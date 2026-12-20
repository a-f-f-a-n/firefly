package com.firefly.mesh

import com.firefly.mesh.transfer.FileHashUtil
import com.firefly.mesh.transfer.FileOffer
import com.firefly.mesh.transfer.FileTransferSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.math.ceil

class FileChunkTransferTest {

    private fun buildOffer(file: File, transferId: String, chunkSize: Int = 16 * 1024): FileOffer {
        val totalChunks = if (file.length() == 0L) 0 else ceil(file.length().toDouble() / chunkSize).toInt()
        return FileOffer(
            transferId = transferId,
            senderDeviceId = "alice_id",
            fileName = file.name,
            mimeType = "application/octet-stream",
            fileSizeBytes = file.length(),
            sha256Hex = FileHashUtil.sha256Hex(file),
            chunkSizeBytes = chunkSize,
            totalChunks = totalChunks
        )
    }

    @Test
    fun fullTransferAndSha256IntegrityVerification() {
        val tmpDir = Files.createTempDirectory("firefly_ft_full").toFile()
        val rxDir = File(tmpDir, "rx").apply { mkdirs() }
        val srcFile = File(tmpDir, "payload.bin")
        val content = ByteArray(100 * 1024) { (it * 31 + 7).toByte() }
        srcFile.writeBytes(content)
        val offer = buildOffer(srcFile, "tx-full")

        val pool = Executors.newFixedThreadPool(2)
        try {
            ServerSocket(0).use { server ->
                val session = FileTransferSession()
                val rxFuture = pool.submit<Result<File>> {
                    server.accept().use { sock ->
                        session.receiveFile(
                            transfersDir = rxDir,
                            input = sock.getInputStream(),
                            output = sock.getOutputStream(),
                            maxSizeBytes = 1024 * 1024,
                            onOfferApproval = { true },
                            onProgress = { _, _ -> }
                        )
                    }
                }
                val txRes = Socket("127.0.0.1", server.localPort).use { sock ->
                    session.sendFile(
                        file = srcFile,
                        offer = offer,
                        input = sock.getInputStream(),
                        output = sock.getOutputStream(),
                        maxSizeBytes = 1024 * 1024,
                        onProgress = { _, _ -> }
                    )
                }
                val rxRes = rxFuture.get()
                assertTrue(txRes.isSuccess)
                assertTrue(rxRes.isSuccess)
                assertArrayEquals(content, rxRes.getOrThrow().readBytes())
                assertEquals(offer.sha256Hex, FileHashUtil.sha256Hex(rxRes.getOrThrow()))
            }
        } finally {
            pool.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun interruptedTransferResumesFromLastVerifiedChunkAndDeclineAborts() {
        val tmpDir = Files.createTempDirectory("firefly_ft_resume").toFile()
        val rxDir = File(tmpDir, "rx").apply { mkdirs() }
        val srcFile = File(tmpDir, "photo.jpg")
        val content = ByteArray(96 * 1024) { (it * 13 + 3).toByte() } // 6 chunks of 16KB
        srcFile.writeBytes(content)
        val offer = buildOffer(srcFile, "tx-resume")

        val pool = Executors.newFixedThreadPool(2)
        try {
            val session = FileTransferSession()

            // First: test recipient decline.
            ServerSocket(0).use { server ->
                val rxFuture = pool.submit<Result<File>> {
                    server.accept().use { sock ->
                        session.receiveFile(rxDir, sock.getInputStream(), sock.getOutputStream(), 1024 * 1024, { false }, { _, _ -> })
                    }
                }
                val txRes = Socket("127.0.0.1", server.localPort).use { sock ->
                    session.sendFile(srcFile, offer, sock.getInputStream(), sock.getOutputStream(), 1024 * 1024, { _, _ -> })
                }
                assertTrue(txRes.isFailure)
                assertTrue(rxFuture.get().isFailure)
            }

            // Second: abort transfer after 3 chunks (before chunk index 3).
            ServerSocket(0).use { server ->
                val rxFuture = pool.submit<Result<File>> {
                    server.accept().use { sock ->
                        session.receiveFile(rxDir, sock.getInputStream(), sock.getOutputStream(), 1024 * 1024, { true }, { _, _ -> })
                    }
                }
                val txRes = Socket("127.0.0.1", server.localPort).use { sock ->
                    session.sendFile(
                        file = srcFile,
                        offer = offer,
                        input = sock.getInputStream(),
                        output = sock.getOutputStream(),
                        maxSizeBytes = 1024 * 1024,
                        onProgress = { _, _ -> },
                        shouldAbortAtChunk = { idx -> idx == 3 }
                    )
                }
                assertTrue(txRes.isFailure)
                assertTrue(rxFuture.get().isFailure)
            }

            val partFile = File(rxDir, "tx-resume.part")
            assertTrue(partFile.exists())
            assertEquals(3L * 16 * 1024, partFile.length())

            // Third: resume from chunk 3 and verify full SHA-256 match!
            ServerSocket(0).use { server ->
                val rxFuture = pool.submit<Result<File>> {
                    server.accept().use { sock ->
                        session.receiveFile(rxDir, sock.getInputStream(), sock.getOutputStream(), 1024 * 1024, { true }, { _, _ -> })
                    }
                }
                val txRes = Socket("127.0.0.1", server.localPort).use { sock ->
                    session.sendFile(srcFile, offer, sock.getInputStream(), sock.getOutputStream(), 1024 * 1024, { _, _ -> })
                }
                val rxRes = rxFuture.get()
                assertTrue(txRes.isSuccess)
                assertTrue(rxRes.isSuccess)
                assertArrayEquals(content, rxRes.getOrThrow().readBytes())
                assertEquals(offer.sha256Hex, FileHashUtil.sha256Hex(rxRes.getOrThrow()))
            }

            // Fourth: oversized file rejected before streaming.
            ServerSocket(0).use { server ->
                val txRes = Socket("127.0.0.1", server.localPort).use { sock ->
                    session.sendFile(srcFile, offer, sock.getInputStream(), sock.getOutputStream(), maxSizeBytes = 1024L, onProgress = { _, _ -> })
                }
                assertTrue(txRes.isFailure)
            }
        } finally {
            pool.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }
}
