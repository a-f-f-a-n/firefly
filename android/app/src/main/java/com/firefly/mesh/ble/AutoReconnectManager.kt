package com.firefly.mesh.ble

/**
 * Tracks exponential-backoff reconnect schedules for disconnected BLE peer addresses.
 *
 * Delay schedule for attempts 0, 1, 2, 3, 4... with defaults:
 * `2_000, 4_000, 8_000, 16_000, 30_000, 30_000, ...` (capped at [maxDelayMs]).
 */
class AutoReconnectManager(
    private val baseDelayMs: Long = 2_000L,
    private val maxDelayMs: Long = 30_000L,
    private val maxAttempts: Int = 8
) {
    private data class ReconnectEntry(
        var attempts: Int,
        var nextAttemptMs: Long
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, ReconnectEntry>()

    fun recordDisconnect(address: String, nowMs: Long, userInitiated: Boolean = false) {
        synchronized(lock) {
            if (userInitiated || maxAttempts <= 0) {
                entries.remove(address)
                return
            }
            // Keep existing backoff state when a reconnect attempt fails and disconnects again.
            if (!entries.containsKey(address)) {
                entries[address] = ReconnectEntry(
                    attempts = 0,
                    nextAttemptMs = nowMs + delayForAttempt(0)
                )
            }
        }
    }

    fun recordConnected(address: String) {
        synchronized(lock) {
            entries.remove(address)
        }
    }

    fun dueReconnects(nowMs: Long): List<String> = synchronized(lock) {
        if (entries.isEmpty()) {
            return@synchronized emptyList()
        }
        val due = ArrayList<String>()
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (address, entry) = iterator.next()
            if (entry.nextAttemptMs <= nowMs) {
                due.add(address)
                val nextAttempt = entry.attempts + 1
                if (nextAttempt >= maxAttempts) {
                    iterator.remove()
                } else {
                    entry.attempts = nextAttempt
                    entry.nextAttemptMs = nowMs + delayForAttempt(nextAttempt)
                }
            }
        }
        due
    }

    fun cancel(address: String) {
        synchronized(lock) {
            entries.remove(address)
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    private fun delayForAttempt(attempt: Int): Long {
        val base = baseDelayMs.coerceAtLeast(0L)
        val cap = maxDelayMs.coerceAtLeast(0L)
        if (attempt <= 0 || base >= cap) {
            return base.coerceAtMost(cap)
        }
        var delay = base
        repeat(attempt) {
            if (delay >= cap) {
                return cap
            }
            delay = if (delay > cap / 2L) cap else delay * 2L
        }
        return delay.coerceAtMost(cap)
    }
}
