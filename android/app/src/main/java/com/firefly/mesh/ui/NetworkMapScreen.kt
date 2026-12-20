package com.firefly.mesh.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.settings.NetworkGraphSnapshot
import com.firefly.mesh.settings.TopologyNode
import com.firefly.mesh.ui.theme.FireflyAmber
import com.firefly.mesh.ui.theme.FireflyBorder
import com.firefly.mesh.ui.theme.FireflyError
import com.firefly.mesh.ui.theme.FireflyOnBackground
import com.firefly.mesh.ui.theme.FireflyOnSurfaceVariant
import com.firefly.mesh.ui.theme.FireflySurface
import com.firefly.mesh.ui.theme.FireflySurfaceVariant
import com.firefly.mesh.ui.theme.FireflyVerifiedGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val IndirectNodeBlue = Color(0xFF79C0FF)
private val MutedOfflineSlate = Color(0xFF6E7681)

@Composable
fun NetworkMapScreen(
    snapshot: NetworkGraphSnapshot,
    recentEvents: List<NetworkEventEntity>,
    modifier: Modifier = Modifier
) {
    var selectedNodeId by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedNode = remember(snapshot.nodes, selectedNodeId) {
        selectedNodeId?.let { id -> snapshot.nodes.firstOrNull { it.id == id } }
    }

    val selectedNodeEvents = remember(selectedNode, recentEvents, snapshot.recentRouteEvents) {
        if (selectedNode == null) {
            emptyList()
        } else {
            val combined = (recentEvents + snapshot.recentRouteEvents)
                .distinctBy { "${it.id}-${it.timestampMs}-${it.detail}" }
                .sortedByDescending { it.timestampMs }
            if (selectedNode.isLocal) {
                combined.take(4)
            } else {
                combined.filter { it.peerId == selectedNode.id }.take(4)
            }
        }
    }

    val displayEvents = remember(snapshot.recentRouteEvents, recentEvents) {
        if (snapshot.recentRouteEvents.isNotEmpty()) {
            snapshot.recentRouteEvents.take(12)
        } else {
            recentEvents.take(12)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "header") {
            Column {
                Text(
                    text = "Network Map",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "${snapshot.stats.connectedPeers} connected · ${snapshot.stats.knownNodes} known nodes",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item(key = "canvas_card") {
            TopologyCanvasCard(
                snapshot = snapshot,
                selectedNodeId = selectedNodeId,
                onSelectNode = { nodeId -> selectedNodeId = nodeId }
            )
        }

        item(key = "inspector") {
            AnimatedVisibility(visible = selectedNode != null) {
                selectedNode?.let { node ->
                    NodeInspectorCard(
                        node = node,
                        nodeEvents = selectedNodeEvents,
                        onDismiss = { selectedNodeId = null }
                    )
                }
            }
        }

        item(key = "health_stats") {
            NetworkHealthStatsSection(snapshot = snapshot)
        }

        item(key = "route_events_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Recent Route & Link Events",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "${displayEvents.size}",
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (displayEvents.isEmpty()) {
            item(key = "empty_events") {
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
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Hub,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "No link or routing events recorded yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(
                items = displayEvents,
                key = { event -> "map_event_${event.id}_${event.timestampMs}_${event.detail.hashCode()}" }
            ) { event ->
                RouteEventRow(event = event)
            }
        }

        item(key = "privacy_note") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Displays only protocol-visible topology around this device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopologyCanvasCard(
    snapshot: NetworkGraphSnapshot,
    selectedNodeId: String?,
    onSelectNode: (String?) -> Unit
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val worldPositions = remember(snapshot.nodes, canvasSize) {
        computeWorldPositions(snapshot.nodes, canvasSize)
    }
    val nodesById = remember(snapshot.nodes) {
        snapshot.nodes.associateBy { it.id }
    }

    val latestWorldPositions by rememberUpdatedState(worldPositions)
    val latestScale by rememberUpdatedState(scale)
    val latestPan by rememberUpdatedState(panOffset)
    val latestSize by rememberUpdatedState(canvasSize)
    val hitRadiusPx = with(density) { 32.dp.toPx() }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(330.dp)
                    .background(Color(0xFF0A0E14))
                    .clipToBounds()
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(0.6f, 2.8f)
                            panOffset += pan
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { tapOffset ->
                            val center = Offset(
                                x = latestSize.width / 2f,
                                y = latestSize.height / 2f
                            )
                            val worldTap = (tapOffset - center - latestPan) /
                                latestScale.coerceAtLeast(0.5f)
                            val hitRadiusWorld = hitRadiusPx / latestScale.coerceAtLeast(0.5f)
                            val hit = latestWorldPositions.entries
                                .map { (id, pos) -> id to (pos - worldTap).getDistance() }
                                .filter { (_, dist) -> dist <= hitRadiusWorld }
                                .minByOrNull { (_, dist) -> dist }
                            onSelectNode(hit?.first)
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f) + panOffset
                    val minDim = min(size.width, size.height)
                    val innerRingRadius = minDim * 0.25f * scale
                    val outerRingRadius = minDim * 0.42f * scale

                    // Concentric hop-distance guide rings
                    val guideDash = PathEffect.dashPathEffect(floatArrayOf(8f, 10f), 0f)
                    drawCircle(
                        color = FireflyBorder.copy(alpha = 0.55f),
                        radius = innerRingRadius,
                        center = center,
                        style = Stroke(width = 1.dp.toPx(), pathEffect = guideDash)
                    )
                    drawCircle(
                        color = FireflyBorder.copy(alpha = 0.35f),
                        radius = outerRingRadius,
                        center = center,
                        style = Stroke(width = 1.dp.toPx(), pathEffect = guideDash)
                    )

                    val ringLabelStyle = TextStyle(
                        color = FireflyOnSurfaceVariant.copy(alpha = 0.55f),
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    val oneHopMeasure = textMeasurer.measure("1-hop", ringLabelStyle)
                    drawText(
                        textLayoutResult = oneHopMeasure,
                        topLeft = Offset(
                            x = center.x - oneHopMeasure.size.width / 2f,
                            y = center.y - innerRingRadius - oneHopMeasure.size.height - 2.dp.toPx()
                        )
                    )
                    val twoHopMeasure = textMeasurer.measure("2-hop", ringLabelStyle)
                    drawText(
                        textLayoutResult = twoHopMeasure,
                        topLeft = Offset(
                            x = center.x - twoHopMeasure.size.width / 2f,
                            y = center.y - outerRingRadius - twoHopMeasure.size.height - 2.dp.toPx()
                        )
                    )

                    // Edges
                    val offlineDash = PathEffect.dashPathEffect(floatArrayOf(12f, 9f), 0f)
                    val indirectDash = PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f)
                    snapshot.edges.forEach { edge ->
                        val fromWorld = worldPositions[edge.fromId] ?: return@forEach
                        val toWorld = worldPositions[edge.toId] ?: return@forEach
                        val start = center + fromWorld * scale
                        val end = center + toWorld * scale
                        val edgeColor = edgeColorFor(
                            rssiDbm = edge.rssiDbm,
                            isActive = edge.isActive,
                            isDirect = edge.isDirect
                        )
                        val strokeWidth = when {
                            !edge.isDirect -> 1.4.dp.toPx()
                            edge.isActive -> 2.6.dp.toPx()
                            else -> 1.8.dp.toPx()
                        }
                        val pathEffect = when {
                            !edge.isDirect -> indirectDash
                            !edge.isActive -> offlineDash
                            else -> null
                        }
                        drawLine(
                            color = edgeColor,
                            start = start,
                            end = end,
                            strokeWidth = strokeWidth,
                            pathEffect = pathEffect
                        )
                    }

                    // Nodes
                    val nodeLabelStyle = TextStyle(
                        color = FireflyOnBackground,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    val localTagStyle = TextStyle(
                        color = FireflyAmber,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )

                    snapshot.nodes.forEach { node ->
                        val worldPos = worldPositions[node.id] ?: return@forEach
                        val pos = center + worldPos * scale
                        val isSelected = node.id == selectedNodeId
                        val radius = when {
                            node.isLocal -> 22.dp.toPx()
                            node.hopDistance <= 1 -> 15.dp.toPx()
                            else -> 11.dp.toPx()
                        } * scale.coerceIn(0.85f, 1.25f)

                        if (node.isLocal) {
                            // Amber glow ring around YOU
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        FireflyAmber.copy(alpha = 0.42f),
                                        FireflyAmber.copy(alpha = 0.12f),
                                        Color.Transparent
                                    ),
                                    center = pos,
                                    radius = radius * 2.2f
                                ),
                                radius = radius * 2.2f,
                                center = pos
                            )
                            drawCircle(
                                color = FireflyAmber.copy(alpha = 0.45f),
                                radius = radius + 5.dp.toPx(),
                                center = pos,
                                style = Stroke(width = 1.5.dp.toPx())
                            )
                        }

                        if (isSelected) {
                            drawCircle(
                                color = FireflyOnBackground.copy(alpha = 0.9f),
                                radius = radius + 6.dp.toPx(),
                                center = pos,
                                style = Stroke(width = 2.dp.toPx())
                            )
                        }

                        val fillColor = when {
                            node.isLocal -> Color(0xFF3B2A00)
                            node.hopDistance <= 1 && node.isConnected -> FireflySurfaceVariant
                            node.hopDistance <= 1 -> FireflySurface
                            else -> Color(0xFF132234)
                        }
                        val strokeColor = when {
                            node.isLocal -> FireflyAmber
                            node.hopDistance <= 1 && node.isConnected -> FireflyVerifiedGreen
                            node.hopDistance <= 1 -> MutedOfflineSlate
                            node.isConnected -> IndirectNodeBlue
                            else -> IndirectNodeBlue.copy(alpha = 0.45f)
                        }

                        drawCircle(
                            color = fillColor,
                            radius = radius,
                            center = pos
                        )
                        drawCircle(
                            color = strokeColor,
                            radius = radius,
                            center = pos,
                            style = Stroke(width = if (node.isLocal) 2.5.dp.toPx() else 2.dp.toPx())
                        )

                        if (node.isLocal) {
                            val youResult = textMeasurer.measure("YOU", localTagStyle)
                            drawText(
                                textLayoutResult = youResult,
                                topLeft = Offset(
                                    x = pos.x - youResult.size.width / 2f,
                                    y = pos.y - youResult.size.height / 2f
                                )
                            )
                        } else if (node.relayEnabled) {
                            // Small amber dot denoting relay capability
                            val badgeCenter = Offset(
                                x = pos.x + radius * 0.72f,
                                y = pos.y - radius * 0.72f
                            )
                            drawCircle(
                                color = FireflyAmber,
                                radius = 4.dp.toPx(),
                                center = badgeCenter
                            )
                            drawCircle(
                                color = Color(0xFF0A0E14),
                                radius = 4.dp.toPx(),
                                center = badgeCenter,
                                style = Stroke(width = 1.dp.toPx())
                            )
                        }

                        val labelText = if (node.isLocal) {
                            node.label.ifBlank { "You" }.take(14)
                        } else {
                            node.label.ifBlank { node.id.take(6) }.take(12)
                        }
                        val measured = textMeasurer.measure(labelText, nodeLabelStyle)
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(
                                x = pos.x - measured.size.width / 2f,
                                y = pos.y + radius + 5.dp.toPx()
                            )
                        )
                    }
                }

                // Reset view button
                FilledTonalIconButton(
                    onClick = {
                        scale = 1f
                        panOffset = Offset.Zero
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = FireflySurface.copy(alpha = 0.85f),
                        contentColor = FireflyAmber
                    ),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CenterFocusStrong,
                        contentDescription = "Reset view",
                        modifier = Modifier.size(20.dp)
                    )
                }

                // Hint badge when there are only local nodes
                if (nodesById.values.none { !it.isLocal }) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = FireflySurface.copy(alpha = 0.88f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    ) {
                        Text(
                            text = "No peers discovered yet — start mesh in Nearby",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = FireflySurface.copy(alpha = 0.72f),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "Pinch/drag · Tap node",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Signal & edge legend
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LegendSwatch(color = FireflyVerifiedGreen, label = "Strong (> -65 dBm)")
                LegendSwatch(color = FireflyAmber, label = "Fair (-65..-80)")
                LegendSwatch(color = FireflyError, label = "Weak (< -80)")
                LegendSwatch(color = MutedOfflineSlate, label = "Offline (dashed)")
                LegendSwatch(color = IndirectNodeBlue, label = "2-hop")
            }
        }
    }
}

