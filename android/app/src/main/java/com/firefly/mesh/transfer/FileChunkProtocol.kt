package com.firefly.mesh.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32

object FileHashUtil {
    private const val BUFFER_SIZE_BYTES = 64 * 1024

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        FileInputStream(file).buffered().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val bytes = digest.digest()
        val hex = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val value = b.toInt() and 0xFF
            hex.append(HEX_CHARS[value ushr 4])
            hex.append(HEX_CHARS[value and 0x0F])
        }
        return hex.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"
}

class FileTransferSession {

    fun sendFile(
        file: File,
        offer: FileOffer,
        input: InputStream,
        output: OutputStream,
        maxSizeBytes: Long,
        onProgress: (Int, Int) -> Unit,
        shouldAbortAtChunk: ((Int) -> Boolean)? = null
    ): Result<String> = runCatching {
        require(file.exists() && file.isFile) { "File does not exist: ${file.name}" }
        require(maxSizeBytes >= 0L) { "maxSizeBytes must be non-negative" }
        val fileSize = file.length()
        require(fileSize <= maxSizeBytes) {
            "File size ($fileSize bytes) exceeds limit ($maxSizeBytes bytes)"
        }
        require(offer.fileSizeBytes == fileSize) {
            "Offer file size (${offer.fileSizeBytes}) does not match file length ($fileSize)"
        }
        require(offer.chunkSizeBytes > 0) { "chunkSizeBytes must be positive" }
        val expectedTotalChunks = computeTotalChunks(fileSize, offer.chunkSizeBytes)
        require(offer.totalChunks == expectedTotalChunks) {
            "Offer totalChunks (${offer.totalChunks}) does not match expected ($expectedTotalChunks)"
        }

        val dis = DataInputStream(input)
        val dos = DataOutputStream(output)

        writeOffer(dos, offer)
        dos.flush()

        val approval = readApproval(dis)
        if (approval.transferId != offer.transferId) {
            throw IOException("Approval transferId mismatch: expected ${offer.transferId}, got ${approval.transferId}")
        }
        if (!approval.accepted) {
            val detail = approval.reason.ifBlank { "rejected by peer" }
            throw IOException("Transfer declined: $detail")
        }
        if (approval.resumeFromChunk < 0 || approval.resumeFromChunk > offer.totalChunks) {
            throw IOException("Invalid resumeFromChunk: ${approval.resumeFromChunk}")
        }

        if (approval.resumeFromChunk > 0) {
            onProgress(approval.resumeFromChunk, offer.totalChunks)
        }

        if (offer.totalChunks > 0 && approval.resumeFromChunk < offer.totalChunks) {
            RandomAccessFile(file, "r").use { raf ->
                val buffer = ByteArray(offer.chunkSizeBytes)
                for (chunkIndex in approval.resumeFromChunk until offer.totalChunks) {
                    if (shouldAbortAtChunk?.invoke(chunkIndex) == true) {
                        throw IOException("Transfer aborted at chunk $chunkIndex")
                    }
                    val offset = chunkIndex.toLong() * offer.chunkSizeBytes
                    val chunkLength = minOf(offer.chunkSizeBytes.toLong(), fileSize - offset).toInt()
                    raf.seek(offset)
                    val data = if (chunkLength == buffer.size) {
                        raf.readFully(buffer)
                        buffer
                    } else {
                        ByteArray(chunkLength).also { raf.readFully(it) }
                    }
                    writeChunk(dos, ChunkMessage(offer.transferId, chunkIndex, data))
                    onProgress(chunkIndex + 1, offer.totalChunks)
                }
            }
            dos.flush()
        }

        val complete = readComplete(dis)
        if (complete.transferId != offer.transferId) {
            throw IOException("Complete transferId mismatch: expected ${offer.transferId}, got ${complete.transferId}")
        }
        if (!complete.verifiedOk || !complete.sha256Hex.equals(offer.sha256Hex, ignoreCase = true)) {
            throw IOException("Remote verification failed (expected ${offer.sha256Hex}, got ${complete.sha256Hex})")
        }
        complete.sha256Hex.lowercase()
    }

