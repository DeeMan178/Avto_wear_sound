package com.custom.autosoundwatch

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
            }
            "/watch_config" -> applyPhoneConfig(payload)
        }
    }

    private fun startMonitoringFromPhone() {
        if (Build.VERSION.SDK_INT >= 23 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            WatchWearMessenger.sendToPhone(
                this,
                WatchPrefs.PATH_WATCH_STATE,
                "PERMISSION_REQUIRED"
            )
            return
        }

        WatchPrefs.preferences(this).edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, true)
            .apply()
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, WearMonitorService::class.java)
            )
        } catch (_: RuntimeException) {
            WatchPrefs.preferences(this).edit()
                .putBoolean(WatchPrefs.KEY_MONITORING, false)
                .apply()
            WatchWearMessenger.sendToPhone(
                this,
                WatchPrefs.PATH_WATCH_STATE,
                "PERMISSION_REQUIRED"
            )
        }
        WatchPrefs.notifyUi(this)
    }

    private fun stopMonitoringFromPhone() {
        WatchPrefs.preferences(this).edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, false)
            .apply()
        stopService(Intent(this, WearMonitorService::class.java))
        WatchPrefs.notifyUi(this)
    }

    private fun applyPhoneConfig(payload: String) {
        val editor = WatchPrefs.preferences(this).edit()
        payload.split(';').forEach { field ->
            val parts = field.split('=', limit = 2)
            if (parts.size != 2) return@forEach
            val mode = parts[1].trim().lowercase()
            if (mode !in setOf(WatchPrefs.MODE_NORMAL, WatchPrefs.MODE_VIBRATE, WatchPrefs.MODE_SILENT)) {
                return@forEach
            }
            when (parts[0].trim()) {
                "onWrist" -> editor.putString(WatchPrefs.KEY_SOUND_ON_WRIST, mode)
                "offWrist" -> editor.putString(WatchPrefs.KEY_SOUND_OFF_WRIST, mode)
            }
        }
        editor.apply()
        WatchAudioController.applyForState(this, WatchPrefs.currentState(this))
        WatchPrefs.notifyUi(this)
    }
}
