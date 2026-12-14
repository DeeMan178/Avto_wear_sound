package com.custom.autosoundwatch

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.TimeUnit

object PhonePrefs {
    const val FILE = "auto_sound_watch_settings"

    const val KEY_MONITORING = "monitoring_enabled"
    const val KEY_WATCH_CONNECTED = "watch_connected"
    const val KEY_WATCH_RUNNING = "watch_monitor_running"
    const val KEY_WATCH_STATE = "watch_state"
    const val KEY_WATCH_ERROR = "watch_error"
    const val KEY_LAST_WATCH_SNAPSHOT_AT = "last_watch_snapshot_at"
    const val KEY_APPLIED_STATE = "applied_state"

    const val KEY_RING_ON = "phone_ring_on_wrist"
    const val KEY_NOTIFICATION_ON = "phone_notification_on_wrist"
    const val KEY_RING_OFF = "phone_ring_off_wrist"
    const val KEY_NOTIFICATION_OFF = "phone_notification_off_wrist"
    const val KEY_DELAY_SECONDS = "switch_delay_seconds"
    const val KEY_VIBRATE_AT_ZERO = "vibrate_at_zero"
    const val KEY_MODE_CHANGE_SOUND = "mode_change_sound"
    const val KEY_MODE_CHANGE_VIBRATION = "mode_change_vibration"
    const val KEY_STATE_SOURCE = "state_source"
    const val KEY_RESTORE_ON_DISCONNECT = "restore_on_disconnect"

    const val STATE_SOURCE_WEAR_SENSOR = "wear_sensor"
    const val STATE_SOURCE_SAMSUNG_CMC = "samsung_cmc_logcat"

    const val WATCH_ERROR_LOGCAT_PERMISSION = "logcat_permission"
    const val WATCH_ERROR_LOGCAT_START_FAILED = "logcat_start_failed"

    const val SIGNAL_OFF = "off"
    const val SIGNAL_BEEP = "beep"
    const val SIGNAL_DOUBLE_BEEP = "double_beep"
    const val SIGNAL_CHIME = "chime"
    const val SIGNAL_SHORT_VIBRATION = "short_vibration"
    const val SIGNAL_DOUBLE_VIBRATION = "double_vibration"
    const val SIGNAL_LONG_VIBRATION = "long_vibration"

    const val KEY_ORIGINAL_SAVED = "original_sound_saved"
    const val KEY_ORIGINAL_RING = "original_ring_volume"
    const val KEY_ORIGINAL_NOTIFICATION = "original_notification_volume"
    const val KEY_ORIGINAL_MEDIA = "original_media_volume"
    const val KEY_ORIGINAL_RINGER_MODE = "original_ringer_mode"

    const val STATE_ON_WRIST = "ON_WRIST"
    const val STATE_OFF_WRIST = "OFF_WRIST"
    const val PATH_WATCH_STATE = "/watch_state"
    const val PATH_WATCH_STATE_SNAPSHOT = "/watch_state_snapshot"
    const val PATH_MONITORING = "/monitoring"
    const val ACTION_UI_UPDATE = "com.custom.autosoundwatch.STATE_CHANGED"

    fun preferences(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun defaultState(context: Context): String =
        preferences(context).getString(KEY_WATCH_STATE, STATE_ON_WRIST) ?: STATE_ON_WRIST

    fun notifyUi(context: Context) {
        context.sendBroadcast(Intent(ACTION_UI_UPDATE).setPackage(context.packageName))
    }
}

object PhoneAudioController {
    private const val TAG = "AutoSoundWatch"

    fun hasNotificationPolicyAccess(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return manager.isNotificationPolicyAccessGranted
    }

    fun profilesNeedNotificationPolicyAccess(context: Context): Boolean {
        val prefs = PhonePrefs.preferences(context)
        return prefs.getInt(PhonePrefs.KEY_RING_ON, 0) == 0 ||
            prefs.getInt(PhonePrefs.KEY_RING_OFF, 80) == 0
    }

