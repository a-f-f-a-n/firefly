package com.firefly.mesh.transfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.firefly.mesh.data.db.FileTransferEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class FileTransferManager(
    private val context: Context,
    private val db: FireflyDatabase,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val outgoingDir = File(appContext.filesDir, OUTGOING_DIR_NAME)
    private val receivedDir = File(appContext.filesDir, RECEIVED_DIR_NAME)
    private val session = FileTransferSession()

    private val serverLock = Any()
    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    private val pendingApprovals = ConcurrentHashMap<String, CompletableFuture<Boolean>>()

    val transfersFlow: Flow<List<FileTransferEntity>> = db.fileTransferDao().observeAll()

    fun startServer(port: Int = DEFAULT_PORT) {
        synchronized(serverLock) {
            if (serverJob?.isActive == true) return
            serverJob = scope.launch(Dispatchers.IO) {
                var localServer: ServerSocket? = null
                try {
                    localServer = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(port))
                    }
                    synchronized(serverLock) {
                        serverSocket = localServer
                    }
                    while (isActive && !localServer.isClosed) {
                        val client = try {
                            localServer.accept()
                        } catch (_: SocketException) {
                            break
                        }
                        scope.launch(Dispatchers.IO) {
                            client.use { handleIncomingSocket(it) }
                        }
                    }
                } catch (_: IOException) {
                    // Server socket closed or could not bind.
                } finally {
                    try {
                        localServer?.close()
                    } catch (_: IOException) {
                        // Ignore close errors.
                    }
                    synchronized(serverLock) {
                        if (serverSocket === localServer) {
                            serverSocket = null
                        }
                    }
                }
            }
        }
    }

    fun stopServer() {
        val jobToCancel: Job?
        val socketToClose: ServerSocket?
        synchronized(serverLock) {
            jobToCancel = serverJob
            serverJob = null
            socketToClose = serverSocket
            serverSocket = null
        }
        jobToCancel?.cancel()
        try {
            socketToClose?.close()
        } catch (_: IOException) {
            // Ignore close errors.
        }
        for ((_, future) in pendingApprovals) {
            future.complete(false)
        }
        pendingApprovals.clear()
    }

    fun approveIncoming(transferId: String) {
        pendingApprovals[transferId]?.complete(true)
    }

    fun declineIncoming(transferId: String) {
        val future = pendingApprovals[transferId]
        if (future != null) {
            future.complete(false)
        } else {
            scope.launch(Dispatchers.IO) {
                val existing = db.fileTransferDao().getById(transferId) ?: return@launch
                if (existing.state == TransferState.PENDING_APPROVAL.code) {
                    db.fileTransferDao().updateProgress(
                        transferId = transferId,
                        state = TransferState.REJECTED.code,
                        completedChunks = existing.completedChunks,
                        errorMessage = "Declined by recipient",
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            }
        }
    }

    suspend fun sendFileUri(
        peerDeviceId: String,
        peerName: String,
        hostAddress: String,
        uri: Uri,
        port: Int = DEFAULT_PORT
    ): Result<FileTransferEntity> = withContext(Dispatchers.IO) {
        val maxMb = settingsRepository.settingsFlow.value.maxFileTransferMb
        val maxBytes = maxMb.toLong() * BYTES_PER_MB
        val meta = queryUriMetadata(uri)
        if (meta.sizeBytes != null && meta.sizeBytes > maxBytes) {
            return@withContext Result.failure(
                IllegalArgumentException("File exceeds maximum transfer size of $maxMb MB")
            )
        }

        if (!outgoingDir.exists() && !outgoingDir.mkdirs()) {
            return@withContext Result.failure(IOException("Could not create outgoing transfer cache"))
        }

        val transferId = UUID.randomUUID().toString()
        val displayName = FileTransferSession.sanitizeFileName(meta.displayName, transferId)
        val localCopy = File(outgoingDir, "$transferId.data")
        val copyResult = copyUriToFile(uri, localCopy, maxBytes)
        copyResult.exceptionOrNull()?.let { err ->
            localCopy.delete()
            return@withContext Result.failure(err)
        }

        val fileSize = localCopy.length()
        val sha256Hex = try {
            FileHashUtil.sha256Hex(localCopy)
        } catch (t: Throwable) {
            localCopy.delete()
            return@withContext Result.failure(t)
        }

        val chunkSize = FileTransferSession.DEFAULT_CHUNK_SIZE_BYTES
        val totalChunks = FileTransferSession.computeTotalChunks(fileSize, chunkSize)
        val nowMs = System.currentTimeMillis()

        val entity = FileTransferEntity(
            transferId = transferId,
            peerDeviceId = peerDeviceId,
            peerDisplayName = peerName.ifBlank { peerDeviceId.take(10) },
            fileName = displayName,
            mimeType = meta.mimeType,
            fileSizeBytes = fileSize,
            sha256Hex = sha256Hex,
            direction = TransferDirection.OUTGOING.code,
            state = TransferState.TRANSFERRING.code,
            chunkSizeBytes = chunkSize,
            totalChunks = totalChunks,
            completedChunks = 0,
            localPath = localCopy.absolutePath,
            errorMessage = "",
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )
        db.fileTransferDao().upsert(entity)

        executeOutgoingTransfer(entity, localCopy, hostAddress, port, maxBytes)
    }

    suspend fun resumeOutgoing(
        transferId: String,
        hostAddress: String,
        port: Int = DEFAULT_PORT
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val entity = db.fileTransferDao().getById(transferId)
            ?: return@withContext Result.failure(IllegalArgumentException("Transfer not found: $transferId"))
        if (entity.direction != TransferDirection.OUTGOING.code) {
            return@withContext Result.failure(IllegalArgumentException("Only outgoing transfers can be resumed"))
        }
        val localFile = File(entity.localPath)
        if (!localFile.exists() || !localFile.isFile) {
            return@withContext Result.failure(IOException("Cached outgoing file no longer exists"))
        }
        val maxBytes = settingsRepository.settingsFlow.value.maxFileTransferMb.toLong() * BYTES_PER_MB
        db.fileTransferDao().updateProgress(
            transferId = transferId,
            state = TransferState.TRANSFERRING.code,
            completedChunks = entity.completedChunks,
            errorMessage = "",
            updatedAtMs = System.currentTimeMillis()
        )
        executeOutgoingTransfer(entity, localFile, hostAddress, port, maxBytes).map { }
    }

    private suspend fun executeOutgoingTransfer(
        entity: FileTransferEntity,
        localFile: File,
        hostAddress: String,
        port: Int,
        maxBytes: Long
    ): Result<FileTransferEntity> {
        val senderDeviceId = db.profileDao().getProfile()?.deviceId.orEmpty()
        val offer = FileOffer(
            transferId = entity.transferId,
            senderDeviceId = senderDeviceId,
            fileName = entity.fileName,
            mimeType = entity.mimeType,
            fileSizeBytes = entity.fileSizeBytes,
            sha256Hex = entity.sha256Hex,
            chunkSizeBytes = entity.chunkSizeBytes,
            totalChunks = entity.totalChunks
        )

        var lastCompleted = entity.completedChunks
        var lastReportChunk = entity.completedChunks
        var lastReportMs = 0L

        val result = try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.soTimeout = SOCKET_IO_TIMEOUT_MS
                socket.connect(InetSocketAddress(hostAddress, port), CONNECT_TIMEOUT_MS)
                session.sendFile(
                    file = localFile,
                    offer = offer,
                    input = socket.getInputStream(),
                    output = socket.getOutputStream(),
                    maxSizeBytes = maxBytes,
                    onProgress = { done, total ->
                        lastCompleted = done
                        val nowMs = System.currentTimeMillis()
                        if (shouldReportProgress(done, total, lastReportChunk, lastReportMs, nowMs)) {
                            lastReportChunk = done
                            lastReportMs = nowMs
                            runBlocking {
                                db.fileTransferDao().updateProgress(
                                    transferId = entity.transferId,
                                    state = TransferState.TRANSFERRING.code,
                                    completedChunks = done,
                                    errorMessage = "",
                                    updatedAtMs = nowMs
                                )
                            }
                        }
                    }
                )
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }

        val nowMs = System.currentTimeMillis()
        return result.fold(
            onSuccess = {
                db.fileTransferDao().updateCompletion(
                    transferId = entity.transferId,
                    state = TransferState.COMPLETED.code,
                    completedChunks = entity.totalChunks,
                    localPath = localFile.absolutePath,
                    errorMessage = "",
                    updatedAtMs = nowMs
                )
                Result.success(
                    entity.copy(
                        state = TransferState.COMPLETED.code,
                        completedChunks = entity.totalChunks,
                        errorMessage = "",
                        updatedAtMs = nowMs
                    )
                )
            },
            onFailure = { error ->
                val message = error.message.orEmpty()
                val nextState = when {
                    message.startsWith("Transfer declined:") -> TransferState.REJECTED
                    error is IllegalArgumentException -> TransferState.FAILED
                    else -> TransferState.PAUSED
                }
                db.fileTransferDao().updateProgress(
                    transferId = entity.transferId,
                    state = nextState.code,
                    completedChunks = lastCompleted,
                    errorMessage = message,
                    updatedAtMs = nowMs
                )
                Result.failure(error)
            }
        )
    }

    private suspend fun handleIncomingSocket(socket: Socket) {
        val maxBytes = settingsRepository.settingsFlow.value.maxFileTransferMb.toLong() * BYTES_PER_MB
        var activeTransferId: String? = null
        var activeTotalChunks = 0
        var lastCompleted = 0
        var lastReportChunk = 0
        var lastReportMs = 0L
        var rejected = false

        try {
            socket.tcpNoDelay = true
            socket.soTimeout = SOCKET_IO_TIMEOUT_MS
            val result = session.receiveFile(
                transfersDir = receivedDir,
                input = socket.getInputStream(),
                output = socket.getOutputStream(),
                maxSizeBytes = maxBytes,
                onOfferApproval = { offer ->
                    val future = CompletableFuture<Boolean>()
                    if (pendingApprovals.putIfAbsent(offer.transferId, future) != null) {
                        rejected = true
                        return@receiveFile false
                    }
                    try {
                        val nowMs = System.currentTimeMillis()
                        val collisionOrExisting = runBlocking {
                            val existing = db.fileTransferDao().getById(offer.transferId)
                            if (existing != null && existing.direction == TransferDirection.OUTGOING.code) {
                                return@runBlocking true to existing
                            }
                            val peerName = db.contactDao().getContact(offer.senderDeviceId)
                                ?.displayName
                                ?.takeIf { it.isNotBlank() }
                                ?: offer.senderDeviceId.take(10).ifBlank { "Nearby Peer" }
                            db.fileTransferDao().upsert(
                                FileTransferEntity(
                                    transferId = offer.transferId,
                                    peerDeviceId = offer.senderDeviceId,
                                    peerDisplayName = peerName,
                                    fileName = offer.fileName,
                                    mimeType = offer.mimeType.ifBlank { DEFAULT_MIME_TYPE },
                                    fileSizeBytes = offer.fileSizeBytes,
                                    sha256Hex = offer.sha256Hex,
                                    direction = TransferDirection.INCOMING.code,
                                    state = TransferState.PENDING_APPROVAL.code,
                                    chunkSizeBytes = offer.chunkSizeBytes,
                                    totalChunks = offer.totalChunks,
                                    completedChunks = existing?.completedChunks ?: 0,
                                    localPath = "",
                                    errorMessage = "",
                                    createdAtMs = existing?.createdAtMs ?: nowMs,
                                    updatedAtMs = nowMs
                                )
                            )
                            false to existing
                        }
                        if (collisionOrExisting.first) {
                            rejected = true
                            return@receiveFile false
                        }
                        activeTransferId = offer.transferId
                        activeTotalChunks = offer.totalChunks
                        lastCompleted = collisionOrExisting.second?.completedChunks ?: 0

                        var timedOut = false
                        val approved = try {
                            future.get(APPROVAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        } catch (_: TimeoutException) {
                            timedOut = true
                            false
                        }
                        rejected = !approved
                        runBlocking {
                            db.fileTransferDao().updateProgress(
                                transferId = offer.transferId,
                                state = if (approved) {
                                    TransferState.TRANSFERRING.code
                                } else {
                                    TransferState.REJECTED.code
                                },
                                completedChunks = lastCompleted,
                                errorMessage = when {
                                    approved -> ""
                                    timedOut -> "Approval timed out"
                                    else -> "Declined by recipient"
                                },
                                updatedAtMs = System.currentTimeMillis()
                            )
                        }
                        approved
                    } finally {
                        pendingApprovals.remove(offer.transferId, future)
                    }
                },
                onProgress = { done, total ->
                    lastCompleted = done
                    val id = activeTransferId ?: return@receiveFile
                    val nowMs = System.currentTimeMillis()
                    if (shouldReportProgress(done, total, lastReportChunk, lastReportMs, nowMs)) {
                        lastReportChunk = done
                        lastReportMs = nowMs
                        runBlocking {
                            db.fileTransferDao().updateProgress(
                                transferId = id,
                                state = TransferState.TRANSFERRING.code,
                                completedChunks = done,
                                errorMessage = "",
                                updatedAtMs = nowMs
                            )
                        }
                    }
                }
            )

            val transferId = activeTransferId ?: return
            val nowMs = System.currentTimeMillis()
            result.fold(
                onSuccess = { finalFile ->
                    db.fileTransferDao().updateCompletion(
                        transferId = transferId,
                        state = TransferState.COMPLETED.code,
                        completedChunks = activeTotalChunks,
                        localPath = finalFile.absolutePath,
                        errorMessage = "",
                        updatedAtMs = nowMs
                    )
                },
                onFailure = { error ->
                    if (rejected) return@fold
                    val message = error.message.orEmpty()
                    val partFile = File(receivedDir, "$transferId.part")
                    val isShaFailure = message.startsWith("SHA-256 verification failed")
                    val nextState = if (!isShaFailure && partFile.exists() && partFile.length() > 0L) {
                        TransferState.PAUSED
                    } else {
                        TransferState.FAILED
                    }
                    db.fileTransferDao().updateProgress(
                        transferId = transferId,
                        state = nextState.code,
                        completedChunks = lastCompleted,
                        errorMessage = message,
                        updatedAtMs = nowMs
                    )
                }
            )
        } catch (_: Throwable) {
            val transferId = activeTransferId ?: return
            if (!rejected) {
                db.fileTransferDao().updateProgress(
                    transferId = transferId,
                    state = TransferState.PAUSED.code,
                    completedChunks = lastCompleted,
                    errorMessage = "Connection interrupted",
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    private fun copyUriToFile(uri: Uri, target: File, maxBytes: Long): Result<Long> = runCatching {
        val resolver = appContext.contentResolver
        val inputStream = resolver.openInputStream(uri)
            ?: throw IOException("Unable to open selected file")
        inputStream.use { input ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var totalBytes = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    totalBytes += read
                    if (totalBytes > maxBytes) {
                        throw IllegalArgumentException(
                            "File exceeds maximum transfer size of ${maxBytes / BYTES_PER_MB} MB"
                        )
                    }
                    output.write(buffer, 0, read)
                }
                output.flush()
                totalBytes
            }
        }
    }

    private fun queryUriMetadata(uri: Uri): UriMetadata {
        val resolver = appContext.contentResolver
        val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: DEFAULT_MIME_TYPE
        var displayName: String? = null
        var sizeBytes: Long? = null
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                        displayName = cursor.getString(nameIndex)
                    }
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        sizeBytes = cursor.getLong(sizeIndex)
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to default metadata when content provider omits columns.
        }
        return UriMetadata(
            displayName = displayName?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "shared_file",
            mimeType = mimeType,
            sizeBytes = sizeBytes?.takeIf { it >= 0L }
        )
    }

    private fun shouldReportProgress(
        done: Int,
        total: Int,
        lastReportChunk: Int,
        lastReportMs: Long,
        nowMs: Long
    ): Boolean {
        return done == total ||
            done == 1 ||
            done - lastReportChunk >= PROGRESS_REPORT_CHUNK_STEP ||
            nowMs - lastReportMs >= PROGRESS_REPORT_INTERVAL_MS
    }

    private data class UriMetadata(
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Long?
    )

    companion object {
        const val DEFAULT_PORT = 8988
        private const val OUTGOING_DIR_NAME = "outgoing_transfers"
        private const val RECEIVED_DIR_NAME = "received_transfers"
        private const val DEFAULT_MIME_TYPE = "application/octet-stream"
        private const val BYTES_PER_MB = 1024L * 1024L
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val SOCKET_IO_TIMEOUT_MS = 60_000
        private const val APPROVAL_TIMEOUT_MS = 120_000L
        private const val PROGRESS_REPORT_CHUNK_STEP = 8
        private const val PROGRESS_REPORT_INTERVAL_MS = 200L
    }
}
