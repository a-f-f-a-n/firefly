package com.firefly.mesh.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.firefly.mesh.FireflyApplication
import com.firefly.mesh.data.DiagnosticsRepository
import com.firefly.mesh.data.GroupRepository
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.MessagingRepository
import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.ConversationEntity
import com.firefly.mesh.data.db.FileTransferEntity
import com.firefly.mesh.data.db.GroupEntity
import com.firefly.mesh.data.db.GroupMemberEntity
import com.firefly.mesh.data.db.GroupMessageEntity
import com.firefly.mesh.data.db.MessageEntity
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.data.db.PeerEntity
import com.firefly.mesh.data.db.ProfileEntity
import com.firefly.mesh.data.db.RelayQueueEntity
import com.firefly.mesh.mesh.BlePeerSnapshot
import com.firefly.mesh.mesh.MeshEngineController
import com.firefly.mesh.mesh.MeshForegroundService
import com.firefly.mesh.mesh.MeshRuntimeState
import com.firefly.mesh.mesh.MessageDetailsUi
import com.firefly.mesh.mesh.NetworkTopologyBuilder
import com.firefly.mesh.nativebridge.NativeNodeStats
import com.firefly.mesh.qr.ContactQrCodec
import com.firefly.mesh.settings.BatteryMonitor
import com.firefly.mesh.settings.BatteryStatus
import com.firefly.mesh.settings.EffectiveResourcePolicy
import com.firefly.mesh.settings.NetworkGraphSnapshot
import com.firefly.mesh.settings.RelayDashboardSnapshot
import com.firefly.mesh.settings.ResourceSettings
import com.firefly.mesh.settings.SettingsRepository
import com.firefly.mesh.transfer.FileTransferManager
import com.firefly.mesh.transfer.WifiDirectConnectionUi
import com.firefly.mesh.transfer.WifiDirectPeerUi
import com.firefly.mesh.wifidirect.WifiDirectManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private data class RelayStorageInputs(
    val usedBytes: Long,
    val queueItems: List<RelayQueueEntity>,
    val pendingOutgoingCount: Int,
    val maxStorageMb: Int
)

private data class LocalTopologyInputs(
    val profile: ProfileEntity?,
    val effectivePolicy: EffectiveResourcePolicy,
    val contacts: List<ContactEntity>
)

private data class PeerTopologyInputs(
    val livePeers: List<BlePeerSnapshot>,
    val savedPeers: List<PeerEntity>
)

