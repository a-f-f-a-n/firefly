package com.firefly.mesh.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey val deviceId: String,
    val username: String,
    val signPublicKey: ByteArray,
    val signSecretCiphertext: ByteArray,
    val signSecretIv: ByteArray,
    val boxPublicKey: ByteArray,
    val boxSecretCiphertext: ByteArray,
    val boxSecretIv: ByteArray,
    val relayEnabled: Boolean,
    val discoverable: Boolean,
    val createdAtMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProfileEntity) return false
        return deviceId == other.deviceId &&
            username == other.username &&
            signPublicKey.contentEquals(other.signPublicKey) &&
            signSecretCiphertext.contentEquals(other.signSecretCiphertext) &&
            signSecretIv.contentEquals(other.signSecretIv) &&
            boxPublicKey.contentEquals(other.boxPublicKey) &&
            boxSecretCiphertext.contentEquals(other.boxSecretCiphertext) &&
            boxSecretIv.contentEquals(other.boxSecretIv) &&
            relayEnabled == other.relayEnabled &&
            discoverable == other.discoverable &&
            createdAtMs == other.createdAtMs
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + username.hashCode()
        result = 31 * result + signPublicKey.contentHashCode()
        result = 31 * result + signSecretCiphertext.contentHashCode()
        result = 31 * result + signSecretIv.contentHashCode()
        result = 31 * result + boxPublicKey.contentHashCode()
        result = 31 * result + boxSecretCiphertext.contentHashCode()
        result = 31 * result + boxSecretIv.contentHashCode()
        result = 31 * result + relayEnabled.hashCode()
        result = 31 * result + discoverable.hashCode()
        result = 31 * result + createdAtMs.hashCode()
        return result
    }
}

@Entity(tableName = "contacts")
data class ContactEntity(
    @PrimaryKey val deviceId: String,
    val displayName: String,
    val signPublicKey: ByteArray,
    val boxPublicKey: ByteArray,
    val safetyNumber: String,
    val verified: Boolean,
    val blocked: Boolean,
    val addedAtMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContactEntity) return false
        return deviceId == other.deviceId &&
            displayName == other.displayName &&
            signPublicKey.contentEquals(other.signPublicKey) &&
            boxPublicKey.contentEquals(other.boxPublicKey) &&
            safetyNumber == other.safetyNumber &&
            verified == other.verified &&
            blocked == other.blocked &&
            addedAtMs == other.addedAtMs
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + signPublicKey.contentHashCode()
        result = 31 * result + boxPublicKey.contentHashCode()
        result = 31 * result + safetyNumber.hashCode()
        result = 31 * result + verified.hashCode()
        result = 31 * result + blocked.hashCode()
        result = 31 * result + addedAtMs.hashCode()
        return result
    }
}

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val conversationId: String,
    val peerDeviceId: String,
    val displayName: String,
    val lastMessagePreview: String,
    val lastMessageAtMs: Long,
    val unreadCount: Int
)

@Entity(
    tableName = "messages",
    indices = [Index(value = ["conversationId"])]
)
data class MessageEntity(
    @PrimaryKey val messageId: String,
    val conversationId: String,
    val senderId: String,
    val recipientId: String,
    val body: String,
    val isOutgoing: Boolean,
    val state: Int,
    val hopCount: Int,
    val createdAtMs: Long,
    val receivedAtMs: Long,
    val expiresAtMs: Long,
    val sequenceNumber: Long
)

@Entity(
    tableName = "outgoing_queue",
    indices = [Index(value = ["state", "expiresAtMs"])]
)
data class OutgoingQueueEntity(
    @PrimaryKey val messageId: String,
    val recipientId: String,
    val serializedPacket: ByteArray,
    val state: Int,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val maxHops: Int,
    val isReceipt: Boolean,
    val ackedMessageId: String,
    val sequenceNumber: Long,
    val forwardedPeersCsv: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OutgoingQueueEntity) return false
        return messageId == other.messageId &&
            recipientId == other.recipientId &&
            serializedPacket.contentEquals(other.serializedPacket) &&
            state == other.state &&
            createdAtMs == other.createdAtMs &&
            expiresAtMs == other.expiresAtMs &&
            maxHops == other.maxHops &&
            isReceipt == other.isReceipt &&
            ackedMessageId == other.ackedMessageId &&
            sequenceNumber == other.sequenceNumber &&
            forwardedPeersCsv == other.forwardedPeersCsv
    }

    override fun hashCode(): Int {
        var result = messageId.hashCode()
        result = 31 * result + recipientId.hashCode()
        result = 31 * result + serializedPacket.contentHashCode()
        result = 31 * result + state
        result = 31 * result + createdAtMs.hashCode()
        result = 31 * result + expiresAtMs.hashCode()
        result = 31 * result + maxHops
        result = 31 * result + isReceipt.hashCode()
        result = 31 * result + ackedMessageId.hashCode()
        result = 31 * result + sequenceNumber.hashCode()
        result = 31 * result + forwardedPeersCsv.hashCode()
        return result
    }
}

