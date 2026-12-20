package com.firefly.mesh.nativebridge

interface FireflyCoreBridge {
    fun generateIdentity(): NativeIdentity
    fun deriveDeviceId(signPublicKey: ByteArray, boxPublicKey: ByteArray): String
    fun computeSafetyNumber(
        aSignPk: ByteArray,
        aBoxPk: ByteArray,
        bSignPk: ByteArray,
        bBoxPk: ByteArray
    ): String
    fun generateUuidV4(): String
}

interface NativeStorageBridge {
    fun upsertContact(
        deviceId: String,
        signPk: ByteArray,
        boxPk: ByteArray,
        displayName: String,
        verified: Boolean,
        blocked: Boolean
    ): Boolean
    fun removeContact(deviceId: String): Boolean
    fun getContact(deviceId: String): ContactRecordDto?
    fun listContacts(): Array<ContactRecordDto>

    fun upsertOutgoing(record: OutgoingRecordDto): Boolean
    fun removeOutgoing(messageId: String): Boolean
    fun getOutgoing(messageId: String): OutgoingRecordDto?
    fun listOutgoing(): Array<OutgoingRecordDto>

    fun upsertRelay(record: RelayRecordDto): Boolean
    fun removeRelay(messageId: String): Boolean
    fun getRelay(messageId: String): RelayRecordDto?
    fun listRelay(): Array<RelayRecordDto>
    fun totalRelayBytes(): Long

    fun hasSeenMessage(messageId: String): Boolean
    fun markMessageSeen(messageId: String, expiresAtMs: Long, seenAtMs: Long): Boolean
    fun seenMessageCount(): Long
    fun purgeExpiredSeen(nowMs: Long): Long
    fun evictOldestSeen(): Boolean

    fun saveReceivedMessage(record: DeliveredMessageDto): Boolean
    fun getReceivedMessage(messageId: String): DeliveredMessageDto?
    fun listReceivedMessages(): Array<DeliveredMessageDto>

    fun saveReceipt(record: ReceiptRecordDto): Boolean
    fun listReceipts(): Array<ReceiptRecordDto>

    fun upsertPeer(record: PeerRecordDto): Boolean
    fun getPeer(deviceId: String): PeerRecordDto?
    fun listPeers(): Array<PeerRecordDto>

    fun appendNetworkEvent(
        timestampMs: Long,
        category: String,
        detail: String,
        peerId: String,
        messageId: String
    ): Boolean
    fun listNetworkEvents(): Array<NetworkEventDto>

    fun clearAll()
}

interface NativeTransportBridge {
    fun sendPacket(peerId: String, packet: ByteArray): Boolean
    fun connectedPeers(): Array<PeerRecordDto>
}

interface NativeEventBridge {
    fun onMessageReceived(message: DeliveredMessageDto)
    fun onMessageStateChanged(messageId: String, state: Int)
    fun onPeerUpdated(peer: PeerRecordDto)
    fun onNetworkEvent(event: NetworkEventDto)
}
