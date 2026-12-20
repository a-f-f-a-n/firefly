package com.firefly.mesh.mesh

import android.content.Context
import android.util.Log
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.RoomStorageBridge
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.ConversationEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.nativebridge.DeliveredMessageDto
import com.firefly.mesh.nativebridge.FireflyNative
import com.firefly.mesh.nativebridge.NativeEventBridge
import com.firefly.mesh.nativebridge.NativeNodeStats
import com.firefly.mesh.nativebridge.NativeSendResult
import com.firefly.mesh.nativebridge.NetworkEventDto
import com.firefly.mesh.nativebridge.NodeConfigDto
import com.firefly.mesh.nativebridge.PeerRecordDto
import com.firefly.mesh.settings.BatteryMonitor
import com.firefly.mesh.settings.BatteryStatus
import com.firefly.mesh.settings.EffectiveResourcePolicy
import com.firefly.mesh.settings.ResourcePolicyEvaluator
import com.firefly.mesh.settings.ResourceSettings
import com.firefly.mesh.settings.SettingsRepository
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
    private val onTick: () -> Unit = {},
    private val settingsRepository: SettingsRepository? = null,
    private val batteryMonitor: BatteryMonitor? = null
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
    private var userRelayEnabled: Boolean = false

    @Volatile
    private var userDiscoverable: Boolean = true

    @Volatile
    private var localDisplayName: String = "Firefly Node"

    private var lastSuspendedForLowBattery: Boolean = false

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

    private val _nodeStats = MutableStateFlow(NativeNodeStats())
    val nodeStats: StateFlow<NativeNodeStats> = _nodeStats.asStateFlow()

    private val _effectivePolicy = MutableStateFlow(EffectiveResourcePolicy())
    val effectivePolicy: StateFlow<EffectiveResourcePolicy> = _effectivePolicy.asStateFlow()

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

            batteryMonitor?.start()
            userRelayEnabled = profile.relayEnabled
            userDiscoverable = profile.discoverable
            localDisplayName = profile.username

            val initialSettings = settingsRepository?.settingsFlow?.value ?: ResourceSettings()
            val initialBattery = currentBatteryStatus()
            val initialPolicy = ResourcePolicyEvaluator.evaluate(
                userRelayEnabled = userRelayEnabled,
                settings = initialSettings,
                battery = initialBattery,
                currentlySuspended = false
            )
            val config = settingsRepository?.toNodeConfig(
                displayName = profile.username,
                effectiveRelayEnabled = initialPolicy.relayEnabled,
                settings = initialSettings
            ) ?: NodeConfigDto(
                displayName = profile.username,
                relayEnabled = initialPolicy.relayEnabled,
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
                runCatching { batteryMonitor?.stop() }
                _runtimeState.update {
                    it.copy(
                        isRunning = false,
                        lastError = t.message ?: "Failed to initialize native mesh node"
                    )
                }
                return@withLock
            }

            if (handle == 0L) {
                runCatching { batteryMonitor?.stop() }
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
                    localDisplayName = profile.username
                    lastDbConnectedCount = 0
                    lastTransportConnectedCount = 0
                    lastSuspendedForLowBattery = initialPolicy.suspendedForLowBattery
                    _effectivePolicy.value = initialPolicy
                    false
                }
            }

            if (stoppedDuringInit) {
                runCatching { batteryMonitor?.stop() }
                postOnCore { engine.destroyNode(handle) }
                return@withLock
            }

            try {
                runOnCore {
                    val activeHandle = nodeHandle
                    if (activeHandle != 0L) {
                        engine.recoverFromStorage(activeHandle)
                        cachedBeacon = runCatching {
                            engine.createPeerBeacon(activeHandle, currentBatteryPercentForBeacon())
                        }.getOrDefault(ByteArray(0))
                        _nodeStats.value = runCatching {
                            engine.getStats(activeHandle)
                        }.getOrDefault(NativeNodeStats())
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

            if (initialPolicy.suspendedForLowBattery) {
                runCatching {
                    db.networkEventDao().insert(
                        NetworkEventEntity(
                            timestampMs = System.currentTimeMillis(),
                            category = EVENT_LOW_BATTERY_SUSPEND,
                            detail = initialPolicy.suspensionReason
                                ?: "Relaying paused due to low battery",
                            peerId = "",
                            messageId = ""
                        )
                    )
                }.onFailure { Log.w(TAG, "Failed to persist low-battery suspend event", it) }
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
                                    engine.createPeerBeacon(
                                        currentHandle,
                                        currentBatteryPercentForBeacon()
                                    ).also {
                                        cachedBeacon = it.copyOf()
                                    }
                                }
                            }.get(BEACON_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        }.getOrElse { cachedBeacon.copyOf() }
                    }
                }
            )

            val initialPeers = transport.discoveredPeers.value
            lastTransportConnectedCount = initialPeers.count {
                it.connectionState == PeerConnectionState.CONNECTED
            }

            _runtimeState.update {
                it.copy(
                    isRunning = true,
                    relayEnabled = initialPolicy.relayEnabled,
                    discoverable = userDiscoverable,
                    discoveredPeerCount = initialPeers.size,
                    connectedPeerCount = lastTransportConnectedCount,
                    lastError = null,
                    suspendedForLowBattery = initialPolicy.suspendedForLowBattery,
                    batteryPercent = initialBattery.levelPercent,
                    batterySavingMode = initialSettings.batterySavingMode
                )
            }

            transport.setBatterySavingMode(initialSettings.batterySavingMode)
            transport.start(
                localDeviceId = profile.deviceId,
                displayName = profile.username,
                discoverable = userDiscoverable,
                relayEnabled = initialPolicy.relayEnabled
            )
            transport.setScanning(initialPolicy.scanningEnabled)

            val startedCleanly = synchronized(stateLock) {
                if (lifecycleGeneration != generation || nodeHandle == 0L) {
                    false
                } else {
                    startTransportObserversLocked()
                    startPolicyObserversLocked()
                    tickerJob?.cancel()
                    tickerJob = scope.launch {
                        while (isActive) {
                            delay(TICK_INTERVAL_MS)
                            if (nodeHandle != 0L) {
                                postOnCore {
                                    val activeHandle = nodeHandle
                                    if (activeHandle != 0L) {
                                        engine.tick(activeHandle)
                                        runCatching {
                                            _nodeStats.value = engine.getStats(activeHandle)
                                        }.onFailure {
                                            Log.w(TAG, "Failed to refresh native mesh node stats", it)
                                        }
                                    }
                                }
                            }
                            runCatching { onTick() }
                                .onFailure { Log.w(TAG, "onTick callback failed", it) }
                        }
                    }
                    true
                }
            }

            if (!startedCleanly) {
                runCatching { transport.stop() }
                return@withLock
            }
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
            lastSuspendedForLowBattery = false
        }

        runCatching { batteryMonitor?.stop() }
            .onFailure { Log.w(TAG, "Error stopping battery monitor", it) }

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
                discoveredPeerCount = 0,
                suspendedForLowBattery = false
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
        userRelayEnabled = relayEnabled
        userDiscoverable = discoverable
        refreshResourcePolicy()
    }

    fun refreshResourcePolicy() {
        val settings = settingsRepository?.settingsFlow?.value ?: ResourceSettings()
        val battery = currentBatteryStatus()

        val policy: EffectiveResourcePolicy
        val wasSuspended: Boolean
        val previousScanningEnabled: Boolean
        val isRunningNow: Boolean
        val discoverableNow: Boolean
        val configChanged: Boolean
        val updatedConfig: NodeConfigDto

        synchronized(stateLock) {
            wasSuspended = lastSuspendedForLowBattery
            previousScanningEnabled = _effectivePolicy.value.scanningEnabled
            policy = ResourcePolicyEvaluator.evaluate(
                userRelayEnabled = userRelayEnabled,
                settings = settings,
                battery = battery,
                currentlySuspended = wasSuspended
            )
            lastSuspendedForLowBattery = policy.suspendedForLowBattery
            isRunningNow = nodeHandle != 0L && _runtimeState.value.isRunning
            discoverableNow = userDiscoverable
            val displayNameNow = localDisplayName
            updatedConfig = settingsRepository?.toNodeConfig(
                displayName = displayNameNow,
                effectiveRelayEnabled = policy.relayEnabled,
                settings = settings
            ) ?: (currentConfig ?: NodeConfigDto(
                displayName = displayNameNow,
                maxTextPayloadBytes = BleConstants.MAX_TEXT_BYTES
            )).copy(
                displayName = displayNameNow,
                relayEnabled = policy.relayEnabled
            )
            configChanged = currentConfig != updatedConfig
            currentConfig = updatedConfig
            _effectivePolicy.value = policy
        }

        _runtimeState.update {
            it.copy(
                relayEnabled = policy.relayEnabled,
                discoverable = discoverableNow,
                suspendedForLowBattery = policy.suspendedForLowBattery,
                batteryPercent = battery.levelPercent,
                batterySavingMode = settings.batterySavingMode
            )
        }

        transport.setBatterySavingMode(settings.batterySavingMode)
        transport.updatePreferences(
            discoverable = discoverableNow,
            relayEnabled = policy.relayEnabled
        )
        if (isRunningNow && (previousScanningEnabled != policy.scanningEnabled || wasSuspended != policy.suspendedForLowBattery)) {
            transport.setScanning(policy.scanningEnabled)
        }

        if (nodeHandle != 0L && (configChanged || wasSuspended != policy.suspendedForLowBattery)) {
            postOnCore {
                val activeHandle = nodeHandle
                val latestConfig = currentConfig
                if (activeHandle != 0L && latestConfig != null) {
                    engine.updateConfig(activeHandle, latestConfig)
                }
            }
        }

        if (isRunningNow && !wasSuspended && policy.suspendedForLowBattery) {
            persistNetworkEvent(
                category = EVENT_LOW_BATTERY_SUSPEND,
                detail = policy.suspensionReason ?: "Relaying paused due to low battery"
            )
        } else if (isRunningNow && wasSuspended && !policy.suspendedForLowBattery) {
            val detail = if (battery.isCharging) {
                "Relaying resumed while charging (${battery.levelPercent}%)"
            } else {
                "Relaying resumed at ${battery.levelPercent}% battery"
            }
            persistNetworkEvent(
                category = EVENT_LOW_BATTERY_RESUME,
                detail = detail
            )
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

    suspend fun refreshStats() {
        val stats = getStats() ?: return
        _nodeStats.value = stats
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

    private fun startPolicyObserversLocked() {
        settingsRepository?.settingsFlow?.let { flow ->
            observerJobs += scope.launch {
                flow.collect {
                    refreshResourcePolicy()
                }
            }
        }
        batteryMonitor?.batteryStatus?.let { flow ->
            observerJobs += scope.launch {
                flow.collect {
                    refreshResourcePolicy()
                }
            }
        }
    }

    private fun currentBatteryStatus(): BatteryStatus {
        return batteryMonitor?.batteryStatus?.value ?: BatteryStatus()
    }

    private fun currentBatteryPercentForBeacon(): Int {
        val status = batteryMonitor?.batteryStatus?.value ?: return UNKNOWN_BATTERY_PERCENT
        return if (status.isUnknown) {
            UNKNOWN_BATTERY_PERCENT
        } else {
            status.levelPercent.coerceIn(0, 100)
        }
    }

    private fun persistNetworkEvent(category: String, detail: String) {
        scope.launch {
            runCatching {
                db.networkEventDao().insert(
                    NetworkEventEntity(
                        timestampMs = System.currentTimeMillis(),
                        category = category,
                        detail = detail,
                        peerId = "",
                        messageId = ""
                    )
                )
            }.onFailure {
                Log.w(TAG, "Failed to persist network event: $category", it)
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
        const val UNKNOWN_BATTERY_PERCENT = 255
        const val EVENT_LOW_BATTERY_SUSPEND = "low_battery_suspend"
        const val EVENT_LOW_BATTERY_RESUME = "low_battery_resume"
    }
}
