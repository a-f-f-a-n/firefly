package com.firefly.mesh.mesh

import android.content.Context
import android.util.Log
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.RoomStorageBridge
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.ConversationEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.nativebridge.DeliveredMessageDto
import com.firefly.mesh.nativebridge.FireflyNative
import com.firefly.mesh.nativebridge.NativeEventBridge
import com.firefly.mesh.nativebridge.NativeNodeStats
import com.firefly.mesh.nativebridge.NativeSendResult
import com.firefly.mesh.nativebridge.NetworkEventDto
import com.firefly.mesh.nativebridge.NodeConfigDto
import com.firefly.mesh.nativebridge.PeerRecordDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

class MeshEngineController(
    private val context: Context,
    private val db: FireflyDatabase,
    private val identityRepository: IdentityRepository,
    private val transport: MeshTransport,
    private val engine: MeshNodeEngine = NativeMeshNodeEngine,
    private val scope: CoroutineScope,
    private val onTick: () -> Unit = {}
) {
    @Volatile
    private var coreThread: Thread? = null

    // All calls into MeshNodeEngine run sequentially on this thread to prevent native races
    // and avoid synchronous re-entry from JNI callbacks.
    private val coreExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, CORE_THREAD_NAME).apply {
            isDaemon = true
            coreThread = this
        }
    }

    private val startMutex = Mutex()
    private val stateLock = Any()
    private var lifecycleGeneration: Long = 0L

    @Volatile
    private var nodeHandle: Long = 0L

    @Volatile
    private var activeConversationId: String? = null

    @Volatile
    private var currentConfig: NodeConfigDto? = null

    @Volatile
    private var cachedBeacon: ByteArray = ByteArray(0)

    @Volatile
    private var lastDbConnectedCount: Int = 0

    @Volatile
    private var lastTransportConnectedCount: Int = 0

    @Volatile
    var localDeviceId: String? = null
        private set

    private var tickerJob: Job? = null
    private val observerJobs = mutableListOf<Job>()

    private val _runtimeState = MutableStateFlow(MeshRuntimeState())
    val runtimeState: StateFlow<MeshRuntimeState> = _runtimeState.asStateFlow()

    val discoveredPeers: StateFlow<List<BlePeerSnapshot>> = transport.discoveredPeers

    private val eventBridge = object : NativeEventBridge {
        override fun onMessageReceived(message: DeliveredMessageDto) {
            db.runInTransaction {
                val existing = db.conversationDao().getConversationSync(message.senderId)
                val contactName = db.contactDao().getContactSync(message.senderId)
                    ?.displayName
                    ?.takeIf { it.isNotBlank() }
                val displayName = contactName ?: existing?.displayName ?: message.senderId.take(10)
                val unreadDelta = if (activeConversationId == message.senderId) 0 else 1
                val messageTimestamp = maxOf(message.receivedAtMs, message.createdAtMs)
                if (existing == null) {
                    db.conversationDao().upsertSync(
                        ConversationEntity(
                            conversationId = message.senderId,
                            peerDeviceId = message.senderId,
                            displayName = displayName,
                            lastMessagePreview = message.textBody,
                            lastMessageAtMs = messageTimestamp,
                            unreadCount = unreadDelta
                        )
                    )
                } else {
                    db.conversationDao().upsertSync(
                        existing.copy(
                            displayName = displayName,
                            lastMessagePreview = message.textBody,
                            lastMessageAtMs = maxOf(existing.lastMessageAtMs, messageTimestamp),
                            unreadCount = existing.unreadCount + unreadDelta
                        )
                    )
                }
            }
        }

        override fun onMessageStateChanged(messageId: String, state: Int) {
            db.messageDao().updateStateSync(messageId, state)
        }

        override fun onPeerUpdated(peer: PeerRecordDto) {
            refreshConnectedPeerCount()
        }

        override fun onNetworkEvent(event: NetworkEventDto) {
            // Already persisted by RoomStorageBridge.appendNetworkEvent.
        }
    }

    fun setActiveConversation(conversationId: String?) {
        activeConversationId = conversationId
    }

    suspend fun start() {
        startMutex.withLock {
            if (_runtimeState.value.isRunning && nodeHandle != 0L) return@withLock

            val generation = synchronized(stateLock) {
                ++lifecycleGeneration
            }

            val profile = try {
                db.profileDao().getProfile()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _runtimeState.update {
                    it.copy(
                        isRunning = false,
                        lastError = t.message ?: "Failed to load local profile"
                    )
                }
                return@withLock
            }

            if (profile == null) {
                _runtimeState.update {
                    it.copy(isRunning = false, lastError = "No local identity profile found")
                }
                return@withLock
            }

            if (engine === NativeMeshNodeEngine && !FireflyNative.isLoaded) {
                _runtimeState.update {
                    it.copy(
                        isRunning = false,
                        lastError = "Native Firefly core library is not loaded"
                    )
                }
                return@withLock
            }

            val identity = try {
                identityRepository.loadUnwrappedIdentity()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _runtimeState.update {
                    it.copy(
                        isRunning = false,
                        lastError = t.message ?: "Failed to unwrap local identity keys"
                    )
                }
                return@withLock
            }

            if (identity == null) {
                _runtimeState.update {
                    it.copy(isRunning = false, lastError = "No local identity keys found")
                }
                return@withLock
            }

            val config = NodeConfigDto(
                displayName = profile.username,
                relayEnabled = profile.relayEnabled,
                maxTextPayloadBytes = BleConstants.MAX_TEXT_BYTES
            )

            val handle = try {
                // Keep coroutine non-cancellable until initNode returns so secret key zeroing
                // never races against native key reads.
                withContext(NonCancellable) {
                    runOnCore {
                        try {
                            engine.initNode(
                                identity = identity,
                                config = config,
                                storageBridge = RoomStorageBridge(db),
                                transportBridge = transport,
                                eventBridge = eventBridge
                            )
                        } finally {
                            identity.signSecretKey.fill(0)
                            identity.boxSecretKey.fill(0)
                        }
                    }
                }
            } catch (t: Throwable) {
                identity.signSecretKey.fill(0)
                identity.boxSecretKey.fill(0)
                _runtimeState.update {
                    it.copy(
                        isRunning = false,
                        lastError = t.message ?: "Failed to initialize native mesh node"
                    )
                }
                return@withLock
            }

            if (handle == 0L) {
                _runtimeState.update {
                    it.copy(
                        isRunning = false,
                        lastError = "Native mesh node returned an invalid handle"
                    )
                }
                return@withLock
            }

            val stoppedDuringInit = synchronized(stateLock) {
                if (lifecycleGeneration != generation) {
                    true
                } else {
                    nodeHandle = handle
                    currentConfig = config
                    localDeviceId = profile.deviceId
                    lastDbConnectedCount = 0
                    lastTransportConnectedCount = 0
                    false
                }
            }

            if (stoppedDuringInit) {
                postOnCore { engine.destroyNode(handle) }
                return@withLock
            }

            try {
                runOnCore {
                    val activeHandle = nodeHandle
                    if (activeHandle != 0L) {
                        engine.recoverFromStorage(activeHandle)
                        cachedBeacon = runCatching {
                            engine.createPeerBeacon(activeHandle)
                        }.getOrDefault(ByteArray(0))
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Storage recovery failed during mesh start", t)
            }

            if (synchronized(stateLock) { lifecycleGeneration != generation || nodeHandle == 0L }) {
                return@withLock
            }

            transport.setCallbacks(
                onPeerConnected = { peer ->
                    postOnCore {
                        val activeHandle = nodeHandle
                        if (activeHandle != 0L) {
                            engine.onPeerConnected(activeHandle, peer)
                        }
                    }
                },
                onPeerDisconnected = { peerId ->
                    postOnCore {
                        val activeHandle = nodeHandle
                        if (activeHandle != 0L) {
                            engine.onPeerDisconnected(activeHandle, peerId)
                        }
                    }
                },
                onPacketReceived = { fromPeerId, rawBytes ->
                    val payloadCopy = rawBytes.copyOf()
                    postOnCore {
                        val activeHandle = nodeHandle
                        if (activeHandle != 0L) {
                            engine.onPacketReceived(activeHandle, fromPeerId, payloadCopy)
                        }
                    }
                },
                createLocalBeacon = {
                    val activeHandle = nodeHandle
                    when {
                        activeHandle == 0L -> ByteArray(0)
                        Thread.currentThread() === coreThread -> cachedBeacon.copyOf()
                        else -> runCatching {
                            submitOnCore {
                                val currentHandle = nodeHandle
                                if (currentHandle == 0L) {
                                    ByteArray(0)
                                } else {
                                    engine.createPeerBeacon(currentHandle).also {
                                        cachedBeacon = it.copyOf()
                                    }
                                }
                            }.get(BEACON_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        }.getOrElse { cachedBeacon.copyOf() }
                    }
                }
            )

            synchronized(stateLock) {
                if (lifecycleGeneration != generation || nodeHandle == 0L) return@withLock
                startTransportObserversLocked()
                tickerJob?.cancel()
                tickerJob = scope.launch {
                    while (isActive) {
                        delay(TICK_INTERVAL_MS)
                        if (nodeHandle != 0L) {
                            postOnCore {
                                val activeHandle = nodeHandle
                                if (activeHandle != 0L) {
                                    engine.tick(activeHandle)
                                }
                            }
                        }
                        runCatching { onTick() }
                            .onFailure { Log.w(TAG, "onTick callback failed", it) }
                    }
                }
            }

            val initialPeers = transport.discoveredPeers.value
            lastTransportConnectedCount = initialPeers.count {
                it.connectionState == PeerConnectionState.CONNECTED
            }

            _runtimeState.update {
                it.copy(
                    isRunning = true,
                    relayEnabled = profile.relayEnabled,
                    discoverable = profile.discoverable,
                    discoveredPeerCount = initialPeers.size,
                    connectedPeerCount = lastTransportConnectedCount,
                    lastError = null
                )
            }

            transport.start(
                localDeviceId = profile.deviceId,
                displayName = profile.username,
                discoverable = profile.discoverable,
                relayEnabled = profile.relayEnabled
            )
        }
    }

    fun stop() {
        val handleToDestroy: Long
        synchronized(stateLock) {
            lifecycleGeneration += 1
            tickerJob?.cancel()
            tickerJob = null
            observerJobs.forEach { it.cancel() }
            observerJobs.clear()

            handleToDestroy = nodeHandle
            nodeHandle = 0L
            cachedBeacon = ByteArray(0)
            lastDbConnectedCount = 0
            lastTransportConnectedCount = 0
        }

        runCatching { transport.stop() }
            .onFailure { Log.w(TAG, "Error stopping mesh transport", it) }

        if (handleToDestroy != 0L) {
            postOnCore {
                engine.destroyNode(handleToDestroy)
            }
        }

        _runtimeState.update {
            it.copy(
                isRunning = false,
                isAdvertising = false,
                isScanning = false,
                connectedPeerCount = 0,
                discoveredPeerCount = 0
            )
        }
    }

    suspend fun sendTextMessage(recipientId: String, text: String): Result<String> {
        if (nodeHandle == 0L) {
            return Result.failure(IllegalStateException("Mesh engine is not running"))
        }
        return try {
            val sendResult = runOnCore {
                val activeHandle = nodeHandle
                if (activeHandle == 0L) {
                    NativeSendResult(
                        errorCode = -1,
                        messageId = null,
                        errorMessage = "Mesh engine is not running"
                    )
                } else {
                    engine.sendTextMessage(activeHandle, recipientId, text)
                }
            }
            if (sendResult.errorCode == 0 && sendResult.messageId != null) {
                Result.success(sendResult.messageId)
            } else {
                Result.failure(
                    IllegalStateException(
                        sendResult.errorMessage
                            ?: "Failed to send message (error ${sendResult.errorCode})"
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun markMessageRead(messageId: String) {
        if (nodeHandle == 0L) return
        postOnCore {
            val activeHandle = nodeHandle
            if (activeHandle != 0L) {
                engine.markMessageRead(activeHandle, messageId)
            }
        }
    }

    fun syncRelayPreferences(relayEnabled: Boolean, discoverable: Boolean) {
        _runtimeState.update {
            it.copy(relayEnabled = relayEnabled, discoverable = discoverable)
        }
        transport.updatePreferences(discoverable = discoverable, relayEnabled = relayEnabled)
        val updatedConfig = (currentConfig ?: NodeConfigDto(
            maxTextPayloadBytes = BleConstants.MAX_TEXT_BYTES
        )).copy(relayEnabled = relayEnabled)
        currentConfig = updatedConfig
        if (nodeHandle == 0L) return
        postOnCore {
            val activeHandle = nodeHandle
            if (activeHandle != 0L) {
                engine.updateConfig(activeHandle, updatedConfig)
            }
        }
    }

    fun syncContactAdded(contact: ContactEntity) {
        if (nodeHandle == 0L) return
        val signPk = contact.signPublicKey.copyOf()
        val boxPk = contact.boxPublicKey.copyOf()
        postOnCore {
            val activeHandle = nodeHandle
            if (activeHandle != 0L) {
                engine.addContact(
                    handle = activeHandle,
                    deviceId = contact.deviceId,
                    signPk = signPk,
                    boxPk = boxPk,
                    displayName = contact.displayName,
                    verified = contact.verified,
                    blocked = contact.blocked
                )
            }
        }
    }

    fun syncContactBlocked(deviceId: String, blocked: Boolean) {
        if (nodeHandle == 0L) return
        postOnCore {
            val activeHandle = nodeHandle
            if (activeHandle != 0L) {
                engine.blockContact(activeHandle, deviceId, blocked)
            }
        }
    }

    fun syncContactRemoved(deviceId: String) {
        if (nodeHandle == 0L) return
        postOnCore {
            val activeHandle = nodeHandle
            if (activeHandle != 0L) {
                engine.removeContact(activeHandle, deviceId)
            }
        }
    }

    fun connectPeer(addressOrId: String) {
        transport.connectPeer(addressOrId)
    }

    fun disconnectPeer(addressOrId: String) {
        transport.disconnectPeer(addressOrId)
    }

    fun setScanning(enabled: Boolean) {
        transport.setScanning(enabled)
    }

    suspend fun getStats(): NativeNodeStats? {
        if (nodeHandle == 0L) return null
        return try {
            runOnCore {
                val activeHandle = nodeHandle
                if (activeHandle == 0L) null else engine.getStats(activeHandle)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to retrieve native mesh node stats", t)
            null
        }
    }

    private fun startTransportObserversLocked() {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()

        observerJobs += scope.launch {
            transport.isAdvertising.collect { advertising ->
                _runtimeState.update { it.copy(isAdvertising = advertising) }
            }
        }
        observerJobs += scope.launch {
            transport.isScanning.collect { scanning ->
                _runtimeState.update { it.copy(isScanning = scanning) }
            }
        }
        observerJobs += scope.launch {
            transport.lastError.collect { error ->
                _runtimeState.update { it.copy(lastError = error) }
            }
        }
        observerJobs += scope.launch {
            transport.discoveredPeers.collect { peers ->
                lastTransportConnectedCount = peers.count {
                    it.connectionState == PeerConnectionState.CONNECTED
                }
                _runtimeState.update {
                    it.copy(
                        discoveredPeerCount = peers.size,
                        connectedPeerCount = maxOf(lastDbConnectedCount, lastTransportConnectedCount)
                    )
                }
            }
        }
    }

    private fun refreshConnectedPeerCount() {
        scope.launch {
            val dbCount = runCatching {
                db.peerDao().listPeers().count { it.connected }
            }.getOrNull()
            if (dbCount != null) {
                lastDbConnectedCount = dbCount
            }
            _runtimeState.update {
                it.copy(
                    connectedPeerCount = maxOf(lastDbConnectedCount, lastTransportConnectedCount)
                )
            }
        }
    }

    private fun postOnCore(block: () -> Unit) {
        coreExecutor.execute {
            try {
                block()
            } catch (t: Throwable) {
                Log.w(TAG, "Core mesh operation failed", t)
            }
        }
    }

    private fun <T> submitOnCore(block: () -> T): Future<T> = coreExecutor.submit(block)

    private suspend fun <T> runOnCore(block: () -> T): T {
        val deferred = CompletableDeferred<T>()
        try {
            coreExecutor.execute {
                try {
                    deferred.complete(block())
                } catch (t: Throwable) {
                    deferred.completeExceptionally(t)
                }
            }
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
        }
        return deferred.await()
    }

    private companion object {
        const val TAG = "MeshEngineController"
        const val CORE_THREAD_NAME = "firefly-mesh-core"
        const val TICK_INTERVAL_MS = 5_000L
        const val BEACON_TIMEOUT_SECONDS = 2L
    }
}
