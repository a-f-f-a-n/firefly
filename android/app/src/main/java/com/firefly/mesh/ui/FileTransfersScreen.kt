package com.firefly.mesh.ui

import android.net.Uri
import android.net.wifi.p2p.WifiP2pDevice
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.firefly.mesh.data.db.FileTransferEntity
import com.firefly.mesh.transfer.TransferDirection
import com.firefly.mesh.transfer.TransferState
import com.firefly.mesh.transfer.WifiDirectConnectionUi
import com.firefly.mesh.transfer.WifiDirectPeerUi
import com.firefly.mesh.ui.theme.FireflyAmber
import com.firefly.mesh.ui.theme.FireflyVerifiedGreen
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FileTransfersScreen(
    peers: List<WifiDirectPeerUi>,
    connection: WifiDirectConnectionUi,
    transfers: List<FileTransferEntity>,
    maxFileTransferMb: Int,
    snackbarHostState: SnackbarHostState,
    snackbarIsError: Boolean,
    onBack: () -> Unit,
    onDiscoverPeers: () -> Unit,
    onConnectPeer: (deviceAddress: String) -> Unit,
    onDisconnect: () -> Unit,
    onSendFile: (uri: Uri, hostAddress: String, peerDeviceId: String, peerName: String) -> Unit,
    onApproveTransfer: (transferId: String) -> Unit,
    onDeclineTransfer: (transferId: String) -> Unit,
    onResumeTransfer: (transferId: String, hostAddress: String) -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    var pendingFileUri by remember { mutableStateOf<Uri?>(null) }
    var pendingResumeTransferId by rememberSaveable { mutableStateOf<String?>(null) }
    var manualHostDraft by rememberSaveable { mutableStateOf("") }
    var showManualIpDialog by rememberSaveable { mutableStateOf(false) }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val ownerIp = connection.groupOwnerAddress?.takeIf { it.isNotBlank() }
            if (connection.isConnected && !connection.isGroupOwner && ownerIp != null) {
                val connectedPeer = peers.firstOrNull { it.isConnected }
                onSendFile(
                    uri,
                    ownerIp,
                    connectedPeer?.deviceAddress ?: ownerIp,
                    connectedPeer?.deviceName?.ifBlank { "Wi-Fi Direct Peer" }
                        ?: "Wi-Fi Direct Peer"
                )
            } else {
                pendingFileUri = uri
                pendingResumeTransferId = null
                manualHostDraft = if (connection.isGroupOwner) "" else ownerIp.orEmpty()
                showManualIpDialog = true
            }
        }
    }

    val pendingIncoming = remember(transfers) {
        transfers.filter {
            TransferDirection.fromCode(it.direction) == TransferDirection.INCOMING &&
                TransferState.fromCode(it.state) == TransferState.PENDING_APPROVAL
        }
    }
    val historyTransfers = remember(transfers) {
        transfers.filterNot {
            TransferDirection.fromCode(it.direction) == TransferDirection.INCOMING &&
                TransferState.fromCode(it.state) == TransferState.PENDING_APPROVAL
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = if (snackbarIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (snackbarIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "File Transfers",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Wi-Fi Direct LAN · SHA-256 verified",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onDiscoverPeers) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "Discover Wi-Fi Direct peers"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "wifi_direct_section") {
                WifiDirectSectionCard(
                    peers = peers,
                    connection = connection,
                    onDiscoverPeers = onDiscoverPeers,
                    onConnectPeer = onConnectPeer,
                    onDisconnect = onDisconnect
                )
            }

            item(key = "send_file_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Upload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Send a File",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Max $maxFileTransferMb MB per file (Settings)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = { documentPickerLauncher.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Send File")
                        }
                    }
                }
            }

            if (pendingIncoming.isNotEmpty()) {
                item(key = "pending_header") {
                    Text(
                        text = "Pending Incoming Approvals (${pendingIncoming.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = FireflyAmber,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                items(
                    items = pendingIncoming,
                    key = { "pending:${it.transferId}" }
                ) { transfer ->
                    PendingApprovalCard(
                        transfer = transfer,
                        onAccept = { onApproveTransfer(transfer.transferId) },
                        onDecline = { onDeclineTransfer(transfer.transferId) }
                    )
                }
            }

            item(key = "transfers_header") {
                Text(
                    text = "Active & Completed Transfers",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (historyTransfers.isEmpty()) {
                item(key = "empty_transfers") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.InsertDriveFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "No transfers yet",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Connect to a Wi-Fi Direct peer or enter a peer IP to transfer files offline with chunk resume and SHA-256 verification.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(
                    items = historyTransfers,
                    key = { "transfer:${it.transferId}" }
                ) { transfer ->
                    TransferStatusCard(
                        transfer = transfer,
                        onResume = {
                            val ownerIp = connection.groupOwnerAddress?.takeIf { it.isNotBlank() }
                            if (connection.isConnected && !connection.isGroupOwner && ownerIp != null) {
                                onResumeTransfer(transfer.transferId, ownerIp)
                            } else {
                                pendingFileUri = null
                                pendingResumeTransferId = transfer.transferId
                                manualHostDraft = if (connection.isGroupOwner) "" else ownerIp.orEmpty()
                                showManualIpDialog = true
                            }
                        }
                    )
                }
            }
        }
    }

    if (showManualIpDialog) {
        val trimmedHost = manualHostDraft.trim()
        val isResume = pendingResumeTransferId != null
        AlertDialog(
            onDismissRequest = {
                showManualIpDialog = false
                pendingFileUri = null
                pendingResumeTransferId = null
            },
            title = { Text(if (isResume) "Resume Transfer" else "Peer IP Address") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (connection.isGroupOwner) {
                            "This device is the Wi-Fi Direct Group Owner. Enter the recipient peer's IP address on the direct link (port 8988)."
                        } else {
                            "Enter the receiver's IP address on the Wi-Fi Direct or local link (port 8988)."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = manualHostDraft,
                        onValueChange = { manualHostDraft = it },
                        label = { Text("Host IP") },
                        placeholder = { Text("192.168.49.1") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val uri = pendingFileUri
                        val resumeId = pendingResumeTransferId
                        showManualIpDialog = false
                        pendingFileUri = null
                        pendingResumeTransferId = null
                        if (resumeId != null) {
                            onResumeTransfer(resumeId, trimmedHost)
                        } else if (uri != null) {
                            val connectedPeer = peers.firstOrNull { it.isConnected }
                            onSendFile(
                                uri,
                                trimmedHost,
                                connectedPeer?.deviceAddress ?: trimmedHost,
                                connectedPeer?.deviceName?.ifBlank { trimmedHost } ?: trimmedHost
                            )
                        }
                    },
                    enabled = trimmedHost.isNotEmpty()
                ) {
                    Text(if (isResume) "Resume" else "Send")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showManualIpDialog = false
                        pendingFileUri = null
                        pendingResumeTransferId = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WifiDirectSectionCard(
    peers: List<WifiDirectPeerUi>,
    connection: WifiDirectConnectionUi,
    onDiscoverPeers: () -> Unit,
    onConnectPeer: (String) -> Unit,
    onDisconnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = if (connection.isConnected) {
                            FireflyVerifiedGreen
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Wi-Fi Direct Discovery & Peers",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                OutlinedButton(
                    onClick = onDiscoverPeers,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Discover")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TransferPill(
                    label = if (connection.isEnabled) "P2P Ready" else "P2P Off",
                    containerColor = if (connection.isEnabled) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (connection.isEnabled) {
                        FireflyVerifiedGreen
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (connection.isDiscovering) {
                    TransferPill(
                        label = "Discovering",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = FireflyAmber
                    )
                }
                TransferPill(
                    label = if (connection.isConnected) "Connected" else "Disconnected",
                    containerColor = if (connection.isConnected) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (connection.isConnected) {
                        FireflyVerifiedGreen
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (connection.isConnected) {
                    TransferPill(
                        label = if (connection.isGroupOwner) "Group Owner" else "Client",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            val ownerAddress = connection.groupOwnerAddress
            if (connection.isConnected && !ownerAddress.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Group Owner IP",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = ownerAddress,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        OutlinedButton(
                            onClick = onDisconnect,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Text("Disconnect")
                        }
                    }
                }
            }

            val lastError = connection.lastError
            if (!lastError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = lastError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            if (peers.isEmpty()) {
                Text(
                    text = "No Wi-Fi Direct peers discovered yet. Tap Discover to scan nearby devices.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    peers.forEach { peer ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (peer.isConnected) {
                                                MaterialTheme.colorScheme.tertiaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.primaryContainer
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = peer.deviceName.firstOrNull()?.uppercase() ?: "?",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = if (peer.isConnected) {
                                            FireflyVerifiedGreen
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        }
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = peer.deviceName.ifBlank { peer.deviceAddress },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.deviceAddress} · ${wifiDirectStatusLabel(peer.status)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                if (peer.isConnected) {
                                    OutlinedButton(
                                        onClick = onDisconnect,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Disconnect")
                                    }
                                } else {
                                    Button(
                                        onClick = { onConnectPeer(peer.deviceAddress) },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Text("Connect")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingApprovalCard(
    transfer: FileTransferEntity,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = FireflyAmber,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.fileName.ifBlank { "Incoming file" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val sender = transfer.peerDisplayName.ifBlank {
                        truncateDeviceId(transfer.peerDeviceId)
                    }
                    Text(
                        text = "From $sender · ${formatByteSize(transfer.fileSizeBytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (transfer.sha256Hex.isNotBlank()) {
                Text(
                    text = "SHA-256: ${transfer.sha256Hex.take(16)}…",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Decline")
                }
                Button(
                    onClick = onAccept,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Accept")
                }
            }
        }
    }
}

@Composable
private fun TransferStatusCard(
    transfer: FileTransferEntity,
    onResume: () -> Unit
) {
    val direction = TransferDirection.fromCode(transfer.direction)
    val state = TransferState.fromCode(transfer.state)
    val progress = if (transfer.totalChunks > 0) {
        (transfer.completedChunks.toFloat() / transfer.totalChunks.toFloat()).coerceIn(0f, 1f)
    } else if (state == TransferState.COMPLETED) {
        1f
    } else {
        0f
    }
    val canResume = direction == TransferDirection.OUTGOING &&
        (state == TransferState.PAUSED || state == TransferState.FAILED)

    val (chipBg, chipFg) = when (state) {
        TransferState.COMPLETED ->
            MaterialTheme.colorScheme.tertiaryContainer to FireflyVerifiedGreen
        TransferState.TRANSFERRING ->
            MaterialTheme.colorScheme.primaryContainer to FireflyAmber
        TransferState.PENDING_APPROVAL ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.secondary
        TransferState.PAUSED ->
            MaterialTheme.colorScheme.primaryContainer to FireflyAmber
        TransferState.REJECTED, TransferState.FAILED ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (direction == TransferDirection.OUTGOING) {
                            Icons.Rounded.Upload
                        } else {
                            Icons.Rounded.Download
                        },
                        contentDescription = null,
                        tint = if (state == TransferState.COMPLETED) {
                            FireflyVerifiedGreen
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.fileName.ifBlank { "Unnamed file" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val peerLabel = transfer.peerDisplayName.ifBlank {
                        truncateDeviceId(transfer.peerDeviceId)
                    }
                    val dirLabel = if (direction == TransferDirection.OUTGOING) "To" else "From"
                    Text(
                        text = "$dirLabel $peerLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                TransferPill(
                    label = state.label,
                    containerColor = chipBg,
                    contentColor = chipFg,
                    leadingIcon = if (state == TransferState.COMPLETED) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = FireflyVerifiedGreen,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    } else {
                        null
                    }
                )
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = when (state) {
                    TransferState.COMPLETED -> FireflyVerifiedGreen
                    TransferState.FAILED, TransferState.REJECTED -> MaterialTheme.colorScheme.error
                    else -> FireflyAmber
                },
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${transfer.completedChunks} / ${transfer.totalChunks} chunks",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatByteSize(transfer.fileSizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (transfer.errorMessage.isNotBlank()) {
                Text(
                    text = transfer.errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (canResume) {
                OutlinedButton(
                    onClick = onResume,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Resume")
                }
            }
        }
    }
}

@Composable
private fun TransferPill(
    label: String,
    containerColor: Color,
    contentColor: Color,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (leadingIcon != null) {
                leadingIcon()
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor
            )
        }
    }
}

private fun wifiDirectStatusLabel(status: Int): String {
    return when (status) {
        WifiP2pDevice.CONNECTED -> "Connected"
        WifiP2pDevice.INVITED -> "Invited"
        WifiP2pDevice.FAILED -> "Failed"
        WifiP2pDevice.AVAILABLE -> "Available"
        WifiP2pDevice.UNAVAILABLE -> "Unavailable"
        else -> "Unknown"
    }
}

private fun formatByteSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "$safe B"
        safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
    }
}