    fun receiveFile(
        transfersDir: File,
        input: InputStream,
        output: OutputStream,
        maxSizeBytes: Long,
        onOfferApproval: (FileOffer) -> Boolean,
        onProgress: (Int, Int) -> Unit
    ): Result<File> = runCatching {
        if (!transfersDir.exists() && !transfersDir.mkdirs()) {
            throw IOException("Could not create transfers directory: ${transfersDir.absolutePath}")
        }
        val dis = DataInputStream(input)
        val dos = DataOutputStream(output)

        val offer = readOffer(dis)
        if (!SAFE_TRANSFER_ID_REGEX.matches(offer.transferId) || offer.transferId.contains("..")) {
            writeApproval(dos, ApprovalMessage(offer.transferId, false, 0, "Invalid transfer ID"))
            dos.flush()
            throw IOException("Invalid transfer ID")
        }
        if (offer.fileSizeBytes < 0L || offer.fileSizeBytes > maxSizeBytes) {
            writeApproval(dos, ApprovalMessage(offer.transferId, false, 0, "File exceeds size limit"))
            dos.flush()
            throw IOException("Offered file size (${offer.fileSizeBytes}) exceeds limit ($maxSizeBytes)")
        }
        if (offer.chunkSizeBytes <= 0 || offer.chunkSizeBytes > MAX_CHUNK_SIZE_BYTES) {
            writeApproval(dos, ApprovalMessage(offer.transferId, false, 0, "Invalid chunk size"))
            dos.flush()
            throw IOException("Invalid chunk size: ${offer.chunkSizeBytes}")
        }
        val expectedTotalChunks = computeTotalChunks(offer.fileSizeBytes, offer.chunkSizeBytes)
        if (offer.totalChunks != expectedTotalChunks) {
            writeApproval(dos, ApprovalMessage(offer.transferId, false, 0, "Invalid chunk count"))
            dos.flush()
            throw IOException("Invalid totalChunks: ${offer.totalChunks}, expected $expectedTotalChunks")
        }
        if (!SHA256_HEX_REGEX.matches(offer.sha256Hex)) {
            writeApproval(dos, ApprovalMessage(offer.transferId, false, 0, "Invalid SHA-256 digest"))
            dos.flush()
            throw IOException("Invalid SHA-256 digest format")
        }

        val sanitizedName = sanitizeFileName(offer.fileName, offer.transferId)
        val accepted = onOfferApproval(offer.copy(fileName = sanitizedName))
        if (!accepted) {
            writeApproval(dos, ApprovalMessage(offer.transferId, false, 0, "Declined by recipient"))
            dos.flush()
            throw IOException("Transfer declined by recipient")
        }

        val partFile = ensureInsideDir(transfersDir, "${offer.transferId}.part")
        val resumeFromChunk = computeAndAlignResumeChunk(partFile, offer)

        writeApproval(dos, ApprovalMessage(offer.transferId, true, resumeFromChunk, ""))
        dos.flush()

        if (resumeFromChunk > 0) {
            onProgress(resumeFromChunk, offer.totalChunks)
        }

        RandomAccessFile(partFile, "rw").use { raf ->
            val startOffset = resumeFromChunk.toLong() * offer.chunkSizeBytes
            raf.seek(startOffset)
            for (expectedIndex in resumeFromChunk until offer.totalChunks) {
                val chunk = readChunk(dis)
                if (chunk.transferId != offer.transferId) {
                    throw IOException("Chunk transferId mismatch: expected ${offer.transferId}, got ${chunk.transferId}")
                }
                if (chunk.chunkIndex != expectedIndex) {
                    throw IOException("Out-of-order chunk: expected $expectedIndex, got ${chunk.chunkIndex}")
                }
                val chunkOffset = expectedIndex.toLong() * offer.chunkSizeBytes
                val expectedLength = minOf(offer.chunkSizeBytes.toLong(), offer.fileSizeBytes - chunkOffset).toInt()
                if (chunk.data.size != expectedLength) {
                    throw IOException("Unexpected chunk $expectedIndex length: expected $expectedLength, got ${chunk.data.size}")
                }
                raf.write(chunk.data)
                onProgress(expectedIndex + 1, offer.totalChunks)
            }
            if (offer.fileSizeBytes == 0L) {
                raf.setLength(0L)
            }
        }

        if (partFile.length() != offer.fileSizeBytes) {
            throw IOException("Incomplete file: expected ${offer.fileSizeBytes} bytes, got ${partFile.length()}")
        }

        val actualSha = FileHashUtil.sha256Hex(partFile)
        if (!actualSha.equals(offer.sha256Hex, ignoreCase = true)) {
            partFile.delete()
            writeComplete(dos, CompleteMessage(offer.transferId, false, actualSha))
            dos.flush()
            throw IOException("SHA-256 verification failed: expected ${offer.sha256Hex}, got $actualSha")
        }

        val finalFile = resolveDestinationFile(transfersDir, sanitizedName)
        moveAtomically(partFile, finalFile)
        writeComplete(dos, CompleteMessage(offer.transferId, true, actualSha))
        dos.flush()
        finalFile
    }

