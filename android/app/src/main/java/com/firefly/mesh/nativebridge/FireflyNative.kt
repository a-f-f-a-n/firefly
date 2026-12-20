package com.firefly.mesh.nativebridge

object FireflyNative : FireflyCoreBridge {
    val isLoaded: Boolean

    init {
        isLoaded = try {
            System.loadLibrary("firefly_jni")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private fun requireLoaded() {
        if (!isLoaded) {
            throw UnsatisfiedLinkError("Native library 'firefly_jni' is not loaded")
        }
    }

    override fun generateIdentity(): NativeIdentity {
        requireLoaded()
        return nativeGenerateIdentity()
    }

    override fun deriveDeviceId(signPublicKey: ByteArray, boxPublicKey: ByteArray): String {
        requireLoaded()
        return nativeDeriveDeviceId(signPublicKey, boxPublicKey)
    }

    override fun computeSafetyNumber(
        aSignPk: ByteArray,
        aBoxPk: ByteArray,
        bSignPk: ByteArray,
        bBoxPk: ByteArray
    ): String {
        requireLoaded()
        return nativeComputeSafetyNumber(aSignPk, aBoxPk, bSignPk, bBoxPk)
    }

    override fun generateUuidV4(): String {
        requireLoaded()
        return nativeGenerateUuidV4()
    }

    fun initNode(
        identity: NativeIdentity,
        config: NodeConfigDto,
        storageBridge: NativeStorageBridge?,
        transportBridge: NativeTransportBridge,
        eventBridge: NativeEventBridge?
    ): Long {
        requireLoaded()
        return nativeInitNode(identity, config, storageBridge, transportBridge, eventBridge)
    }

    fun destroyNode(handle: Long) {
        requireLoaded()
        nativeDestroyNode(handle)
    }

    fun recoverFromStorage(handle: Long) {
        requireLoaded()
        nativeRecoverFromStorage(handle)
    }

    fun updateConfig(handle: Long, config: NodeConfigDto) {
        requireLoaded()
        nativeUpdateConfig(handle, config)
    }

    fun addContact(
        handle: Long,
        deviceId: String,
        signPk: ByteArray,
        boxPk: ByteArray,
        displayName: String,
        verified: Boolean,
        blocked: Boolean
    ): Int {
        requireLoaded()
        return nativeAddContact(handle, deviceId, signPk, boxPk, displayName, verified, blocked)
    }

    fun blockContact(handle: Long, deviceId: String, blocked: Boolean): Int {
        requireLoaded()
        return nativeBlockContact(handle, deviceId, blocked)
    }

    fun removeContact(handle: Long, deviceId: String): Int {
        requireLoaded()
        return nativeRemoveContact(handle, deviceId)
    }

    fun sendTextMessage(handle: Long, recipientId: String, text: String): NativeSendResult {
        requireLoaded()
        return nativeSendTextMessage(handle, recipientId, text)
    }

    fun markMessageRead(handle: Long, messageId: String): Int {
        requireLoaded()
        return nativeMarkMessageRead(handle, messageId)
    }

    fun createPeerBeacon(handle: Long, batteryPercent: Int = 255): ByteArray {
        requireLoaded()
        return nativeCreatePeerBeacon(handle, batteryPercent)
    }

    fun onPeerConnected(handle: Long, peer: PeerRecordDto) {
        requireLoaded()
        nativeOnPeerConnected(handle, peer)
    }

    fun onPeerDisconnected(handle: Long, peerId: String) {
        requireLoaded()
        nativeOnPeerDisconnected(handle, peerId)
    }

    fun onPacketReceived(handle: Long, fromPeerId: String, rawBytes: ByteArray) {
        requireLoaded()
        nativeOnPacketReceived(handle, fromPeerId, rawBytes)
    }

    fun tick(handle: Long) {
        requireLoaded()
        nativeTick(handle)
    }

    fun getStats(handle: Long): NativeNodeStats {
        requireLoaded()
        return nativeGetStats(handle)
    }

    fun fragmentPacket(packet: ByteArray, transferId: Int, maxFrameBytes: Int): Array<ByteArray>? {
        requireLoaded()
        return nativeFragmentPacket(packet, transferId, maxFrameBytes)
    }

    private external fun nativeGenerateIdentity(): NativeIdentity
    private external fun nativeDeriveDeviceId(signPublicKey: ByteArray, boxPublicKey: ByteArray): String
    private external fun nativeComputeSafetyNumber(
        aSignPk: ByteArray,
        aBoxPk: ByteArray,
        bSignPk: ByteArray,
        bBoxPk: ByteArray
    ): String
    private external fun nativeGenerateUuidV4(): String

    private external fun nativeInitNode(
        identity: NativeIdentity,
        config: NodeConfigDto,
        storageBridge: NativeStorageBridge?,
        transportBridge: NativeTransportBridge,
        eventBridge: NativeEventBridge?
    ): Long
    private external fun nativeDestroyNode(handle: Long)
    private external fun nativeRecoverFromStorage(handle: Long)
    private external fun nativeUpdateConfig(handle: Long, config: NodeConfigDto)
    private external fun nativeAddContact(
        handle: Long,
        deviceId: String,
        signPk: ByteArray,
        boxPk: ByteArray,
        displayName: String,
        verified: Boolean,
        blocked: Boolean
    ): Int
    private external fun nativeBlockContact(handle: Long, deviceId: String, blocked: Boolean): Int
    private external fun nativeRemoveContact(handle: Long, deviceId: String): Int
    private external fun nativeSendTextMessage(
        handle: Long,
        recipientId: String,
        text: String
    ): NativeSendResult
    private external fun nativeMarkMessageRead(handle: Long, messageId: String): Int
    private external fun nativeCreatePeerBeacon(handle: Long, batteryPercent: Int): ByteArray
    private external fun nativeOnPeerConnected(handle: Long, peer: PeerRecordDto)
    private external fun nativeOnPeerDisconnected(handle: Long, peerId: String)
    private external fun nativeOnPacketReceived(handle: Long, fromPeerId: String, rawBytes: ByteArray)
    private external fun nativeTick(handle: Long)
    private external fun nativeGetStats(handle: Long): NativeNodeStats
    private external fun nativeFragmentPacket(
        packet: ByteArray,
        transferId: Int,
        maxFrameBytes: Int
    ): Array<ByteArray>?
}
