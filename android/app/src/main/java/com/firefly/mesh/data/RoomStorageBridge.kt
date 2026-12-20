package com.firefly.mesh.data

import com.firefly.mesh.data.db.ContactEntity
import com.firefly.mesh.data.db.DeliveryReceiptEntity
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.data.db.MessageEntity
import com.firefly.mesh.data.db.NetworkEventEntity
import com.firefly.mesh.data.db.OutgoingQueueEntity
import com.firefly.mesh.data.db.PeerEntity
import com.firefly.mesh.data.db.RelayQueueEntity
import com.firefly.mesh.data.db.SeenMessageEntity
import com.firefly.mesh.nativebridge.ContactRecordDto
import com.firefly.mesh.nativebridge.DeliveredMessageDto
import com.firefly.mesh.nativebridge.NativeStorageBridge
import com.firefly.mesh.nativebridge.NetworkEventDto
import com.firefly.mesh.nativebridge.OutgoingRecordDto
import com.firefly.mesh.nativebridge.PeerRecordDto
import com.firefly.mesh.nativebridge.ReceiptRecordDto
import com.firefly.mesh.nativebridge.RelayRecordDto

class RoomStorageBridge(private val db: FireflyDatabase) : NativeStorageBridge {
    override fun upsertContact(
        deviceId: String,
        signPk: ByteArray,
        boxPk: ByteArray,
        displayName: String,
        verified: Boolean,
        blocked: Boolean
    ): Boolean {
        return db.runInTransaction<Boolean> {
            val existing = db.contactDao().getContactSync(deviceId)
            db.contactDao().upsertSync(
                ContactEntity(
                    deviceId = deviceId,
                    displayName = displayName,
                    signPublicKey = signPk.copyOf(),
                    boxPublicKey = boxPk.copyOf(),
                    safetyNumber = existing?.safetyNumber ?: "",
                    verified = verified,
                    blocked = blocked,
                    addedAtMs = existing?.addedAtMs ?: System.currentTimeMillis()
                )
            )
            true
        }
    }

    override fun removeContact(deviceId: String): Boolean {
        return db.contactDao().deleteByIdSync(deviceId) > 0
    }

    override fun getContact(deviceId: String): ContactRecordDto? {
        return db.contactDao().getContactSync(deviceId)?.toDto()
    }

    override fun listContacts(): Array<ContactRecordDto> {
        return db.contactDao().listContactsSync().map { it.toDto() }.toTypedArray()
    }

    override fun upsertOutgoing(record: OutgoingRecordDto): Boolean {
        db.outgoingQueueDao().upsertSync(
            OutgoingQueueEntity(
                messageId = record.messageId,
                recipientId = record.recipientId,
                serializedPacket = record.serializedPacket.copyOf(),
                state = record.state,
                createdAtMs = record.createdAtMs,
                expiresAtMs = record.expiresAtMs,
                maxHops = record.maxHops,
                isReceipt = record.isReceipt,
                ackedMessageId = record.ackedMessageId,
                sequenceNumber = record.sequenceNumber,
                forwardedPeersCsv = encodeForwardedPeers(record.forwardedPeers)
            )
        )
        return true
    }

    override fun removeOutgoing(messageId: String): Boolean {
        return db.outgoingQueueDao().deleteByIdSync(messageId) > 0
    }

    override fun getOutgoing(messageId: String): OutgoingRecordDto? {
        return db.outgoingQueueDao().getByIdSync(messageId)?.toDto()
    }

    override fun listOutgoing(): Array<OutgoingRecordDto> {
        return db.outgoingQueueDao().listAllSync().map { it.toDto() }.toTypedArray()
    }