@Composable
private fun LegendSwatch(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun NodeInspectorCard(
    node: TopologyNode,
    nodeEvents: List<NetworkEventEntity>,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (node.isLocal) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (node.isConnected || node.isLocal) {
                            Icons.Rounded.Wifi
                        } else {
                            Icons.Rounded.WifiOff
                        },
                        contentDescription = null,
                        tint = when {
                            node.isLocal -> FireflyAmber
                            node.isConnected -> FireflyVerifiedGreen
                            else -> MutedOfflineSlate
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = node.label.ifBlank { truncateDeviceId(node.id) },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (node.isLocal) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ) {
                            Text(
                                text = when {
                                    node.isLocal -> "YOU"
                                    node.hopDistance <= 1 -> "1-hop"
                                    else -> "${node.hopDistance}-hop"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (node.isLocal) {
                                    FireflyAmber
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = truncateDeviceId(node.id),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close inspector",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InspectorStatPill(
                    label = "Status",
                    value = when {
                        node.isLocal -> "Local"
                        node.isConnected -> "Connected"
                        else -> "Offline"
                    },
                    modifier = Modifier.weight(1f)
                )
                InspectorStatPill(
                    label = "RSSI",
                    value = node.rssiDbm?.let { "$it dBm" } ?: "N/A",
                    modifier = Modifier.weight(1f)
                )
                InspectorStatPill(
                    label = "Relay",
                    value = if (node.relayEnabled) "Enabled" else "Off",
                    modifier = Modifier.weight(1f)
                )
            }

            if (node.lastSeenMs > 0L) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Last seen: ${formatRelativeTime(node.lastSeenMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (nodeEvents.isNotEmpty()) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                Text(
                    text = "Recent events",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                nodeEvents.forEach { event ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = event.detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        Text(
                            text = formatClockTime(event.timestampMs),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectorStatPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun NetworkHealthStatsSection(snapshot: NetworkGraphSnapshot) {
    val stats = snapshot.stats
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Network Health Stats",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HealthMetricCard(
                label = "Connected peers",
                value = stats.connectedPeers.toString(),
                accent = FireflyVerifiedGreen,
                modifier = Modifier.weight(1f)
            )
            HealthMetricCard(
                label = "Known nodes",
                value = stats.knownNodes.toString(),
                accent = IndirectNodeBlue,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HealthMetricCard(
                label = "Messages relayed",
                value = stats.messagesRelayed.toString(),
                accent = FireflyAmber,
                modifier = Modifier.weight(1f)
            )
            HealthMetricCard(
                label = "Pending messages",
                value = stats.pendingMessages.toString(),
                accent = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HealthMetricCard(
                label = "Average hop count",
                value = String.format(Locale.US, "%.1f", stats.averageHopCount),
                accent = FireflyAmber,
                modifier = Modifier.weight(1f)
            )
            HealthMetricCard(
                label = "Route changes",
                value = stats.routeChanges.toString(),
                accent = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun HealthMetricCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = accent
            )
        }
    }
}

@Composable
private fun RouteEventRow(event: NetworkEventEntity) {
    val badgeColor = categoryColorFor(event.category)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(badgeColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Router,
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeColor.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = event.category.ifBlank { "EVENT" }.uppercase(Locale.US),
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = formatClockTime(event.timestampMs),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = event.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (event.peerId.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "peer ${truncateDeviceId(event.peerId)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun computeWorldPositions(
    nodes: List<TopologyNode>,
    canvasSize: IntSize
): Map<String, Offset> {
    if (nodes.isEmpty() || canvasSize.width == 0 || canvasSize.height == 0) {
        return emptyMap()
    }
    val minDim = min(canvasSize.width, canvasSize.height).toFloat()
    val innerRadius = minDim * 0.25f
    val outerRadius = minDim * 0.42f

    val positions = mutableMapOf<String, Offset>()
    val localNodes = nodes.filter { it.isLocal }
    val oneHopNodes = nodes.filter { !it.isLocal && it.hopDistance <= 1 }.sortedBy { it.id }
    val outerNodes = nodes.filter { !it.isLocal && it.hopDistance >= 2 }.sortedBy { it.id }

    localNodes.forEach { positions[it.id] = Offset.Zero }

    oneHopNodes.forEachIndexed { index, node ->
        val angle = (-PI / 2.0) + (2.0 * PI * index / oneHopNodes.size.coerceAtLeast(1))
        positions[node.id] = Offset(
            x = (cos(angle) * innerRadius).toFloat(),
            y = (sin(angle) * innerRadius).toFloat()
        )
    }

    outerNodes.forEachIndexed { index, node ->
        val phaseOffset = PI / outerNodes.size.coerceAtLeast(2)
        val angle = (-PI / 2.0) + phaseOffset + (2.0 * PI * index / outerNodes.size.coerceAtLeast(1))
        positions[node.id] = Offset(
            x = (cos(angle) * outerRadius).toFloat(),
            y = (sin(angle) * outerRadius).toFloat()
        )
    }

    return positions
}

private fun edgeColorFor(rssiDbm: Int?, isActive: Boolean, isDirect: Boolean): Color {
    if (!isDirect) {
        return IndirectNodeBlue.copy(alpha = if (isActive) 0.55f else 0.30f)
    }
    val base = when {
        rssiDbm == null -> if (isActive) FireflyAmber else MutedOfflineSlate
        rssiDbm > -65 -> FireflyVerifiedGreen
        rssiDbm >= -80 -> FireflyAmber
        else -> FireflyError
    }
    return if (isActive) base.copy(alpha = 0.9f) else base.copy(alpha = 0.5f)
}

private fun formatClockTime(timestampMs: Long): String {
    if (timestampMs <= 0L) return "--:--"
    return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
}

private fun formatRelativeTime(timestampMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 10 -> "just now"
        diffSec < 60 -> "${diffSec}s ago"
        diffSec < 3600 -> "${diffSec / 60}m ago"
        diffSec < 86_400 -> "${diffSec / 3600}h ago"
        else -> "${diffSec / 86_400}d ago"
    }
}

internal fun categoryColorFor(category: String): Color {
    val normalized = category.uppercase(Locale.US)
    return when {
        normalized.contains("PEER") || normalized.contains("LINK") || normalized.contains("ROUTE") ->
            Color(0xFF79C0FF)
        normalized.contains("RELAY") -> FireflyAmber
        normalized.contains("DELIV") || normalized.contains("RECEIPT") || normalized.contains("MSG") ->
            FireflyVerifiedGreen
        normalized.contains("SEC") || normalized.contains("AUTH") ||
            normalized.contains("BLOCK") || normalized.contains("DROP") ||
            normalized.contains("MALFORM") || normalized.contains("RATE") -> FireflyError
        normalized.contains("BAT") || normalized.contains("POWER") || normalized.contains("POLICY") ->
            Color(0xFFD2A8FF)
        else -> FireflyOnSurfaceVariant
    }
}
