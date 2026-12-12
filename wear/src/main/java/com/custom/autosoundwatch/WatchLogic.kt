package com.custom.autosoundwatch

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.util.Log
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.PutDataMapRequest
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
    const val PATH_WATCH_STATE_SNAPSHOT = "/watch_state_snapshot"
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
    private const val TAG = "AutoSoundWatch"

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
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not apply watch ringer mode; DND access may be missing", error)
        }
    }
}

object WatchWearMessenger {
    private const val TAG = "AutoSoundWatch"

    /** Persists the latest state and sends the required /watch_state message as a fast path. */
    fun sendState(context: Context, value: String) {
        saveStateSnapshot(context, value)
        sendToConnectedNodes(context, WatchPrefs.PATH_WATCH_STATE, value)
    }

    fun sendToPhone(context: Context, path: String, value: String) {
        sendToConnectedNodes(context, path, value)
    }

    fun sendToNode(context: Context, node: Node, path: String, value: String) {
        runCatching {
            Wearable.getMessageClient(context).sendMessage(
                node.id,
                path,
                value.toByteArray(Charsets.UTF_8)
            ).addOnFailureListener { error ->
                Log.w(TAG, "Wear message failed ($path) for ${node.displayName}", error)
            }
        }.onFailure { error ->
            Log.w(TAG, "Could not send Wear message ($path)", error)
        }
    }

    private fun saveStateSnapshot(context: Context, value: String) {
        runCatching {
            val active = WatchPrefs.preferences(context)
                .getBoolean(WatchPrefs.KEY_MONITORING, false)
            val request = PutDataMapRequest.create(WatchPrefs.PATH_WATCH_STATE_SNAPSHOT).apply {
                dataMap.putString("state", value)
                dataMap.putBoolean("monitoring", active)
                dataMap.putLong("updated_at", System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(context).putDataItem(request)
                .addOnFailureListener { error -> Log.w(TAG, "Could not persist watch state", error) }
        }.onFailure { error ->
            Log.w(TAG, "Could not create watch state snapshot", error)
        }
    }

    private fun sendToConnectedNodes(context: Context, path: String, value: String) {
        runCatching {
            Wearable.getNodeClient(context).connectedNodes
                .addOnSuccessListener { nodes ->
                    nodes.forEach { node -> sendToNode(context, node, path, value) }
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Could not query peers for $path", error)
                }
        }.onFailure { error ->
            Log.w(TAG, "Wearable services are unavailable for $path", error)
        }
    }
}