    override fun upsertRelay(record: RelayRecordDto): Boolean {
        db.relayQueueDao().upsertSync(
            RelayQueueEntity(
                messageId = record.messageId,
                senderId = record.senderId,
                recipientId = record.recipientId,
                previousHopId = record.previousHopId,
                serializedPacket = record.serializedPacket.copyOf(),
                sizeBytes = record.sizeBytes,
                receivedAtMs = record.receivedAtMs,
                expiresAtMs = record.expiresAtMs,
                hopCount = record.hopCount,
                maxHops = record.maxHops,
                forwardedPeersCsv = encodeForwardedPeers(record.forwardedPeers)
            )
        )
        return true
    }

    override fun removeRelay(messageId: String): Boolean {
        return db.relayQueueDao().deleteByIdSync(messageId) > 0
    }

    override fun getRelay(messageId: String): RelayRecordDto? {
        return db.relayQueueDao().getByIdSync(messageId)?.toDto()
    }

    override fun listRelay(): Array<RelayRecordDto> {
        return db.relayQueueDao().listAllSync().map { it.toDto() }.toTypedArray()
    }

    override fun totalRelayBytes(): Long {
        return db.relayQueueDao().totalRelayBytes()
    }

    override fun hasSeenMessage(messageId: String): Boolean {
        return db.seenMessageDao().existsSync(messageId)
    }

    override fun markMessageSeen(messageId: String, expiresAtMs: Long, seenAtMs: Long): Boolean {
        db.seenMessageDao().upsertSync(
            SeenMessageEntity(
                messageId = messageId,
                expiresAtMs = expiresAtMs,
                seenAtMs = seenAtMs
            )
        )
        return true
    }

    override fun seenMessageCount(): Long {
        return db.seenMessageDao().count()
    }

    override fun purgeExpiredSeen(nowMs: Long): Long {
        return db.seenMessageDao().deleteExpired(nowMs).toLong()
    }

    override fun evictOldestSeen(): Boolean {
        return db.runInTransaction<Boolean> {
            val oldest = db.seenMessageDao().oldest() ?: return@runInTransaction false
            db.seenMessageDao().deleteByIdSync(oldest.messageId) > 0
        }
    }

    override fun saveReceivedMessage(record: DeliveredMessageDto): Boolean {
        db.messageDao().upsertSync(
            MessageEntity(
                messageId = record.messageId,
                conversationId = record.senderId,
                senderId = record.senderId,
                recipientId = record.recipientId,
                body = record.textBody,
                isOutgoing = false,
                state = STATE_DELIVERED,
                hopCount = record.hopCount,
                createdAtMs = record.createdAtMs,
                receivedAtMs = record.receivedAtMs,
                expiresAtMs = 0L,
                sequenceNumber = record.sequenceNumber
            )
        )
        return true
    }

    override fun getReceivedMessage(messageId: String): DeliveredMessageDto? {
        return db.messageDao().getReceivedMessageSync(messageId)?.toDeliveredDto()
    }

    override fun listReceivedMessages(): Array<DeliveredMessageDto> {
        return db.messageDao().listReceivedMessagesSync().map { it.toDeliveredDto() }.toTypedArray()
    }

    override fun saveReceipt(record: ReceiptRecordDto): Boolean {
        db.deliveryReceiptDao().insertSync(
            DeliveryReceiptEntity(
                ackedMessageId = record.ackedMessageId,
                fromDeviceId = record.fromDeviceId,
                receivedAtMs = record.receivedAtMs,
                observedHopCount = record.observedHopCount,
                isRead = record.isRead
            )
        )
        return true
    }

    override fun listReceipts(): Array<ReceiptRecordDto> {
        return db.deliveryReceiptDao().listAllSync().map { it.toDto() }.toTypedArray()
    }

    override fun upsertPeer(record: PeerRecordDto): Boolean {
        db.peerDao().upsertSync(
            PeerEntity(
                deviceId = record.deviceId,
                displayName = record.displayName,
                rssiDbm = record.rssiDbm,
                connected = record.connected,
                relayEnabled = record.relayEnabled,
                lastSeenMs = record.lastSeenMs
            )
        )
        return true
    }

