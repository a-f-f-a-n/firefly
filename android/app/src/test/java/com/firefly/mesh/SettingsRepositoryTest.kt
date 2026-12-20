package com.firefly.mesh

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.firefly.mesh.settings.EvictionPolicyOption
import com.firefly.mesh.settings.ResourceSettings
import com.firefly.mesh.settings.RoutingAlgorithmOption
import com.firefly.mesh.settings.SettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryTest {

    @Test
    fun persistsClampsConvertsToNodeConfigAndResetsDefaults() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SettingsRepository(context)
        repo.resetDefaults()

        val updated = repo.update {
            ResourceSettings(
                batterySavingMode = true,
                maxRelayStorageMb = 999, // clamps to 200
                evictionPolicy = EvictionPolicyOption.DROP_HIGHEST_HOPS,
                maxMessageTtlHours = 0, // clamps to 1
                maxHopCount = 50, // clamps to 16
                discoveryIntervalSec = 1, // clamps to 5
                lowBatterySuspendEnabled = true,
                lowBatteryThresholdPercent = 90, // clamps to 30
                sendReadReceipts = true,
                routingAlgorithm = RoutingAlgorithmOption.ADAPTIVE
            )
        }
        assertEquals(200, updated.maxRelayStorageMb)
        assertEquals(1, updated.maxMessageTtlHours)
        assertEquals(16, updated.maxHopCount)
        assertEquals(5, updated.discoveryIntervalSec)
        assertEquals(30, updated.lowBatteryThresholdPercent)
        assertEquals(RoutingAlgorithmOption.ADAPTIVE, updated.routingAlgorithm)

        // Reload via fresh repository instance to verify persistence.
        val reloaded = SettingsRepository(context).settingsFlow.value
        assertEquals(updated, reloaded)

        val cfg = repo.toNodeConfig(displayName = "Alice", effectiveRelayEnabled = true)
        assertEquals("Alice", cfg.displayName)
        assertTrue(cfg.relayEnabled)
        assertEquals(200L * 1024L * 1024L, cfg.maxRelayStorageBytes)
        assertEquals(3_600_000L, cfg.defaultTtlMs)
        assertEquals(16, cfg.defaultMaxHops)
        assertEquals(2, cfg.relayEvictionPolicy)
        assertTrue(cfg.sendReadReceipts)
        assertEquals(4, cfg.routingAlgorithm)

        repo.resetDefaults()
        assertEquals(ResourceSettings(), repo.settingsFlow.value)
    }
}
