package com.firefly.mesh

import com.firefly.mesh.ble.BleFrameCodec
import com.firefly.mesh.ble.BleFrameReassembler
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleFramingTest {

    @Test
    fun headerMatchesCppWireProtocolByteForByte() {
        val payload = ByteArray(15) { (it + 1).toByte() }
        val frames = BleFrameCodec.fragment(payload, transferId = 0x1234, maxFrameBytes = 20)
        assertTrue(frames.isSuccess)
        val list = frames.getOrThrow()
        assertEquals(2, list.size)

        val f0 = list[0]
        assertEquals(0xF1.toByte(), f0[0])
        assertEquals(0x00.toByte(), f0[1])
        assertEquals(0x12.toByte(), f0[2])
        assertEquals(0x34.toByte(), f0[3])
        assertEquals(0x00.toByte(), f0[4])
        assertEquals(0x00.toByte(), f0[5])
        assertEquals(0x00.toByte(), f0[6])
        assertEquals(0x02.toByte(), f0[7])
        assertEquals(0x00.toByte(), f0[8])
        assertEquals(10.toByte(), f0[9])
        assertEquals(20, f0.size)

        val f1 = list[1]
        assertEquals(0x00.toByte(), f1[4])
        assertEquals(0x01.toByte(), f1[5])
        assertEquals(0x00.toByte(), f1[6])
        assertEquals(0x02.toByte(), f1[7])
        assertEquals(0x00.toByte(), f1[8])
        assertEquals(5.toByte(), f1[9])
        assertEquals(15, f1.size)
    }

    @Test
    fun roundTripsAcrossMtusWithOutOfOrderAndDuplicates() {
        for (mtu in listOf(20, 185, 512)) {
            val payload = ByteArray(if (mtu == 20) 95 else 1024) { (it * 7 + 3).toByte() }
            val frames = BleFrameCodec.fragment(payload, transferId = 42, maxFrameBytes = mtu).getOrThrow()
            val reassembler = BleFrameReassembler(maxPacketBytes = 16384)
            val shuffled = frames.reversed().toMutableList()
            shuffled.add(1, shuffled.first()) // duplicate

            var reassembled: ByteArray? = null
            for (frame in shuffled) {
                assertTrue(frame.size <= mtu)
                val out = reassembler.feed("peer_a", frame, nowMs = 1_000L).getOrThrow()
                if (out != null) {
                    reassembled = out
                }
            }
            assertNotNull(reassembled)
            assertArrayEquals(payload, reassembled)
        }
    }

    @Test
    fun rejectsMalformedConflictingOversizedAndPrunesExpiredAndOverflow() {
        assertTrue(BleFrameCodec.fragment(ByteArray(0), 1, 20).isFailure)
        assertTrue(BleFrameCodec.fragment(ByteArray(5), 1, 10).isFailure)

        val reassembler = BleFrameReassembler(
            maxPacketBytes = 50,
            maxPendingPerPeer = 2,
            assemblyTimeoutMs = 1_000L
        )
        assertTrue(reassembler.feed("p", byteArrayOf(0xF1.toByte(), 0), 0).isFailure)
        assertTrue(reassembler.feed("p", ByteArray(10), 0).isFailure) // bad magic
        assertTrue(reassembler.feed("p", byteArrayOf(0xF1.toByte(), 0, 0, 1, 0, 0, 0, 0, 0, 0), 0).isFailure)
        assertTrue(reassembler.feed("p", byteArrayOf(0xF1.toByte(), 0, 0, 1, 0, 2, 0, 2, 0, 0), 0).isFailure)
        assertTrue(reassembler.feed("p", byteArrayOf(0xF1.toByte(), 0, 0, 1, 0, 0, 0, 1, 0, 5), 0).isFailure)

        // Conflicting fragment count.
        val f1 = BleFrameCodec.fragment(ByteArray(20) { 1 }, 5, 20).getOrThrow()
        assertTrue(reassembler.feed("p", f1.first(), 100L).isSuccess)
        val conflict = f1.first().clone()
        conflict[7] = 9
        assertTrue(reassembler.feed("p", conflict, 101L).isFailure)

        // Oversized packet rejection.
        val big = BleFrameCodec.fragment(ByteArray(80) { 2 }, 6, 30).getOrThrow()
        assertTrue(big.any { reassembler.feed("p", it, 200L).isFailure })

        // Max-pending eviction & timeout pruning.
        val t1 = BleFrameCodec.fragment(ByteArray(30) { 1 }, 1, 25).getOrThrow()
        val t2 = BleFrameCodec.fragment(ByteArray(30) { 2 }, 2, 25).getOrThrow()
        val t3 = BleFrameCodec.fragment(ByteArray(30) { 3 }, 3, 25).getOrThrow()
        reassembler.feed("p", t1.first(), 100L).getOrThrow()
        reassembler.feed("p", t2.first(), 200L).getOrThrow()
        reassembler.feed("p", t3.first(), 300L).getOrThrow()
        assertNull(reassembler.feed("p", t1.last(), 400L).getOrThrow())

        reassembler.pruneExpired(2_000L)
        assertNull(reassembler.feed("p", t2.last(), 2_001L).getOrThrow())
    }
}
