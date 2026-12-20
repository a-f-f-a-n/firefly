package com.firefly.mesh.mesh

import com.firefly.mesh.data.db.DeliveryReceiptEntity
import com.firefly.mesh.data.db.MessageEntity
import com.firefly.mesh.nativebridge.NativeEventBridge
import com.firefly.mesh.nativebridge.NativeIdentity
import com.firefly.mesh.nativebridge.NativeNodeStats
import com.firefly.mesh.nativebridge.NativeSendResult
import com.firefly.mesh.nativebridge.NativeStorageBridge
import com.firefly.mesh.nativebridge.NativeTransportBridge
import com.firefly.mesh.nativebridge.NodeConfigDto
import com.firefly.mesh.nativebridge.PeerRecordDto
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

object BleConstants {
    val SERVICE_UUID: UUID = UUID.fromString("f1e2f300-7a4b-4c5d-8e9f-1a2b3c4d5e01")
    val RX_CHAR_UUID: UUID = UUID.fromString("f1e2f301-7a4b-4c5d-8e9f-1a2b3c4d5e01")
    val TX_CHAR_UUID: UUID = UUID.fromString("f1e2f302-7a4b-4c5d-8e9f-1a2b3c4d5e01")
    val IDENTITY_CHAR_UUID: UUID = UUID.fromString("f1e2f303-7a4b-4c5d-8e9f-1a2b3c4d5e01")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val DEFAULT_ATT_MTU = 23
    const val TARGET_ATT_MTU = 517
    const val MIN_FRAME_BYTES = 20
    const val MAX_TEXT_BYTES = 4096
}

enum class PeerConnectionState {
    DISCOVERED,
    CONNECTING,
    CONNECTED
}

data class BlePeerSnapshot(
    val address: String,
    val deviceId: String?,
    val displayName: String,
    val rssiDbm: Int,
    val connectionState: PeerConnectionState,
    val relayEnabled: Boolean,
    val lastSeenMs: Long
)

data class MeshRuntimeState(
    val isRunning: Boolean = false,
    val isAdvertising: Boolean = false,
    val isScanning: Boolean = false,
    val relayEnabled: Boolean = false,
    val discoverable: Boolean = true,
    val connectedPeerCount: Int = 0,
    val discoveredPeerCount: Int = 0,
    val lastError: String? = null,
    val suspendedForLowBattery: Boolean = false,
    val batteryPercent: Int = 100,
    val batterySavingMode: Boolean = false
)

data class MessageDetailsUi(
    val message: MessageEntity,
    val forwardedPeers: List<String>,
    val maxHops: Int?,
    val receipts: List<DeliveryReceiptEntity>
)

interface MeshNodeEngine {
    fun initNode(
        identity: NativeIdentity,
        config: NodeConfigDto,
        storageBridge: NativeStorageBridge?,
        transportBridge: NativeTransportBridge,
        eventBridge: NativeEventBridge?
    ): Long

    fun destroyNode(handle: Long)
    fun recoverFromStorage(handle: Long)
    fun updateConfig(handle: Long, config: NodeConfigDto)
    fun addContact(
        handle: Long,
        deviceId: String,
        signPk: ByteArray,
        boxPk: ByteArray,
        displayName: String,
        verified: Boolean,
        blocked: Boolean
    ): Int

    fun blockContact(handle: Long, deviceId: String, blocked: Boolean): Int
    fun removeContact(handle: Long, deviceId: String): Int
    fun sendTextMessage(handle: Long, recipientId: String, text: String): NativeSendResult
    fun markMessageRead(handle: Long, messageId: String): Int
    fun createPeerBeacon(handle: Long, batteryPercent: Int = 255): ByteArray
    fun onPeerConnected(handle: Long, peer: PeerRecordDto)
    fun onPeerDisconnected(handle: Long, peerId: String)
    fun onPacketReceived(handle: Long, fromPeerId: String, rawBytes: ByteArray)
    fun tick(handle: Long)
    fun getStats(handle: Long): NativeNodeStats
}

interface MeshTransport : NativeTransportBridge {
    val discoveredPeers: StateFlow<List<BlePeerSnapshot>>
    val isAdvertising: StateFlow<Boolean>
    val isScanning: StateFlow<Boolean>
    val lastError: StateFlow<String?>

    fun setCallbacks(
        onPeerConnected: (PeerRecordDto) -> Unit,
        onPeerDisconnected: (String) -> Unit,
        onPacketReceived: (String, ByteArray) -> Unit,
        createLocalBeacon: () -> ByteArray
    )

    fun start(
        localDeviceId: String,
        displayName: String,
        discoverable: Boolean,
        relayEnabled: Boolean
    )

    fun stop()
    fun updatePreferences(discoverable: Boolean, relayEnabled: Boolean)
    fun setScanning(enabled: Boolean)
    fun setBatterySavingMode(enabled: Boolean) {}
    fun connectPeer(addressOrId: String)
    fun disconnectPeer(addressOrId: String)
}
