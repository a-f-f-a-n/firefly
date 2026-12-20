package com.firefly.mesh.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.firefly.mesh.FireflyApplication
import com.firefly.mesh.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

class MeshForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var startJob: Job? = null
    private var observeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as FireflyApplication
        return when (intent?.action) {
            ACTION_STOP -> {
                observeJob?.cancel()
                observeJob = null
                startJob?.cancel()
                startJob = null
                app.meshEngineController.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                START_NOT_STICKY
            }

            ACTION_START, null -> {
                ensureNotificationChannel()
                val initialNotification = buildNotification(app.meshEngineController.runtimeState.value)
                if (!promoteToForeground(initialNotification)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (startJob?.isActive != true) {
                    startJob = serviceScope.launch {
                        app.meshEngineController.start()
                    }
                }
                if (observeJob?.isActive != true) {
                    observeJob = serviceScope.launch {
                        app.meshEngineController.runtimeState
                            .distinctUntilChangedBy { it.connectedPeerCount to it.relayEnabled }
                            .collect { state ->
                                val manager = getSystemService(NotificationManager::class.java)
                                manager?.notify(NOTIFICATION_ID, buildNotification(state))
                            }
                    }
                }
                START_STICKY
            }

            else -> START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        observeJob?.cancel()
        startJob?.cancel()
        serviceScope.cancel()
        (application as? FireflyApplication)?.meshEngineController?.stop()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Firefly Mesh Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Maintains local peer-to-peer mesh relay connectivity"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: MeshRuntimeState): Notification {
        val relayLabel = if (state.relayEnabled) "ON" else "OFF"
        val contentText = "Connected peers: ${state.connectedPeerCount} • Relay $relayLabel"

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Firefly Mesh")
            .setContentText(contentText)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun promoteToForeground(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (se: SecurityException) {
            Log.w(TAG, "Unable to start foreground service due to missing permission", se)
            false
        } catch (ise: IllegalStateException) {
            Log.w(TAG, "Unable to start foreground service in current state", ise)
            false
        }
    }

    companion object {
        private const val TAG = "MeshForegroundService"
        const val CHANNEL_ID = "firefly_mesh_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.firefly.mesh.action.START_MESH"
        const val ACTION_STOP = "com.firefly.mesh.action.STOP_MESH"

        fun start(context: Context) {
            val intent = Intent(context, MeshForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, MeshForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (_: IllegalStateException) {
                context.stopService(Intent(context, MeshForegroundService::class.java))
            }
        }
    }
}
