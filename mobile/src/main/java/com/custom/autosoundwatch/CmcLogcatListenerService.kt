package com.custom.autosoundwatch

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.InputStreamReader

/** Optional, event-driven listener for Samsung's CMC watch-wearing log messages. */
class CmcLogcatListenerService : Service() {
    @Volatile
    private var listening = false
    @Volatile
    private var logcatProcess: Process? = null
    @Volatile
    private var readerThread: Thread? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = PhonePrefs.preferences(this)
        if (!prefs.getBoolean(PhonePrefs.KEY_MONITORING, false) ||
            prefs.getString(PhonePrefs.KEY_STATE_SOURCE, PhonePrefs.STATE_SOURCE_WEAR_SENSOR) !=
            PhonePrefs.STATE_SOURCE_SAMSUNG_CMC
        ) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!hasReadLogsPermission(this)) {
            PhoneStateCoordinator.markCmcLogcatFailed(
                this,
                PhonePrefs.WATCH_ERROR_LOGCAT_PERMISSION
            )
            stopSelf(startId)
            return START_NOT_STICKY
        }

        try {
            if (Build.VERSION.SDK_INT >= 34) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), 0)
            }
        } catch (error: RuntimeException) {
            Log.e(TAG, "Could not promote Samsung CMC listener to foreground", error)
            PhoneStateCoordinator.markCmcLogcatFailed(
                this,
                PhonePrefs.WATCH_ERROR_LOGCAT_START_FAILED
            )
            stopSelf(startId)
            return START_NOT_STICKY
        }

        synchronized(this) {
            if (readerThread?.isAlive != true) {
                listening = true
                readerThread = Thread(::readLogcat, "asw-cmc-logcat").apply {
                    isDaemon = true
                    start()
                }
            }
        }
        PhoneStateCoordinator.markCmcLogcatStarted(this)
        return START_STICKY
    }

    private fun readLogcat() {
        val currentThread = Thread.currentThread()
        try {
            val process = ProcessBuilder(
                "/system/bin/logcat",
                "-v", "brief",
                "-b", "main",
                "-b", "system",
                "-b", "crash",
                "-T", "1",
                "Cmc/CmcController:V",
                "*:S"
            ).redirectErrorStream(true).start()
            logcatProcess = process
            BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                while (listening) {
                    val line = reader.readLine() ?: break
                    val state = parseWearingState(line) ?: continue
                    Log.i(TAG, "Received Samsung CMC wearing state: $state")
                    PhoneStateCoordinator.receiveCmcLogcatState(applicationContext, state)
                }
            }
            if (listening) {
                val exitCode = process.waitFor()
                Log.e(TAG, "Samsung CMC LogCat reader exited unexpectedly (code $exitCode)")
                PhoneStateCoordinator.markCmcLogcatFailed(
                    applicationContext,
                    PhonePrefs.WATCH_ERROR_LOGCAT_START_FAILED
                )
                stopSelf()
            }
        } catch (error: Exception) {
            if (listening) {
                Log.e(TAG, "Could not read Samsung CMC LogCat events", error)
                PhoneStateCoordinator.markCmcLogcatFailed(
                    applicationContext,
                    PhonePrefs.WATCH_ERROR_LOGCAT_START_FAILED
                )
                stopSelf()
            }
        } finally {
            logcatProcess?.destroy()
            logcatProcess = null
            synchronized(this) {
                if (readerThread === currentThread) readerThread = null
            }
        }
    }

    override fun onDestroy() {
        listening = false
        logcatProcess?.destroy()
        readerThread?.interrupt()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        PhoneStateCoordinator.markCmcLogcatStopped(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Samsung watch state listener",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ожидание событий isWearing от Samsung CMC; опрос не выполняется"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_app)
        .setContentTitle("Auto Sound Watch")
        .setContentText("Ожидание событий Samsung CMC isWearing")
        .setOngoing(true)
        .setSilent(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .build()

    private fun parseWearingState(line: String): String? {
        if (!line.contains(CMC_COMPONENT, ignoreCase = true)) return null
        val match = WEARING_STATE_REGEX.find(line) ?: return null
        return if (match.groupValues[1].equals("true", ignoreCase = true)) {
            PhonePrefs.STATE_ON_WRIST
        } else {
            PhonePrefs.STATE_OFF_WRIST
        }
    }

    companion object {
        private const val TAG = "AutoSoundWatch"
        private const val CHANNEL_ID = "auto_sound_watch_cmc_listener"
        private const val NOTIFICATION_ID = 7307
        private const val CMC_COMPONENT = "Cmc/CmcController"
        private val WEARING_STATE_REGEX = Regex("isWearing=(true|false)", RegexOption.IGNORE_CASE)

        fun hasReadLogsPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_LOGS) ==
                PackageManager.PERMISSION_GRANTED
    }
}