    fun captureOriginalIfNeeded(context: Context) {
        val prefs = PhonePrefs.preferences(context)
        if (prefs.getBoolean(PhonePrefs.KEY_ORIGINAL_SAVED, false)) return

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        prefs.edit()
            .putInt(PhonePrefs.KEY_ORIGINAL_RING, audio.getStreamVolume(AudioManager.STREAM_RING))
            .putInt(
                PhonePrefs.KEY_ORIGINAL_NOTIFICATION,
                audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            )
            .putInt(PhonePrefs.KEY_ORIGINAL_MEDIA, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
            .putInt(PhonePrefs.KEY_ORIGINAL_RINGER_MODE, audio.ringerMode)
            .putBoolean(PhonePrefs.KEY_ORIGINAL_SAVED, true)
            .apply()
    }

    fun applyProfile(context: Context, state: String) {
        val prefs = PhonePrefs.preferences(context)
        val onWrist = state == PhonePrefs.STATE_ON_WRIST
        val ringPercent = prefs.getInt(
            if (onWrist) PhonePrefs.KEY_RING_ON else PhonePrefs.KEY_RING_OFF,
            if (onWrist) 0 else 80
        ).coerceIn(0, 100)
        val notificationPercent = prefs.getInt(
            if (onWrist) PhonePrefs.KEY_NOTIFICATION_ON else PhonePrefs.KEY_NOTIFICATION_OFF,
            if (onWrist) 0 else 80
        ).coerceIn(0, 100)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        safeAudioOperation("set ring volume") {
            setPercent(audio, AudioManager.STREAM_RING, ringPercent)
        }
        safeAudioOperation("set notification volume") {
            setPercent(audio, AudioManager.STREAM_NOTIFICATION, notificationPercent)
        }

        val requestedMode = when {
            ringPercent > 0 -> AudioManager.RINGER_MODE_NORMAL
            prefs.getBoolean(PhonePrefs.KEY_VIBRATE_AT_ZERO, false) -> AudioManager.RINGER_MODE_VIBRATE
            else -> AudioManager.RINGER_MODE_SILENT
        }
        try {
            if (hasNotificationPolicyAccess(context) || requestedMode == AudioManager.RINGER_MODE_NORMAL) {
                audio.ringerMode = requestedMode
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not apply phone ringer mode", error)
            // The profile volumes are still applied. Ringer-mode changes require DND access.
        }
    }

    fun restoreOriginal(context: Context) {
        val prefs = PhonePrefs.preferences(context)
        if (!prefs.getBoolean(PhonePrefs.KEY_ORIGINAL_SAVED, false)) return

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        safeAudioOperation("restore ring volume") {
            setVolumeIndex(audio, AudioManager.STREAM_RING, prefs.getInt(PhonePrefs.KEY_ORIGINAL_RING, 0))
        }
        safeAudioOperation("restore notification volume") {
            setVolumeIndex(
                audio,
                AudioManager.STREAM_NOTIFICATION,
                prefs.getInt(PhonePrefs.KEY_ORIGINAL_NOTIFICATION, 0)
            )
        }
        safeAudioOperation("restore media volume") {
            setVolumeIndex(audio, AudioManager.STREAM_MUSIC, prefs.getInt(PhonePrefs.KEY_ORIGINAL_MEDIA, 0))
        }
        try {
            val mode = prefs.getInt(
                PhonePrefs.KEY_ORIGINAL_RINGER_MODE,
                AudioManager.RINGER_MODE_NORMAL
            )
            if (hasNotificationPolicyAccess(context) || mode == AudioManager.RINGER_MODE_NORMAL) {
                audio.ringerMode = mode
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not restore phone ringer mode", error)
            // Restoring stream volumes remains useful even without notification-policy access.
        }

        prefs.edit()
            .putBoolean(PhonePrefs.KEY_ORIGINAL_SAVED, false)
            .remove(PhonePrefs.KEY_APPLIED_STATE)
            .apply()
    }

    fun streamPercent(context: Context, stream: Int): Int {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        return (audio.getStreamVolume(stream) * 100f / max).toInt().coerceIn(0, 100)
    }

    fun setStreamPercent(context: Context, stream: Int, percent: Int) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        safeAudioOperation("set manual stream volume") {
            setPercent(audio, stream, percent.coerceIn(0, 100))
        }
    }

    private fun safeAudioOperation(operation: String, block: () -> Unit) {
        runCatching(block).onFailure { error ->
            Log.w(TAG, "Could not $operation", error)
        }
    }

    private fun setPercent(audio: AudioManager, stream: Int, percent: Int) {
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        val index = ((percent.coerceIn(0, 100) / 100f) * max).toInt().coerceIn(0, max)
        setVolumeIndex(audio, stream, index)
    }

    private fun setVolumeIndex(audio: AudioManager, stream: Int, index: Int) {
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        audio.setStreamVolume(stream, index.coerceIn(0, max), 0)
    }
}

object PhoneWearMessenger {
    private const val TAG = "AutoSoundWatch"

    fun sendMonitoring(context: Context, enabled: Boolean) {
        sendToConnectedNodes(
            context,
            PhonePrefs.PATH_MONITORING,
            if (enabled) "START" else "STOP"
        )
    }

    fun sendToNode(context: Context, node: Node, path: String, payload: String) {
        runCatching {
            Wearable.getMessageClient(context).sendMessage(
                node.id,
                path,
                payload.toByteArray(Charsets.UTF_8)
            ).addOnFailureListener { error ->
                Log.w(TAG, "Wear message failed ($path) for ${node.displayName}", error)
            }
        }.onFailure { error ->
            Log.w(TAG, "Could not send Wear message ($path)", error)
        }
    }

    fun refreshConnection(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            Wearable.getNodeClient(appContext).connectedNodes
                .addOnSuccessListener { nodes ->
                    PhoneStateCoordinator.onConnectionSnapshot(appContext, nodes)
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Could not query connected Wear devices", error)
                }
        }.onFailure { error ->
            Log.w(TAG, "Wearable services are unavailable", error)
        }
        refreshLatestWatchSnapshot(appContext)
    }

    private fun refreshLatestWatchSnapshot(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            Wearable.getDataClient(appContext).getDataItems()
                .addOnSuccessListener { items ->
                    try {
                        for (item in items) {
                            if (item.uri.path != PhonePrefs.PATH_WATCH_STATE_SNAPSHOT) continue
                            val map = DataMapItem.fromDataItem(item).dataMap
                            val state = map.getString("state") ?: continue
                            PhoneStateCoordinator.receiveWatchSnapshot(
                                appContext,
                                state,
                                map.getBoolean("monitoring", false),
                                map.getLong("updated_at", 0L)
                            )
                        }
                    } catch (error: RuntimeException) {
                        Log.w(TAG, "Could not read saved watch status", error)
                    } finally {
                        items.release()
                    }
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Could not query saved watch status", error)
                }
        }.onFailure { error ->
            Log.w(TAG, "Wearable data service is unavailable", error)
        }
    }

