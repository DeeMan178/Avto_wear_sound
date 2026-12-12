package com.custom.autosoundwatch

import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

class WatchCommandListenerService : WearableListenerService() {
    override fun onMessageReceived(messageEvent: MessageEvent) {
        val payload = messageEvent.data.toString(Charsets.UTF_8)
        when (messageEvent.path) {
            WatchPrefs.PATH_MONITORING -> when (payload) {
                "START" -> startMonitoringFromPhone()
                "STOP" -> stopMonitoringFromPhone()
                "SYNC" -> sendCurrentStatus()
            }
        }
    }

    private fun startMonitoringFromPhone() {
        if (!WearSensorPermissions.hasSensorAccess(this)) {
            WatchPrefs.preferences(this).edit()
                .putBoolean(WatchPrefs.KEY_MONITORING, false)
                .apply()
            WatchWearMessenger.sendToPhone(
                this,
                WatchPrefs.PATH_WATCH_STATE,
                "PERMISSION_REQUIRED"
            )
            WatchPrefs.notifyUi(this)
            return
        }

        WatchPrefs.preferences(this).edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, true)
            .putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
            .apply()
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, WearMonitorService::class.java)
            )
        } catch (error: RuntimeException) {
            WatchPrefs.preferences(this).edit()
                .putBoolean(WatchPrefs.KEY_MONITORING, false)
                .apply()
            val status = if (Build.VERSION.SDK_INT >= 31 &&
                error.javaClass.simpleName == "ForegroundServiceStartNotAllowedException"
            ) "START_FROM_WATCH" else "START_FAILED"
            WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, status)
        }
        WatchPrefs.notifyUi(this)
    }

    private fun stopMonitoringFromPhone() {
        val prefs = WatchPrefs.preferences(this)
        prefs.edit().putBoolean(WatchPrefs.KEY_MONITORING, false).apply()
        WatchWearMessenger.sendState(this, WatchPrefs.currentState(this))
        stopService(Intent(this, WearMonitorService::class.java))
        WatchWearMessenger.sendToPhone(
            this,
            WatchPrefs.PATH_WATCH_STATE,
            "MONITORING_STOPPED"
        )
        WatchPrefs.notifyUi(this)
    }

    private fun sendCurrentStatus() {
        val prefs = WatchPrefs.preferences(this)
        val monitoring = prefs.getBoolean(WatchPrefs.KEY_MONITORING, false)
        val sensorAvailable = prefs.getBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
        when {
            monitoring && sensorAvailable -> {
                WatchWearMessenger.sendToPhone(
                    this,
                    WatchPrefs.PATH_WATCH_STATE,
                    "MONITORING_STARTED"
                )
                WatchWearMessenger.sendState(this, WatchPrefs.currentState(this))
            }
            monitoring -> WatchWearMessenger.sendToPhone(
                this,
                WatchPrefs.PATH_WATCH_STATE,
                "SENSOR_UNAVAILABLE"
            )
            else -> WatchWearMessenger.sendToPhone(
                this,
                WatchPrefs.PATH_WATCH_STATE,
                "WATCH_IDLE"
            )
        }
    }

}
