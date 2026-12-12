package com.custom.autosoundwatch

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable

object WatchPrefs {
    const val FILE = "auto_sound_watch_settings"
    const val KEY_MONITORING = "monitoring_enabled"
    const val KEY_WATCH_STATE = "watch_state"
    const val KEY_SENSOR_AVAILABLE = "offbody_sensor_available"

    const val STATE_ON_WRIST = "ON_WRIST"
    const val STATE_OFF_WRIST = "OFF_WRIST"
    const val PATH_WATCH_STATE = "/watch_state"
    const val PATH_WATCH_STATE_SNAPSHOT = "/watch_state_snapshot"
    const val PATH_MONITORING = "/monitoring"
    const val ACTION_UI_UPDATE = "com.custom.autosoundwatch.WATCH_STATE_CHANGED"

    fun preferences(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun currentState(context: Context): String =
        preferences(context).getString(KEY_WATCH_STATE, STATE_ON_WRIST) ?: STATE_ON_WRIST

    fun notifyUi(context: Context) {
        context.sendBroadcast(Intent(ACTION_UI_UPDATE).setPackage(context.packageName))
    }
}

/** Wear OS 6 (API 36) migrated legacy body-sensor access to granular health permissions. */
object WearSensorPermissions {
    const val HEALTH_PERMISSION = "android.permission.health.READ_HEART_RATE"
    private const val WEAR_OS_6_API = 36

    fun sensorPermission(): String = if (Build.VERSION.SDK_INT >= WEAR_OS_6_API) {
        HEALTH_PERMISSION
    } else {
        Manifest.permission.BODY_SENSORS
    }

    fun hasSensorAccess(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, sensorPermission()) ==
            PackageManager.PERMISSION_GRANTED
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
                android.util.Log.w(TAG, "Wear message failed ($path) for ${node.displayName}", error)
            }
        }.onFailure { error ->
            android.util.Log.w(TAG, "Could not send Wear message ($path)", error)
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
                .addOnFailureListener { error -> android.util.Log.w(TAG, "Could not persist watch state", error) }
        }.onFailure { error ->
            android.util.Log.w(TAG, "Could not create watch state snapshot", error)
        }
    }

    private fun sendToConnectedNodes(context: Context, path: String, value: String) {
        runCatching {
            Wearable.getNodeClient(context).connectedNodes
                .addOnSuccessListener { nodes ->
                    nodes.forEach { node -> sendToNode(context, node, path, value) }
                }
                .addOnFailureListener { error ->
                    android.util.Log.w(TAG, "Could not query peers for $path", error)
                }
        }.onFailure { error ->
            android.util.Log.w(TAG, "Wearable services are unavailable for $path", error)
        }
    }
}
