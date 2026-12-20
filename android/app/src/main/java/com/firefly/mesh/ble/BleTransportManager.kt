package com.firefly.mesh.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import com.firefly.mesh.mesh.BleConstants
import com.firefly.mesh.mesh.BlePeerSnapshot
import com.firefly.mesh.mesh.MeshTransport
import com.firefly.mesh.mesh.PeerConnectionState
import com.firefly.mesh.nativebridge.PeerRecordDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

class BleTransportManager(private val context: Context) : MeshTransport {

    private class PeerSession(
        val address: String,
        var bluetoothDevice: BluetoothDevice? = null,
        var deviceId: String? = null,
        var displayName: String = DEFAULT_PEER_NAME,
        var rssiDbm: Int = UNKNOWN_RSSI,
        var connectionState: PeerConnectionState = PeerConnectionState.DISCOVERED,
        var relayEnabled: Boolean = false,
        var lastSeenMs: Long = 0L,
        var clientGatt: BluetoothGatt? = null,
        var clientRxChar: BluetoothGattCharacteristic? = null,
        var clientTxChar: BluetoothGattCharacteristic? = null,
        var clientIdentityChar: BluetoothGattCharacteristic? = null,
        var clientConnected: Boolean = false,
        var clientReady: Boolean = false,
        var servicesDiscoveryStarted: Boolean = false,
        var clientMtu: Int = BleConstants.DEFAULT_ATT_MTU,
        val clientWriteQueue: BleGattWriteQueue = BleGattWriteQueue(),
        var serverConnected: Boolean = false,
        var serverNotificationsEnabled: Boolean = false,
        var serverMtu: Int = BleConstants.DEFAULT_ATT_MTU,
        val serverWriteQueue: BleGattWriteQueue = BleGattWriteQueue(),
        var notifiedConnectedDeviceId: String? = null
    ) {
        fun hasActiveTransport(): Boolean {
            return (clientConnected && clientReady) || (serverConnected && serverNotificationsEnabled)
        }

        fun toSnapshot(): BlePeerSnapshot {
            return BlePeerSnapshot(
                address = address,
                deviceId = deviceId,
                displayName = displayName,
                rssiDbm = rssiDbm,
                connectionState = connectionState,
                relayEnabled = relayEnabled,
                lastSeenMs = lastSeenMs
            )
        }

        fun toPeerRecordOrNull(): PeerRecordDto? {
            val id = deviceId ?: return null
            return PeerRecordDto(
                deviceId = id,
                displayName = displayName,
                rssiDbm = rssiDbm,
                connected = hasActiveTransport(),
                relayEnabled = relayEnabled,
                lastSeenMs = lastSeenMs
            )
        }
    }

    private val appContext: Context = context.applicationContext ?: context
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val lock = Any()
    private val serverNotifyLock = Any()
    private val transferIdCounter = AtomicInteger(1)
    private val reassembler = BleFrameReassembler()
    private val reconnectManager = AutoReconnectManager()

    private val sessions = LinkedHashMap<String, PeerSession>()
    private val deviceToAddress = HashMap<String, String>()
    private val userDisconnectedAddresses = HashSet<String>()
    private val selfAddresses = HashSet<String>()
    private val reconnectBackoffAddresses = HashSet<String>()

    private val _discoveredPeers = MutableStateFlow<List<BlePeerSnapshot>>(emptyList())
    override val discoveredPeers: StateFlow<List<BlePeerSnapshot>> = _discoveredPeers.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    override val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var onPeerConnectedCallback: ((PeerRecordDto) -> Unit)? = null

    @Volatile
    private var onPeerDisconnectedCallback: ((String) -> Unit)? = null

    @Volatile
    private var onPacketReceivedCallback: ((String, ByteArray) -> Unit)? = null

    @Volatile
    private var createLocalBeaconCallback: (() -> ByteArray)? = null

    @Volatile
    private var localDeviceId: String = ""

    @Volatile
    private var displayName: String = "Firefly Node"

    @Volatile
    private var discoverable: Boolean = true

    @Volatile
    private var relayEnabled: Boolean = false

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var scanningRequested: Boolean = false

    @Volatile
    private var batterySavingMode: Boolean = false

    @Volatile
    private var gattServer: BluetoothGattServer? = null

    @Volatile
    private var serverTxChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var activeAdvertiser: BluetoothLeAdvertiser? = null

