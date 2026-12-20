package com.firefly.mesh.data

import androidx.room.withTransaction
import com.firefly.mesh.data.db.ConversationEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.MessageEntity
import com.firefly.mesh.data.db.PeerEntity
import com.firefly.mesh.mesh.BleConstants
import com.firefly.mesh.mesh.MeshEngineController
import com.firefly.mesh.mesh.MessageDetailsUi
import kotlinx.coroutines.flow.Flow

class MessagingRepository(
    private val db: FireflyDatabase,
    private val meshController: MeshEngineController
) {
    val conversationsFlow: Flow<List<ConversationEntity>> =
        db.conversationDao().observeConversations()

    val peersFlow: Flow<List<PeerEntity>> =
        db.peerDao().observePeers()

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        db.messageDao().observeMessages(conversationId)

    suspend fun sendMessage(peerDeviceId: String, text: String): Result<MessageEntity> {
        if (text.trim().isEmpty()) {
            return Result.failure(IllegalArgumentException("Message text must not be blank"))
        }
        val payloadBytes = text.toByteArray(Charsets.UTF_8)
        if (payloadBytes.size > BleConstants.MAX_TEXT_BYTES) {
            return Result.failure(
                IllegalArgumentException(
                    "Message exceeds maximum length of ${BleConstants.MAX_TEXT_BYTES} UTF-8 bytes"
                )
            )
        }

        val messageId = meshController.sendTextMessage(peerDeviceId, text)
            .getOrElse { return Result.failure(it) }

        val localId = db.profileDao().getProfile()?.deviceId.orEmpty()
        val queued = db.outgoingQueueDao().getById(messageId)
        val contactName = db.contactDao().getContact(peerDeviceId)
            ?.displayName
            ?.takeIf { it.isNotBlank() }
        val nowMs = System.currentTimeMillis()

        val message = MessageEntity(
            messageId = messageId,
            conversationId = peerDeviceId,
            senderId = localId,
            recipientId = peerDeviceId,
            body = text,
            isOutgoing = true,
            state = queued?.state ?: STATE_QUEUED,
            hopCount = 0,
            createdAtMs = nowMs,
            receivedAtMs = 0L,
            expiresAtMs = queued?.expiresAtMs ?: (nowMs + DEFAULT_TTL_MS),
            sequenceNumber = queued?.sequenceNumber ?: 0L
        )

        db.withTransaction {
            val existingConversation = db.conversationDao().getConversation(peerDeviceId)
            val displayName = contactName ?: existingConversation?.displayName ?: peerDeviceId.take(10)
            db.messageDao().upsert(message)
            db.conversationDao().upsert(
                ConversationEntity(
                    conversationId = peerDeviceId,
                    peerDeviceId = peerDeviceId,
                    displayName = displayName,
                    lastMessagePreview = text,
                    lastMessageAtMs = nowMs,
                    unreadCount = existingConversation?.unreadCount ?: 0
                )
            )
        }

        return Result.success(message)
    }

    suspend fun markConversationRead(conversationId: String) {
        db.conversationDao().clearUnread(conversationId)
        val unreadMessages = db.messageDao().listUnreadIncoming(conversationId)
        for (msg in unreadMessages) {
            meshController.markMessageRead(msg.messageId)
            db.messageDao().updateState(msg.messageId, STATE_READ)
        }
    }

    suspend fun deleteMessage(messageId: String) {
        db.withTransaction {
            val msg = db.messageDao().getMessage(messageId) ?: return@withTransaction
            db.messageDao().deleteById(messageId)
            db.outgoingQueueDao().deleteById(messageId)

            val existingConversation = db.conversationDao().getConversation(msg.conversationId)
                ?: return@withTransaction
            val latest = db.messageDao().getLatestInConversation(msg.conversationId)
            val lastPreview = latest?.body.orEmpty()
            val lastTimestamp = if (latest == null) {
                0L
            } else if (latest.isOutgoing) {
                latest.createdAtMs
            } else {
                maxOf(latest.receivedAtMs, latest.createdAtMs)
            }
            db.conversationDao().upsert(
                existingConversation.copy(
                    lastMessagePreview = lastPreview,
                    lastMessageAtMs = lastTimestamp
                )
            )
        }
    }

    suspend fun deleteConversation(conversationId: String) {
        db.withTransaction {
            db.messageDao().deleteByConversation(conversationId)
            db.conversationDao().deleteById(conversationId)
        }
    }

    suspend fun getMessageDetails(messageId: String): MessageDetailsUi? {
        val message = db.messageDao().getMessage(messageId) ?: return null
        val queued = db.outgoingQueueDao().getById(messageId)
        val forwardedPeers = queued?.forwardedPeersCsv
            ?.takeIf { it.isNotBlank() }
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val receipts = db.deliveryReceiptDao().listByMessage(messageId)
        return MessageDetailsUi(
            message = message,
            forwardedPeers = forwardedPeers,
            maxHops = queued?.maxHops,
            receipts = receipts
        )
    }

    private companion object {
        const val STATE_QUEUED = 0
        const val STATE_READ = 4
        const val DEFAULT_TTL_MS = 86_400_000L
    }
}
