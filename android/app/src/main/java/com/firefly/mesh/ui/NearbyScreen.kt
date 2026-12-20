package com.firefly.mesh.ui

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
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.firefly.mesh.data.db.PeerEntity
import com.firefly.mesh.mesh.BlePeerSnapshot
import com.firefly.mesh.mesh.MeshRuntimeState
import com.firefly.mesh.mesh.PeerConnectionState
import com.firefly.mesh.ui.theme.FireflyVerifiedGreen

@Composable
fun NearbyScreen(
    meshState: MeshRuntimeState,
    nearbyPeers: List<BlePeerSnapshot>,
    savedPeers: List<PeerEntity>,
    wifiDirectPeerCount: Int,
    pendingIncomingTransferCount: Int,
    onOpenFileTransfers: () -> Unit,
    onStartMesh: () -> Unit,
    onStopMesh: () -> Unit,
    onToggleScanning: (Boolean) -> Unit,
    onConnectPeer: (String) -> Unit,
    onDisconnectPeer: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val mergedPeers = remember(nearbyPeers, savedPeers) {
        mergePeers(nearbyPeers, savedPeers)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(16.dp))

        Column {
            Text(
                text = "Nearby",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "${nearbyPeers.size} live · ${savedPeers.size} remembered",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        MeshRadioControlCard(
            meshState = meshState,
            onStartMesh = onStartMesh,
            onStopMesh = onStopMesh,
            onToggleScanning = onToggleScanning
        )

        Spacer(modifier = Modifier.height(12.dp))

        WifiDirectTransfersCard(
            wifiDirectPeerCount = wifiDirectPeerCount,
            pendingIncomingTransferCount = pendingIncomingTransferCount,
            onOpenTransfers = onOpenFileTransfers
        )

        Spacer(modifier = Modifier.height(16.dp))

        if (mergedPeers.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "No nearby peers yet",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (meshState.isRunning) {
                                "Scanning Bluetooth LE for nearby Firefly nodes. Keep another Firefly device within range."
                            } else {
                                "Start the mesh service above to advertise your presence and discover nearby Firefly nodes."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = mergedPeers,
                    key = { it.key }
                ) { peer ->
                    NearbyPeerCard(
                        peer = peer,
                        onConnect = {
                            peer.addressOrId?.let(onConnectPeer)
                        },
                        onDisconnect = {
                            peer.addressOrId?.let(onDisconnectPeer)
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeshRadioControlCard(
    meshState: MeshRuntimeState,
    onStartMesh: () -> Unit,
    onStopMesh: () -> Unit,
    onToggleScanning: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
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
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (meshState.isRunning) {
                                    FireflyVerifiedGreen
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = if (meshState.isRunning) "Mesh Service Running" else "Mesh Service Stopped",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${meshState.connectedPeerCount} connected · ${meshState.discoveredPeerCount} discovered",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                if (meshState.isRunning) {
                    OutlinedButton(
                        onClick = onStopMesh,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Stop")
                    }
                } else {
                    Button(
                        onClick = onStartMesh,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Start")
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RadioStatusPill(
                    label = when {
                        meshState.isAdvertising -> "Advertising"
                        meshState.discoverable -> "Discoverable"
                        else -> "Hidden"
                    },
                    containerColor = when {
                        meshState.isAdvertising -> MaterialTheme.colorScheme.tertiaryContainer
                        meshState.discoverable -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = when {
                        meshState.isAdvertising -> FireflyVerifiedGreen
                        meshState.discoverable -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )

                RadioStatusPill(
                    label = if (meshState.relayEnabled) "Relaying ON" else "Relaying OFF",
                    containerColor = if (meshState.relayEnabled) {
                        MaterialTheme.colorScheme.tertiaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (meshState.relayEnabled) {
                        FireflyVerifiedGreen
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Scan for peers",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = when {
                            !meshState.isRunning -> "Start the mesh service to scan"
                            meshState.isScanning -> "BLE discovery active"
                            else -> "BLE discovery paused"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = meshState.isScanning,
                    onCheckedChange = onToggleScanning,
                    enabled = meshState.isRunning
                )
            }

            val lastError = meshState.lastError
            if (!lastError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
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
        }
    }
}

@Composable
private fun WifiDirectTransfersCard(
    wifiDirectPeerCount: Int,
    pendingIncomingTransferCount: Int,
    onOpenTransfers: () -> Unit
) {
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
                    imageVector = Icons.Rounded.SwapHoriz,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Wi-Fi Direct & File Transfers",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val peerWord = if (wifiDirectPeerCount == 1) "peer" else "peers"
                    Text(
                        text = "$wifiDirectPeerCount Wi-Fi Direct $peerWord",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (pendingIncomingTransferCount > 0) {
                        RadioStatusPill(
                            label = "$pendingIncomingTransferCount pending",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Button(
                onClick = onOpenTransfers,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text("Open Transfers")
            }
        }
    }
}

@Composable
private fun NearbyPeerCard(
    peer: NearbyPeerRowItem,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    val isOffline = peer.status == NearbyRowStatus.OFFLINE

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
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            if (peer.status == NearbyRowStatus.CONNECTED) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = peer.displayName.firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (peer.status == NearbyRowStatus.CONNECTED) {
                            FireflyVerifiedGreen
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = peer.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = peer.identifier,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                RssiIndicator(
                    rssiDbm = peer.rssiDbm,
                    isOffline = isOffline
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val (statusBg, statusFg) = when (peer.status) {
                        NearbyRowStatus.CONNECTED ->
                            MaterialTheme.colorScheme.tertiaryContainer to FireflyVerifiedGreen
                        NearbyRowStatus.CONNECTING ->
                            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.primary
                        NearbyRowStatus.NEARBY ->
                            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.secondary
                        NearbyRowStatus.OFFLINE ->
                            MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    RadioStatusPill(
                        label = peer.status.label,
                        containerColor = statusBg,
                        contentColor = statusFg
                    )

                    if (peer.relayEnabled) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Hub,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Relay",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                if (peer.isLive && peer.addressOrId != null) {
                    if (peer.status == NearbyRowStatus.CONNECTED ||
                        peer.status == NearbyRowStatus.CONNECTING
                    ) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Disconnect")
                        }
                    } else {
                        Button(
                            onClick = onConnect,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Connect")
                        }
                    }
                } else {
                    val lastSeen = formatShortTimestamp(peer.lastSeenMs)
                    if (lastSeen.isNotEmpty()) {
                        Text(
                            text = "Seen $lastSeen",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RadioStatusPill(
    label: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun RssiIndicator(
    rssiDbm: Int,
    isOffline: Boolean
) {
    val activeBars = when {
        isOffline -> 0
        rssiDbm >= -60 -> 4
        rssiDbm >= -72 -> 3
        rssiDbm >= -84 -> 2
        else -> 1
    }
    val activeColor = when (activeBars) {
        4, 3 -> FireflyVerifiedGreen
        2 -> MaterialTheme.colorScheme.primary
        1 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    Column(horizontalAlignment = Alignment.End) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            listOf(6.dp, 10.dp, 14.dp, 18.dp).forEachIndexed { index, barHeight ->
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(barHeight)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(
                            if (index < activeBars) {
                                activeColor
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        )
                )
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = if (isOffline && rssiDbm == 0) "— dBm" else "$rssiDbm dBm",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private enum class NearbyRowStatus(val label: String, val sortOrder: Int) {
    CONNECTED("Connected", 0),
    CONNECTING("Connecting", 1),
    NEARBY("Nearby", 2),
    OFFLINE("Offline", 3)
}

private data class NearbyPeerRowItem(
    val key: String,
    val displayName: String,
    val identifier: String,
    val addressOrId: String?,
    val rssiDbm: Int,
    val status: NearbyRowStatus,
    val relayEnabled: Boolean,
    val lastSeenMs: Long,
    val isLive: Boolean
)

private fun mergePeers(
    nearbyPeers: List<BlePeerSnapshot>,
    savedPeers: List<PeerEntity>
): List<NearbyPeerRowItem> {
    val liveRows = nearbyPeers.map { peer ->
        val resolvedId = peer.deviceId?.takeIf { it.isNotBlank() }
        val status = when (peer.connectionState) {
            PeerConnectionState.CONNECTED -> NearbyRowStatus.CONNECTED
            PeerConnectionState.CONNECTING -> NearbyRowStatus.CONNECTING
            PeerConnectionState.DISCOVERED -> NearbyRowStatus.NEARBY
        }
        NearbyPeerRowItem(
            key = "live:${peer.address}",
            displayName = peer.displayName.ifBlank {
                resolvedId?.let(::truncateDeviceId) ?: "Firefly Peer"
            },
            identifier = resolvedId?.let(::truncateDeviceId) ?: peer.address,
            addressOrId = peer.address,
            rssiDbm = peer.rssiDbm,
            status = status,
            relayEnabled = peer.relayEnabled,
            lastSeenMs = peer.lastSeenMs,
            isLive = true
        )
    }

    val liveDeviceIds = nearbyPeers
        .mapNotNull { it.deviceId?.takeIf(String::isNotBlank) }
        .toSet()

    val offlineRows = savedPeers
        .filterNot { it.deviceId in liveDeviceIds }
        .map { peer ->
            NearbyPeerRowItem(
                key = "saved:${peer.deviceId}",
                displayName = peer.displayName.ifBlank { truncateDeviceId(peer.deviceId) },
                identifier = truncateDeviceId(peer.deviceId),
                addressOrId = null,
                rssiDbm = peer.rssiDbm,
                status = NearbyRowStatus.OFFLINE,
                relayEnabled = peer.relayEnabled,
                lastSeenMs = peer.lastSeenMs,
                isLive = false
            )
        }

    return (liveRows + offlineRows).sortedWith(
        compareBy<NearbyPeerRowItem> { it.status.sortOrder }
            .thenByDescending { if (it.isLive) it.rssiDbm else Int.MIN_VALUE }
            .thenByDescending { it.lastSeenMs }
    )
}