    private fun sendToConnectedNodes(context: Context, path: String, payload: String) {
        runCatching {
            Wearable.getNodeClient(context).connectedNodes
                .addOnSuccessListener { nodes ->
                    nodes.forEach { node -> sendToNode(context, node, path, payload) }
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Could not query peers for $path", error)
                }
        }.onFailure { error ->
            Log.w(TAG, "Wearable services are unavailable for $path", error)
        }
    }
}

object PhoneStateCoordinator {
    private const val MONITOR_START_RESPONSE_TIMEOUT_MS = 15_000L
    private const val PROFILE_APPLY_WORK_NAME = "apply_phone_profile_for_watch_state"
    private const val TAG = "AutoSoundWatch"
    private val handler = Handler(Looper.getMainLooper())
    private val profileApplyLock = Any()
    private var pendingTask: Runnable? = null
    private var startResponseTimeout: Runnable? = null

    fun startMonitoring(context: Context) {
        val appContext = context.applicationContext
        val prefs = PhonePrefs.preferences(appContext)
        val useCmcLogcat = stateSource(appContext) == PhonePrefs.STATE_SOURCE_SAMSUNG_CMC
        cancelPending(appContext)
        cancelStartResponseTimeout()

        if (useCmcLogcat && !CmcLogcatListenerService.hasReadLogsPermission(appContext)) {
            appContext.stopService(Intent(appContext, CmcLogcatListenerService::class.java))
            PhoneWearMessenger.sendMonitoring(appContext, false)
            prefs.edit()
                .putBoolean(PhonePrefs.KEY_MONITORING, true)
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                .putString(PhonePrefs.KEY_WATCH_ERROR, PhonePrefs.WATCH_ERROR_LOGCAT_PERMISSION)
                .apply()
            PhonePrefs.notifyUi(appContext)
            return
        }

        val currentState = PhonePrefs.defaultState(appContext)
        synchronized(profileApplyLock) {
            PhoneAudioController.captureOriginalIfNeeded(appContext)
            prefs.edit()
                .putBoolean(PhonePrefs.KEY_MONITORING, true)
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                .remove(PhonePrefs.KEY_WATCH_ERROR)
                .apply()
            PhoneAudioController.applyProfile(appContext, currentState)
            prefs.edit().putString(PhonePrefs.KEY_APPLIED_STATE, currentState).apply()
        }

        if (useCmcLogcat) {
            PhoneWearMessenger.sendMonitoring(appContext, false)
            startCmcLogcatListener(appContext)
        } else {
            appContext.stopService(Intent(appContext, CmcLogcatListenerService::class.java))
            PhoneWearMessenger.sendMonitoring(appContext, true)
            PhoneWearMessenger.refreshConnection(appContext)
            scheduleStartResponseTimeout(appContext)
        }
        PhonePrefs.notifyUi(appContext)
    }

