package com.firefly.mesh.mesh

import com.firefly.mesh.nativebridge.FireflyNative
import com.firefly.mesh.nativebridge.NativeEventBridge
import com.firefly.mesh.nativebridge.NativeIdentity
import com.firefly.mesh.nativebridge.NativeNodeStats
import com.firefly.mesh.nativebridge.NativeSendResult
import com.firefly.mesh.nativebridge.NativeStorageBridge
import com.firefly.mesh.nativebridge.NativeTransportBridge
import com.firefly.mesh.nativebridge.NodeConfigDto
import com.firefly.mesh.nativebridge.PeerRecordDto

object NativeMeshNodeEngine : MeshNodeEngine {
    override fun initNode(
        identity: NativeIdentity,
        config: NodeConfigDto,
        storageBridge: NativeStorageBridge?,
        transportBridge: NativeTransportBridge,
        eventBridge: NativeEventBridge?
    ): Long = FireflyNative.initNode(
        identity = identity,
        config = config,
        storageBridge = storageBridge,
        transportBridge = transportBridge,
        eventBridge = eventBridge
    )

    override fun destroyNode(handle: Long) {
        FireflyNative.destroyNode(handle)
    }

    override fun recoverFromStorage(handle: Long) {
        FireflyNative.recoverFromStorage(handle)
    }

    override fun updateConfig(handle: Long, config: NodeConfigDto) {
        FireflyNative.updateConfig(handle, config)
    }

    override fun addContact(
        handle: Long,
        deviceId: String,
        signPk: ByteArray,
        boxPk: ByteArray,
        displayName: String,
        verified: Boolean,
        blocked: Boolean
    ): Int = FireflyNative.addContact(
        handle = handle,
        deviceId = deviceId,
        signPk = signPk,
        boxPk = boxPk,
        displayName = displayName,
        verified = verified,
        blocked = blocked
    )

    override fun blockContact(handle: Long, deviceId: String, blocked: Boolean): Int =
        FireflyNative.blockContact(handle, deviceId, blocked)

    override fun removeContact(handle: Long, deviceId: String): Int =
        FireflyNative.removeContact(handle, deviceId)

    override fun sendTextMessage(handle: Long, recipientId: String, text: String): NativeSendResult =
        FireflyNative.sendTextMessage(handle, recipientId, text)

    override fun markMessageRead(handle: Long, messageId: String): Int =
        FireflyNative.markMessageRead(handle, messageId)

    override fun createPeerBeacon(handle: Long, batteryPercent: Int): ByteArray =
        FireflyNative.createPeerBeacon(handle, batteryPercent)

    override fun onPeerConnected(handle: Long, peer: PeerRecordDto) {
        FireflyNative.onPeerConnected(handle, peer)
    }

    override fun onPeerDisconnected(handle: Long, peerId: String) {
        FireflyNative.onPeerDisconnected(handle, peerId)
    }

    override fun onPacketReceived(handle: Long, fromPeerId: String, rawBytes: ByteArray) {
        FireflyNative.onPacketReceived(handle, fromPeerId, rawBytes)
    }

    override fun tick(handle: Long) {
        FireflyNative.tick(handle)
    }

    override fun getStats(handle: Long): NativeNodeStats = FireflyNative.getStats(handle)
}
