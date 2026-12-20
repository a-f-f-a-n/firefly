package com.firefly.mesh.transfer

enum class TransferDirection(val code: Int) {
    OUTGOING(0),
    INCOMING(1);

    companion object {
        fun fromCode(code: Int): TransferDirection {
            return entries.firstOrNull { it.code == code } ?: INCOMING
        }
    }
}

enum class TransferState(val code: Int, val label: String) {
    PENDING_APPROVAL(0, "Pending Approval"),
    TRANSFERRING(1, "Transferring"),
    PAUSED(2, "Interrupted"),
    COMPLETED(3, "Verified"),
    REJECTED(4, "Declined"),
    FAILED(5, "Failed");

    companion object {
        fun fromCode(code: Int): TransferState {
            return entries.firstOrNull { it.code == code } ?: FAILED
        }
    }
}

data class FileOffer(
    val transferId: String,
    val senderDeviceId: String,
    val fileName: String,
    val mimeType: String,
    val fileSizeBytes: Long,
    val sha256Hex: String,
    val chunkSizeBytes: Int,
    val totalChunks: Int
)

data class ApprovalMessage(
    val transferId: String,
    val accepted: Boolean,
    val resumeFromChunk: Int,
    val reason: String
)

data class ChunkMessage(
    val transferId: String,
    val chunkIndex: Int,
    val data: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChunkMessage) return false
        return transferId == other.transferId &&
            chunkIndex == other.chunkIndex &&
            data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = transferId.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + data.contentHashCode()
        return result
    }
}

data class CompleteMessage(
    val transferId: String,
    val verifiedOk: Boolean,
    val sha256Hex: String
)

data class WifiDirectPeerUi(
    val deviceAddress: String,
    val deviceName: String,
    val status: Int,
    val isConnected: Boolean
)

data class WifiDirectConnectionUi(
    val isEnabled: Boolean = false,
    val isDiscovering: Boolean = false,
    val isConnected: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerAddress: String? = null,
    val lastError: String? = null
)
