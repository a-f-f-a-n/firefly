package com.firefly.mesh

import android.app.Application
import android.util.Log
import com.firefly.mesh.ble.BleTransportManager
import com.firefly.mesh.data.DiagnosticsRepository
import com.firefly.mesh.data.GroupRepository
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.MessagingRepository
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.mesh.MeshEngineController
import com.firefly.mesh.mesh.NativeMeshNodeEngine
import com.firefly.mesh.nativebridge.FireflyNative
import com.firefly.mesh.security.AndroidKeystoreKeyWrapper
import com.firefly.mesh.settings.BatteryMonitor
import com.firefly.mesh.settings.SettingsRepository
import com.firefly.mesh.transfer.FileTransferManager
import com.firefly.mesh.wifidirect.WifiDirectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class FireflyApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: FireflyDatabase by lazy {
        FireflyDatabase.getInstance(this)
    }

    val keyWrapper: AndroidKeystoreKeyWrapper by lazy {
        AndroidKeystoreKeyWrapper()
    }

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(this)
    }

    val batteryMonitor: BatteryMonitor by lazy {
        BatteryMonitor(this)
    }

    val diagnosticsRepository: DiagnosticsRepository by lazy {
        DiagnosticsRepository(database)
    }

    val identityRepository: IdentityRepository by lazy {
        IdentityRepository(
            db = database,
            keyWrapper = keyWrapper,
            coreBridge = FireflyNative
        )
    }

    val groupRepository: GroupRepository by lazy {
        GroupRepository(
            db = database,
            keyWrapper = keyWrapper
        )
    }

    val wifiDirectManager: WifiDirectManager by lazy {
        WifiDirectManager(this)
    }

    val fileTransferManager: FileTransferManager by lazy {
        FileTransferManager(
            context = this,
            db = database,
            settingsRepository = settingsRepository,
            scope = applicationScope
        )
    }

    val bleTransportManager: BleTransportManager by lazy {
        BleTransportManager(this)
    }

    val meshEngineController: MeshEngineController by lazy {
        MeshEngineController(
            context = this,
            db = database,
            identityRepository = identityRepository,
            transport = bleTransportManager,
            engine = NativeMeshNodeEngine,
            scope = applicationScope,
            onTick = { bleTransportManager.processDueReconnects() },
            settingsRepository = settingsRepository,
            batteryMonitor = batteryMonitor
        )
    }

    val messagingRepository: MessagingRepository by lazy {
        MessagingRepository(
            db = database,
            meshController = meshEngineController
        )
    }

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            runCatching {
                identityRepository.runStartupRecovery()
            }.onFailure { throwable ->
                Log.w(TAG, "Startup storage recovery failed", throwable)
            }
        }
    }

    companion object {
        private const val TAG = "FireflyApplication"
    }
}
