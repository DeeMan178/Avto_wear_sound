package com.custom.autosoundwatch

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import com.google.android.gms.wearable.Wearable

object WatchPrefs {
    const val FILE = "auto_sound_watch_settings"
    const val KEY_MONITORING = "monitoring_enabled"
    const val KEY_WATCH_STATE = "watch_state"
    const val KEY_SENSOR_AVAILABLE = "offbody_sensor_available"
    const val KEY_SOUND_ON_WRIST = "sound_mode_on_wrist"
    const val KEY_SOUND_OFF_WRIST = "sound_mode_off_wrist"

    const val STATE_ON_WRIST = "ON_WRIST"
    const val STATE_OFF_WRIST = "OFF_WRIST"
    const val PATH_WATCH_STATE = "/watch_state"
    const val PATH_MONITORING = "/monitoring"
    const val ACTION_UI_UPDATE = "com.custom.autosoundwatch.WATCH_STATE_CHANGED"

    const val MODE_NORMAL = "normal"
    const val MODE_VIBRATE = "vibrate"
    const val MODE_SILENT = "silent"

    fun preferences(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun currentState(context: Context): String =
        preferences(context).getString(KEY_WATCH_STATE, STATE_ON_WRIST) ?: STATE_ON_WRIST

    fun notifyUi(context: Context) {
        context.sendBroadcast(Intent(ACTION_UI_UPDATE).setPackage(context.packageName))
    }
}

object WatchAudioController {
    fun hasNotificationPolicyAccess(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return manager.isNotificationPolicyAccessGranted
    }

    fun selectedMode(context: Context, state: String): String {
        val prefs = WatchPrefs.preferences(context)
        return if (state == WatchPrefs.STATE_ON_WRIST) {
            prefs.getString(WatchPrefs.KEY_SOUND_ON_WRIST, WatchPrefs.MODE_NORMAL)
        } else {
            prefs.getString(WatchPrefs.KEY_SOUND_OFF_WRIST, WatchPrefs.MODE_SILENT)
        } ?: if (state == WatchPrefs.STATE_ON_WRIST) WatchPrefs.MODE_NORMAL else WatchPrefs.MODE_SILENT
    }

    fun applyForState(context: Context, state: String) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val target = when (selectedMode(context, state)) {
            WatchPrefs.MODE_VIBRATE -> AudioManager.RINGER_MODE_VIBRATE
            WatchPrefs.MODE_SILENT -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        try {
            if (hasNotificationPolicyAccess(context) || target == AudioManager.RINGER_MODE_NORMAL) {
                audio.ringerMode = target
            }
        } catch (_: SecurityException) {
            // Ringer mode cannot be changed until the user grants notification-policy access.
        }
    }
}

object WatchWearMessenger {
    fun sendState(context: Context, value: String) {
        runCatching {
            Wearable.getNodeClient(context).connectedNodes
                .addOnSuccessListener { nodes ->
                    val client = Wearable.getMessageClient(context)
                    nodes.forEach { node ->
                        client.sendMessage(
                            node.id,
                            WatchPrefs.PATH_WATCH_STATE,
                            value.toByteArray(Charsets.UTF_8)
                        )
                    }
                }
        }
    }

    fun sendToPhone(context: Context, path: String, value: String) {
        sendStateOnPath(context, path, value)
    }

    private fun sendStateOnPath(context: Context, path: String, value: String) {
        runCatching {
            Wearable.getNodeClient(context).connectedNodes
                .addOnSuccessListener { nodes ->
                    val client = Wearable.getMessageClient(context)
                    nodes.forEach { node ->
                        client.sendMessage(node.id, path, value.toByteArray(Charsets.UTF_8))
                    }
                }
        }
    }
}
