package com.custom.autosoundwatch

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private enum class Screen { HOME, SOUND }

    private var screen = Screen.HOME
    private var isReceiverRegistered = false
    private var openedDndSettings = false

    private val uiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            renderCurrentScreen()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = DEEP_BLUE
        window.navigationBarColor = DEEP_BLUE
        renderCurrentScreen()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(WatchPrefs.ACTION_UI_UPDATE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(uiReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(uiReceiver, filter)
        }
        isReceiverRegistered = true
    }

    override fun onStop() {
        if (isReceiverRegistered) {
            unregisterReceiver(uiReceiver)
            isReceiverRegistered = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (openedDndSettings && WatchAudioController.hasNotificationPolicyAccess(this)) {
            WatchAudioController.applyForState(this, WatchPrefs.currentState(this))
        }
        openedDndSettings = false
        if (screen == Screen.SOUND) renderCurrentScreen()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MONITOR_PERMISSIONS) return
        val bodyPermissionGranted = Build.VERSION.SDK_INT < 23 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) ==
            PackageManager.PERMISSION_GRANTED
        if (bodyPermissionGranted) {
            startMonitorService()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Нет доступа к датчику")
                .setMessage(
                    "Откройте настройки Auto Sound Watch именно на часах: Приложения → Auto Sound Watch → Разрешения → «Датчики тела / Sensors». Этот доступ нельзя выдать из приложения телефона."
                )
                .setPositiveButton("Открыть настройки приложения") { _, _ -> openAppDetailsSettings() }
                .setNegativeButton("Позже", null)
                .show()
        }
    }

    private fun renderCurrentScreen() {
        when (screen) {
            Screen.HOME -> showHome()
            Screen.SOUND -> showSoundSettings()
        }
    }

    private fun showHome() {
        screen = Screen.HOME
        val content = newPage()
        addHeader(content)
        addSpace(content, 12)

        val prefs = WatchPrefs.preferences(this)
        val enabled = prefs.getBoolean(WatchPrefs.KEY_MONITORING, false)
        val state = WatchPrefs.currentState(this)
        val sensorAvailable = prefs.getBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
        val bodyPermissionGranted = hasBodySensorPermission()

        content.addView(
            textView(
                if (enabled) "Автоматизация включена" else "Автоматизация выключена",
                15f,
                if (enabled) TEAL else MUTED,
                bold = true
            )
        )
        addSpace(content, 5)
        content.addView(
            textView(
                if (state == WatchPrefs.STATE_ON_WRIST) "Часы на руке" else "Часы сняты",
                17f,
                Color.WHITE,
                bold = true
            )
        )
        if (enabled) {
            addSpace(content, 6)
            content.addView(
                textView(
                    if (sensorAvailable) "Датчик положения активен" else "Датчик проверяется или недоступен",
                    11f,
                    if (sensorAvailable) TEAL else MUTED
                )
            )
        }
        if (!bodyPermissionGranted) {
            addSpace(content, 8)
            content.addView(
                textView(
                    "Разрешение нужно запросить в Auto Sound Watch на часах. Если запрос уже отклонён, откройте настройки приложения и разрешите «Датчики тела / Sensors».",
                    10f,
                    MUTED
                )
            )
            content.addView(
                capsuleButton("Запросить доступ к датчику") { requestPermissionsAndStart() },
                matchParentParams(top = 6)
            )
            content.addView(
                capsuleButton("Настройки Auto Sound Watch") { openAppDetailsSettings() },
                matchParentParams(top = 6)
            )
        }

        addSpace(content, 14)
        content.addView(
            capsuleButton(if (enabled) "Остановить" else "Запустить") {
                if (enabled) stopMonitorFromWatchUi() else requestPermissionsAndStart()
            }, matchParentParams(top = 6)
        )
        content.addView(
            capsuleButton("Звук устройства") {
                screen = Screen.SOUND
                renderCurrentScreen()
            }, matchParentParams(top = 10)
        )
        addSpace(content, 13)
        content.addView(
            textView(
                "Снятие с руки определяется системным датчиком Wear OS. На телефоне можно настроить задержку переключения.",
                11f,
                MUTED
            )
        )
        setPage(content)
    }

    private fun showSoundSettings() {
        screen = Screen.SOUND
        val content = newPage()
        content.addView(
            capsuleButton("‹   Звук устройства") {
                screen = Screen.HOME
                renderCurrentScreen()
            }, matchParentParams(top = 0)
        )
        addSpace(content, 10)
        content.addView(
            textView("Выберите режим часов отдельно для каждого состояния.", 11f, MUTED)
        )
        addModeGroup(content, "Часы на руке", WatchPrefs.STATE_ON_WRIST)
        addModeGroup(content, "Часы сняты", WatchPrefs.STATE_OFF_WRIST)

        addSpace(content, 10)
        val access = WatchAudioController.hasNotificationPolicyAccess(this)
        content.addView(
            textView(
                "Доступ к Не беспокоить: ${if (access) "предоставлен" else "не предоставлен"}",
                11f,
                if (access) TEAL else MUTED,
                bold = true
            )
        )
        if (!access) {
            addSpace(content, 4)
            content.addView(
                textView("Выбор сохранится, но Android не применит режим тишины без этого доступа.", 10f, MUTED)
            )
        }
        content.addView(
            capsuleButton("Выдать доступ к Не беспокоить") {
                openNotificationPolicySettings()
            }, matchParentParams(top = 7)
        )
        addSpace(content, 14)
        setPage(content)
    }

    private fun addModeGroup(content: LinearLayout, title: String, state: String) {
        addSpace(content, 13)
        content.addView(textView(title, 13f, TEAL, bold = true))
        val options = listOf(
            WatchPrefs.MODE_NORMAL to "Со звуком",
            WatchPrefs.MODE_VIBRATE to "Только вибрация",
            WatchPrefs.MODE_SILENT to "Без звука и вибрации"
        )
        options.forEach { (mode, label) ->
            val selected = WatchAudioController.selectedMode(this, state) == mode
            content.addView(
                capsuleButton(if (selected) "✓  $label" else label) {
                    val key = if (state == WatchPrefs.STATE_ON_WRIST) {
                        WatchPrefs.KEY_SOUND_ON_WRIST
                    } else {
                        WatchPrefs.KEY_SOUND_OFF_WRIST
                    }
                    WatchPrefs.preferences(this).edit().putString(key, mode).apply()
                    if (WatchPrefs.currentState(this) == state) {
                        WatchAudioController.applyForState(this, state)
                    }
                    renderCurrentScreen()
                    if (mode != WatchPrefs.MODE_NORMAL &&
                        !WatchAudioController.hasNotificationPolicyAccess(this)
                    ) {
                        showDndPermissionDialog()
                    }
                }, matchParentParams(top = 6)
            )
        }
    }

    private fun showDndPermissionDialog() {
        AlertDialog.Builder(this)
            .setTitle("Нужен доступ к режиму тишины")
            .setMessage(
                "Чтобы часы могли переключаться на вибрацию или беззвучный режим, Android требует отдельный доступ к «Не беспокоить»."
            )
            .setPositiveButton("Открыть настройки") { _, _ -> openNotificationPolicySettings() }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun openNotificationPolicySettings() {
        openedDndSettings = true
        val appSpecificIntent = Intent("android.settings.NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS")
            .putExtra("android.provider.extra.APP_PACKAGE", packageName)
        val opened = runCatching { startActivity(appSpecificIntent) }.isSuccess ||
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                        .putExtra("android.provider.extra.APP_PACKAGE", packageName)
                )
            }.isSuccess
        if (!opened) {
            openedDndSettings = false
            Toast.makeText(this, "Откройте настройки «Не беспокоить» вручную", Toast.LENGTH_LONG).show()
        }
    }

    private fun hasBodySensorPermission(): Boolean =
        Build.VERSION.SDK_INT < 23 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) ==
            PackageManager.PERMISSION_GRANTED

    private fun openAppDetailsSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
            )
        }.onFailure {
            Toast.makeText(this, "Откройте вручную настройки приложения на часах", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestPermissionsAndStart() {
        val required = mutableListOf<String>()
        if (!hasBodySensorPermission()) {
            required += Manifest.permission.BODY_SENSORS
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            required += Manifest.permission.POST_NOTIFICATIONS
        }
        if (required.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, required.toTypedArray(), REQUEST_MONITOR_PERMISSIONS)
        } else {
            startMonitorService()
        }
    }

    private fun startMonitorService() {
        WatchPrefs.preferences(this).edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, true)
            .apply()
        try {
            ContextCompat.startForegroundService(this, Intent(this, WearMonitorService::class.java))
        } catch (_: RuntimeException) {
            WatchPrefs.preferences(this).edit()
                .putBoolean(WatchPrefs.KEY_MONITORING, false)
                .apply()
            Toast.makeText(this, "Не удалось запустить фоновый мониторинг", Toast.LENGTH_LONG).show()
        }
        screen = Screen.HOME
        renderCurrentScreen()
    }

    private fun stopMonitorFromWatchUi() {
        WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "MONITORING_STOPPED")
        WatchPrefs.preferences(this).edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, false)
            .apply()
        WatchWearMessenger.sendState(this, WatchPrefs.currentState(this))
        stopService(Intent(this, WearMonitorService::class.java))
        renderCurrentScreen()
    }

    private fun addHeader(content: LinearLayout) {
        content.addView(textView("◷  AUTO SOUND WATCH", 16f, TEAL, bold = true))
        addSpace(content, 2)
        content.addView(textView("GALAXY WATCH 6 CLASSIC", 10f, MUTED))
    }

    private fun newPage(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Extra side inset keeps capsule buttons inside the round display's safe area.
            setPadding(dp(27), dp(18), dp(27), dp(24))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(DEEP_BLUE, 0xFF10252E.toInt(), 0xFF0B1B21.toInt())
            )
        }
    }

    private fun setPage(content: LinearLayout) {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            setBackgroundColor(DEEP_BLUE)
        }
        setContentView(scroll)
    }

    private fun capsuleButton(value: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = value
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = dp(50)
            stateListAnimator = null
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF253138.toInt(), 0xFF182329.toInt())
            ).apply {
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), BRONZE)
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { onClick() }
        }
    }

    private fun textView(value: String, size: Float, color: Int, bold: Boolean = false): TextView {
        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setLineSpacing(dp(2).toFloat(), 1f)
        }
    }

    private fun matchParentParams(top: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
        }

    private fun addSpace(parent: LinearLayout, heightDp: Int) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(heightDp)))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_MONITOR_PERMISSIONS = 5201
        private val DEEP_BLUE = 0xFF09141A.toInt()
        private val TEAL = 0xFF5EEAD4.toInt()
        private val MUTED = 0xFFB0BEC5.toInt()
        private val BRONZE = 0xFF74664D.toInt()
    }
}
