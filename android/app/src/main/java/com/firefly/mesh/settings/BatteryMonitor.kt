package com.firefly.mesh.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class BatteryMonitor(private val context: Context) {
    private val _batteryStatus = MutableStateFlow(readInitialBatteryStatus())
    val batteryStatus: StateFlow<BatteryStatus> = _batteryStatus.asStateFlow()

    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                _batteryStatus.value = parseBatteryIntent(intent)
            }
        }
    }

    fun start() = synchronized(this) {
        if (registered) return
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (sticky != null) {
            _batteryStatus.value = parseBatteryIntent(sticky)
        }
        registered = true
    }

    fun stop() = synchronized(this) {
        if (!registered) return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was already unregistered.
        } finally {
            registered = false
        }
    }

    private fun readInitialBatteryStatus(): BatteryStatus {
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return parseBatteryIntent(sticky)
    }

    private fun parseBatteryIntent(intent: Intent?): BatteryStatus {
        if (intent == null) {
            return BatteryStatus(levelPercent = 100, isCharging = false, isUnknown = true)
        }
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        if (level < 0 || scale <= 0) {
            return BatteryStatus(levelPercent = 100, isCharging = isCharging, isUnknown = true)
        }
        val percent = ((level.toLong() * 100L) / scale.toLong()).toInt().coerceIn(0, 100)
        return BatteryStatus(
            levelPercent = percent,
            isCharging = isCharging,
            isUnknown = false
        )
    }
}