    private fun computeAndAlignResumeChunk(partFile: File, offer: FileOffer): Int {
        if (!partFile.exists()) return 0
        if (offer.fileSizeBytes == 0L) {
            RandomAccessFile(partFile, "rw").use { it.setLength(0L) }
            return 0
        }
        val length = partFile.length()
        if (length > offer.fileSizeBytes) {
            RandomAccessFile(partFile, "rw").use { it.setLength(0L) }
            return 0
        }
        if (length == offer.fileSizeBytes) {
            return offer.totalChunks
        }
        val alignedChunks = (length / offer.chunkSizeBytes).toInt()
        val alignedLength = alignedChunks.toLong() * offer.chunkSizeBytes
        if (length != alignedLength) {
            RandomAccessFile(partFile, "rw").use { it.setLength(alignedLength) }
        }
        return alignedChunks.coerceIn(0, offer.totalChunks)
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES = 16 * 1024
        const val MAGIC = 0x46465431 // "FFT1"

        const val TYPE_OFFER: Byte = 1
        const val TYPE_APPROVAL: Byte = 2
        const val TYPE_CHUNK: Byte = 3
        const val TYPE_COMPLETE: Byte = 4

        private const val MAX_STRING_BYTES = 64 * 1024
        private const val MAX_CHUNK_SIZE_BYTES = 16 * 1024 * 1024
        private const val MAX_FRAME_BYTES = MAX_CHUNK_SIZE_BYTES + 128 * 1024

        private val SAFE_TRANSFER_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val ILLEGAL_FILE_CHARS_REGEX = Regex("[:*?\"<>|\\x00-\\x1F\\x7F]")

        fun computeTotalChunks(fileSizeBytes: Long, chunkSizeBytes: Int): Int {
            require(fileSizeBytes >= 0L) { "fileSizeBytes must be non-negative" }
            require(chunkSizeBytes > 0) { "chunkSizeBytes must be positive" }
            if (fileSizeBytes == 0L) return 0
            return ((fileSizeBytes + chunkSizeBytes - 1L) / chunkSizeBytes).toInt()
        }

        fun sanitizeFileName(rawName: String, transferId: String): String {
            val baseName = rawName.replace('\\', '/').substringAfterLast('/')
            val cleaned = baseName
                .replace(ILLEGAL_FILE_CHARS_REGEX, "_")
                .replace("..", "_")
                .trim()
                .trimEnd('.')
            val safeId = transferId.replace(ILLEGAL_FILE_CHARS_REGEX, "_").replace("..", "_").take(32)
            if (cleaned.isEmpty() || cleaned == "." || cleaned == "_") {
                return "file_$safeId"
            }
            return cleaned.take(180)
        }

        private fun ensureInsideDir(dir: File, childName: String): File {
            val canonicalDir = dir.canonicalFile
            val candidate = File(canonicalDir, childName).canonicalFile
            if (candidate.parentFile != canonicalDir) {
                throw IOException("Rejected unsafe path outside transfers directory")
            }
            return candidate
        }

        private fun resolveDestinationFile(dir: File, sanitizedName: String): File {
            val baseCandidate = ensureInsideDir(dir, sanitizedName)
            if (!baseCandidate.exists()) return baseCandidate

            val dotIndex = sanitizedName.lastIndexOf('.')
            val stem = if (dotIndex > 0) sanitizedName.substring(0, dotIndex) else sanitizedName
            val extension = if (dotIndex > 0) sanitizedName.substring(dotIndex) else ""
            var counter = 1
            while (counter < 10_000) {
                val candidate = ensureInsideDir(dir, "$stem ($counter)$extension")
                if (!candidate.exists()) return candidate
                counter++
            }
            return ensureInsideDir(dir, "${stem}_${System.currentTimeMillis()}$extension")
        }

        fun writeOffer(dos: DataOutputStream, offer: FileOffer) {
            writeFrame(dos, TYPE_OFFER) { out ->
                writeString(out, offer.transferId)
                writeString(out, offer.senderDeviceId)
                writeString(out, offer.fileName)
                writeString(out, offer.mimeType)
                out.writeLong(offer.fileSizeBytes)
                writeString(out, offer.sha256Hex)
                out.writeInt(offer.chunkSizeBytes)
                out.writeInt(offer.totalChunks)
            }
        }

        fun readOffer(dis: DataInputStream): FileOffer {
            val payload = readFrame(dis, TYPE_OFFER)
            DataInputStream(ByteArrayInputStream(payload)).use { input ->
                return FileOffer(
                    transferId = readString(input),
                    senderDeviceId = readString(input),
                    fileName = readString(input),
                    mimeType = readString(input),
                    fileSizeBytes = input.readLong(),
                    sha256Hex = readString(input),
                    chunkSizeBytes = input.readInt(),
                    totalChunks = input.readInt()
                )
            }
        }

        fun writeApproval(dos: DataOutputStream, approval: ApprovalMessage) {
            writeFrame(dos, TYPE_APPROVAL) { out ->
                writeString(out, approval.transferId)
                out.writeBoolean(approval.accepted)
                out.writeInt(approval.resumeFromChunk)
                writeString(out, approval.reason)
            }
        }

        fun readApproval(dis: DataInputStream): ApprovalMessage {
            val payload = readFrame(dis, TYPE_APPROVAL)
            DataInputStream(ByteArrayInputStream(payload)).use { input ->
                return ApprovalMessage(
                    transferId = readString(input),
                    accepted = input.readBoolean(),
                    resumeFromChunk = input.readInt(),
                    reason = readString(input)
                )
            }
        }

        fun writeChunk(dos: DataOutputStream, chunk: ChunkMessage) {
            val crc = CRC32()
            crc.update(chunk.data)
            val checksum = crc.value
            writeFrame(dos, TYPE_CHUNK) { out ->
                writeString(out, chunk.transferId)
                out.writeInt(chunk.chunkIndex)
                out.writeLong(checksum)
                out.writeInt(chunk.data.size)
                out.write(chunk.data)
            }
        }

        fun readChunk(dis: DataInputStream): ChunkMessage {
            val payload = readFrame(dis, TYPE_CHUNK)
            DataInputStream(ByteArrayInputStream(payload)).use { input ->
                val transferId = readString(input)
                val chunkIndex = input.readInt()
                val expectedCrc = input.readLong()
                val dataLength = input.readInt()
                if (dataLength < 0 || dataLength > MAX_CHUNK_SIZE_BYTES) {
                    throw IOException("Invalid chunk data length: $dataLength")
                }
                val data = ByteArray(dataLength)
                input.readFully(data)
                val crc = CRC32()
                crc.update(data)
                if (crc.value != expectedCrc) {
                    throw IOException("CRC32 mismatch on chunk $chunkIndex: expected $expectedCrc, got ${crc.value}")
                }
                return ChunkMessage(transferId, chunkIndex, data)
            }
        }

        fun writeComplete(dos: DataOutputStream, complete: CompleteMessage) {
            writeFrame(dos, TYPE_COMPLETE) { out ->
                writeString(out, complete.transferId)
                out.writeBoolean(complete.verifiedOk)
                writeString(out, complete.sha256Hex)
            }
        }

        fun readComplete(dis: DataInputStream): CompleteMessage {
            val payload = readFrame(dis, TYPE_COMPLETE)
            DataInputStream(ByteArrayInputStream(payload)).use { input ->
                return CompleteMessage(
                    transferId = readString(input),
                    verifiedOk = input.readBoolean(),
                    sha256Hex = readString(input)
                )
            }
        }

        private inline fun writeFrame(
            dos: DataOutputStream,
            type: Byte,
            writer: (DataOutputStream) -> Unit
        ) {
            val baos = ByteArrayOutputStream()
            DataOutputStream(baos).use { writer(it) }
            val payload = baos.toByteArray()
            if (payload.size > MAX_FRAME_BYTES) {
                throw IOException("Frame exceeds maximum size: ${payload.size}")
            }
            dos.writeInt(MAGIC)
            dos.writeByte(type.toInt())
            dos.writeInt(payload.size)
            dos.write(payload)
        }

        private fun readFrame(dis: DataInputStream, expectedType: Byte): ByteArray {
            val magic = dis.readInt()
            if (magic != MAGIC) {
                throw IOException("Invalid frame magic: 0x${magic.toUInt().toString(16)}")
            }
            val type = dis.readByte()
            if (type != expectedType) {
                throw IOException("Unexpected frame type: expected $expectedType, got $type")
            }
            val length = dis.readInt()
            if (length < 0 || length > MAX_FRAME_BYTES) {
                throw IOException("Invalid frame length: $length")
            }
            val payload = ByteArray(length)
            dis.readFully(payload)
            return payload
        }

        private fun writeString(dos: DataOutputStream, value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            if (bytes.size > MAX_STRING_BYTES) {
                throw IOException("String exceeds maximum length: ${bytes.size}")
            }
            dos.writeInt(bytes.size)
            dos.write(bytes)
        }

        private fun readString(dis: DataInputStream): String {
            val length = dis.readInt()
            if (length < 0 || length > MAX_STRING_BYTES) {
                throw IOException("Invalid string length: $length")
            }
            val bytes = ByteArray(length)
            dis.readFully(bytes)
            return String(bytes, StandardCharsets.UTF_8)
        }
    }
}
