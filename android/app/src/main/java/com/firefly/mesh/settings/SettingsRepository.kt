package com.firefly.mesh.settings

import android.content.Context
import com.firefly.mesh.mesh.BleConstants
import com.firefly.mesh.nativebridge.NodeConfigDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _settingsFlow = MutableStateFlow(loadSettings())
    val settingsFlow: StateFlow<ResourceSettings> = _settingsFlow.asStateFlow()

    fun update(transform: (ResourceSettings) -> ResourceSettings): ResourceSettings =
        synchronized(this) {
            val next = clamp(transform(_settingsFlow.value))
            prefs.edit()
                .putBoolean(KEY_BATTERY_SAVING_MODE, next.batterySavingMode)
                .putInt(KEY_MAX_RELAY_STORAGE_MB, next.maxRelayStorageMb)
                .putInt(KEY_EVICTION_POLICY, next.evictionPolicy.ordinalValue)
                .putInt(KEY_MAX_MESSAGE_TTL_HOURS, next.maxMessageTtlHours)
                .putInt(KEY_MAX_HOP_COUNT, next.maxHopCount)
                .putInt(KEY_DISCOVERY_INTERVAL_SEC, next.discoveryIntervalSec)
                .putBoolean(KEY_LOW_BATTERY_SUSPEND_ENABLED, next.lowBatterySuspendEnabled)
                .putInt(KEY_LOW_BATTERY_THRESHOLD_PERCENT, next.lowBatteryThresholdPercent)
                .putBoolean(KEY_SEND_READ_RECEIPTS, next.sendReadReceipts)
                .putInt(KEY_ROUTING_ALGORITHM, next.routingAlgorithm.ordinalValue)
                .putInt(KEY_MAX_FILE_TRANSFER_MB, next.maxFileTransferMb)
                .apply()
            _settingsFlow.value = next
            next
        }

    fun resetDefaults() = synchronized(this) {
        prefs.edit().clear().apply()
        _settingsFlow.value = ResourceSettings()
    }

    fun toNodeConfig(
        displayName: String,
        effectiveRelayEnabled: Boolean,
        settings: ResourceSettings = settingsFlow.value
    ): NodeConfigDto {
        val clamped = clamp(settings)
        return NodeConfigDto(
            displayName = displayName,
            defaultMaxHops = clamped.maxHopCount,
            defaultTtlMs = clamped.maxMessageTtlHours.toLong() * MS_PER_HOUR,
            maxTextPayloadBytes = BleConstants.MAX_TEXT_BYTES,
            maxRelayStorageBytes = clamped.maxRelayStorageMb.toLong() * BYTES_PER_MB,
            relayEnabled = effectiveRelayEnabled,
            relayEvictionPolicy = clamped.evictionPolicy.ordinalValue,
            sendReadReceipts = clamped.sendReadReceipts,
            routingAlgorithm = clamped.routingAlgorithm.ordinalValue
        )
    }

    private fun loadSettings(): ResourceSettings {
        val defaults = ResourceSettings()
        return clamp(
            ResourceSettings(
                batterySavingMode = prefs.getBoolean(
                    KEY_BATTERY_SAVING_MODE,
                    defaults.batterySavingMode
                ),
                maxRelayStorageMb = prefs.getInt(
                    KEY_MAX_RELAY_STORAGE_MB,
                    defaults.maxRelayStorageMb
                ),
                evictionPolicy = EvictionPolicyOption.fromOrdinalValue(
                    prefs.getInt(KEY_EVICTION_POLICY, defaults.evictionPolicy.ordinalValue)
                ),
                maxMessageTtlHours = prefs.getInt(
                    KEY_MAX_MESSAGE_TTL_HOURS,
                    defaults.maxMessageTtlHours
                ),
                maxHopCount = prefs.getInt(KEY_MAX_HOP_COUNT, defaults.maxHopCount),
                discoveryIntervalSec = prefs.getInt(
                    KEY_DISCOVERY_INTERVAL_SEC,
                    defaults.discoveryIntervalSec
                ),
                lowBatterySuspendEnabled = prefs.getBoolean(
                    KEY_LOW_BATTERY_SUSPEND_ENABLED,
                    defaults.lowBatterySuspendEnabled
                ),
                lowBatteryThresholdPercent = prefs.getInt(
                    KEY_LOW_BATTERY_THRESHOLD_PERCENT,
                    defaults.lowBatteryThresholdPercent
                ),
                sendReadReceipts = prefs.getBoolean(
                    KEY_SEND_READ_RECEIPTS,
                    defaults.sendReadReceipts
                ),
                routingAlgorithm = RoutingAlgorithmOption.fromOrdinalValue(
                    prefs.getInt(KEY_ROUTING_ALGORITHM, defaults.routingAlgorithm.ordinalValue)
                ),
                maxFileTransferMb = prefs.getInt(
                    KEY_MAX_FILE_TRANSFER_MB,
                    defaults.maxFileTransferMb
                )
            )
        )
    }

    private fun clamp(settings: ResourceSettings): ResourceSettings {
        return settings.copy(
            maxRelayStorageMb = settings.maxRelayStorageMb.coerceIn(5, 200),
            maxMessageTtlHours = settings.maxMessageTtlHours.coerceIn(1, 72),
            maxHopCount = settings.maxHopCount.coerceIn(1, 16),
            discoveryIntervalSec = settings.discoveryIntervalSec.coerceIn(5, 120),
            lowBatteryThresholdPercent = settings.lowBatteryThresholdPercent.coerceIn(5, 30),
            maxFileTransferMb = settings.maxFileTransferMb.coerceIn(1, 50)
        )
    }

    companion object {
        private const val PREFS_NAME = "firefly_resource_settings"
        private const val BYTES_PER_MB = 1024L * 1024L
        private const val MS_PER_HOUR = 3_600_000L

        private const val KEY_BATTERY_SAVING_MODE = "battery_saving_mode"
        private const val KEY_MAX_RELAY_STORAGE_MB = "max_relay_storage_mb"
        private const val KEY_EVICTION_POLICY = "eviction_policy"
        private const val KEY_MAX_MESSAGE_TTL_HOURS = "max_message_ttl_hours"
        private const val KEY_MAX_HOP_COUNT = "max_hop_count"
        private const val KEY_DISCOVERY_INTERVAL_SEC = "discovery_interval_sec"
        private const val KEY_LOW_BATTERY_SUSPEND_ENABLED = "low_battery_suspend_enabled"
        private const val KEY_LOW_BATTERY_THRESHOLD_PERCENT = "low_battery_threshold_percent"
        private const val KEY_SEND_READ_RECEIPTS = "send_read_receipts"
        private const val KEY_ROUTING_ALGORITHM = "routing_algorithm"
        private const val KEY_MAX_FILE_TRANSFER_MB = "max_file_transfer_mb"
    }
}
