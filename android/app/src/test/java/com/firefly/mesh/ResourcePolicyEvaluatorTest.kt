package com.firefly.mesh

import com.firefly.mesh.settings.BatteryStatus
import com.firefly.mesh.settings.ResourcePolicyEvaluator
import com.firefly.mesh.settings.ResourceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourcePolicyEvaluatorTest {

    @Test
    fun suspendsAtThresholdWhenDischargingAndResumesWithHysteresis() {
        val settings = ResourceSettings(
            lowBatterySuspendEnabled = true,
            lowBatteryThresholdPercent = 15,
            batterySavingMode = false
        )

        // At threshold while discharging -> suspend.
        val suspended = ResourcePolicyEvaluator.evaluate(
            userRelayEnabled = true,
            settings = settings,
            battery = BatteryStatus(levelPercent = 15, isCharging = false),
            currentlySuspended = false
        )
        assertTrue(suspended.suspendedForLowBattery)
        assertFalse(suspended.relayEnabled)
        assertNotNull(suspended.suspensionReason)

        // Still below threshold + 5% hysteresis -> stay suspended.
        val stillSuspended = ResourcePolicyEvaluator.evaluate(
            userRelayEnabled = true,
            settings = settings,
            battery = BatteryStatus(levelPercent = 19, isCharging = false),
            currentlySuspended = true
        )
        assertTrue(stillSuspended.suspendedForLowBattery)
        assertFalse(stillSuspended.relayEnabled)

        // At 20% (threshold + 5%) -> resume relaying.
        val resumed = ResourcePolicyEvaluator.evaluate(
            userRelayEnabled = true,
            settings = settings,
            battery = BatteryStatus(levelPercent = 20, isCharging = false),
            currentlySuspended = true
        )
        assertFalse(resumed.suspendedForLowBattery)
        assertTrue(resumed.relayEnabled)
        assertNull(resumed.suspensionReason)
    }

    @Test
    fun chargingAndDisabledAutoSuspendPreventSuspension() {
        val settings = ResourceSettings(lowBatterySuspendEnabled = true, lowBatteryThresholdPercent = 15)
        val charging = ResourcePolicyEvaluator.evaluate(
            userRelayEnabled = true,
            settings = settings,
            battery = BatteryStatus(levelPercent = 5, isCharging = true),
            currentlySuspended = true
        )
        assertFalse(charging.suspendedForLowBattery)
        assertTrue(charging.relayEnabled)

        val disabled = ResourcePolicyEvaluator.evaluate(
            userRelayEnabled = true,
            settings = settings.copy(lowBatterySuspendEnabled = false),
            battery = BatteryStatus(levelPercent = 5, isCharging = false),
            currentlySuspended = true
        )
        assertFalse(disabled.suspendedForLowBattery)
        assertTrue(disabled.relayEnabled)
    }

    @Test
    fun batterySavingModeAndUserRelayPreferenceRespected() {
        val eco = ResourceSettings(
            batterySavingMode = true,
            discoveryIntervalSec = 15,
            lowBatterySuspendEnabled = true,
            lowBatteryThresholdPercent = 15
        )
        val policy = ResourcePolicyEvaluator.evaluate(
            userRelayEnabled = false,
            settings = eco,
            battery = BatteryStatus(levelPercent = 80, isCharging = false),
            currentlySuspended = false
        )
        assertFalse(policy.relayEnabled)
        assertTrue(policy.scanningEnabled)
        assertEquals(45, policy.discoveryIntervalSec)

        // When both suspended and battery-saving mode active, scanning pauses too.
        val suspendedEco = ResourcePolicyEvaluator.evaluate(
            userRelayEnabled = true,
            settings = eco,
            battery = BatteryStatus(levelPercent = 10, isCharging = false),
            currentlySuspended = false
        )
        assertTrue(suspendedEco.suspendedForLowBattery)
        assertFalse(suspendedEco.scanningEnabled)
    }
}