private data class MetricsTopologyInputs(
    val relayQueue: List<RelayQueueEntity>,
    val pendingOutgoingCount: Int,
    val stats: NativeNodeStats,
    val averageHopCount: Double,
    val recentEvents: List<NetworkEventEntity>
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FireflyApplication
    private val repository: IdentityRepository = app.identityRepository
    private val messagingRepository: MessagingRepository = app.messagingRepository
    private val groupRepository: GroupRepository = app.groupRepository
    private val wifiDirectManager: WifiDirectManager = app.wifiDirectManager
    private val fileTransferManager: FileTransferManager = app.fileTransferManager
    private val meshEngineController: MeshEngineController = app.meshEngineController
    private val settingsRepository: SettingsRepository = app.settingsRepository
    private val batteryMonitor: BatteryMonitor = app.batteryMonitor
    private val diagnosticsRepository: DiagnosticsRepository = app.diagnosticsRepository

    private val _profile = MutableStateFlow<ProfileEntity?>(null)
    val profile: StateFlow<ProfileEntity?> = _profile.asStateFlow()

    private val _isProfileLoaded = MutableStateFlow(false)
    val isProfileLoaded: StateFlow<Boolean> = _isProfileLoaded.asStateFlow()

    private val _contacts = MutableStateFlow<List<ContactEntity>>(emptyList())
    val contacts: StateFlow<List<ContactEntity>> = _contacts.asStateFlow()

    private val _conversations = MutableStateFlow<List<ConversationEntity>>(emptyList())
    val conversations: StateFlow<List<ConversationEntity>> = _conversations.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeMessages: StateFlow<List<MessageEntity>> = _activeConversationId
        .flatMapLatest { conversationId ->
            if (conversationId == null) {
                flowOf(emptyList())
            } else {
                messagingRepository.observeMessages(conversationId)
                    .catch { throwable ->
                        _errorMessage.value = formatThrowable(
                            throwable,
                            "Failed to load messages."
                        )
                        emit(emptyList())
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val _activeGroupId = MutableStateFlow<String?>(null)
    val activeGroupId: StateFlow<String?> = _activeGroupId.asStateFlow()

    val groups: StateFlow<List<GroupEntity>> = groupRepository.groupsFlow
        .catch { throwable ->
            _errorMessage.value = formatThrowable(throwable, "Failed to load groups.")
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeGroupMembers: StateFlow<List<GroupMemberEntity>> = _activeGroupId
        .flatMapLatest { groupId ->
            if (groupId == null) {
                flowOf(emptyList())
            } else {
                groupRepository.observeMembers(groupId)
                    .catch { throwable ->
                        _errorMessage.value = formatThrowable(
                            throwable,
                            "Failed to load group members."
                        )
                        emit(emptyList())
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    @OptIn(ExperimentalCoroutinesApi::class)
    val activeGroupMessages: StateFlow<List<GroupMessageEntity>> = _activeGroupId
        .flatMapLatest { groupId ->
            if (groupId == null) {
                flowOf(emptyList())
            } else {
                groupRepository.observeMessages(groupId)
                    .catch { throwable ->
                        _errorMessage.value = formatThrowable(
                            throwable,
                            "Failed to load group messages."
                        )
                        emit(emptyList())
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val wifiDirectPeers: StateFlow<List<WifiDirectPeerUi>> = wifiDirectManager.peersFlow

    val wifiDirectConnection: StateFlow<WifiDirectConnectionUi> = wifiDirectManager.connectionFlow

    val fileTransfers: StateFlow<List<FileTransferEntity>> = fileTransferManager.transfersFlow
        .catch { throwable ->
            _errorMessage.value = formatThrowable(throwable, "Failed to load file transfers.")
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val nearbyPeers: StateFlow<List<BlePeerSnapshot>> = meshEngineController.discoveredPeers

    private val _savedPeers = MutableStateFlow<List<PeerEntity>>(emptyList())
    val savedPeers: StateFlow<List<PeerEntity>> = _savedPeers.asStateFlow()

    val meshState: StateFlow<MeshRuntimeState> = meshEngineController.runtimeState

    val resourceSettings: StateFlow<ResourceSettings> = settingsRepository.settingsFlow

    val batteryStatus: StateFlow<BatteryStatus> = batteryMonitor.batteryStatus

    val effectivePolicy: StateFlow<EffectiveResourcePolicy> = meshEngineController.effectivePolicy

    val nodeStats: StateFlow<NativeNodeStats> = meshEngineController.nodeStats

    private val _selectedMessageDetails = MutableStateFlow<MessageDetailsUi?>(null)
    val selectedMessageDetails: StateFlow<MessageDetailsUi?> = _selectedMessageDetails.asStateFlow()

    private val _tableCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val tableCounts: StateFlow<Map<String, Int>> = _tableCounts.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    val networkEvents: StateFlow<List<NetworkEventEntity>> = diagnosticsRepository.recentEventsFlow
        .catch { throwable ->
            _errorMessage.value = formatThrowable(throwable, "Failed to load diagnostic events.")
            emit(emptyList())
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val relayQueue: StateFlow<List<RelayQueueEntity>> = diagnosticsRepository.relayQueueFlow
        .catch { emit(emptyList()) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    private val totalRelayBytes: StateFlow<Long> = diagnosticsRepository.totalRelayBytesFlow
        .catch { emit(0L) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0L
        )

    private val pendingOutgoingCount: StateFlow<Int> = diagnosticsRepository.pendingOutgoingCountFlow
        .catch { emit(0) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0
        )

    private val averageHopCount: StateFlow<Double> = diagnosticsRepository.averageHopCountFlow
        .catch { emit(0.0) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0.0
        )

    private val relayStorageInputs = combine(
        totalRelayBytes,
        relayQueue,
        pendingOutgoingCount,
        resourceSettings
    ) { usedBytes, queueItems, pendingCount, settings ->
        RelayStorageInputs(
            usedBytes = usedBytes,
            queueItems = queueItems,
            pendingOutgoingCount = pendingCount,
            maxStorageMb = settings.maxRelayStorageMb
        )
    }

    val relayDashboard: StateFlow<RelayDashboardSnapshot> = combine(
        relayStorageInputs,
        nodeStats,
        batteryStatus,
        effectivePolicy
    ) { storage, stats, battery, policy ->
        RelayDashboardSnapshot(
            relayStorageUsedBytes = storage.usedBytes,
            relayStorageMaxBytes = storage.maxStorageMb.toLong() * 1024L * 1024L,
            relayQueueItems = storage.queueItems,
            pendingOutgoingCount = storage.pendingOutgoingCount,
            stats = stats,
            batteryStatus = battery,
            effectivePolicy = policy
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RelayDashboardSnapshot()
    )

    private val localTopologyInputs = combine(
        _profile,
        effectivePolicy,
        _contacts
    ) { profile, policy, contacts ->
        LocalTopologyInputs(
            profile = profile,
            effectivePolicy = policy,
            contacts = contacts
        )
    }

    private val peerTopologyInputs = combine(
        nearbyPeers,
        _savedPeers
    ) { livePeers, savedPeers ->
        PeerTopologyInputs(
            livePeers = livePeers,
            savedPeers = savedPeers
        )
    }

    private val metricsTopologyInputs = combine(
        relayQueue,
        pendingOutgoingCount,
        nodeStats,
        averageHopCount,
        networkEvents
    ) { queue, pendingCount, stats, avgHop, events ->
        MetricsTopologyInputs(
            relayQueue = queue,
            pendingOutgoingCount = pendingCount,
            stats = stats,
            averageHopCount = avgHop,
            recentEvents = events
        )
    }

    val topologySnapshot: StateFlow<NetworkGraphSnapshot> = combine(
        localTopologyInputs,
        peerTopologyInputs,
        metricsTopologyInputs
    ) { local, peers, metrics ->
        val currentProfile = local.profile
        NetworkTopologyBuilder.build(
            localDeviceId = currentProfile?.deviceId ?: "local",
            localName = currentProfile?.username?.takeIf { it.isNotBlank() } ?: "You",
            localRelayEnabled = local.effectivePolicy.relayEnabled,
            livePeers = peers.livePeers,
            savedPeers = peers.savedPeers,
            contacts = local.contacts,
            relayQueue = metrics.relayQueue,
            pendingOutgoingCount = metrics.pendingOutgoingCount,
            stats = metrics.stats,
            averageHopCount = metrics.averageHopCount,
            recentEvents = metrics.recentEvents
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NetworkGraphSnapshot()
    )

    init {
        viewModelScope.launch {
            repository.profileFlow
                .catch { throwable ->
                    _errorMessage.value = formatThrowable(throwable, "Failed to load local profile.")
                    _isProfileLoaded.value = true
                }
                .collect { loadedProfile ->
                    _profile.value = loadedProfile
                    _isProfileLoaded.value = true
                }
        }

        viewModelScope.launch {
            repository.contactsFlow
                .catch { throwable ->
                    _errorMessage.value = formatThrowable(throwable, "Failed to load contacts.")
                }
                .collect { loadedContacts ->
                    _contacts.value = loadedContacts
                }
        }

        viewModelScope.launch {
            messagingRepository.conversationsFlow
                .catch { throwable ->
                    _errorMessage.value = formatThrowable(throwable, "Failed to load conversations.")
                }
                .collect { loadedConversations ->
                    _conversations.value = loadedConversations
                }
        }

        viewModelScope.launch {
            messagingRepository.peersFlow
                .catch { throwable ->
                    _errorMessage.value = formatThrowable(throwable, "Failed to load peers.")
                }
                .collect { loadedPeers ->
                    _savedPeers.value = loadedPeers
                }
        }
    }

    fun createIdentity(username: String, relayEnabled: Boolean, discoverable: Boolean) {
        val cleanName = username.trim()
        if (cleanName.isEmpty()) {
            _errorMessage.value = "Display name cannot be blank."
            return
        }
        runGuarded(
            successMessage = "Offline identity created.",
            fallbackError = "Could not create offline identity."
        ) {
            repository.createOfflineIdentity(
                username = cleanName,
                relayEnabled = relayEnabled,
                discoverable = discoverable
            )
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun updateRelayPreference(relayEnabled: Boolean, discoverable: Boolean) {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not update mesh preferences."
        ) {
            repository.updateRelayPreference(
                relayEnabled = relayEnabled,
                discoverable = discoverable
            )
            meshEngineController.syncRelayPreferences(
                relayEnabled = relayEnabled,
                discoverable = discoverable
            )
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun addContactFromQr(qrText: String) {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not import contact QR code."
        ) {
            val result = repository.addContactFromQr(qrText)
            result.fold(
                onSuccess = { contact ->
                    meshEngineController.syncContactAdded(contact)
                    _statusMessage.value = "Added ${contact.displayName}."
                    _tableCounts.value = repository.getTableCounts()
                },
                onFailure = { throwable ->
                    _errorMessage.value = formatThrowable(
                        throwable,
                        "Invalid Firefly contact QR code."
                    )
                }
            )
        }
    }

    fun handleScannedQr(qrText: String) {
        if (qrText.trim().startsWith("firefly://group/")) {
            joinGroupFromQr(qrText)
        } else {
            addContactFromQr(qrText)
        }
    }

    fun createGroup(name: String, invitedContacts: List<ContactEntity>) {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not create group."
        ) {
            val group = groupRepository.createGroup(name, invitedContacts)
            _activeConversationId.value = null
            _selectedMessageDetails.value = null
            meshEngineController.setActiveConversation(null)
            _activeGroupId.value = group.groupId
            _statusMessage.value = "Created group ${group.name}."
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun joinGroupFromQr(qrText: String) {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not join group from QR code."
        ) {
            val result = groupRepository.joinGroupFromQr(qrText)
            result.fold(
                onSuccess = { group ->
                    _activeConversationId.value = null
                    _selectedMessageDetails.value = null
                    meshEngineController.setActiveConversation(null)
                    _activeGroupId.value = group.groupId
                    _statusMessage.value = "Joined ${group.name}."
                    _tableCounts.value = repository.getTableCounts()
                },
                onFailure = { throwable ->
                    _errorMessage.value = formatThrowable(
                        throwable,
                        "Invalid Firefly group QR code."
                    )
                }
            )
        }
    }

    fun openGroup(groupId: String) {
        _activeConversationId.value = null
        _selectedMessageDetails.value = null
        meshEngineController.setActiveConversation(null)
        _activeGroupId.value = groupId
    }

    fun closeGroup() {
        _activeGroupId.value = null
    }

    fun sendGroupMessage(groupId: String, body: String) {
        viewModelScope.launch {
            try {
                val result = groupRepository.sendGroupMessage(groupId, body)
                result.onFailure { throwable ->
                    _errorMessage.value = formatThrowable(
                        throwable,
                        "Could not send group message."
                    )
                }
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(
                    throwable,
                    "Could not send group message."
                )
            }
        }
    }

    fun inviteContactToGroup(groupId: String, contact: ContactEntity) {
        runGuarded(
            successMessage = "Invited ${contact.displayName}.",
            fallbackError = "Could not invite contact to group."
        ) {
            groupRepository.inviteMember(groupId, contact)
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun removeMemberAndRotateKey(groupId: String, deviceId: String) {
        runGuarded(
            successMessage = "Member removed and group key rotated.",
            fallbackError = "Could not remove member and rotate key."
        ) {
            groupRepository.removeMemberAndRotateKey(groupId, deviceId)
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun leaveGroup(groupId: String) {
        runGuarded(
            successMessage = "Left group.",
            fallbackError = "Could not leave group."
        ) {
            groupRepository.leaveGroup(groupId)
            if (_activeGroupId.value == groupId) {
                _activeGroupId.value = null
            }
            _tableCounts.value = repository.getTableCounts()
        }
    }

    suspend fun buildGroupQrUri(groupId: String): Result<String> {
        return groupRepository.buildGroupInviteQr(groupId)
    }

    fun setContactVerified(deviceId: String, verified: Boolean) {
        runGuarded(
            successMessage = if (verified) "Contact marked verified." else "Contact marked unverified.",
            fallbackError = "Could not update verification status."
        ) {
            repository.setContactVerified(deviceId, verified)
        }
    }

    fun setContactBlocked(deviceId: String, blocked: Boolean) {
        runGuarded(
            successMessage = if (blocked) "Contact blocked." else "Contact unblocked.",
            fallbackError = "Could not update blocked status."
        ) {
            repository.setContactBlocked(deviceId, blocked)
            meshEngineController.syncContactBlocked(deviceId, blocked)
        }
    }

    fun removeContact(deviceId: String) {
        runGuarded(
            successMessage = "Contact removed.",
            fallbackError = "Could not remove contact."
        ) {
            repository.removeContact(deviceId)
            meshEngineController.syncContactRemoved(deviceId)
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun openConversation(peerDeviceId: String) {
        _activeGroupId.value = null
        _activeConversationId.value = peerDeviceId
        _selectedMessageDetails.value = null
        meshEngineController.setActiveConversation(peerDeviceId)
        viewModelScope.launch {
            runCatching {
                messagingRepository.markConversationRead(peerDeviceId)
            }.onFailure { throwable ->
                _errorMessage.value = formatThrowable(
                    throwable,
                    "Could not mark conversation read."
                )
            }
        }
    }

    fun closeConversation() {
        _activeConversationId.value = null
        _selectedMessageDetails.value = null
        meshEngineController.setActiveConversation(null)
    }

    fun sendMessage(peerDeviceId: String, text: String) {
        viewModelScope.launch {
            try {
                val result = messagingRepository.sendMessage(peerDeviceId, text)
                result.onFailure { throwable ->
                    _errorMessage.value = formatThrowable(throwable, "Could not send message.")
                }
            } catch (error: UnsatisfiedLinkError) {
                _errorMessage.value =
                    "Native Firefly crypto library failed to load: ${error.localizedMessage ?: "missing libfirefly_native.so"}"
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(throwable, "Could not send message.")
            }
        }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            try {
                messagingRepository.deleteMessage(messageId)
                if (_selectedMessageDetails.value?.message?.messageId == messageId) {
                    _selectedMessageDetails.value = null
                }
                _statusMessage.value = "Message deleted."
                runCatching { _tableCounts.value = repository.getTableCounts() }
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(throwable, "Could not delete message.")
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            try {
                messagingRepository.deleteConversation(conversationId)
                if (_activeConversationId.value == conversationId) {
                    closeConversation()
                }
                _statusMessage.value = "Conversation deleted."
                runCatching { _tableCounts.value = repository.getTableCounts() }
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(throwable, "Could not delete conversation.")
            }
        }
    }

    fun inspectMessage(messageId: String) {
        viewModelScope.launch {
            try {
                val details = messagingRepository.getMessageDetails(messageId)
                _selectedMessageDetails.value = details
                if (details == null) {
                    _errorMessage.value = "Message details are no longer available."
                }
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(throwable, "Could not load message details.")
            }
        }
    }

    fun clearMessageDetails() {
        _selectedMessageDetails.value = null
    }

    fun startMesh() {
        runCatching {
            MeshForegroundService.start(getApplication())
        }.onFailure { throwable ->
            _errorMessage.value = formatThrowable(throwable, "Could not start mesh service.")
        }
    }

    fun stopMesh() {
        runCatching {
            MeshForegroundService.stop(getApplication())
        }.onFailure { throwable ->
            _errorMessage.value = formatThrowable(throwable, "Could not stop mesh service.")
        }
    }

    fun toggleScanning(enabled: Boolean) {
        meshEngineController.setScanning(enabled)
    }

    fun connectPeer(addressOrId: String) {
        meshEngineController.connectPeer(addressOrId)
    }

    fun disconnectPeer(addressOrId: String) {
        meshEngineController.disconnectPeer(addressOrId)
    }

    fun startFileTransferServices() {
        wifiDirectManager.start()
        fileTransferManager.startServer()
    }

    fun startWifiDirectDiscovery() {
        wifiDirectManager.start()
        fileTransferManager.startServer()
        wifiDirectManager.discoverPeers()
    }

    fun connectWifiDirectPeer(deviceAddress: String) {
        wifiDirectManager.start()
        fileTransferManager.startServer()
        wifiDirectManager.connect(deviceAddress)
    }

    fun disconnectWifiDirect() {
        wifiDirectManager.disconnect()
    }

    fun sendFileToPeer(
        uri: Uri,
        hostAddress: String,
        peerDeviceId: String,
        peerName: String
    ) {
        val cleanHost = hostAddress.trim()
        if (cleanHost.isEmpty()) {
            _errorMessage.value = "Enter a valid peer IP address before sending a file."
            return
        }
        viewModelScope.launch {
            try {
                val result = fileTransferManager.sendFileUri(
                    peerDeviceId = peerDeviceId,
                    peerName = peerName,
                    hostAddress = cleanHost,
                    uri = uri
                )
                result.fold(
                    onSuccess = { transfer ->
                        _statusMessage.value = "Sent ${transfer.fileName} (SHA-256 verified)."
                    },
                    onFailure = { throwable ->
                        _errorMessage.value = formatThrowable(
                            throwable,
                            "File transfer failed."
                        )
                    }
                )
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(throwable, "File transfer failed.")
            }
        }
    }

    fun approveFileTransfer(transferId: String) {
        fileTransferManager.approveIncoming(transferId)
        _statusMessage.value = "Incoming file transfer accepted."
    }

    fun declineFileTransfer(transferId: String) {
        fileTransferManager.declineIncoming(transferId)
        _statusMessage.value = "Incoming file transfer declined."
    }

    fun resumeFileTransfer(
        transferId: String,
        hostAddress: String = wifiDirectConnection.value.groupOwnerAddress.orEmpty()
    ) {
        val cleanHost = hostAddress.trim()
        if (cleanHost.isEmpty()) {
            _errorMessage.value = "Connect to the Wi-Fi Direct peer or enter its IP address to resume."
            return
        }
        viewModelScope.launch {
            try {
                val result = fileTransferManager.resumeOutgoing(transferId, cleanHost)
                result.fold(
                    onSuccess = {
                        _statusMessage.value = "Transfer resumed and verified."
                    },
                    onFailure = { throwable ->
                        _errorMessage.value = formatThrowable(
                            throwable,
                            "Could not resume file transfer."
                        )
                    }
                )
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(
                    throwable,
                    "Could not resume file transfer."
                )
            }
        }
    }

    fun updateResourceSettings(transform: (ResourceSettings) -> ResourceSettings) {
        viewModelScope.launch {
            try {
                settingsRepository.update(transform)
                meshEngineController.refreshResourcePolicy()
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(
                    throwable,
                    "Could not update resource settings."
                )
            }
        }
    }

    fun clearDiagnosticLogs() {
        viewModelScope.launch {
            try {
                diagnosticsRepository.clearNetworkEvents()
                _statusMessage.value = "Diagnostic logs cleared."
                _tableCounts.value = repository.getTableCounts()
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(
                    throwable,
                    "Could not clear diagnostic logs."
                )
            }
        }
    }

    fun refreshStats() {
        viewModelScope.launch {
            try {
                meshEngineController.refreshStats()
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(
                    throwable,
                    "Could not refresh mesh statistics."
                )
            }
        }
    }

    fun deleteLocalAccount() {
        runGuarded(
            successMessage = null,
            fallbackError = "Could not delete local account."
        ) {
            MeshForegroundService.stop(getApplication())
            wifiDirectManager.stop()
            fileTransferManager.stopServer()
            _activeGroupId.value = null
            _activeConversationId.value = null
            _selectedMessageDetails.value = null
            meshEngineController.setActiveConversation(null)
            meshEngineController.stop()
            repository.deleteLocalAccount()
            settingsRepository.resetDefaults()
            _statusMessage.value = null
            _tableCounts.value = repository.getTableCounts()
        }
    }

    fun refreshTableCounts() {
        viewModelScope.launch {
            try {
                _tableCounts.value = repository.getTableCounts()
            } catch (t: Throwable) {
                _errorMessage.value = formatThrowable(t, "Could not read local database counts.")
            }
        }
    }

    fun notifyStatus(message: String) {
        _statusMessage.value = message
    }

    fun notifyError(message: String) {
        _errorMessage.value = message
    }

    fun clearMessages() {
        _statusMessage.value = null
        _errorMessage.value = null
    }

    fun buildMyQrUri(profile: ProfileEntity): String {
        return ContactQrCodec.encode(
            deviceId = profile.deviceId,
            displayName = profile.username,
            signPublicKey = profile.signPublicKey,
            boxPublicKey = profile.boxPublicKey
        )
    }

    private fun runGuarded(
        successMessage: String?,
        fallbackError: String,
        block: suspend () -> Unit
    ) {
        if (_isBusy.value) return
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            try {
                block()
                if (successMessage != null) {
                    _statusMessage.value = successMessage
                }
            } catch (error: UnsatisfiedLinkError) {
                _errorMessage.value =
                    "Native Firefly crypto library failed to load: ${error.localizedMessage ?: "missing libfirefly_native.so"}"
            } catch (throwable: Throwable) {
                _errorMessage.value = formatThrowable(throwable, fallbackError)
            } finally {
                _isBusy.value = false
            }
        }
    }

    private fun formatThrowable(throwable: Throwable, fallback: String): String {
        return when (throwable) {
            is UnsatisfiedLinkError ->
                "Native Firefly crypto library unavailable: ${throwable.localizedMessage ?: "UnsatisfiedLinkError"}"
            else -> throwable.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback
        }
    }
}
