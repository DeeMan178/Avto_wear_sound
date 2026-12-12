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
        }.onFailure {
            // The user can restart monitoring from the watch UI if Android blocks boot startup.
            WatchPrefs.notifyUi(context)
        }
    }
}
