package com.firefly.mesh.nativebridge

data class NativeIdentity(
    val deviceId: String,
    val signPublicKey: ByteArray,
    val signSecretKey: ByteArray,
    val boxPublicKey: ByteArray,
    val boxSecretKey: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NativeIdentity) return false
        return deviceId == other.deviceId &&
            signPublicKey.contentEquals(other.signPublicKey) &&
            signSecretKey.contentEquals(other.signSecretKey) &&
            boxPublicKey.contentEquals(other.boxPublicKey) &&
            boxSecretKey.contentEquals(other.boxSecretKey)
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + signPublicKey.contentHashCode()
        result = 31 * result + signSecretKey.contentHashCode()
        result = 31 * result + boxPublicKey.contentHashCode()
        result = 31 * result + boxSecretKey.contentHashCode()
        return result
    }
}

data class NativeSendResult(
    val errorCode: Int,
    val messageId: String?,
    val errorMessage: String?
)

data class NativeNodeStats(
    val messagesSent: Long = 0,
    val messagesDeliveredToSelf: Long = 0,
    val receiptsReceived: Long = 0,
    val messagesRelayed: Long = 0,
    val messagesExpired: Long = 0,
    val droppedDuplicate: Long = 0,
    val droppedExpired: Long = 0,
    val droppedMaxHops: Long = 0,
    val droppedMalformed: Long = 0,
    val droppedAuthFailed: Long = 0,
    val droppedRateLimited: Long = 0,
    val droppedBlocked: Long = 0,
    val droppedRelayDisabled: Long = 0,
    val evictedRelayMessages: Long = 0
)

data class ContactRecordDto(
    val deviceId: String,
    val signPublicKey: ByteArray,
    val boxPublicKey: ByteArray,
    val displayName: String,
    val verified: Boolean,
    val blocked: Boolean
)

data class OutgoingRecordDto(
    val messageId: String,
    val recipientId: String,
    val serializedPacket: ByteArray,
    val state: Int,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val maxHops: Int,
    val isReceipt: Boolean,
    val ackedMessageId: String,
    val sequenceNumber: Long,
    val forwardedPeers: Array<String>
)

data class RelayRecordDto(
    val messageId: String,
    val senderId: String,
    val recipientId: String,
    val previousHopId: String,
    val serializedPacket: ByteArray,
    val sizeBytes: Long,
    val receivedAtMs: Long,
    val expiresAtMs: Long,
    val hopCount: Int,
    val maxHops: Int,
    val forwardedPeers: Array<String>
)

data class DeliveredMessageDto(
    val messageId: String,
    val senderId: String,
    val recipientId: String,
    val textBody: String,
    val createdAtMs: Long,
    val receivedAtMs: Long,
    val hopCount: Int,
    val sequenceNumber: Long
)

data class ReceiptRecordDto(
    val ackedMessageId: String,
    val fromDeviceId: String,
    val receivedAtMs: Long,
    val observedHopCount: Int,
    val isRead: Boolean
)

data class PeerRecordDto(
    val deviceId: String,
    val displayName: String,
    val rssiDbm: Int,
    val connected: Boolean,
    val relayEnabled: Boolean,
    val lastSeenMs: Long
)

data class NetworkEventDto(
    val timestampMs: Long,
    val category: String,
    val detail: String,
    val peerId: String,
    val messageId: String
)

data class NodeConfigDto(
    val displayName: String = "Firefly Node",
    val defaultMaxHops: Int = 8,
    val defaultTtlMs: Long = 24L * 60 * 60 * 1000,
    val maxTextPayloadBytes: Int = 4096,
    val maxPacketBytes: Int = 16384,
    val maxRelayStorageBytes: Long = 50L * 1024 * 1024,
    val maxSeenMessages: Int = 100000,
    val relayEnabled: Boolean = false,
    val relayEvictionPolicy: Int = 0,
    val maxClockSkewMs: Long = 5L * 60 * 1000,
    val rateLimitPacketsPerSec: Double = 50.0,
    val rateLimitBurst: Double = 100.0,
    val sendReadReceipts: Boolean = false,
    val routingAlgorithm: Int = 0
)