@Entity(
    tableName = "relay_queue",
    indices = [Index(value = ["expiresAtMs"])]
)
data class RelayQueueEntity(
    @PrimaryKey val messageId: String,
    val senderId: String,
    val recipientId: String,
    val previousHopId: String,
    val serializedPacket: ByteArray,
    val sizeBytes: Long,
    val receivedAtMs: Long,
    val expiresAtMs: Long,
    val hopCount: Int,
    val maxHops: Int,
    val forwardedPeersCsv: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RelayQueueEntity) return false
        return messageId == other.messageId &&
            senderId == other.senderId &&
            recipientId == other.recipientId &&
            previousHopId == other.previousHopId &&
            serializedPacket.contentEquals(other.serializedPacket) &&
            sizeBytes == other.sizeBytes &&
            receivedAtMs == other.receivedAtMs &&
            expiresAtMs == other.expiresAtMs &&
            hopCount == other.hopCount &&
            maxHops == other.maxHops &&
            forwardedPeersCsv == other.forwardedPeersCsv
    }

    override fun hashCode(): Int {
        var result = messageId.hashCode()
        result = 31 * result + senderId.hashCode()
        result = 31 * result + recipientId.hashCode()
        result = 31 * result + previousHopId.hashCode()
        result = 31 * result + serializedPacket.contentHashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + receivedAtMs.hashCode()
        result = 31 * result + expiresAtMs.hashCode()
        result = 31 * result + hopCount
        result = 31 * result + maxHops
        result = 31 * result + forwardedPeersCsv.hashCode()
        return result
    }
}

@Entity(
    tableName = "seen_messages",
    indices = [
        Index(value = ["expiresAtMs"]),
        Index(value = ["seenAtMs"])
    ]
)
data class SeenMessageEntity(
    @PrimaryKey val messageId: String,
    val expiresAtMs: Long,
    val seenAtMs: Long
)

@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey val deviceId: String,
    val displayName: String,
    val rssiDbm: Int,
    val connected: Boolean,
    val relayEnabled: Boolean,
    val lastSeenMs: Long
)

@Entity(
    tableName = "delivery_receipts",
    indices = [Index(value = ["ackedMessageId"])]
)
data class DeliveryReceiptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ackedMessageId: String,
    val fromDeviceId: String,
    val receivedAtMs: Long,
    val observedHopCount: Int,
    val isRead: Boolean
)

@Entity(tableName = "network_events")
data class NetworkEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val category: String,
    val detail: String,
    val peerId: String,
    val messageId: String
)

@Entity(tableName = "groups")
data class GroupEntity(
    @PrimaryKey val groupId: String,
    val name: String,
    val creatorDeviceId: String,
    val epoch: Int,
    val wrappedKeyCiphertext: ByteArray,
    val wrappedKeyIv: ByteArray,
    val lastMessagePreview: String,
    val lastMessageAtMs: Long,
    val createdAtMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GroupEntity) return false
        return groupId == other.groupId &&
            name == other.name &&
            creatorDeviceId == other.creatorDeviceId &&
            epoch == other.epoch &&
            wrappedKeyCiphertext.contentEquals(other.wrappedKeyCiphertext) &&
            wrappedKeyIv.contentEquals(other.wrappedKeyIv) &&
            lastMessagePreview == other.lastMessagePreview &&
            lastMessageAtMs == other.lastMessageAtMs &&
            createdAtMs == other.createdAtMs
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + creatorDeviceId.hashCode()
        result = 31 * result + epoch
        result = 31 * result + wrappedKeyCiphertext.contentHashCode()
        result = 31 * result + wrappedKeyIv.contentHashCode()
        result = 31 * result + lastMessagePreview.hashCode()
        result = 31 * result + lastMessageAtMs.hashCode()
        result = 31 * result + createdAtMs.hashCode()
        return result
    }
}

@Entity(
    tableName = "group_members",
    primaryKeys = ["groupId", "deviceId"]
)
data class GroupMemberEntity(
    val groupId: String,
    val deviceId: String,
    val displayName: String,
    val joinedAtMs: Long,
    val lastSeenSeq: Long
)

@Entity(
    tableName = "group_messages",
    indices = [Index(value = ["groupId", "lamportClock", "createdAtMs"])]
)
data class GroupMessageEntity(
    @PrimaryKey val messageId: String,
    val groupId: String,
    val senderId: String,
    val senderName: String,
    val epoch: Int,
    val senderSeq: Long,
    val lamportClock: Long,
    val body: String,
    val eventType: Int,
    val createdAtMs: Long,
    val receivedAtMs: Long
)

@Entity(
    tableName = "file_transfers",
    indices = [Index(value = ["state", "updatedAtMs"])]
)
data class FileTransferEntity(
    @PrimaryKey val transferId: String,
    val peerDeviceId: String,
    val peerDisplayName: String,
    val fileName: String,
    val mimeType: String,
    val fileSizeBytes: Long,
    val sha256Hex: String,
    val direction: Int,
    val state: Int,
    val chunkSizeBytes: Int,
    val totalChunks: Int,
    val completedChunks: Int,
    val localPath: String,
    val errorMessage: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)
