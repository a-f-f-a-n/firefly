package com.firefly.mesh

import com.firefly.mesh.ble.AutoReconnectManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoReconnectManagerTest {

    @Test
    fun exponentialBackoffCapsAtMaxDelayAndStopsAtMaxAttempts() {
        val manager = AutoReconnectManager(
            baseDelayMs = 2_000L,
            maxDelayMs = 30_000L,
            maxAttempts = 6
        )
        val addr = "AA:BB:CC:DD:EE:FF"
        var now = 1_000L

        manager.recordDisconnect(addr, nowMs = now)
        assertTrue(manager.dueReconnects(now + 1_999L).isEmpty())

        val expectedDelays = listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L)
        for (delay in expectedDelays) {
            now += delay
            assertEquals(listOf(addr), manager.dueReconnects(now))
        }

        // After maxAttempts, no further retries are emitted.
        assertTrue(manager.dueReconnects(now + 60_000L).isEmpty())
    }

    @Test
    fun userInitiatedDisconnectAndRecordConnectedSuppressRetries() {
        val manager = AutoReconnectManager(baseDelayMs = 2_000L)
        manager.recordDisconnect("11:11", nowMs = 0L, userInitiated = true)
        assertTrue(manager.dueReconnects(10_000L).isEmpty())

        manager.recordDisconnect("22:22", nowMs = 0L, userInitiated = false)
        manager.recordConnected("22:22")
        assertTrue(manager.dueReconnects(10_000L).isEmpty())

        manager.recordDisconnect("33:33", nowMs = 0L)
        manager.cancel("33:33")
        assertTrue(manager.dueReconnects(10_000L).isEmpty())
    }
}
