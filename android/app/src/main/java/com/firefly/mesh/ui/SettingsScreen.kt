package com.firefly.mesh.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.firefly.mesh.data.db.ProfileEntity
import com.firefly.mesh.settings.EffectiveResourcePolicy
import com.firefly.mesh.settings.EvictionPolicyOption
import com.firefly.mesh.settings.RelayDashboardSnapshot
import com.firefly.mesh.settings.ResourceSettings
import com.firefly.mesh.settings.RoutingAlgorithmOption
import com.firefly.mesh.ui.theme.FireflyAmber
import com.firefly.mesh.ui.theme.FireflyVerifiedGreen
import kotlin.math.roundToInt

private data class IntervalChoice(val seconds: Int, val label: String)

private val DISCOVERY_INTERVAL_CHOICES = listOf(
    IntervalChoice(5, "5s Fast"),
    IntervalChoice(15, "15s Balanced"),
    IntervalChoice(45, "45s Eco")
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    profile: ProfileEntity,
    resourceSettings: ResourceSettings,
    effectivePolicy: EffectiveResourcePolicy,
    relayDashboard: RelayDashboardSnapshot,
    eventCount: Int,
    isBusy: Boolean,
    onOpenRelayDashboard: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onUpdateRelayPreference: (relayEnabled: Boolean, discoverable: Boolean) -> Unit,
    onUpdateResourceSettings: ((ResourceSettings) -> ResourceSettings) -> Unit,
    onRefreshTableCounts: () -> Unit,
    onDeleteLocalAccount: () -> Unit,
    onCopiedFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    var showDeleteConfirmation by rememberSaveable { mutableStateOf(false) }

    var batteryThresholdDraft by remember(resourceSettings.lowBatteryThresholdPercent) {
        mutableFloatStateOf(resourceSettings.lowBatteryThresholdPercent.toFloat())
    }
    var storageLimitDraft by remember(resourceSettings.maxRelayStorageMb) {
        mutableFloatStateOf(resourceSettings.maxRelayStorageMb.toFloat())
    }
    var ttlHoursDraft by remember(resourceSettings.maxMessageTtlHours) {
        mutableFloatStateOf(resourceSettings.maxMessageTtlHours.toFloat())
    }
    var maxHopDraft by remember(resourceSettings.maxHopCount) {
        mutableFloatStateOf(resourceSettings.maxHopCount.toFloat())
    }
    var maxFileTransferDraft by remember(resourceSettings.maxFileTransferMb) {
        mutableFloatStateOf(resourceSettings.maxFileTransferMb.toFloat())
    }

    LaunchedEffect(Unit) {
        onRefreshTableCounts()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )

        // Quick-navigation cards
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            QuickNavCard(
                icon = Icons.Rounded.Router,
                title = "Relay Dashboard",
                subtitle = "${relayDashboard.stats.messagesRelayed} relayed · ${formatMegabytes(relayDashboard.relayStorageUsedBytes)}",
                onClick = onOpenRelayDashboard,
                modifier = Modifier.weight(1f)
            )
            QuickNavCard(
                icon = Icons.Rounded.MonitorHeart,
                title = "Diagnostics",
                subtitle = "$eventCount event(s)",
                onClick = onOpenDiagnostics,
                modifier = Modifier.weight(1f)
            )
        }

        // Resource Management (FR-10)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Resource Management",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (effectivePolicy.suspendedForLowBattery) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = "Low Battery",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    } else if (resourceSettings.batterySavingMode) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.BatterySaver,
                                    contentDescription = null,
                                    tint = FireflyAmber,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Eco",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FireflyAmber
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                PreferenceSwitchRow(
                    title = "Participate in message relaying",
                    subtitle = "Forward encrypted packets for nearby Firefly peers.",
                    checked = profile.relayEnabled,
                    enabled = !isBusy,
                    onCheckedChange = { enabled ->
                        onUpdateRelayPreference(enabled, profile.discoverable)
                    }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                PreferenceSwitchRow(
                    title = "Discoverable to nearby devices",
                    subtitle = "Advertise presence over Bluetooth LE to nearby peers.",
                    checked = profile.discoverable,
                    enabled = !isBusy,
                    onCheckedChange = { enabled ->
                        onUpdateRelayPreference(profile.relayEnabled, enabled)
                    }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                PreferenceSwitchRow(
                    title = "Battery-saving mode",
                    subtitle = "Prefer lower-power discovery cadence and reduce background work.",
                    checked = resourceSettings.batterySavingMode,
                    enabled = !isBusy,
                    onCheckedChange = { enabled ->
                        onUpdateResourceSettings { it.copy(batterySavingMode = enabled) }
                    }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                PreferenceSwitchRow(
                    title = "Auto-suspend on low battery",
                    subtitle = "Pause relaying automatically when battery drops below threshold.",
                    checked = resourceSettings.lowBatterySuspendEnabled,
                    enabled = !isBusy,
                    onCheckedChange = { enabled ->
                        onUpdateResourceSettings { it.copy(lowBatterySuspendEnabled = enabled) }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                SliderSettingRow(
                    label = "Low-battery threshold",
                    valueLabel = "${batteryThresholdDraft.roundToInt()}%",
                    value = batteryThresholdDraft,
                    valueRange = 5f..30f,
                    steps = 24,
                    enabled = !isBusy && resourceSettings.lowBatterySuspendEnabled,
                    onValueChange = { batteryThresholdDraft = it },
                    onValueChangeFinished = {
                        val clamped = batteryThresholdDraft.roundToInt().coerceIn(5, 30)
                        onUpdateResourceSettings {
                            it.copy(lowBatteryThresholdPercent = clamped)
                        }
                    }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                SliderSettingRow(
                    label = "Max relay storage",
                    valueLabel = "${storageLimitDraft.roundToInt()} MB",
                    value = storageLimitDraft,
                    valueRange = 5f..200f,
                    steps = 38,
                    enabled = !isBusy,
                    onValueChange = { storageLimitDraft = it },
                    onValueChangeFinished = {
                        val rounded = storageLimitDraft.roundToInt().coerceIn(5, 200)
                        onUpdateResourceSettings {
                            it.copy(maxRelayStorageMb = rounded)
                        }
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SliderSettingRow(
                    label = "Max file transfer size",
                    valueLabel = "${maxFileTransferDraft.roundToInt()} MB",
                    value = maxFileTransferDraft,
                    valueRange = 1f..50f,
                    steps = 48,
                    enabled = !isBusy,
                    onValueChange = { maxFileTransferDraft = it },
                    onValueChangeFinished = {
                        val mb = maxFileTransferDraft.roundToInt().coerceIn(1, 50)
                        onUpdateResourceSettings {
                            it.copy(maxFileTransferMb = mb)
                        }
                    }
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Eviction policy",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    EvictionPolicyOption.entries.forEach { option ->
                        val chipLabel = when (option) {
                            EvictionPolicyOption.DROP_OLDEST -> "Drop Oldest"
                            EvictionPolicyOption.DROP_SHORTEST_TTL -> "Shortest TTL"
                            EvictionPolicyOption.DROP_HIGHEST_HOPS -> "Highest Hops"
                        }
                        FilterChip(
                            selected = resourceSettings.evictionPolicy == option,
                            onClick = {
                                onUpdateResourceSettings { it.copy(evictionPolicy = option) }
                            },
                            enabled = !isBusy,
                            label = { Text(chipLabel) }
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                Text(
                    text = "Routing algorithm",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RoutingAlgorithmOption.entries.forEach { option ->
                        FilterChip(
                            selected = resourceSettings.routingAlgorithm == option,
                            onClick = {
                                onUpdateResourceSettings { it.copy(routingAlgorithm = option) }
                            },
                            enabled = !isBusy,
                            label = { Text(option.label) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = resourceSettings.routingAlgorithm.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                SliderSettingRow(
                    label = "Max message lifetime",
                    valueLabel = "${ttlHoursDraft.roundToInt()} h",
                    value = ttlHoursDraft,
                    valueRange = 1f..72f,
                    steps = 70,
                    enabled = !isBusy,
                    onValueChange = { ttlHoursDraft = it },
                    onValueChangeFinished = {
                        val hours = ttlHoursDraft.roundToInt().coerceIn(1, 72)
                        onUpdateResourceSettings {
                            it.copy(maxMessageTtlHours = hours)
                        }
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                SliderSettingRow(
                    label = "Max hop count",
                    valueLabel = "${maxHopDraft.roundToInt()} hops",
                    value = maxHopDraft,
                    valueRange = 1f..16f,
                    steps = 14,
                    enabled = !isBusy,
                    onValueChange = { maxHopDraft = it },
                    onValueChangeFinished = {
                        val hops = maxHopDraft.roundToInt().coerceIn(1, 16)
                        onUpdateResourceSettings {
                            it.copy(maxHopCount = hops)
                        }
                    }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                Text(
                    text = "Discovery interval",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DISCOVERY_INTERVAL_CHOICES.forEach { choice ->
                        FilterChip(
                            selected = resourceSettings.discoveryIntervalSec == choice.seconds,
                            onClick = {
                                onUpdateResourceSettings {
                                    it.copy(discoveryIntervalSec = choice.seconds)
                                }
                            },
                            enabled = !isBusy,
                            label = { Text(choice.label) }
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )

                PreferenceSwitchRow(
                    title = "Send read receipts",
                    subtitle = "Notify contacts when you open their incoming messages.",
                    checked = resourceSettings.sendReadReceipts,
                    enabled = !isBusy,
                    onCheckedChange = { enabled ->
                        onUpdateResourceSettings { it.copy(sendReadReceipts = enabled) }
                    }
                )
            }
        }

        // Identity & Privacy (matching AccountScreen.kt)
        Text(
            text = "Identity & Privacy",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = profile.username.firstOrNull()?.uppercase() ?: "F",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile.username,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = truncateDeviceId(profile.deviceId),
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = FireflyVerifiedGreen,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Keys protected by Android Keystore",
                            style = MaterialTheme.typography.labelSmall,
                            color = FireflyVerifiedGreen
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "Full Device ID",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = profile.deviceId,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(profile.deviceId))
                                onCopiedFeedback("Device ID copied")
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "Copy Device ID",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { showDeleteConfirmation = true },
            enabled = !isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            )
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteForever,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Delete Local Account & Data",
                style = MaterialTheme.typography.labelLarge
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text("Delete Local Account & Data?") },
            text = {
                Text(
                    text = "This permanently removes your cryptographic identity, contacts, and all local Room database tables from this device. Because Firefly has no server backup, this cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirmation = false
                        onDeleteLocalAccount()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Delete Everything")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun QuickNavCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = FireflyAmber,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SliderSettingRow(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelLarge,
                fontFamily = FontFamily.Monospace,
                color = if (enabled) FireflyAmber else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled
        )
    }
}
