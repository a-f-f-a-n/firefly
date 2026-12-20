package com.firefly.mesh

import android.app.Application
import android.util.Log
import com.firefly.mesh.data.IdentityRepository
import com.firefly.mesh.data.db.FireflyDatabase
import com.firefly.mesh.nativebridge.FireflyNative
import com.firefly.mesh.security.AndroidKeystoreKeyWrapper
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

    val identityRepository: IdentityRepository by lazy {
        IdentityRepository(
            db = database,
            keyWrapper = keyWrapper,
            coreBridge = FireflyNative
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
