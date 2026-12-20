package com.firefly.mesh.ble

/**
 * Thread-safe reassembler for 10-byte `0xF1` framed BLE packets, matching `core/src/framing.cpp`.
 */
class BleFrameReassembler(
    private val maxPacketBytes: Int = 16384,
    private val maxPendingPerPeer: Int = 16,
    private val assemblyTimeoutMs: Long = 30_000L
) {
    private data class TransferKey(val peerKey: String, val transferId: Int)

    private class PendingAssembly(
        val fragmentCount: Int,
        val firstSeenMs: Long,
        var lastUpdatedMs: Long
    ) {
        var receivedFragments: Int = 0
        var totalBytes: Int = 0
        val fragments: Array<ByteArray?> = arrayOfNulls(fragmentCount)
    }

    private val lock = Any()
    private val pending = LinkedHashMap<TransferKey, PendingAssembly>()

    fun feed(
        peerKey: String,
        frame: ByteArray,
        nowMs: Long = System.currentTimeMillis()
    ): Result<ByteArray?> = synchronized(lock) {
        pruneExpiredLocked(nowMs)

        if (frame.size < BleFrameCodec.FRAME_HEADER_BYTES) {
            return@synchronized Result.failure(IllegalArgumentException("Truncated frame header"))
        }
        if (frame[0] != BleFrameCodec.FRAME_MAGIC) {
            return@synchronized Result.failure(IllegalArgumentException("Invalid frame magic"))
        }

        val transferId = BleFrameCodec.readBe16(frame, 2)
        val fragmentIndex = BleFrameCodec.readBe16(frame, 4)
        val fragmentCount = BleFrameCodec.readBe16(frame, 6)
        val payloadLength = BleFrameCodec.readBe16(frame, 8)

        if (fragmentCount == 0 || fragmentIndex >= fragmentCount) {
            return@synchronized Result.failure(IllegalArgumentException("Invalid fragment index or count"))
        }
        if (frame.size != BleFrameCodec.FRAME_HEADER_BYTES + payloadLength) {
            return@synchronized Result.failure(IllegalArgumentException("Frame payload length mismatch"))
        }

        val key = TransferKey(peerKey, transferId)
        var assembly = pending[key]
        if (assembly == null) {
            // Enforce per-peer pending assembly cap by evicting the oldest incomplete transfer.
            var peerPendingCount = 0
            var oldestKey: TransferKey? = null
            var oldestFirstSeenMs = Long.MAX_VALUE
            for ((existingKey, existingAssembly) in pending) {
                if (existingKey.peerKey == peerKey) {
                    peerPendingCount += 1
                    if (oldestKey == null || existingAssembly.firstSeenMs < oldestFirstSeenMs) {
                        oldestKey = existingKey
                        oldestFirstSeenMs = existingAssembly.firstSeenMs
                    }
                }
            }
            if (peerPendingCount >= maxPendingPerPeer && oldestKey != null) {
                pending.remove(oldestKey)
            }

            assembly = PendingAssembly(
                fragmentCount = fragmentCount,
                firstSeenMs = nowMs,
                lastUpdatedMs = nowMs
            )
            pending[key] = assembly
        } else if (assembly.fragmentCount != fragmentCount) {
            pending.remove(key)
            return@synchronized Result.failure(
                IllegalArgumentException("Conflicting fragmentCount for transfer")
            )
        }

        if (assembly.fragments[fragmentIndex] != null) {
            // Idempotent duplicate fragment.
            return@synchronized Result.success(null)
        }

        if (assembly.totalBytes.toLong() + payloadLength.toLong() > maxPacketBytes.toLong()) {
            pending.remove(key)
            return@synchronized Result.failure(
                IllegalArgumentException("Reassembled packet exceeds maxPacketBytes")
            )
        }

        assembly.fragments[fragmentIndex] =
            frame.copyOfRange(BleFrameCodec.FRAME_HEADER_BYTES, frame.size)
        assembly.totalBytes += payloadLength
        assembly.receivedFragments += 1
        assembly.lastUpdatedMs = nowMs

        if (assembly.receivedFragments < assembly.fragmentCount) {
            return@synchronized Result.success(null)
        }

        val reassembled = ByteArray(assembly.totalBytes)
        var offset = 0
        for (fragment in assembly.fragments) {
            val bytes = fragment ?: continue
            System.arraycopy(bytes, 0, reassembled, offset, bytes.size)
            offset += bytes.size
        }
        pending.remove(key)
        Result.success(reassembled)
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        pruneExpiredLocked(nowMs)
    }

    fun clearPeer(peerKey: String) = synchronized(lock) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().key.peerKey == peerKey) {
                iterator.remove()
            }
        }
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.lastUpdatedMs >= assemblyTimeoutMs) {
                iterator.remove()
            }
        }
    }
}
