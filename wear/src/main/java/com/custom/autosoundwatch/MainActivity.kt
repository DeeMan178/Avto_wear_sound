package com.custom.autosoundwatch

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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private var isReceiverRegistered = false
    private var openedAppSettingsForStart = false
    private var pageScrollView: ScrollView? = null

    private val uiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            renderHome()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = DEEP_BLUE
        window.navigationBarColor = DEEP_BLUE
        renderHome()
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
        if (openedAppSettingsForStart) {
            openedAppSettingsForStart = false
            if (WearSensorPermissions.hasSensorAccess(this)) {
                requestNotificationPermissionOrStart()
                return
            }
        }
        renderHome()
    }

    override fun onDestroy() {
        pageScrollView = null
        super.onDestroy()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL &&
            event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
        ) {
            val axis = event.getAxisValue(MotionEvent.AXIS_SCROLL)
                .takeIf { it != 0f }
                ?: event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (axis != 0f) {
                pageScrollView?.smoothScrollBy(0, (-axis * dp(34)).roundToInt())
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_SENSOR_PERMISSION -> {
                if (WearSensorPermissions.hasSensorAccess(this)) {
                    requestNotificationPermissionOrStart()
                } else {
                    WatchPrefs.preferences(this).edit()
                        .putBoolean(WatchPrefs.KEY_MONITORING, false)
                        .apply()
                    WatchWearMessenger.sendToPhone(
                        this,
                        WatchPrefs.PATH_WATCH_STATE,
                        "PERMISSION_REQUIRED"
                    )
                    renderHome()
                    showSensorPermissionDeniedDialog()
                }
            }

            REQUEST_NOTIFICATION_PERMISSION -> {
                if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(
                        this,
                        "Уведомление отключено; мониторинг всё равно будет запущен.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                startMonitorService()
            }
        }
    }

    private fun renderHome() {
        val content = newPage()
        addHeader(content)
        addSpace(content, 12)

        val prefs = WatchPrefs.preferences(this)
        val monitoring = prefs.getBoolean(WatchPrefs.KEY_MONITORING, false)
        val sensorAvailable = prefs.getBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
        val sensorPermissionGranted = WearSensorPermissions.hasSensorAccess(this)
        val state = WatchPrefs.currentState(this)

        content.addView(
            textView(
                if (monitoring) "Мониторинг включён" else "Мониторинг выключен",
                16f,
                if (monitoring) TEAL else MUTED,
                bold = true
            )
        )

        if (monitoring) {
            addSpace(content, 5)
            content.addView(
                textView(
                    if (state == WatchPrefs.STATE_ON_WRIST) "Состояние: часы на руке" else "Состояние: часы сняты",
                    14f,
                    Color.WHITE,
                    bold = true
                )
            )
            addSpace(content, 4)
            content.addView(
                textView(
                    if (sensorAvailable) "Датчик положения активен" else "Проверяю датчик положения…",
                    11f,
                    if (sensorAvailable) TEAL else MUTED
                )
            )
        } else {
            addSpace(content, 5)
            content.addView(
                textView(
                    "Запустите мониторинг на часах. Они будут только отправлять телефону состояние «на руке / сняты».",
                    12f,
                    Color.WHITE
                )
            )
        }

        addSpace(content, 12)
        if (!sensorPermissionGranted) {
            content.addView(
                textView(sensorPermissionExplanation(), 11f, MUTED)
            )
            content.addView(
                capsuleButton("Запросить доступ и запустить") { requestMonitoringStart() },
                matchParentParams(top = 8)
            )
            content.addView(
                capsuleButton("Настройки разрешений приложения") { openAppDetailsSettings() },
                matchParentParams(top = 6)
            )
        } else {
            content.addView(
                capsuleButton(if (monitoring) "Остановить мониторинг" else "Запустить мониторинг") {
                    if (monitoring) stopMonitoringFromWatchUi() else requestNotificationPermissionOrStart()
                }, matchParentParams(top = 6)
            )
        }

        addSpace(content, 14)
        content.addView(
            textView(
                "Звук и режим «Не беспокоить» на часах не меняются. Профиль звука применяется только на телефоне.",
                11f,
                MUTED
            )
        )
        addSpace(content, 10)
        content.addView(
            textView(
                "Если телефон ждёт мониторинг: установите обе APK из одного релиза, затем запустите мониторинг здесь. На телефоне отдельно разрешите «Не беспокоить», если нужно переключать беззвучный режим.",
                11f,
                MUTED
            )
        )
        setPage(content)
    }

    private fun requestMonitoringStart() {
        if (WearSensorPermissions.hasSensorAccess(this)) {
            requestNotificationPermissionOrStart()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Разрешить обнаружение снятия с руки?")
            .setMessage(sensorPermissionExplanation())
            .setPositiveButton("Запросить доступ") { _, _ -> requestSensorPermission() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun requestSensorPermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(WearSensorPermissions.sensorPermission()),
            REQUEST_SENSOR_PERMISSION
        )
    }

    private fun requestNotificationPermissionOrStart() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATION_PERMISSION
            )
        } else {
            startMonitorService()
        }
    }

    private fun showSensorPermissionDeniedDialog() {
        val osHint = if (Build.VERSION.SDK_INT >= 36) {
            "На Wear OS 6 старый пункт «Датчики тела / Sensors» заменён доступом к данным о здоровье (системное разрешение «Частота пульса»). Приложение не измеряет и не сохраняет пульс — оно использует только датчик «на руке / сняты»."
        } else {
            "Разрешение «Датчики тела / Sensors» нужно выдать на самих часах, приложению Auto Sound Watch."
        }
        AlertDialog.Builder(this)
            .setTitle("Доступ не выдан")
            .setMessage("$osHint Если системный запрос больше не появляется, откройте настройки разрешений приложения или повторите запрос.")
            .setPositiveButton("Повторить запрос") { _, _ -> requestSensorPermission() }
            .setNegativeButton("Настройки приложения") { _, _ -> openAppDetailsSettings() }
            .setNeutralButton("Позже", null)
            .show()
    }

    private fun openAppDetailsSettings() {
        openedAppSettingsForStart = true
        val opened = runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
            )
        }.isSuccess
        if (!opened) {
            openedAppSettingsForStart = false
            Toast.makeText(
                this,
                "На Wear OS 6 ищите разрешение Auto Sound Watch в разделе «Здоровье».",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun startMonitorService() {
        WatchPrefs.preferences(this).edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, true)
            .putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
            .apply()
        try {
            ContextCompat.startForegroundService(this, Intent(this, WearMonitorService::class.java))
        } catch (error: RuntimeException) {
            WatchPrefs.preferences(this).edit()
                .putBoolean(WatchPrefs.KEY_MONITORING, false)
                .apply()
            val status = if (Build.VERSION.SDK_INT >= 31 &&
                error.javaClass.simpleName == "ForegroundServiceStartNotAllowedException"
            ) "START_FROM_WATCH" else "START_FAILED"
            WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, status)
            Toast.makeText(this, "Не удалось запустить мониторинг: ${error.message ?: "ошибка службы"}", Toast.LENGTH_LONG).show()
        }
        renderHome()
    }

    private fun stopMonitoringFromWatchUi() {
        WatchWearMessenger.sendToPhone(this, WatchPrefs.PATH_WATCH_STATE, "MONITORING_STOPPED")
        WatchPrefs.preferences(this).edit()
            .putBoolean(WatchPrefs.KEY_MONITORING, false)
            .putBoolean(WatchPrefs.KEY_SENSOR_AVAILABLE, false)
            .apply()
        WatchWearMessenger.sendState(this, WatchPrefs.currentState(this))
        stopService(Intent(this, WearMonitorService::class.java))
        renderHome()
    }

    private fun sensorPermissionExplanation(): String = if (Build.VERSION.SDK_INT >= 36) {
        "Wear OS 6 использует разрешение «Здоровье / Частота пульса» вместо старого пункта «Датчики тела». Auto Sound Watch не измеряет и не отправляет пульс: доступ нужен только для обнаружения состояния часов «на руке / сняты». Разрешение предоставляется на часах."
    } else {
        "Auto Sound Watch использует только датчик положения часов «на руке / сняты». Выдайте приложению разрешение «Датчики тела / Sensors» на часах; пульс не измеряется и не сохраняется."
    }

    private fun addHeader(content: LinearLayout) {
        content.addView(textView("◷  AUTO SOUND WATCH", 16f, TEAL, bold = true))
        addSpace(content, 2)
        content.addView(textView("GALAXY WATCH · СИГНАЛ НА ТЕЛЕФОН", 10f, MUTED))
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        if (!version.isNullOrBlank()) content.addView(textView("Версия $version", 9f, MUTED))
    }

    private fun newPage(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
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
        pageScrollView = scroll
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
        private const val REQUEST_SENSOR_PERMISSION = 5201
        private const val REQUEST_NOTIFICATION_PERMISSION = 5202
        private val DEEP_BLUE = 0xFF09141A.toInt()
        private val TEAL = 0xFF5EEAD4.toInt()
        private val MUTED = 0xFFB0BEC5.toInt()
        private val BRONZE = 0xFF74664D.toInt()
    }
}