    fun stopMonitoring(context: Context) {
        val appContext = context.applicationContext
        val prefs = PhonePrefs.preferences(appContext)
        cancelPending(appContext)
        cancelStartResponseTimeout()
        synchronized(profileApplyLock) {
            prefs.edit()
                .putBoolean(PhonePrefs.KEY_MONITORING, false)
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                .remove(PhonePrefs.KEY_WATCH_ERROR)
                .apply()
            if (prefs.getBoolean(PhonePrefs.KEY_RESTORE_ON_DISCONNECT, true)) {
                PhoneAudioController.restoreOriginal(appContext)
            }
        }
        appContext.stopService(Intent(appContext, CmcLogcatListenerService::class.java))
        PhoneWearMessenger.sendMonitoring(appContext, false)
        PhonePrefs.notifyUi(appContext)
    }

    fun receiveWatchState(context: Context, state: String) {
        receiveStateFromSource(context, state, PhonePrefs.STATE_SOURCE_WEAR_SENSOR)
    }

    fun receiveCmcLogcatState(context: Context, state: String) {
        receiveStateFromSource(context, state, PhonePrefs.STATE_SOURCE_SAMSUNG_CMC)
    }

    private fun receiveStateFromSource(context: Context, state: String, source: String) {
        if (state != PhonePrefs.STATE_ON_WRIST && state != PhonePrefs.STATE_OFF_WRIST) return
        val appContext = context.applicationContext
        if (dispatchToMain { receiveStateFromSource(appContext, state, source) }) return
        val prefs = PhonePrefs.preferences(appContext)
        if (stateSource(appContext) != source) return

        cancelStartResponseTimeout()
        synchronized(profileApplyLock) {
            prefs.edit()
                .putString(PhonePrefs.KEY_WATCH_STATE, state)
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, true)
                .remove(PhonePrefs.KEY_WATCH_ERROR)
                .apply()
        }

