package com.firefly.mesh.settings

object ResourcePolicyEvaluator {
    const val RESUME_HYSTERESIS_PERCENT = 5

    fun evaluate(
        userRelayEnabled: Boolean,
        settings: ResourceSettings,
        battery: BatteryStatus,
        currentlySuspended: Boolean
    ): EffectiveResourcePolicy {
        val suspended = if (!settings.lowBatterySuspendEnabled || battery.isUnknown || battery.isCharging) {
            false
        } else if (currentlySuspended) {
            val resumeThreshold = (settings.lowBatteryThresholdPercent + RESUME_HYSTERESIS_PERCENT)
                .coerceAtMost(100)
            battery.levelPercent < resumeThreshold
        } else {
            battery.levelPercent <= settings.lowBatteryThresholdPercent
        }

        val effectiveRelay = userRelayEnabled && !suspended
        val effectiveScanning = !(suspended && settings.batterySavingMode)
        val effectiveInterval = if (settings.batterySavingMode) {
            maxOf(settings.discoveryIntervalSec, BATTERY_SAVING_MIN_INTERVAL_SEC)
        } else {
            settings.discoveryIntervalSec
        }
        val suspensionReason = if (suspended) {
            "Relaying paused at ${battery.levelPercent}% battery (threshold ${settings.lowBatteryThresholdPercent}%)"
        } else {
            null
        }

        return EffectiveResourcePolicy(
            relayEnabled = effectiveRelay,
            scanningEnabled = effectiveScanning,
            discoveryIntervalSec = effectiveInterval,
            suspendedForLowBattery = suspended,
            suspensionReason = suspensionReason
        )
    }

    private const val BATTERY_SAVING_MIN_INTERVAL_SEC = 45
}