    @Volatile
    private var activeScanner: BluetoothLeScanner? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            if (!running || !discoverable) {
                stopAdvertising()
                return
            }
            _isAdvertising.value = true
            _lastError.value = null
        }

        override fun onStartFailure(errorCode: Int) {
            _isAdvertising.value = false
            val message = "BLE advertising failed (code=$errorCode)"
            Log.w(TAG, message)
            _lastError.value = message
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (result in results) {
                handleScanResult(result)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            if (errorCode == SCAN_FAILED_ALREADY_STARTED) {
                _isScanning.value = true
                return
            }
            _isScanning.value = false
            val message = "BLE scan failed (code=$errorCode)"
            Log.w(TAG, message)
            _lastError.value = message
        }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                val message = "Failed to add BLE GATT service (status=$status)"
                Log.w(TAG, message)
                _lastError.value = message
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val address = device.address ?: return
            val nowMs = System.currentTimeMillis()
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                val remoteName = safeDeviceName(device)?.takeIf { it.isNotBlank() }
                synchronized(lock) {
                    if (!running) {
                        return
                    }
                    val session = getOrCreateSessionLocked(address)
                    session.bluetoothDevice = device
                    session.serverConnected = true
                    session.lastSeenMs = nowMs
                    if (session.displayName == DEFAULT_PEER_NAME && remoteName != null) {
                        session.displayName = remoteName
                    }
                }
                publishPeers()
                return
            }

            if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                var notifiedDisconnectedId: String? = null
                var shouldScheduleReconnect = false
                var userInitiated = false
                var serverQueue: BleGattWriteQueue? = null
                synchronized(lock) {
                    val session = sessions[address]
                    if (session != null) {
                        session.serverConnected = false
                        session.serverNotificationsEnabled = false
                        session.serverMtu = BleConstants.DEFAULT_ATT_MTU
                        serverQueue = session.serverWriteQueue
                        if (!session.clientConnected && session.clientGatt == null) {
                            session.connectionState = PeerConnectionState.DISCOVERED
                            notifiedDisconnectedId = clearNotifiedConnectionLocked(session)
                            userInitiated = userDisconnectedAddresses.contains(address)
                            shouldScheduleReconnect = running &&
                                !userInitiated &&
                                !selfAddresses.contains(address)
                            if (shouldScheduleReconnect) {
                                reconnectBackoffAddresses.add(address)
                            }
                        } else if (session.clientConnected && session.clientReady) {
                            session.connectionState = PeerConnectionState.CONNECTED
                        } else if (session.clientGatt != null) {
                            session.connectionState = PeerConnectionState.CONNECTING
                        } else {
                            session.connectionState = PeerConnectionState.DISCOVERED
                        }
                    }
                }
                serverQueue?.clear()
                reassembler.clearPeer(serverReassemblerKey(address))
                if (shouldScheduleReconnect) {
                    reconnectManager.recordDisconnect(address, nowMs, userInitiated = userInitiated)
                }
                notifiedDisconnectedId?.let { onPeerDisconnectedCallback?.invoke(it) }
                publishPeers()
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            val address = device.address ?: return
            synchronized(lock) {
                sessions[address]?.let { session ->
                    session.serverMtu = maxOf(BleConstants.DEFAULT_ATT_MTU, mtu)
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == BleConstants.IDENTITY_CHAR_UUID) {
                val idBytes = localDeviceId.toByteArray(Charsets.UTF_8)
                if (offset < 0 || offset > idBytes.size) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                } else {
                    val slice = idBytes.copyOfRange(offset, idBytes.size)
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
                }
                return
            }
            sendServerResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor
        ) {
            if (descriptor.uuid == BleConstants.CCCD_UUID) {
                val address = device.address
                val enabled = if (address != null) {
                    synchronized(lock) {
                        sessions[address]?.serverNotificationsEnabled == true
                    }
                } else {
                    false
                }
                val bytes = if (enabled) {
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                } else {
                    BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                }
                if (offset < 0 || offset > bytes.size) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                } else {
                    sendServerResponse(
                        device,
                        requestId,
                        BluetoothGatt.GATT_SUCCESS,
                        offset,
                        bytes.copyOfRange(offset, bytes.size)
                    )
                }
                return
            }
            sendServerResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (preparedWrite) {
                if (responseNeeded) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null)
                }
                return
            }
            if (offset != 0) {
                if (responseNeeded) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                }
                return
            }
            if (descriptor.uuid != BleConstants.CCCD_UUID ||
                descriptor.characteristic?.uuid != BleConstants.TX_CHAR_UUID
            ) {
                if (responseNeeded) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
                return
            }

            val address = device.address
            val enable = value != null && value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            val disable = value != null && value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
            if (!enable && !disable) {
                if (responseNeeded) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
                return
            }

            var sessionForBeacon: PeerSession? = null
            var connectedRecord: PeerRecordDto? = null
            if (address != null) {
                synchronized(lock) {
                    val session = getOrCreateSessionLocked(address)
                    session.bluetoothDevice = device
                    session.serverConnected = true
                    session.serverNotificationsEnabled = enable
                    session.lastSeenMs = System.currentTimeMillis()
                    if (enable) {
                        sessionForBeacon = session
                        if (session.deviceId != null) {
                            session.connectionState = PeerConnectionState.CONNECTED
                            connectedRecord = markNotifiedConnectedLocked(session)
                        }
                    }
                }
            }

            if (responseNeeded) {
                sendServerResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
            connectedRecord?.let { onPeerConnectedCallback?.invoke(it) }
            publishPeers()

            val targetSession = sessionForBeacon
            if (enable && targetSession != null && running) {
                val beacon = createLocalBeaconCallback?.invoke()
                if (beacon != null && beacon.isNotEmpty()) {
                    enqueueServerFrames(targetSession, beacon)
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (preparedWrite) {
                if (responseNeeded) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null)
                }
                return
            }
            if (offset != 0) {
                if (responseNeeded) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                }
                return
            }
            if (characteristic.uuid != BleConstants.RX_CHAR_UUID) {
                if (responseNeeded) {
                    sendServerResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
                return
            }
            if (responseNeeded) {
                sendServerResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }

            val address = device.address ?: return
            if (value == null || value.isEmpty() || !running) {
                return
            }
            handleIncomingFrame(
                address = address,
                reassemblerKey = serverReassemblerKey(address),
                frame = value
            )
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            val address = device.address ?: return
            val queue = synchronized(lock) {
                sessions[address]?.serverWriteQueue
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "GATT notification failed for $address (status=$status)")
            }
            queue?.onOperationComplete()
        }
    }

    private val gattClientCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device?.address ?: return
            val nowMs = System.currentTimeMillis()
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                val shouldRequestMtu = synchronized(lock) {
                    val session = sessions[address]
                    if (session == null || session.clientGatt !== gatt || !running) {
                        false
                    } else {
                        session.clientConnected = true
                        session.servicesDiscoveryStarted = false
                        session.lastSeenMs = nowMs
                        reconnectBackoffAddresses.remove(address)
                        true
                    }
                }
                if (!shouldRequestMtu) {
                    disconnectAndCloseGatt(gatt)
                    return
                }
                reconnectManager.recordConnected(address)
                publishPeers()
                requestMtuOrDiscoverServices(gatt, address)
                return
            }

            if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                var shouldClose = false
                var clientQueue: BleGattWriteQueue? = null
                var notifiedDisconnectedId: String? = null
                var shouldScheduleReconnect = false
                var userInitiated = false
                synchronized(lock) {
                    val session = sessions[address]
                    if (session != null && session.clientGatt === gatt) {
                        shouldClose = true
                        session.clientGatt = null
                        session.clientConnected = false
                        session.clientReady = false
                        session.servicesDiscoveryStarted = false
                        session.clientRxChar = null
                        session.clientTxChar = null
                        session.clientIdentityChar = null
                        session.clientMtu = BleConstants.DEFAULT_ATT_MTU
                        clientQueue = session.clientWriteQueue
                        if (!session.serverConnected) {
                            session.connectionState = PeerConnectionState.DISCOVERED
                            notifiedDisconnectedId = clearNotifiedConnectionLocked(session)
                            userInitiated = userDisconnectedAddresses.contains(address)
                            shouldScheduleReconnect = running &&
                                !userInitiated &&
                                !selfAddresses.contains(address)
                            if (shouldScheduleReconnect) {
                                reconnectBackoffAddresses.add(address)
                            }
                        } else if (session.serverNotificationsEnabled && session.deviceId != null) {
                            session.connectionState = PeerConnectionState.CONNECTED
                        } else {
                            session.connectionState = PeerConnectionState.DISCOVERED
                        }
                    }
                }
                if (!shouldClose) {
                    // Stale callback from a previously replaced BluetoothGatt instance.
                    return
                }
                clientQueue?.clear()
                reassembler.clearPeer(clientReassemblerKey(address))
                closeGattQuietly(gatt)
                if (shouldScheduleReconnect) {
                    reconnectManager.recordDisconnect(address, nowMs, userInitiated = userInitiated)
                }
                notifiedDisconnectedId?.let { onPeerDisconnectedCallback?.invoke(it) }
                publishPeers()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            val address = gatt.device?.address ?: return
            val shouldDiscover = synchronized(lock) {
                val session = sessions[address] ?: return@synchronized false
                if (session.clientGatt !== gatt || !running) {
                    return@synchronized false
                }
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    session.clientMtu = maxOf(BleConstants.DEFAULT_ATT_MTU, mtu)
                }
                if (session.servicesDiscoveryStarted) {
                    false
                } else {
                    session.servicesDiscoveryStarted = true
                    true
                }
            }
            if (shouldDiscover) {
                discoverServicesOrDisconnect(gatt)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val address = gatt.device?.address ?: return
            val isCurrent = synchronized(lock) {
                val session = sessions[address]
                session != null && session.clientGatt === gatt && running
            }
            if (!isCurrent) {
                return
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _lastError.value = "BLE service discovery failed for $address (status=$status)"
                disconnectGattQuietly(gatt)
                return
            }

            val service = gatt.getService(BleConstants.SERVICE_UUID)
            val rxChar = service?.getCharacteristic(BleConstants.RX_CHAR_UUID)
            val txChar = service?.getCharacteristic(BleConstants.TX_CHAR_UUID)
            val identityChar = service?.getCharacteristic(BleConstants.IDENTITY_CHAR_UUID)
            if (service == null || rxChar == null || txChar == null || identityChar == null) {
                _lastError.value = "Remote peer $address missing required Firefly GATT characteristics"
                disconnectGattQuietly(gatt)
                return
            }

            synchronized(lock) {
                val session = sessions[address]
                if (session == null || session.clientGatt !== gatt) {
                    return
                }
                session.clientRxChar = rxChar
                session.clientTxChar = txChar
                session.clientIdentityChar = identityChar
            }

            if (!readCharacteristicCompat(gatt, identityChar)) {
                disconnectGattQuietly(gatt)
            }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val value = characteristic.value ?: ByteArray(0)
            handleCharacteristicRead(gatt, characteristic, value, status)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            handleCharacteristicRead(gatt, characteristic, value, status)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val address = gatt.device?.address ?: return
            val queue = synchronized(lock) {
                val session = sessions[address]
                if (session != null && session.clientGatt === gatt) {
                    session.clientWriteQueue
                } else {
                    null
                }
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "GATT write failed for $address (status=$status)")
            }
            queue?.onOperationComplete()
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            val value = characteristic.value ?: ByteArray(0)
            handleCharacteristicChanged(gatt, characteristic, value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleCharacteristicChanged(gatt, characteristic, value)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            val address = gatt.device?.address ?: return
            val session = synchronized(lock) {
                val current = sessions[address]
                if (current != null && current.clientGatt === gatt) current else null
            } ?: return

            session.clientWriteQueue.onOperationComplete()

            if (descriptor.uuid != BleConstants.CCCD_UUID) {
                return
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _lastError.value = "Failed to subscribe to notifications for $address (status=$status)"
                disconnectGattQuietly(gatt)
                return
            }
            markClientReadyAndSendBeacon(session)
        }
    }

    override fun setCallbacks(
        onPeerConnected: (PeerRecordDto) -> Unit,
        onPeerDisconnected: (String) -> Unit,
        onPacketReceived: (String, ByteArray) -> Unit,
        createLocalBeacon: () -> ByteArray
    ) {
        onPeerConnectedCallback = onPeerConnected
        onPeerDisconnectedCallback = onPeerDisconnected
        onPacketReceivedCallback = onPacketReceived
        createLocalBeaconCallback = createLocalBeacon
    }

    override fun start(
        localDeviceId: String,
        displayName: String,
        discoverable: Boolean,
        relayEnabled: Boolean
    ) {
        val adapter = bluetoothAdapter()
        if (adapter == null) {
            running = false
            _isAdvertising.value = false
            _isScanning.value = false
            _lastError.value = "Bluetooth hardware unavailable"
            return
        }
        if (!adapter.isEnabled) {
            running = false
            _isAdvertising.value = false
            _isScanning.value = false
            _lastError.value = "Bluetooth is disabled"
            return
        }

        this.localDeviceId = localDeviceId
        this.displayName = displayName
        this.discoverable = discoverable
        this.relayEnabled = relayEnabled
        this.running = true
        this.scanningRequested = true
        _lastError.value = null

        synchronized(lock) {
            userDisconnectedAddresses.clear()
            selfAddresses.clear()
        }

        if (gattServer == null) {
            openGattServer()
        }
        if (discoverable) {
            startAdvertising()
        } else {
            stopAdvertising()
        }
        startScanning()
    }

    override fun stop() {
        running = false
        scanningRequested = false
        stopScanning()
        stopAdvertising()

        val gattToClose = ArrayList<BluetoothGatt>()
        val queuesToClear = ArrayList<BleGattWriteQueue>()
        val disconnectedPeerIds = ArrayList<String>()
        val serverToClose: BluetoothGattServer?

        synchronized(lock) {
            for (session in sessions.values) {
                session.clientGatt?.let { gattToClose.add(it) }
                queuesToClear.add(session.clientWriteQueue)
                queuesToClear.add(session.serverWriteQueue)
                clearNotifiedConnectionLocked(session)?.let { disconnectedPeerIds.add(it) }
                reassembler.clearPeer(clientReassemblerKey(session.address))
                reassembler.clearPeer(serverReassemblerKey(session.address))
            }
            sessions.clear()
            deviceToAddress.clear()
            userDisconnectedAddresses.clear()
            selfAddresses.clear()
            reconnectBackoffAddresses.clear()
            serverToClose = gattServer
            gattServer = null
            serverTxChar = null
        }

        reconnectManager.clear()
        for (queue in queuesToClear) {
            queue.clear()
        }
        for (gatt in gattToClose) {
            disconnectAndCloseGatt(gatt)
        }
        serverToClose?.let { closeGattServerQuietly(it) }

        _isAdvertising.value = false
        _isScanning.value = false
        publishPeers()

        for (peerId in disconnectedPeerIds) {
            onPeerDisconnectedCallback?.invoke(peerId)
        }
    }

    override fun updatePreferences(discoverable: Boolean, relayEnabled: Boolean) {
        this.discoverable = discoverable
        this.relayEnabled = relayEnabled
        if (!running) {
            return
        }
        if (discoverable) {
            if (!_isAdvertising.value) {
                startAdvertising()
            }
        } else {
            stopAdvertising()
        }
    }

    override fun setScanning(enabled: Boolean) {
        scanningRequested = enabled
        if (!running) {
            return
        }
        if (enabled) {
            startScanning()
        } else {
            stopScanning()
        }
    }

    override fun setBatterySavingMode(enabled: Boolean) {
        val changed = synchronized(lock) {
            if (batterySavingMode == enabled) {
                false
            } else {
                batterySavingMode = enabled
                true
            }
        }
        if (!running || !changed) {
            return
        }
        if (discoverable) {
            startAdvertising()
        }
        if (scanningRequested) {
            stopScanning()
            startScanning()
        }
    }

    override fun connectPeer(addressOrId: String) {
        val adapter = bluetoothAdapter()
        if (!running || adapter == null || !adapter.isEnabled) {
            _lastError.value = "Bluetooth is unavailable or disabled"
            return
        }
        if (!hasConnectPermission()) {
            _lastError.value = "Missing Bluetooth connect permission"
            return
        }

        val resolvedAddress: String
        val cachedDevice: BluetoothDevice?
        synchronized(lock) {
            resolvedAddress = deviceToAddress[addressOrId] ?: addressOrId
            val session = sessions[resolvedAddress]
            if (session != null && (session.clientConnected || session.clientGatt != null)) {
                return
            }
            userDisconnectedAddresses.remove(resolvedAddress)
            selfAddresses.remove(resolvedAddress)
            reconnectBackoffAddresses.remove(resolvedAddress)
            cachedDevice = session?.bluetoothDevice
        }
        reconnectManager.cancel(resolvedAddress)

        val device = cachedDevice ?: getRemoteDeviceSafely(adapter, resolvedAddress)
        if (device == null) {
            _lastError.value = "Invalid BLE peer address: $addressOrId"
            return
        }
        initiateClientConnect(device)
    }

    override fun disconnectPeer(addressOrId: String) {
        val nowMs = System.currentTimeMillis()
        val resolvedAddress: String
        var clientGatt: BluetoothGatt? = null
        var serverDevice: BluetoothDevice? = null
        var clientQueue: BleGattWriteQueue? = null
        var serverQueue: BleGattWriteQueue? = null
        var notifiedDisconnectedId: String? = null

        synchronized(lock) {
            resolvedAddress = deviceToAddress[addressOrId] ?: addressOrId
            userDisconnectedAddresses.add(resolvedAddress)
            reconnectBackoffAddresses.remove(resolvedAddress)
            val session = sessions[resolvedAddress]
            if (session != null) {
                clientGatt = session.clientGatt
                if (session.serverConnected) {
                    serverDevice = session.bluetoothDevice
                }
                session.clientGatt = null
                session.clientConnected = false
                session.clientReady = false
                session.servicesDiscoveryStarted = false
                session.clientRxChar = null
                session.clientTxChar = null
                session.clientIdentityChar = null
                session.clientMtu = BleConstants.DEFAULT_ATT_MTU
                session.serverConnected = false
                session.serverNotificationsEnabled = false
                session.serverMtu = BleConstants.DEFAULT_ATT_MTU
                session.connectionState = PeerConnectionState.DISCOVERED
                clientQueue = session.clientWriteQueue
                serverQueue = session.serverWriteQueue
                notifiedDisconnectedId = clearNotifiedConnectionLocked(session)
            }
        }

        reconnectManager.recordDisconnect(resolvedAddress, nowMs, userInitiated = true)
        clientQueue?.clear()
        serverQueue?.clear()
        reassembler.clearPeer(clientReassemblerKey(resolvedAddress))
        reassembler.clearPeer(serverReassemblerKey(resolvedAddress))
        clientGatt?.let { disconnectAndCloseGatt(it) }
        serverDevice?.let { cancelServerConnection(it) }
        notifiedDisconnectedId?.let { onPeerDisconnectedCallback?.invoke(it) }
        publishPeers()
    }

    override fun sendPacket(peerId: String, packet: ByteArray): Boolean {
        if (!running || packet.isEmpty()) {
            return false
        }

        val session = synchronized(lock) {
            val address = deviceToAddress[peerId] ?: peerId
            sessions[address]
        } ?: return false

        val canUseClient = synchronized(lock) {
            session.clientConnected &&
                session.clientReady &&
                session.clientGatt != null &&
                session.clientRxChar != null
        }
        if (canUseClient) {
            return enqueueClientFrames(session, packet)
        }

        val canUseServer = synchronized(lock) {
            session.serverConnected &&
                session.serverNotificationsEnabled &&
                session.bluetoothDevice != null &&
                serverTxChar != null &&
                gattServer != null
        }
        if (canUseServer) {
            return enqueueServerFrames(session, packet)
        }
        return false
    }

    override fun connectedPeers(): Array<PeerRecordDto> {
        val result = ArrayList<PeerRecordDto>()
        synchronized(lock) {
            for (session in sessions.values) {
                if (session.hasActiveTransport()) {
                    session.toPeerRecordOrNull()?.let { result.add(it) }
                }
            }
        }
        return result.toTypedArray()
    }

    /**
     * Drives reassembly expiry, GATT write queue watchdogs, and exponential-backoff reconnects.
     * Intended to be called periodically by `MeshEngineController`.
     */
    fun processDueReconnects(nowMs: Long = System.currentTimeMillis()) {
        reassembler.pruneExpired(nowMs)

        val queues = ArrayList<BleGattWriteQueue>()
        synchronized(lock) {
            for (session in sessions.values) {
                queues.add(session.clientWriteQueue)
                queues.add(session.serverWriteQueue)
            }
        }
        for (queue in queues) {
            queue.checkWatchdog(nowMs)
        }

        if (!running) {
            return
        }
        val adapter = bluetoothAdapter()
        if (adapter == null || !adapter.isEnabled || !hasConnectPermission()) {
            return
        }

        val dueAddresses = reconnectManager.dueReconnects(nowMs)
        for (address in dueAddresses) {
            val cachedDevice: BluetoothDevice?
            val shouldAttempt = synchronized(lock) {
                val session = sessions[address]
                when {
                    userDisconnectedAddresses.contains(address) -> {
                        cachedDevice = null
                        false
                    }
                    selfAddresses.contains(address) -> {
                        cachedDevice = null
                        false
                    }
                    session != null && (session.clientConnected || session.clientGatt != null) -> {
                        reconnectBackoffAddresses.remove(address)
                        cachedDevice = null
                        false
                    }
                    else -> {
                        cachedDevice = session?.bluetoothDevice
                        true
                    }
                }
            }
            if (!shouldAttempt) {
                continue
            }
            val device = cachedDevice ?: getRemoteDeviceSafely(adapter, address) ?: continue
            initiateClientConnect(device)
        }
    }

    private fun handleScanResult(result: ScanResult) {
        if (!running) {
            return
        }
        val device = result.device ?: return
        val address = device.address ?: return
        val nowMs = System.currentTimeMillis()
        val scanRecord = result.scanRecord
        val serviceData = scanRecord?.getServiceData(ParcelUuid(BleConstants.SERVICE_UUID))
        val prefixHex = serviceData?.takeIf { it.isNotEmpty() }?.toLowerHex()
        val advertisedName = scanRecord?.deviceName?.takeIf { it.isNotBlank() }
            ?: safeDeviceName(device)?.takeIf { it.isNotBlank() }

        val shouldAutoConnect: Boolean
        synchronized(lock) {
            val session = getOrCreateSessionLocked(address)
            session.bluetoothDevice = device
            session.rssiDbm = result.rssi
            session.lastSeenMs = nowMs
            if (advertisedName != null) {
                session.displayName = advertisedName
            } else if (session.displayName == DEFAULT_PEER_NAME && prefixHex != null) {
                session.displayName = "Firefly ${prefixHex.take(6)}"
            }
            shouldAutoConnect = !session.clientConnected &&
                session.clientGatt == null &&
                !userDisconnectedAddresses.contains(address) &&
                !selfAddresses.contains(address) &&
                !reconnectBackoffAddresses.contains(address)
        }
        publishPeers()

        if (shouldAutoConnect && hasConnectPermission()) {
            initiateClientConnect(device)
        }
    }

    private fun handleCharacteristicRead(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        status: Int
    ) {
        val address = gatt.device?.address ?: return
        if (characteristic.uuid != BleConstants.IDENTITY_CHAR_UUID) {
            return
        }
        val isCurrent = synchronized(lock) {
            val session = sessions[address]
            session != null && session.clientGatt === gatt && running
        }
        if (!isCurrent) {
            return
        }
        if (status != BluetoothGatt.GATT_SUCCESS) {
            _lastError.value = "Failed to read peer identity from $address (status=$status)"
            disconnectGattQuietly(gatt)
            return
        }

        val remoteDeviceId = value.toString(Charsets.UTF_8).trim()
        if (remoteDeviceId.isEmpty()) {
            _lastError.value = "Peer $address returned empty device identity"
            disconnectGattQuietly(gatt)
            return
        }
        if (remoteDeviceId == localDeviceId) {
            synchronized(lock) {
                selfAddresses.add(address)
            }
            disconnectGattQuietly(gatt)
            return
        }

        val bound = synchronized(lock) {
            val currentSession = sessions[address]
            if (currentSession == null || currentSession.clientGatt !== gatt) {
                null
            } else {
                currentSession.deviceId = remoteDeviceId
                currentSession.lastSeenMs = System.currentTimeMillis()
                deviceToAddress[remoteDeviceId] = address
                val currentTxChar = currentSession.clientTxChar
                if (currentTxChar != null) {
                    currentSession to currentTxChar
                } else {
                    null
                }
            }
        }
        publishPeers()

        if (bound == null) {
            disconnectGattQuietly(gatt)
            return
        }
        val (session, txChar) = bound

        if (!setCharacteristicNotificationSafely(gatt, txChar, true)) {
            disconnectGattQuietly(gatt)
            return
        }

        val cccd = txChar.getDescriptor(BleConstants.CCCD_UUID)
        if (cccd == null) {
            markClientReadyAndSendBeacon(session)
            return
        }

        session.clientWriteQueue.enqueue {
            val valid = synchronized(lock) {
                session.clientGatt === gatt && session.clientConnected && running
            }
            if (!valid) {
                false
            } else {
                writeDescriptorCompat(gatt, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        }
    }

    private fun handleCharacteristicChanged(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ) {
        if (!running || characteristic.uuid != BleConstants.TX_CHAR_UUID || value.isEmpty()) {
            return
        }
        val address = gatt.device?.address ?: return
        val isCurrent = synchronized(lock) {
            val session = sessions[address]
            session != null && session.clientGatt === gatt
        }
        if (!isCurrent) {
            return
        }
        handleIncomingFrame(
            address = address,
            reassemblerKey = clientReassemblerKey(address),
            frame = value
        )
    }

    private fun handleIncomingFrame(address: String, reassemblerKey: String, frame: ByteArray) {
        val nowMs = System.currentTimeMillis()
        val reassembled = reassembler.feed(reassemblerKey, frame, nowMs)
        reassembled.onFailure { throwable ->
            Log.w(TAG, "Dropped malformed BLE frame from $address: ${throwable.message}")
            return
        }
        val packet = reassembled.getOrNull() ?: return
        val peerId = synchronized(lock) {
            val session = sessions[address]
            session?.lastSeenMs = nowMs
            session?.deviceId ?: address
        }
        onPacketReceivedCallback?.invoke(peerId, packet)
    }

    private fun markClientReadyAndSendBeacon(session: PeerSession) {
        val connectedRecord = synchronized(lock) {
            if (!session.clientConnected || !running) {
                return
            }
            session.clientReady = true
            session.connectionState = PeerConnectionState.CONNECTED
            session.lastSeenMs = System.currentTimeMillis()
            markNotifiedConnectedLocked(session)
        }
        publishPeers()
        connectedRecord?.let { onPeerConnectedCallback?.invoke(it) }

        val beacon = createLocalBeaconCallback?.invoke()
        if (beacon != null && beacon.isNotEmpty()) {
            enqueueClientFrames(session, beacon)
        }
    }

    private fun enqueueClientFrames(session: PeerSession, packet: ByteArray): Boolean {
        val gatt: BluetoothGatt
        val rxChar: BluetoothGattCharacteristic
        val maxFrameBytes: Int
        synchronized(lock) {
            val currentGatt = session.clientGatt
            val currentRx = session.clientRxChar
            if (!session.clientConnected || !session.clientReady || currentGatt == null || currentRx == null) {
                return false
            }
            gatt = currentGatt
            rxChar = currentRx
            maxFrameBytes = maxOf(BleConstants.MIN_FRAME_BYTES, session.clientMtu - ATT_OVERHEAD_BYTES)
        }

        val frames = BleFrameCodec.fragment(packet, nextTransferId(), maxFrameBytes)
            .onFailure { throwable ->
                Log.w(TAG, "Failed to fragment outgoing client packet: ${throwable.message}")
            }
            .getOrNull() ?: return false

        val writeType = if ((rxChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }

        for (frame in frames) {
            session.clientWriteQueue.enqueue {
                val valid = synchronized(lock) {
                    running && session.clientConnected && session.clientGatt === gatt
                }
                if (!valid) {
                    false
                } else {
                    writeCharacteristicCompat(gatt, rxChar, frame, writeType)
                }
            }
        }
        return true
    }

    private fun enqueueServerFrames(session: PeerSession, packet: ByteArray): Boolean {
        val server: BluetoothGattServer
        val txChar: BluetoothGattCharacteristic
        val device: BluetoothDevice
        val maxFrameBytes: Int
        synchronized(lock) {
            val currentServer = gattServer
            val currentTx = serverTxChar
            val currentDevice = session.bluetoothDevice
            if (!session.serverConnected ||
                !session.serverNotificationsEnabled ||
                currentServer == null ||
                currentTx == null ||
                currentDevice == null
            ) {
                return false
            }
            server = currentServer
            txChar = currentTx
            device = currentDevice
            maxFrameBytes = maxOf(BleConstants.MIN_FRAME_BYTES, session.serverMtu - ATT_OVERHEAD_BYTES)
        }

        val frames = BleFrameCodec.fragment(packet, nextTransferId(), maxFrameBytes)
            .onFailure { throwable ->
                Log.w(TAG, "Failed to fragment outgoing server packet: ${throwable.message}")
            }
            .getOrNull() ?: return false

        for (frame in frames) {
            session.serverWriteQueue.enqueue {
                val valid = synchronized(lock) {
                    running &&
                        gattServer === server &&
                        session.serverConnected &&
                        session.serverNotificationsEnabled
                }
                if (!valid) {
                    false
                } else {
                    notifyCharacteristicChangedCompat(server, device, txChar, frame)
                }
            }
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun openGattServer() {
        val manager = bluetoothManager ?: return
        if (!hasConnectPermission()) {
            _lastError.value = "Missing Bluetooth connect permission for GATT server"
            return
        }
        try {
            val server = manager.openGattServer(appContext, gattServerCallback)
            if (server == null) {
                _lastError.value = "Unable to open BLE GATT server"
                return
            }

            val service = BluetoothGattService(
                BleConstants.SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY
            )
            val rxChar = BluetoothGattCharacteristic(
                BleConstants.RX_CHAR_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            val txChar = BluetoothGattCharacteristic(
                BleConstants.TX_CHAR_UUID,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                0
            )
            val cccd = BluetoothGattDescriptor(
                BleConstants.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
            txChar.addDescriptor(cccd)

            val identityChar = BluetoothGattCharacteristic(
                BleConstants.IDENTITY_CHAR_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )

            service.addCharacteristic(rxChar)
            service.addCharacteristic(txChar)
            service.addCharacteristic(identityChar)

            if (!server.addService(service)) {
                _lastError.value = "Failed to register BLE GATT service"
                closeGattServerQuietly(server)
                return
            }

            val attached = synchronized(lock) {
                if (!running || gattServer != null) {
                    false
                } else {
                    gattServer = server
                    serverTxChar = txChar
                    true
                }
            }
            if (!attached) {
                closeGattServerQuietly(server)
            }
        } catch (se: SecurityException) {
            handleSecurityException("openGattServer", se)
        } catch (e: Exception) {
            Log.w(TAG, "openGattServer failed", e)
            _lastError.value = "Failed to open BLE GATT server: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising() {
        val adapter = bluetoothAdapter()
        if (adapter == null || !adapter.isEnabled) {
            _isAdvertising.value = false
            _lastError.value = "Bluetooth is unavailable or disabled"
            return
        }
        if (!hasAdvertisePermission()) {
            _isAdvertising.value = false
            _lastError.value = "Missing Bluetooth advertise permission"
            return
        }
        val advertiser = try {
            adapter.bluetoothLeAdvertiser
        } catch (se: SecurityException) {
            handleSecurityException("bluetoothLeAdvertiser", se)
            null
        }
        if (advertiser == null) {
            _isAdvertising.value = false
            _lastError.value = "BLE advertising not supported on this device"
            return
        }

        stopAdvertising()

        val advertiseMode = if (batterySavingMode) {
            AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
        } else {
            AdvertiseSettings.ADVERTISE_MODE_BALANCED
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(advertiseMode)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        // Keep service UUID in primary payload and 8-byte ID prefix in scan response to stay within 31-byte legacy limits.
        val serviceParcelUuid = ParcelUuid(BleConstants.SERVICE_UUID)
        val advertiseData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(serviceParcelUuid)
            .build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceData(serviceParcelUuid, deviceIdPrefixBytes(localDeviceId))
            .build()

        try {
            activeAdvertiser = advertiser
            advertiser.startAdvertising(settings, advertiseData, scanResponse, advertiseCallback)
        } catch (se: SecurityException) {
            activeAdvertiser = null
            _isAdvertising.value = false
            handleSecurityException("startAdvertising", se)
        } catch (e: Exception) {
            activeAdvertiser = null
            _isAdvertising.value = false
            Log.w(TAG, "startAdvertising failed", e)
            _lastError.value = "BLE advertising failed: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertising() {
        val advertiser = activeAdvertiser
        activeAdvertiser = null
        if (advertiser != null && hasAdvertisePermission()) {
            try {
                advertiser.stopAdvertising(advertiseCallback)
            } catch (se: SecurityException) {
                Log.w(TAG, "stopAdvertising denied", se)
            } catch (e: Exception) {
                Log.w(TAG, "stopAdvertising failed", e)
            }
        }
        _isAdvertising.value = false
    }

    @SuppressLint("MissingPermission")
    private fun startScanning() {
        if (!running || !scanningRequested || _isScanning.value) {
            return
        }
        val adapter = bluetoothAdapter()
        if (adapter == null || !adapter.isEnabled) {
            _isScanning.value = false
            _lastError.value = "Bluetooth is unavailable or disabled"
            return
        }
        if (!hasScanPermission()) {
            _isScanning.value = false
            _lastError.value = "Missing Bluetooth scan permission"
            return
        }
        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (se: SecurityException) {
            handleSecurityException("bluetoothLeScanner", se)
            null
        }
        if (scanner == null) {
            _isScanning.value = false
            _lastError.value = "BLE scanning not available"
            return
        }

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID))
            .build()
        val scanMode = if (batterySavingMode) {
            ScanSettings.SCAN_MODE_LOW_POWER
        } else {
            ScanSettings.SCAN_MODE_BALANCED
        }
        val settings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .build()

        try {
            activeScanner = scanner
            scanner.startScan(listOf(filter), settings, scanCallback)
            _isScanning.value = true
        } catch (se: SecurityException) {
            activeScanner = null
            _isScanning.value = false
            handleSecurityException("startScan", se)
        } catch (e: Exception) {
            activeScanner = null
            _isScanning.value = false
            Log.w(TAG, "startScan failed", e)
            _lastError.value = "BLE scanning failed: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScanning() {
        val scanner = activeScanner
        activeScanner = null
        if (scanner != null && hasScanPermission()) {
            try {
                scanner.stopScan(scanCallback)
            } catch (se: SecurityException) {
                Log.w(TAG, "stopScan denied", se)
            } catch (e: Exception) {
                Log.w(TAG, "stopScan failed", e)
            }
        }
        _isScanning.value = false
    }

    @SuppressLint("MissingPermission")
    private fun initiateClientConnect(device: BluetoothDevice) {
        val address = device.address ?: return
        if (!running || !hasConnectPermission()) {
            return
        }
        val shouldConnect = synchronized(lock) {
            val session = getOrCreateSessionLocked(address)
            if (session.clientConnected || session.clientGatt != null) {
                false
            } else {
                session.bluetoothDevice = device
                session.servicesDiscoveryStarted = false
                if (!session.hasActiveTransport()) {
                    session.connectionState = PeerConnectionState.CONNECTING
                }
                true
            }
        }
        if (!shouldConnect) {
            return
        }
        publishPeers()

        val gatt = try {
            device.connectGatt(appContext, false, gattClientCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (se: SecurityException) {
            handleSecurityException("connectGatt", se)
            null
        } catch (e: Exception) {
            Log.w(TAG, "connectGatt failed for $address", e)
            _lastError.value = "Failed to connect to $address: ${e.message}"
            null
        }

        if (gatt == null) {
            var shouldScheduleReconnect = false
            synchronized(lock) {
                val session = sessions[address]
                if (session != null && !session.serverConnected) {
                    session.connectionState = PeerConnectionState.DISCOVERED
                    shouldScheduleReconnect = running &&
                        !userDisconnectedAddresses.contains(address) &&
                        !selfAddresses.contains(address)
                    if (shouldScheduleReconnect) {
                        reconnectBackoffAddresses.add(address)
                    }
                }
            }
            if (shouldScheduleReconnect) {
                reconnectManager.recordDisconnect(address, System.currentTimeMillis(), userInitiated = false)
            }
            publishPeers()
            return
        }

        val attached = synchronized(lock) {
            val session = sessions[address]
            if (session == null || !running || session.clientGatt != null) {
                false
            } else {
                session.clientGatt = gatt
                true
            }
        }
        if (!attached) {
            disconnectAndCloseGatt(gatt)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestMtuOrDiscoverServices(gatt: BluetoothGatt, address: String) {
        if (!hasConnectPermission()) {
            disconnectGattQuietly(gatt)
            return
        }
        val mtuRequested = try {
            gatt.requestMtu(BleConstants.TARGET_ATT_MTU)
        } catch (se: SecurityException) {
            handleSecurityException("requestMtu", se)
            false
        } catch (e: Exception) {
            Log.w(TAG, "requestMtu failed for $address", e)
            false
        }
        if (!mtuRequested) {
            val shouldDiscover = synchronized(lock) {
                val session = sessions[address]
                if (session != null && session.clientGatt === gatt && !session.servicesDiscoveryStarted) {
                    session.servicesDiscoveryStarted = true
                    true
                } else {
                    false
                }
            }
            if (shouldDiscover) {
                discoverServicesOrDisconnect(gatt)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun discoverServicesOrDisconnect(gatt: BluetoothGatt) {
        if (!hasConnectPermission()) {
            disconnectGattQuietly(gatt)
            return
        }
        val started = try {
            gatt.discoverServices()
        } catch (se: SecurityException) {
            handleSecurityException("discoverServices", se)
            false
        } catch (e: Exception) {
            Log.w(TAG, "discoverServices failed", e)
            false
        }
        if (!started) {
            disconnectGattQuietly(gatt)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic
    ): Boolean {
        if (!hasConnectPermission()) {
            return false
        }
        return try {
            gatt.readCharacteristic(characteristic)
        } catch (se: SecurityException) {
            handleSecurityException("readCharacteristic", se)
            false
        } catch (e: Exception) {
            Log.w(TAG, "readCharacteristic failed", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun setCharacteristicNotificationSafely(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        enable: Boolean
    ): Boolean {
        if (!hasConnectPermission()) {
            return false
        }
        return try {
            gatt.setCharacteristicNotification(characteristic, enable)
        } catch (se: SecurityException) {
            handleSecurityException("setCharacteristicNotification", se)
            false
        } catch (e: Exception) {
            Log.w(TAG, "setCharacteristicNotification failed", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        writeType: Int
    ): Boolean {
        if (!hasConnectPermission()) {
            return false
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(characteristic, payload, writeType) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                writeCharacteristicLegacy(gatt, characteristic, payload, writeType)
            }
        } catch (se: SecurityException) {
            handleSecurityException("writeCharacteristic", se)
            false
        } catch (e: Exception) {
            Log.w(TAG, "writeCharacteristic failed", e)
            false
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun writeCharacteristicLegacy(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        writeType: Int
    ): Boolean {
        characteristic.writeType = writeType
        characteristic.value = payload
        return gatt.writeCharacteristic(characteristic)
    }

    @SuppressLint("MissingPermission")
    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray
    ): Boolean {
        if (!hasConnectPermission()) {
            return false
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                writeDescriptorLegacy(gatt, descriptor, value)
            }
        } catch (se: SecurityException) {
            handleSecurityException("writeDescriptor", se)
            false
        } catch (e: Exception) {
            Log.w(TAG, "writeDescriptor failed", e)
            false
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun writeDescriptorLegacy(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray
    ): Boolean {
        descriptor.value = value
        return gatt.writeDescriptor(descriptor)
    }

    @SuppressLint("MissingPermission")
    private fun notifyCharacteristicChangedCompat(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray
    ): Boolean {
        if (!hasConnectPermission()) {
            return false
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(device, characteristic, false, payload) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                synchronized(serverNotifyLock) {
                    notifyCharacteristicChangedLegacy(server, device, characteristic, payload)
                }
            }
        } catch (se: SecurityException) {
            handleSecurityException("notifyCharacteristicChanged", se)
            false
        } catch (e: Exception) {
            Log.w(TAG, "notifyCharacteristicChanged failed", e)
            false
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun notifyCharacteristicChangedLegacy(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray
    ): Boolean {
        characteristic.value = payload
        return server.notifyCharacteristicChanged(device, characteristic, false)
    }

    @SuppressLint("MissingPermission")
    private fun sendServerResponse(
        device: BluetoothDevice,
        requestId: Int,
        status: Int,
        offset: Int,
        value: ByteArray?
    ) {
        val server = gattServer ?: return
        if (!hasConnectPermission()) {
            return
        }
        try {
            server.sendResponse(device, requestId, status, offset, value)
        } catch (se: SecurityException) {
            handleSecurityException("sendResponse", se)
        } catch (e: Exception) {
            Log.w(TAG, "sendResponse failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun cancelServerConnection(device: BluetoothDevice) {
        val server = gattServer ?: return
        if (!hasConnectPermission()) {
            return
        }
        try {
            server.cancelConnection(device)
        } catch (se: SecurityException) {
            Log.w(TAG, "cancelConnection denied", se)
        } catch (e: Exception) {
            Log.w(TAG, "cancelConnection failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun disconnectGattQuietly(gatt: BluetoothGatt) {
        if (!hasConnectPermission()) {
            return
        }
        try {
            gatt.disconnect()
        } catch (se: SecurityException) {
            Log.w(TAG, "gatt.disconnect denied", se)
        } catch (e: Exception) {
            Log.w(TAG, "gatt.disconnect failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGattQuietly(gatt: BluetoothGatt) {
        if (!hasConnectPermission()) {
            return
        }
        try {
            gatt.close()
        } catch (se: SecurityException) {
            Log.w(TAG, "gatt.close denied", se)
        } catch (e: Exception) {
            Log.w(TAG, "gatt.close failed", e)
        }
    }

    private fun disconnectAndCloseGatt(gatt: BluetoothGatt) {
        disconnectGattQuietly(gatt)
        closeGattQuietly(gatt)
    }

    @SuppressLint("MissingPermission")
    private fun closeGattServerQuietly(server: BluetoothGattServer) {
        if (!hasConnectPermission()) {
            return
        }
        try {
            server.clearServices()
            server.close()
        } catch (se: SecurityException) {
            Log.w(TAG, "gattServer.close denied", se)
        } catch (e: Exception) {
            Log.w(TAG, "gattServer.close failed", e)
        }
    }

    private fun bluetoothAdapter(): BluetoothAdapter? {
        return bluetoothManager?.adapter
    }

    private fun getRemoteDeviceSafely(adapter: BluetoothAdapter, address: String): BluetoothDevice? {
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            return null
        }
        return try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String? {
        if (!hasConnectPermission()) {
            return null
        }
        return try {
            device.name
        } catch (_: SecurityException) {
            null
        }
    }

    private fun getOrCreateSessionLocked(address: String): PeerSession {
        return sessions.getOrPut(address) { PeerSession(address = address) }
    }

    private fun markNotifiedConnectedLocked(session: PeerSession): PeerRecordDto? {
        val deviceId = session.deviceId ?: return null
        if (session.notifiedConnectedDeviceId == deviceId) {
            return null
        }
        session.notifiedConnectedDeviceId = deviceId
        deviceToAddress[deviceId] = session.address
        return session.toPeerRecordOrNull()
    }

    private fun clearNotifiedConnectionLocked(session: PeerSession): String? {
        val notifiedId = session.notifiedConnectedDeviceId ?: return null
        session.notifiedConnectedDeviceId = null
        if (deviceToAddress[notifiedId] == session.address) {
            deviceToAddress.remove(notifiedId)
        }
        return notifiedId
    }

    private fun publishPeers() {
        val snapshots = synchronized(lock) {
            sessions.values
                .map { it.toSnapshot() }
                .sortedWith(
                    compareBy<BlePeerSnapshot> { connectionSortRank(it.connectionState) }
                        .thenByDescending { it.rssiDbm }
                        .thenBy { it.address }
                )
        }
        _discoveredPeers.value = snapshots
    }

    private fun connectionSortRank(state: PeerConnectionState): Int {
        return when (state) {
            PeerConnectionState.CONNECTED -> 0
            PeerConnectionState.CONNECTING -> 1
            PeerConnectionState.DISCOVERED -> 2
        }
    }

    private fun nextTransferId(): Int {
        return transferIdCounter.getAndIncrement() and 0xFFFF
    }

    private fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isPermissionGranted(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            isPermissionGranted(Manifest.permission.BLUETOOTH) &&
                isPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun hasAdvertisePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isPermissionGranted(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            isPermissionGranted(Manifest.permission.BLUETOOTH) &&
                isPermissionGranted(Manifest.permission.BLUETOOTH_ADMIN)
        }
    }

    private fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isPermissionGranted(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            isPermissionGranted(Manifest.permission.BLUETOOTH)
        }
    }

    private fun isPermissionGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun handleSecurityException(operation: String, exception: SecurityException) {
        val message = "Bluetooth permission denied for $operation"
        Log.w(TAG, message, exception)
        _lastError.value = message
    }

    private fun clientReassemblerKey(address: String): String = "$address:cli"

    private fun serverReassemblerKey(address: String): String = "$address:srv"

    private fun deviceIdPrefixBytes(deviceId: String): ByteArray {
        val prefix = ByteArray(SERVICE_DATA_PREFIX_BYTES)
        val hexCharsNeeded = SERVICE_DATA_PREFIX_BYTES * 2
        if (deviceId.length >= hexCharsNeeded && isHexPrefix(deviceId, hexCharsNeeded)) {
            for (i in 0 until SERVICE_DATA_PREFIX_BYTES) {
                val hi = hexDigitValue(deviceId[i * 2])
                val lo = hexDigitValue(deviceId[i * 2 + 1])
                prefix[i] = ((hi shl 4) or lo).toByte()
            }
            return prefix
        }
        val utf8 = deviceId.toByteArray(Charsets.UTF_8)
        System.arraycopy(utf8, 0, prefix, 0, minOf(utf8.size, SERVICE_DATA_PREFIX_BYTES))
        return prefix
    }

    private fun isHexPrefix(value: String, length: Int): Boolean {
        for (i in 0 until length) {
            if (hexDigitValue(value[i]) < 0) {
                return false
            }
        }
        return true
    }

    private fun hexDigitValue(ch: Char): Int {
        return when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> -1
        }
    }

    private fun ByteArray.toLowerHex(): String {
        val hexChars = HEX_DIGITS
        val result = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            result[i * 2] = hexChars[v ushr 4]
            result[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(result)
    }

    companion object {
        private const val TAG = "BleTransportManager"
        private const val ATT_OVERHEAD_BYTES = 3
        private const val SERVICE_DATA_PREFIX_BYTES = 8
        private const val DEFAULT_PEER_NAME = "Firefly Peer"
        private const val UNKNOWN_RSSI = -127
        private const val HEX_DIGITS = "0123456789abcdef"
    }
}