        if (prefs.getBoolean(PhonePrefs.KEY_MONITORING, false)) {
            val appliedState = prefs.getString(PhonePrefs.KEY_APPLIED_STATE, null)
            if (state == appliedState) {
                cancelPending(appContext)
            } else {
                cancelPending(appContext)
                val delayMillis = prefs.getInt(PhonePrefs.KEY_DELAY_SECONDS, 3)
                    .coerceIn(0, 300) * 1_000L
                // WorkManager survives process death; the Handler remains the low-latency fast path.
                enqueueProfileApply(appContext, state, delayMillis)
                val task = Runnable {
                    applyProfileIfCurrent(appContext, state)
                    pendingTask = null
                    cancelPersistentProfileApply(appContext)
                    PhonePrefs.notifyUi(appContext)
                }
                pendingTask = task
                if (delayMillis == 0L) task.run() else handler.postDelayed(task, delayMillis)
            }
        } else {
            cancelPending(appContext)
        }
        PhonePrefs.notifyUi(appContext)
    }

    fun markCmcLogcatStarted(context: Context) {
        val appContext = context.applicationContext
        val prefs = PhonePrefs.preferences(appContext)
        if (!prefs.getBoolean(PhonePrefs.KEY_MONITORING, false) ||
            stateSource(appContext) != PhonePrefs.STATE_SOURCE_SAMSUNG_CMC
        ) return
        prefs.edit()
            .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, true)
            .remove(PhonePrefs.KEY_WATCH_ERROR)
            .apply()
        PhonePrefs.notifyUi(appContext)
    }

    fun markCmcLogcatFailed(context: Context, error: String) {
        val appContext = context.applicationContext
        val prefs = PhonePrefs.preferences(appContext)
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) return
        prefs.edit()
            .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
            .putString(PhonePrefs.KEY_WATCH_ERROR, error)
            .apply()
        PhonePrefs.notifyUi(appContext)
    }

    fun markCmcLogcatStopped(context: Context) {
        val appContext = context.applicationContext
        val prefs = PhonePrefs.preferences(appContext)
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) return
        val monitoring = prefs.getBoolean(PhonePrefs.KEY_MONITORING, false)
        val existingError = prefs.getString(PhonePrefs.KEY_WATCH_ERROR, null)
        val editor = prefs.edit().putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
        if (monitoring && existingError == null) {
            editor.putString(PhonePrefs.KEY_WATCH_ERROR, PhonePrefs.WATCH_ERROR_LOGCAT_START_FAILED)
        } else if (!monitoring) {
            editor.remove(PhonePrefs.KEY_WATCH_ERROR)
        }
        editor.apply()
        PhonePrefs.notifyUi(appContext)
    }

    fun applyProfileIfCurrent(context: Context, state: String): Boolean {
        if (state != PhonePrefs.STATE_ON_WRIST && state != PhonePrefs.STATE_OFF_WRIST) return false
        val appContext = context.applicationContext
        var profileChanged = false
        synchronized(profileApplyLock) {
            val prefs = PhonePrefs.preferences(appContext)
            if (!prefs.getBoolean(PhonePrefs.KEY_MONITORING, false) ||
                !prefs.getBoolean(PhonePrefs.KEY_WATCH_RUNNING, false) ||
                prefs.getString(PhonePrefs.KEY_WATCH_STATE, null) != state ||
                prefs.getString(PhonePrefs.KEY_APPLIED_STATE, null) == state
            ) return false

            val previousAppliedState = prefs.getString(PhonePrefs.KEY_APPLIED_STATE, null)
            PhoneAudioController.captureOriginalIfNeeded(appContext)
            PhoneAudioController.applyProfile(appContext, state)
            prefs.edit().putString(PhonePrefs.KEY_APPLIED_STATE, state).apply()
            profileChanged = previousAppliedState != null && previousAppliedState != state
        }
        if (profileChanged) ModeChangeNotifier.notifyProfileChanged(appContext, state)
        return true
    }

    fun refreshConnection(context: Context) {
        val appContext = context.applicationContext
        if (stateSource(appContext) == PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) return
        PhoneWearMessenger.refreshConnection(appContext)
    }

    fun retryWatchStart(context: Context) {
        val appContext = context.applicationContext
        val prefs = PhonePrefs.preferences(appContext)
        if (!prefs.getBoolean(PhonePrefs.KEY_MONITORING, false)) return
        cancelStartResponseTimeout()

        if (stateSource(appContext) == PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) {
            if (!CmcLogcatListenerService.hasReadLogsPermission(appContext)) {
                markCmcLogcatFailed(appContext, PhonePrefs.WATCH_ERROR_LOGCAT_PERMISSION)
                return
            }
            startCmcLogcatListener(appContext)
            PhonePrefs.notifyUi(appContext)
            return
        }

        cancelPending(appContext)
        synchronized(profileApplyLock) {
            prefs.edit()
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                .remove(PhonePrefs.KEY_WATCH_ERROR)
                .apply()
        }
        PhoneWearMessenger.refreshConnection(appContext)
        scheduleStartResponseTimeout(appContext)
        PhonePrefs.notifyUi(appContext)
    }

    fun onConnectionSnapshot(context: Context, nodes: List<Node>) {
        val appContext = context.applicationContext
        if (dispatchToMain { onConnectionSnapshot(appContext, nodes.toList()) }) return
        val prefs = PhonePrefs.preferences(appContext)
        val wasConnected = prefs.getBoolean(PhonePrefs.KEY_WATCH_CONNECTED, false)
        val wasRunning = prefs.getBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)

        if (nodes.isEmpty()) {
            if (wasConnected || wasRunning) handlePeerDisconnected(appContext)
            return
        }

        prefs.edit().putBoolean(PhonePrefs.KEY_WATCH_CONNECTED, true).apply()
        if (stateSource(appContext) == PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) {
            if (!wasConnected) PhonePrefs.notifyUi(appContext)
            return
        }
        if (!wasConnected || !wasRunning) {
            val monitoring = prefs.getBoolean(PhonePrefs.KEY_MONITORING, false)
            val hasWatchIssue = prefs.getString(PhonePrefs.KEY_WATCH_ERROR, null) != null
            val command = if (monitoring && !hasWatchIssue) "START" else "SYNC"
            nodes.forEach { node ->
                PhoneWearMessenger.sendToNode(appContext, node, PhonePrefs.PATH_MONITORING, command)
            }
            if (monitoring && !hasWatchIssue) scheduleStartResponseTimeout(appContext)
        }
        if (!wasConnected) PhonePrefs.notifyUi(appContext)
    }

    fun handlePeerConnected(context: Context, node: Node) {
        val appContext = context.applicationContext
        if (dispatchToMain { handlePeerConnected(appContext, node) }) return
        val prefs = PhonePrefs.preferences(appContext)
        prefs.edit().putBoolean(PhonePrefs.KEY_WATCH_CONNECTED, true).apply()
        if (stateSource(appContext) == PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) {
            PhonePrefs.notifyUi(appContext)
            return
        }
        val monitoring = prefs.getBoolean(PhonePrefs.KEY_MONITORING, false)
        val hasWatchIssue = prefs.getString(PhonePrefs.KEY_WATCH_ERROR, null) != null
        val command = if (monitoring && !hasWatchIssue) "START" else "SYNC"
        PhoneWearMessenger.sendToNode(appContext, node, PhonePrefs.PATH_MONITORING, command)
        if (monitoring && !hasWatchIssue) scheduleStartResponseTimeout(appContext)
        PhonePrefs.notifyUi(appContext)
    }

    fun receiveWatchSnapshot(
        context: Context,
        state: String,
        watchMonitoring: Boolean,
        updatedAt: Long = 0L
    ) {
        if (state != PhonePrefs.STATE_ON_WRIST && state != PhonePrefs.STATE_OFF_WRIST) return
        val appContext = context.applicationContext
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_WEAR_SENSOR) return
        if (dispatchToMain {
                receiveWatchSnapshot(appContext, state, watchMonitoring, updatedAt)
            }
        ) return
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_WEAR_SENSOR) return

        val prefs = PhonePrefs.preferences(appContext)
        val lastUpdatedAt = prefs.getLong(PhonePrefs.KEY_LAST_WATCH_SNAPSHOT_AT, 0L)
        if (updatedAt > 0L && lastUpdatedAt > 0L && updatedAt < lastUpdatedAt) return
        val alreadyApplied = updatedAt > 0L && updatedAt == lastUpdatedAt &&
            prefs.getString(PhonePrefs.KEY_WATCH_STATE, null) == state &&
            prefs.getBoolean(PhonePrefs.KEY_WATCH_RUNNING, false) == watchMonitoring
        if (alreadyApplied) return

        synchronized(profileApplyLock) {
            val editor = prefs.edit()
                .putString(PhonePrefs.KEY_WATCH_STATE, state)
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, watchMonitoring)
            if (updatedAt > lastUpdatedAt) {
                editor.putLong(PhonePrefs.KEY_LAST_WATCH_SNAPSHOT_AT, updatedAt)
            }
            editor.apply()
        }

        if (watchMonitoring) {
            receiveWatchState(appContext, state)
        } else {
            markWatchIdle(appContext)
            PhonePrefs.notifyUi(appContext)
        }
    }

    fun markWatchIssue(context: Context, issue: String) {
        val appContext = context.applicationContext
        if (dispatchToMain { markWatchIssue(appContext, issue) }) return
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_WEAR_SENSOR) return
        cancelStartResponseTimeout()
        cancelPending(appContext)
        val prefs = PhonePrefs.preferences(appContext)
        var changed = false
        synchronized(profileApplyLock) {
            changed = prefs.getString(PhonePrefs.KEY_WATCH_ERROR, null) != issue ||
                prefs.getBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
            prefs.edit()
                .putString(PhonePrefs.KEY_WATCH_ERROR, issue)
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                .apply()
        }
        if (changed) PhonePrefs.notifyUi(appContext)
    }

    fun markWatchIdle(context: Context) {
        val appContext = context.applicationContext
        if (dispatchToMain { markWatchIdle(appContext) }) return
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_WEAR_SENSOR) return
        cancelStartResponseTimeout()
        cancelPending(appContext)
        val prefs = PhonePrefs.preferences(appContext)
        var changed = false
        synchronized(profileApplyLock) {
            val error = prefs.getString(PhonePrefs.KEY_WATCH_ERROR, null)
            val hasSpecificWatchIssue = error == "permission" || error == "launch" ||
                error == "sensor" || error == "start_failed"
            val shouldShowIdle = prefs.getBoolean(PhonePrefs.KEY_MONITORING, false) &&
                !hasSpecificWatchIssue
            val nextError = if (shouldShowIdle) "idle" else error
            changed = prefs.getBoolean(PhonePrefs.KEY_WATCH_RUNNING, false) || error != nextError
            val editor = prefs.edit().putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
            if (nextError == null) editor.remove(PhonePrefs.KEY_WATCH_ERROR)
            else editor.putString(PhonePrefs.KEY_WATCH_ERROR, nextError)
            editor.apply()
        }
        if (changed) PhonePrefs.notifyUi(appContext)
    }

    fun handlePeerDisconnected(context: Context) {
        val appContext = context.applicationContext
        if (dispatchToMain { handlePeerDisconnected(appContext) }) return
        if (stateSource(appContext) == PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) {
            val prefs = PhonePrefs.preferences(appContext)
            val changed = prefs.getBoolean(PhonePrefs.KEY_WATCH_CONNECTED, false)
            prefs.edit().putBoolean(PhonePrefs.KEY_WATCH_CONNECTED, false).apply()
            if (changed) PhonePrefs.notifyUi(appContext)
            return
        }
        cancelStartResponseTimeout()
        cancelPending(appContext)
        val prefs = PhonePrefs.preferences(appContext)
        synchronized(profileApplyLock) {
            prefs.edit()
                .putBoolean(PhonePrefs.KEY_WATCH_CONNECTED, false)
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                .apply()
            if (prefs.getBoolean(PhonePrefs.KEY_MONITORING, false) &&
                prefs.getBoolean(PhonePrefs.KEY_RESTORE_ON_DISCONNECT, true)
            ) {
                PhoneAudioController.restoreOriginal(appContext)
            }
        }
        PhonePrefs.notifyUi(appContext)
    }

    fun handleWatchStopped(context: Context) {
        val appContext = context.applicationContext
        if (dispatchToMain { handleWatchStopped(appContext) }) return
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_WEAR_SENSOR) return
        cancelStartResponseTimeout()
        cancelPending(appContext)
        val prefs = PhonePrefs.preferences(appContext)
        synchronized(profileApplyLock) {
            prefs.edit()
                .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
                .putBoolean(PhonePrefs.KEY_MONITORING, false)
                .remove(PhonePrefs.KEY_WATCH_ERROR)
                .apply()
            if (prefs.getBoolean(PhonePrefs.KEY_RESTORE_ON_DISCONNECT, true)) {
                PhoneAudioController.restoreOriginal(appContext)
            }
        }
        PhonePrefs.notifyUi(appContext)
    }

    fun markWatchRunning(context: Context) {
        val appContext = context.applicationContext
        if (dispatchToMain { markWatchRunning(appContext) }) return
        if (stateSource(appContext) != PhonePrefs.STATE_SOURCE_WEAR_SENSOR) return
        cancelStartResponseTimeout()
        PhonePrefs.preferences(appContext).edit()
            .putBoolean(PhonePrefs.KEY_WATCH_RUNNING, true)
            .remove(PhonePrefs.KEY_WATCH_ERROR)
            .apply()
        PhonePrefs.notifyUi(appContext)
    }

    private fun scheduleStartResponseTimeout(context: Context) {
        if (startResponseTimeout != null) return
        val appContext = context.applicationContext
        val timeout = Runnable {
            val prefs = PhonePrefs.preferences(appContext)
            val canReportNoResponse = prefs.getBoolean(PhonePrefs.KEY_MONITORING, false) &&
                !prefs.getBoolean(PhonePrefs.KEY_WATCH_RUNNING, false) &&
                prefs.getString(PhonePrefs.KEY_WATCH_ERROR, null) == null
            if (canReportNoResponse) {
                prefs.edit().putString(PhonePrefs.KEY_WATCH_ERROR, "no_response").apply()
                PhonePrefs.notifyUi(appContext)
            }
            startResponseTimeout = null
        }
        startResponseTimeout = timeout
        handler.postDelayed(timeout, MONITOR_START_RESPONSE_TIMEOUT_MS)
    }

    private fun cancelStartResponseTimeout() {
        startResponseTimeout?.let(handler::removeCallbacks)
        startResponseTimeout = null
    }

    fun cancelPending(context: Context) {
        val appContext = context.applicationContext
        if (dispatchToMain { cancelPending(appContext) }) return
        pendingTask?.let(handler::removeCallbacks)
        pendingTask = null
        cancelPersistentProfileApply(appContext)
    }

    private fun enqueueProfileApply(context: Context, state: String, delayMillis: Long) {
        runCatching {
            val requestBuilder = OneTimeWorkRequest.Builder(PhoneProfileApplyWorker::class.java)
                .setInputData(Data.Builder().putString(PhoneProfileApplyWorker.INPUT_STATE, state).build())
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            if (delayMillis == 0L) {
                requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                PROFILE_APPLY_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                requestBuilder.build()
            )
        }.onFailure { error ->
            Log.e(TAG, "Could not queue persistent profile application", error)
        }
    }

    private fun cancelPersistentProfileApply(context: Context) {
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(PROFILE_APPLY_WORK_NAME)
        }.onFailure { error ->
            Log.w(TAG, "Could not cancel queued profile application", error)
        }
    }

    private fun startCmcLogcatListener(context: Context) {
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, CmcLogcatListenerService::class.java)
            )
        } catch (error: RuntimeException) {
            Log.e(TAG, "Could not start Samsung CMC LogCat listener", error)
            markCmcLogcatFailed(context, PhonePrefs.WATCH_ERROR_LOGCAT_START_FAILED)
        }
    }

    private fun stateSource(context: Context): String =
        PhonePrefs.preferences(context).getString(
            PhonePrefs.KEY_STATE_SOURCE,
            PhonePrefs.STATE_SOURCE_WEAR_SENSOR
        ) ?: PhonePrefs.STATE_SOURCE_WEAR_SENSOR

    private fun dispatchToMain(action: () -> Unit): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        handler.post { action() }
        return true
    }
}