    override fun getPeer(deviceId: String): PeerRecordDto? {
        return db.peerDao().getPeerSync(deviceId)?.toDto()
    }

    override fun listPeers(): Array<PeerRecordDto> {
        return db.peerDao().listPeersSync().map { it.toDto() }.toTypedArray()
    }

    override fun appendNetworkEvent(
        timestampMs: Long,
        category: String,
        detail: String,
        peerId: String,
        messageId: String
    ): Boolean {
        db.networkEventDao().insertSync(
            NetworkEventEntity(
                timestampMs = timestampMs,
                category = category,
                detail = detail,
                peerId = peerId,
                messageId = messageId
            )
        )
        return true
    }

    override fun listNetworkEvents(): Array<NetworkEventDto> {
        return db.networkEventDao().listAllSync().map { it.toDto() }.toTypedArray()
    }

    override fun clearAll() {
        db.clearAllTables()
    }

    private fun ContactEntity.toDto(): ContactRecordDto = ContactRecordDto(
        deviceId = deviceId,
        signPublicKey = signPublicKey,
        boxPublicKey = boxPublicKey,
        displayName = displayName,
        verified = verified,
        blocked = blocked
    )

    private fun OutgoingQueueEntity.toDto(): OutgoingRecordDto = OutgoingRecordDto(
        messageId = messageId,
        recipientId = recipientId,
        serializedPacket = serializedPacket,
        state = state,
        createdAtMs = createdAtMs,
        expiresAtMs = expiresAtMs,
        maxHops = maxHops,
        isReceipt = isReceipt,
        ackedMessageId = ackedMessageId,
        sequenceNumber = sequenceNumber,
        forwardedPeers = decodeForwardedPeers(forwardedPeersCsv)
    )

    private fun RelayQueueEntity.toDto(): RelayRecordDto = RelayRecordDto(
        messageId = messageId,
        senderId = senderId,
        recipientId = recipientId,
        previousHopId = previousHopId,
        serializedPacket = serializedPacket,
        sizeBytes = sizeBytes,
        receivedAtMs = receivedAtMs,
        expiresAtMs = expiresAtMs,
        hopCount = hopCount,
        maxHops = maxHops,
        forwardedPeers = decodeForwardedPeers(forwardedPeersCsv)
    )

    private fun MessageEntity.toDeliveredDto(): DeliveredMessageDto = DeliveredMessageDto(
        messageId = messageId,
        senderId = senderId,
        recipientId = recipientId,
        textBody = body,
        createdAtMs = createdAtMs,
        receivedAtMs = receivedAtMs,
        hopCount = hopCount,
        sequenceNumber = sequenceNumber
    )

    private fun DeliveryReceiptEntity.toDto(): ReceiptRecordDto = ReceiptRecordDto(
        ackedMessageId = ackedMessageId,
        fromDeviceId = fromDeviceId,
        receivedAtMs = receivedAtMs,
        observedHopCount = observedHopCount,
        isRead = isRead
    )

    private fun PeerEntity.toDto(): PeerRecordDto = PeerRecordDto(
        deviceId = deviceId,
        displayName = displayName,
        rssiDbm = rssiDbm,
        connected = connected,
        relayEnabled = relayEnabled,
        lastSeenMs = lastSeenMs
    )

    private fun NetworkEventEntity.toDto(): NetworkEventDto = NetworkEventDto(
        timestampMs = timestampMs,
        category = category,
        detail = detail,
        peerId = peerId,
        messageId = messageId
    )

    private companion object {
        const val STATE_DELIVERED = 3

        fun encodeForwardedPeers(peers: Array<String>): String {
            return peers.asSequence()
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(",")
        }

        fun decodeForwardedPeers(csv: String): Array<String> {
            if (csv.isBlank()) return emptyArray()
            return csv.split(',')
                .filter { it.isNotBlank() }
                .toTypedArray()
        }
    }
}
