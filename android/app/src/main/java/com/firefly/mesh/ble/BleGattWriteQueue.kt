package com.firefly.mesh.ble

/**
 * Thread-safe FIFO queue ensuring at most one GATT write/descriptor/notify operation runs
 * at a time per connection, with a watchdog timeout to recover from dropped callbacks.
 */
class BleGattWriteQueue(
    private val watchdogTimeoutMs: Long = DEFAULT_WATCHDOG_TIMEOUT_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private data class DispatchedOp(val op: () -> Boolean, val token: Long)

    private val lock = Any()
    private val queue = ArrayDeque<() -> Boolean>()
    private var inFlight = false
    private var inFlightSinceMs = 0L
    private var activeToken = 0L
    private var nextToken = 1L

    fun enqueue(op: () -> Boolean) {
        val dispatched = synchronized(lock) {
            if (inFlight) {
                queue.addLast(op)
                null
            } else {
                startLocked(op, clockMs())
            }
        }
        if (dispatched != null) {
            runAndAdvance(dispatched)
        }
    }

    fun onOperationComplete() {
        val dispatched = synchronized(lock) {
            if (!inFlight) {
                null
            } else {
                advanceLocked(clockMs())
            }
        }
        if (dispatched != null) {
            runAndAdvance(dispatched)
        }
    }

    fun checkWatchdog(nowMs: Long = clockMs()) {
        val dispatched = synchronized(lock) {
            if (!inFlight || nowMs - inFlightSinceMs < watchdogTimeoutMs) {
                null
            } else {
                advanceLocked(nowMs)
            }
        }
        if (dispatched != null) {
            runAndAdvance(dispatched)
        }
    }

    fun clear() {
        synchronized(lock) {
            queue.clear()
            inFlight = false
            inFlightSinceMs = 0L
            activeToken = 0L
        }
    }

    /** Returns the number of unfinished operations, including any operation currently in flight. */
    fun pendingCount(): Int = synchronized(lock) {
        queue.size + if (inFlight) 1 else 0
    }

    private fun startLocked(op: () -> Boolean, nowMs: Long): DispatchedOp {
        val token = nextToken++
        inFlight = true
        inFlightSinceMs = nowMs
        activeToken = token
        return DispatchedOp(op, token)
    }

    private fun advanceLocked(nowMs: Long): DispatchedOp? {
        val next = queue.removeFirstOrNull()
        return if (next == null) {
            inFlight = false
            inFlightSinceMs = 0L
            activeToken = 0L
            null
        } else {
            startLocked(next, nowMs)
        }
    }

    private fun runAndAdvance(initial: DispatchedOp) {
        var current: DispatchedOp? = initial
        while (current != null) {
            val opToRun = current
            val started = try {
                opToRun.op()
            } catch (_: Exception) {
                false
            }
            if (started) {
                return
            }
            current = synchronized(lock) {
                // Only advance if this exact dispatched operation is still active.
                if (inFlight && activeToken == opToRun.token) {
                    advanceLocked(clockMs())
                } else {
                    null
                }
            }
        }
    }

    companion object {
        const val DEFAULT_WATCHDOG_TIMEOUT_MS = 5_000L
    }
}
