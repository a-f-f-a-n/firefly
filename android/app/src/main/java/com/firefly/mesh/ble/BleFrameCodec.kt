package com.firefly.mesh.ble

/**
 * BLE frame codec matching `core/src/framing.cpp` byte-for-byte.
 *
 * Header layout (10 bytes, big-endian unsigned 16-bit integers):
 * - `[0]` = [FRAME_MAGIC] (`0xF1`)
 * - `[1]` = [FRAME_FLAGS_DEFAULT] (`0x00`)
 * - `[2..3]` = `transferId` (masked to 16 bits)
 * - `[4..5]` = `fragmentIndex`
 * - `[6..7]` = `fragmentCount`
 * - `[8..9]` = `payloadLength`
 * - `[10..]` = payload bytes
 */
object BleFrameCodec {
    const val FRAME_MAGIC: Byte = 0xF1.toByte()
    const val FRAME_FLAGS_DEFAULT: Byte = 0x00
    const val FRAME_HEADER_BYTES: Int = 10

    private const val MAX_U16: Int = 0xFFFF

    fun fragment(packet: ByteArray, transferId: Int, maxFrameBytes: Int): Result<List<ByteArray>> {
        if (packet.isEmpty()) {
            return Result.failure(IllegalArgumentException("Packet must not be empty"))
        }
        if (maxFrameBytes <= FRAME_HEADER_BYTES) {
            return Result.failure(IllegalArgumentException("maxFrameBytes must exceed header size"))
        }

        val maxPayload = minOf(maxFrameBytes - FRAME_HEADER_BYTES, MAX_U16)
        val fragmentCountLong = (packet.size.toLong() + maxPayload.toLong() - 1L) / maxPayload.toLong()
        if (fragmentCountLong > MAX_U16.toLong()) {
            return Result.failure(IllegalArgumentException("Packet requires too many fragments"))
        }

        val fragmentCount = fragmentCountLong.toInt()
        val maskedTransferId = transferId and MAX_U16
        val frames = ArrayList<ByteArray>(fragmentCount)

        for (index in 0 until fragmentCount) {
            val offset = index * maxPayload
            val chunkLen = minOf(maxPayload, packet.size - offset)
            val frame = ByteArray(FRAME_HEADER_BYTES + chunkLen)
            frame[0] = FRAME_MAGIC
            frame[1] = FRAME_FLAGS_DEFAULT
            writeBe16(frame, 2, maskedTransferId)
            writeBe16(frame, 4, index)
            writeBe16(frame, 6, fragmentCount)
            writeBe16(frame, 8, chunkLen)
            System.arraycopy(packet, offset, frame, FRAME_HEADER_BYTES, chunkLen)
            frames.add(frame)
        }

        return Result.success(frames)
    }

    internal fun writeBe16(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 1] = (value and 0xFF).toByte()
    }

    internal fun readBe16(src: ByteArray, offset: Int): Int {
        val hi = src[offset].toInt() and 0xFF
        val lo = src[offset + 1].toInt() and 0xFF
        return (hi shl 8) or lo
    }
}
