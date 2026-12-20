package com.firefly.mesh.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.firefly.mesh.mesh.PeerConnectionState
import com.firefly.mesh.transfer.TransferDirection
import com.firefly.mesh.transfer.TransferState

private enum class FireflyTab(
    val label: String,
    val icon: ImageVector
) {
    CHATS("Chats", Icons.Rounded.ChatBubbleOutline),
    CONTACTS("Contacts", Icons.Rounded.Contacts),
    NEARBY("Nearby", Icons.Rounded.Radar),
    MAP("Map", Icons.Rounded.Hub),
    SETTINGS("Settings", Icons.Rounded.Tune)
}

private enum class SettingsSubScreen {
    NONE,
    RELAY_DASHBOARD,
    DIAGNOSTICS
}

@Composable
fun FireflyApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val isProfileLoaded by viewModel.isProfileLoaded.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConversationId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val activeMessages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val activeGroupId by viewModel.activeGroupId.collectAsStateWithLifecycle()
    val activeGroupMembers by viewModel.activeGroupMembers.collectAsStateWithLifecycle()
    val activeGroupMessages by viewModel.activeGroupMessages.collectAsStateWithLifecycle()
    val nearbyPeers by viewModel.nearbyPeers.collectAsStateWithLifecycle()
    val savedPeers by viewModel.savedPeers.collectAsStateWithLifecycle()
    val wifiDirectPeers by viewModel.wifiDirectPeers.collectAsStateWithLifecycle()
    val wifiDirectConnection by viewModel.wifiDirectConnection.collectAsStateWithLifecycle()
    val fileTransfers by viewModel.fileTransfers.collectAsStateWithLifecycle()
    val meshState by viewModel.meshState.collectAsStateWithLifecycle()
    val resourceSettings by viewModel.resourceSettings.collectAsStateWithLifecycle()
    val effectivePolicy by viewModel.effectivePolicy.collectAsStateWithLifecycle()
    val networkEvents by viewModel.networkEvents.collectAsStateWithLifecycle()
    val relayDashboard by viewModel.relayDashboard.collectAsStateWithLifecycle()
    val topologySnapshot by viewModel.topologySnapshot.collectAsStateWithLifecycle()
    val selectedMessageDetails by viewModel.selectedMessageDetails.collectAsStateWithLifecycle()
    val tableCounts by viewModel.tableCounts.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableStateOf(FireflyTab.CONTACTS) }
    var settingsSubScreen by rememberSaveable { mutableStateOf(SettingsSubScreen.NONE) }
    var isScannerOpen by rememberSaveable { mutableStateOf(false) }
    var isFileTransfersOpen by rememberSaveable { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    var activeSnackbarIsError by remember { mutableStateOf(false) }

    val totalUnreadCount = remember(conversations) {
        conversations.sumOf { it.unreadCount.coerceAtLeast(0) }
    }
    val pendingIncomingTransferCount = remember(fileTransfers) {
        fileTransfers.count {
            TransferDirection.fromCode(it.direction) == TransferDirection.INCOMING &&
                TransferState.fromCode(it.state) == TransferState.PENDING_APPROVAL
        }
    }

    val meshPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val bleGranted = requiredBlePermissions().all { permission ->
            results[permission] == true ||
                ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED
        }
        if (bleGranted) {
            viewModel.startMesh()
        } else {
            viewModel.notifyError("Bluetooth permissions are required to run the Firefly mesh.")
        }
    }

    val requestStartMesh: () -> Unit = remember(context, meshPermissionLauncher, viewModel) {
        {
            val bleGranted = requiredBlePermissions().all { permission ->
                ContextCompat.checkSelfPermission(context, permission) ==
                    PackageManager.PERMISSION_GRANTED
            }
            if (bleGranted) {
                viewModel.startMesh()
            } else {
                meshPermissionLauncher.launch(requiredMeshPermissions())
            }
        }
    }

    val wifiDirectPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = requiredWifiDirectPermissions().all { permission ->
            results[permission] == true ||
                ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED
        }
        if (granted) {
            viewModel.startWifiDirectDiscovery()
        } else {
            viewModel.notifyError("Wi-Fi Direct permissions are required to discover nearby peers.")
        }
    }

    val requestWifiDirectDiscovery: () -> Unit = remember(
        context,
        wifiDirectPermissionLauncher,
        viewModel
    ) {
        {
            val permissions = requiredWifiDirectPermissions()
            val granted = permissions.all { permission ->
                ContextCompat.checkSelfPermission(context, permission) ==
                    PackageManager.PERMISSION_GRANTED
            }
            if (granted) {
                viewModel.startWifiDirectDiscovery()
            } else {
                wifiDirectPermissionLauncher.launch(permissions)
            }
        }
    }

    LaunchedEffect(statusMessage, errorMessage, profile != null) {
        val currentProfileExists = profile != null
        val error = errorMessage
        val status = statusMessage
        if (currentProfileExists) {
            if (error != null) {
                activeSnackbarIsError = true
                snackbarHostState.showSnackbar(
                    message = error,
                    duration = SnackbarDuration.Long
                )
                viewModel.clearMessages()
            } else if (status != null) {
                activeSnackbarIsError = false
                snackbarHostState.showSnackbar(
                    message = status,
                    duration = SnackbarDuration.Short
                )
                viewModel.clearMessages()
            }
        }
    }

    LaunchedEffect(profile) {
        if (profile == null) {
            isScannerOpen = false
            isFileTransfersOpen = false
            selectedTab = FireflyTab.CONTACTS
            settingsSubScreen = SettingsSubScreen.NONE
            viewModel.closeConversation()
            viewModel.closeGroup()
        }
    }

    if (!isProfileLoaded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        return
    }

    val activeProfile = profile
    if (activeProfile == null) {
        OnboardingScreen(
            isBusy = isBusy,
            errorMessage = errorMessage,
            onCreateIdentity = { username, relayEnabled, discoverable ->
                viewModel.createIdentity(username, relayEnabled, discoverable)
            },
            onDismissError = { viewModel.clearMessages() }
        )
        return
    }

    if (isScannerOpen) {
        QrScannerScreen(
            onQrDecoded = { qrText ->
                isScannerOpen = false
                viewModel.handleScannedQr(qrText)
            },
            onBack = { isScannerOpen = false }
        )
        return
    }

    val currentGroupId = activeGroupId
    if (currentGroupId != null) {
        val currentGroup = groups.firstOrNull { it.groupId == currentGroupId }
        if (currentGroup != null) {
            key(currentGroupId) {
                GroupConversationScreen(
                    group = currentGroup,
                    localDeviceId = activeProfile.deviceId,
                    members = activeGroupMembers,
                    messages = activeGroupMessages,
                    contacts = contacts,
                    snackbarHostState = snackbarHostState,
                    snackbarIsError = activeSnackbarIsError,
                    onBack = viewModel::closeGroup,
                    onSendMessage = { body -> viewModel.sendGroupMessage(currentGroupId, body) },
                    onBuildGroupQrUri = viewModel::buildGroupQrUri,
                    onInviteContact = { contact ->
                        viewModel.inviteContactToGroup(currentGroupId, contact)
                    },
                    onRemoveMemberAndRotateKey = { deviceId ->
                        viewModel.removeMemberAndRotateKey(currentGroupId, deviceId)
                    },
                    onLeaveGroup = { viewModel.leaveGroup(currentGroupId) },
                    onCopiedFeedback = viewModel::notifyStatus
                )
            }
            return
        }
    }

    val currentConversationId = activeConversationId
    if (currentConversationId != null) {
        val peerContact = contacts.firstOrNull { it.deviceId == currentConversationId }
        val peerConversation = conversations.firstOrNull { it.conversationId == currentConversationId }
        val peerDisplayName = peerContact?.displayName
            ?: peerConversation?.displayName?.takeIf { it.isNotBlank() }
            ?: truncateDeviceId(currentConversationId)
        val isPeerOnline = nearbyPeers.any {
            it.deviceId == currentConversationId &&
                it.connectionState == PeerConnectionState.CONNECTED
        } || savedPeers.any {
            it.deviceId == currentConversationId && it.connected
        }

        key(currentConversationId) {
            ConversationScreen(
                peerDisplayName = peerDisplayName,
                isVerified = peerContact?.verified == true,
                isBlocked = peerContact?.blocked == true,
                isOnline = isPeerOnline,
                messages = activeMessages,
                selectedMessageDetails = selectedMessageDetails,
                snackbarHostState = snackbarHostState,
                snackbarIsError = activeSnackbarIsError,
                onBack = viewModel::closeConversation,
                onSendMessage = { text -> viewModel.sendMessage(currentConversationId, text) },
                onInspectMessage = viewModel::inspectMessage,
                onClearMessageDetails = viewModel::clearMessageDetails,
                onDeleteMessage = viewModel::deleteMessage,
                onDeleteConversation = { viewModel.deleteConversation(currentConversationId) }
            )
        }
        return
    }

    if (isFileTransfersOpen) {
        FileTransfersScreen(
            peers = wifiDirectPeers,
            connection = wifiDirectConnection,
            transfers = fileTransfers,
            maxFileTransferMb = resourceSettings.maxFileTransferMb,
            snackbarHostState = snackbarHostState,
            snackbarIsError = activeSnackbarIsError,
            onBack = { isFileTransfersOpen = false },
            onDiscoverPeers = requestWifiDirectDiscovery,
            onConnectPeer = viewModel::connectWifiDirectPeer,
            onDisconnect = viewModel::disconnectWifiDirect,
            onSendFile = { uri, hostAddress, peerDeviceId, peerName ->
                viewModel.sendFileToPeer(uri, hostAddress, peerDeviceId, peerName)
            },
            onApproveTransfer = viewModel::approveFileTransfer,
            onDeclineTransfer = viewModel::declineFileTransfer,
            onResumeTransfer = { transferId, hostAddress ->
                viewModel.resumeFileTransfer(transferId, hostAddress)
            }
        )
        return
    }

    if (selectedTab == FireflyTab.SETTINGS && settingsSubScreen == SettingsSubScreen.RELAY_DASHBOARD) {
        RelayDashboardScreen(
            dashboard = relayDashboard,
            snackbarHostState = snackbarHostState,
            snackbarIsError = activeSnackbarIsError,
            onBack = { settingsSubScreen = SettingsSubScreen.NONE },
            onRefresh = viewModel::refreshStats,
            routingAlgorithm = resourceSettings.routingAlgorithm
        )
        return
    }

    if (selectedTab == FireflyTab.SETTINGS && settingsSubScreen == SettingsSubScreen.DIAGNOSTICS) {
        DiagnosticsScreen(
            events = networkEvents,
            tableCounts = tableCounts,
            snackbarHostState = snackbarHostState,
            snackbarIsError = activeSnackbarIsError,
            onBack = { settingsSubScreen = SettingsSubScreen.NONE },
            onRefresh = {
                viewModel.refreshStats()
                viewModel.refreshTableCounts()
            },
            onClearLogs = viewModel::clearDiagnosticLogs
        )
        return
    }

    val myQrUriResult = remember(
        activeProfile.deviceId,
        activeProfile.username,
        activeProfile.signPublicKey,
        activeProfile.boxPublicKey
    ) {
        runCatching { viewModel.buildMyQrUri(activeProfile) }
    }
    val myQrUri = myQrUriResult.getOrDefault("")

    LaunchedEffect(myQrUriResult) {
        myQrUriResult.exceptionOrNull()?.let { throwable ->
            viewModel.notifyError(
                throwable.localizedMessage ?: "Unable to encode contact QR URI."
            )
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = if (activeSnackbarIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (activeSnackbarIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                FireflyTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = {
                            if (tab != FireflyTab.SETTINGS) {
                                settingsSubScreen = SettingsSubScreen.NONE
                            }
                            selectedTab = tab
                        },
                        icon = {
                            if (tab == FireflyTab.CHATS && totalUnreadCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary
                                        ) {
                                            Text(
                                                text = if (totalUnreadCount > 99) {
                                                    "99+"
                                                } else {
                                                    totalUnreadCount.toString()
                                                }
                                            )
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label
                                    )
                                }
                            } else if (tab == FireflyTab.NEARBY && pendingIncomingTransferCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary
                                        ) {
                                            Text(
                                                text = if (pendingIncomingTransferCount > 99) {
                                                    "99+"
                                                } else {
                                                    pendingIncomingTransferCount.toString()
                                                }
                                            )
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label
                                )
                            }
                        },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)

        when (selectedTab) {
            FireflyTab.CHATS -> ChatsScreen(
                conversations = conversations,
                groups = groups,
                contacts = contacts,
                meshState = meshState,
                onOpenConversation = viewModel::openConversation,
                onOpenGroup = viewModel::openGroup,
                onCreateGroup = viewModel::createGroup,
                onOpenGroupScanner = { isScannerOpen = true },
                onStartMesh = requestStartMesh,
                onStopMesh = viewModel::stopMesh,
                modifier = contentModifier
            )

            FireflyTab.CONTACTS -> ContactsScreen(
                profile = activeProfile,
                contacts = contacts,
                myQrUri = myQrUri,
                onOpenScanner = { isScannerOpen = true },
                onMessageContact = { contact ->
                    selectedTab = FireflyTab.CHATS
                    viewModel.openConversation(contact.deviceId)
                },
                onSetVerified = viewModel::setContactVerified,
                onSetBlocked = viewModel::setContactBlocked,
                onRemoveContact = viewModel::removeContact,
                onCopiedFeedback = viewModel::notifyStatus,
                modifier = contentModifier
            )

            FireflyTab.NEARBY -> NearbyScreen(
                meshState = meshState,
                nearbyPeers = nearbyPeers,
                savedPeers = savedPeers,
                wifiDirectPeerCount = wifiDirectPeers.size,
                pendingIncomingTransferCount = pendingIncomingTransferCount,
                onOpenFileTransfers = {
                    viewModel.startFileTransferServices()
                    isFileTransfersOpen = true
                },
                onStartMesh = requestStartMesh,
                onStopMesh = viewModel::stopMesh,
                onToggleScanning = viewModel::toggleScanning,
                onConnectPeer = viewModel::connectPeer,
                onDisconnectPeer = viewModel::disconnectPeer,
                modifier = contentModifier
            )

            FireflyTab.MAP -> NetworkMapScreen(
                snapshot = topologySnapshot,
                recentEvents = networkEvents,
                modifier = contentModifier
            )

            FireflyTab.SETTINGS -> SettingsScreen(
                profile = activeProfile,
                resourceSettings = resourceSettings,
                effectivePolicy = effectivePolicy,
                relayDashboard = relayDashboard,
                eventCount = networkEvents.size,
                isBusy = isBusy,
                onOpenRelayDashboard = {
                    settingsSubScreen = SettingsSubScreen.RELAY_DASHBOARD
                },
                onOpenDiagnostics = {
                    settingsSubScreen = SettingsSubScreen.DIAGNOSTICS
                },
                onUpdateRelayPreference = viewModel::updateRelayPreference,
                onUpdateResourceSettings = viewModel::updateResourceSettings,
                onRefreshTableCounts = viewModel::refreshTableCounts,
                onDeleteLocalAccount = viewModel::deleteLocalAccount,
                onCopiedFeedback = viewModel::notifyStatus,
                modifier = contentModifier
            )
        }
    }
}

private fun requiredBlePermissions(): List<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT
        )
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

private fun requiredWifiDirectPermissions(): Array<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

private fun requiredMeshPermissions(): Array<String> {
    return buildList {
        addAll(requiredBlePermissions())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()
}
