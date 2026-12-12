package com.custom.autosoundwatch

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

class WearMonitorService : Service(), SensorEventListener {
    private lateinit var sensorManager: SensorManager
    private var offBodySensor: Sensor? = null
    private var hasReceivedSensorReading = false
    private var foregroundStarted = false
    private var listenerRegistered = false

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        offBodySensor = runCatching {
            sensorManager.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)
        }.getOrNull()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = WatchPrefs.preferences(this)
        if (!prefs.getBoolean(WatchPrefs.KEY_MONITORING, false)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!hasBodySensorPermission()) {
            prefs.edit().putBoolean(WatchPrefs.KEY_MONITORING, false).apply()
            WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "PERMISSION_REQUIRED")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        try {
            if (!foregroundStarted) {
                val notification = buildNotification()
                if (Build.VERSION.SDK_INT >= 34) {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                    )
                } else {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, 0)
                }
                foregroundStarted = true
            }
        } catch (error: RuntimeException) {
            prefs.edit().putBoolean(WatchPrefs.KEY_MONITORING, false).apply()
            val status = if (Build.VERSION.SDK_INT >= 31 &&
                error.javaClass.simpleName == "ForegroundServiceStartNotAllowedException"
            ) "START_FROM_WATCH" else "PERMISSION_REQUIRED"
            WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, status)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "MONITORING_STARTED")
        WatchWearMessenger.sendState(this, WatchPrefs.currentState(this))
        val sensor = offBodySensor
        if (sensor == null) {
            prefs.edit().putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false).apply()
            WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "SENSOR_UNAVAILABLE")
            WatchPrefs.notifyUi(this)
        } else if (!listenerRegistered) {
            try {
                // The first low-latency sample is the immediate on-start wrist-state check.
                listenerRegistered = sensorManager.registerListener(
                    this,
                    sensor,
                    SensorManager.SENSOR_DELAY_FASTEST
                )
                if (!listenerRegistered) {
                    prefs.edit().putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false).apply()
                    WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "SENSOR_UNAVAILABLE")
                } else {
                    prefs.edit().putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, true).apply()
                }
            } catch (error: RuntimeException) {
                prefs.edit()
                    .putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
                    .putBoolean(WatchPrefs.KEY_MONITORING, false)
                    .apply()
                WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "PERMISSION_REQUIRED")
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        WatchPrefs.notifyUi(this)
        return START_STICKY
    }

    override fun onSensorChanged(event: SensorEvent) {
        val value = event.values.getOrNull(0) ?: return
        // TYPE_LOW_LATENCY_OFFBODY_DETECT reports 1 for on-body and 0 for off-body.
        val state = if (value >= 0.5f) WatchPrefs.STATE_ON_WRIST else WatchPrefs.STATE_OFF_WRIST
        val prefs = WatchPrefs.preferences(this)
        val previous = prefs.getString(WatchPrefs.KEY_WATCH_STATE, null)
        val isFirstReading = !hasReceivedSensorReading
        hasReceivedSensorReading = true
        if (isFirstReading || previous != state) {
            prefs.edit().putString(WatchPrefs.KEY_WATCH_STATE, state).apply()
            WatchAudioController.applyForState(this, state)
            WatchWearMessenger.sendState(this, state)
            WatchPrefs.notifyUi(this)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onDestroy() {
        runCatching { sensorManager.unregisterListener(this) }
        val prefs = WatchPrefs.preferences(this)
        val wasMonitoring = prefs.getBoolean(WatchPrefs.KEY_MONITORING, false)
        prefs.edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, false)
            .apply()
        if (wasMonitoring) {
            WatchWearMessenger.sendState(this, WatchPrefs.currentState(this))
            WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "MONITORING_STOPPED")
        }
        WatchPrefs.notifyUi(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasBodySensorPermission(): Boolean {
        return Build.VERSION.SDK_INT < 23 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Auto Sound Watch monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Тихое постоянное уведомление мониторинга часов"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_app)
        .setContentTitle("Auto Sound Watch")
        .setContentText("Мониторинг положения часов включён")
        .setOngoing(true)
        .setSilent(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .build()

    companion object {
        const val NOTIFICATION_ID = 7306
        private const val CHANNEL_ID = "auto_sound_watch_monitor"
    }
}
