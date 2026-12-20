package com.firefly.mesh.wifidirect

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.os.Parcelable
import androidx.core.content.ContextCompat
import com.firefly.mesh.transfer.WifiDirectConnectionUi
import com.firefly.mesh.transfer.WifiDirectPeerUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class WifiDirectManager(context: Context) {
    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false

    private val _peersFlow = MutableStateFlow<List<WifiDirectPeerUi>>(emptyList())
    val peersFlow: StateFlow<List<WifiDirectPeerUi>> = _peersFlow.asStateFlow()

    private val _connectionFlow = MutableStateFlow(WifiDirectConnectionUi())
    val connectionFlow: StateFlow<WifiDirectConnectionUi> = _connectionFlow.asStateFlow()

    private val intentFilter = IntentFilter().apply {
        addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> handleStateChanged(intent)
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> handleConnectionChanged(intent)
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> handleThisDeviceChanged(intent)
            }
        }
    }

    fun start() {
        if (receiverRegistered) return
        val p2pManager = manager
        if (p2pManager == null) {
            _connectionFlow.update {
                it.copy(
                    isEnabled = false,
                    isDiscovering = false,
                    lastError = "Wi-Fi Direct not supported on this device"
                )
            }
            return
        }

        channel = p2pManager.initialize(appContext, Looper.getMainLooper(), null)
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            intentFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true

        if (hasRequiredPermission()) {
            requestPeers()
            requestConnectionInfo()
        }
    }

    fun stop() {
        if (receiverRegistered) {
            try {
                appContext.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Receiver already unregistered.
            }
            receiverRegistered = false
        }
        val activeChannel = channel
        if (activeChannel != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            try {
                activeChannel.close()
            } catch (_: Exception) {
                // Ignore close failures during teardown.
            }
        }
        channel = null
        _connectionFlow.update { it.copy(isDiscovering = false) }
    }

    fun discoverPeers() {
        val p2pManager = manager
        val activeChannel = channel
        if (p2pManager == null) {
            _connectionFlow.update { it.copy(lastError = "Wi-Fi Direct not supported on this device") }
            return
        }
        if (activeChannel == null) {
            _connectionFlow.update { it.copy(lastError = "Wi-Fi Direct manager not started") }
            return
        }
        if (!hasRequiredPermission()) {
            _connectionFlow.update {
                it.copy(
                    isDiscovering = false,
                    lastError = missingPermissionMessage()
                )
            }
            return
        }

        try {
            p2pManager.discoverPeers(
                activeChannel,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        _connectionFlow.update {
                            it.copy(isDiscovering = true, lastError = null)
                        }
                    }

                    override fun onFailure(reason: Int) {
                        _connectionFlow.update {
                            it.copy(
                                isDiscovering = false,
                                lastError = "Peer discovery failed: ${reasonLabel(reason)}"
                            )
                        }
                    }
                }
            )
        } catch (_: SecurityException) {
            _connectionFlow.update {
                it.copy(isDiscovering = false, lastError = missingPermissionMessage())
            }
        }
    }

    fun connect(deviceAddress: String) {
        val cleanAddress = deviceAddress.trim()
        if (cleanAddress.isEmpty()) {
            _connectionFlow.update { it.copy(lastError = "Invalid peer device address") }
            return
        }
        val p2pManager = manager
        val activeChannel = channel
        if (p2pManager == null) {
            _connectionFlow.update { it.copy(lastError = "Wi-Fi Direct not supported on this device") }
            return
        }
        if (activeChannel == null) {
            _connectionFlow.update { it.copy(lastError = "Wi-Fi Direct manager not started") }
            return
        }
        if (!hasRequiredPermission()) {
            _connectionFlow.update { it.copy(lastError = missingPermissionMessage()) }
            return
        }

        val config = WifiP2pConfig().apply {
            this.deviceAddress = cleanAddress
            wps.setup = WpsInfo.PBC
        }

        try {
            p2pManager.connect(
                activeChannel,
                config,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        _connectionFlow.update { it.copy(lastError = null) }
                    }

                    override fun onFailure(reason: Int) {
                        _connectionFlow.update {
                            it.copy(lastError = "Connection failed: ${reasonLabel(reason)}")
                        }
                    }
                }
            )
        } catch (_: SecurityException) {
            _connectionFlow.update { it.copy(lastError = missingPermissionMessage()) }
        }
    }

    fun disconnect() {
        val p2pManager = manager ?: return
        val activeChannel = channel ?: return
        val listener = object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                _connectionFlow.update {
                    it.copy(
                        isConnected = false,
                        isGroupOwner = false,
                        groupOwnerAddress = null,
                        lastError = null
                    )
                }
            }

            override fun onFailure(reason: Int) {
                _connectionFlow.update {
                    it.copy(lastError = "Disconnect failed: ${reasonLabel(reason)}")
                }
            }
        }
        try {
            if (_connectionFlow.value.isConnected) {
                p2pManager.removeGroup(activeChannel, listener)
            } else {
                p2pManager.cancelConnect(activeChannel, listener)
            }
        } catch (_: SecurityException) {
            _connectionFlow.update { it.copy(lastError = missingPermissionMessage()) }
        }
    }

    private fun handleStateChanged(intent: Intent) {
        val state = intent.getIntExtra(
            WifiP2pManager.EXTRA_WIFI_STATE,
            WifiP2pManager.WIFI_P2P_STATE_DISABLED
        )
        val enabled = state == WifiP2pManager.WIFI_P2P_STATE_ENABLED
        if (!enabled) {
            _peersFlow.value = emptyList()
            _connectionFlow.update {
                it.copy(
                    isEnabled = false,
                    isDiscovering = false,
                    isConnected = false,
                    isGroupOwner = false,
                    groupOwnerAddress = null
                )
            }
        } else {
            _connectionFlow.update { it.copy(isEnabled = true) }
        }
    }

    private fun handleConnectionChanged(intent: Intent) {
        val info = getParcelableExtraCompat(
            intent,
            WifiP2pManager.EXTRA_WIFI_P2P_INFO,
            WifiP2pInfo::class.java
        )
        if (info != null) {
            updateConnectionInfo(info)
        }
        requestConnectionInfo()
        requestPeers()
    }

    private fun handleThisDeviceChanged(intent: Intent) {
        getParcelableExtraCompat(
            intent,
            WifiP2pManager.EXTRA_WIFI_P2P_DEVICE,
            WifiP2pDevice::class.java
        )
    }

    private fun requestPeers() {
        val p2pManager = manager ?: return
        val activeChannel = channel ?: return
        if (!hasRequiredPermission()) return

        try {
            p2pManager.requestPeers(activeChannel) { peerList ->
                val mapped = peerList.deviceList.map { device ->
                    WifiDirectPeerUi(
                        deviceAddress = device.deviceAddress.orEmpty(),
                        deviceName = device.deviceName.orEmpty().ifBlank {
                            device.deviceAddress.orEmpty()
                        },
                        status = device.status,
                        isConnected = device.status == WifiP2pDevice.CONNECTED
                    )
                }.sortedWith(compareByDescending<WifiDirectPeerUi> { it.isConnected }.thenBy { it.deviceName })
                _peersFlow.value = mapped
            }
        } catch (_: SecurityException) {
            _connectionFlow.update { it.copy(lastError = missingPermissionMessage()) }
        }
    }

    private fun requestConnectionInfo() {
        val p2pManager = manager ?: return
        val activeChannel = channel ?: return
        try {
            p2pManager.requestConnectionInfo(activeChannel) { info ->
                if (info != null) {
                    updateConnectionInfo(info)
                }
            }
        } catch (_: SecurityException) {
            _connectionFlow.update { it.copy(lastError = missingPermissionMessage()) }
        }
    }

    private fun updateConnectionInfo(info: WifiP2pInfo) {
        _connectionFlow.update {
            it.copy(
                isConnected = info.groupFormed,
                isGroupOwner = info.groupFormed && info.isGroupOwner,
                groupOwnerAddress = if (info.groupFormed) info.groupOwnerAddress?.hostAddress else null,
                lastError = if (info.groupFormed) null else it.lastError
            )
        }
    }

    private fun hasRequiredPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(appContext, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun missingPermissionMessage(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "Nearby Wi-Fi Devices permission required"
        } else {
            "Location permission required for Wi-Fi Direct"
        }
    }

    private fun reasonLabel(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "Wi-Fi Direct unsupported"
        WifiP2pManager.BUSY -> "Wi-Fi Direct busy"
        WifiP2pManager.ERROR -> "Internal error"
        else -> "Error code $reason"
    }

    private fun <T : Parcelable> getParcelableExtraCompat(
        intent: Intent,
        key: String,
        clazz: Class<T>
    ): T? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, clazz)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(key)
        }
    }
}
