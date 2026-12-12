package com.custom.autosoundwatch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!WatchPrefs.preferences(context).getBoolean(WatchPrefs.KEY_MONITORING, false)) return

        runCatching {
            val serviceIntent = Intent(context, WearMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                ContextCompat.startForegroundService(context, serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        }.onFailure { error ->
            // Newer Wear OS versions can block health foreground-service starts from boot.
            WatchPrefs.preferences(context).edit()
                .putBoolean(WatchPrefs.KEY_MONITORING, false)
                .putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
                .apply()
            val status = if (Build.VERSION.SDK_INT >= 31 &&
                error.javaClass.simpleName == "ForegroundServiceStartNotAllowedException"
            ) "START_FROM_WATCH" else "START_FAILED"
            WatchWearMessenger.sendToPhone(context, WatchPrefs.PATH_WATCH_STATE, status)
            WatchPrefs.notifyUi(context)
        }
    }
}
