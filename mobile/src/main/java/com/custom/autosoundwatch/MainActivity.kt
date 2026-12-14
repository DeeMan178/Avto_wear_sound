package com.custom.autosoundwatch

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private enum class Screen { HOME, SETTINGS, AUDIO }

    private var screen = Screen.HOME
    private var isReceiverRegistered = false
    private var toneGenerator: ToneGenerator? = null
    private var pendingMonitoringEnable = false
    private var openedDndSettings = false
    private val connectionHandler = Handler(Looper.getMainLooper())
    private val connectionRefresh = object : Runnable {
        override fun run() {
            val source = PhonePrefs.preferences(this@MainActivity).getString(
                PhonePrefs.KEY_STATE_SOURCE,
                PhonePrefs.STATE_SOURCE_WEAR_SENSOR
            )
            if (!isFinishing && source != PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) {
                PhoneStateCoordinator.refreshConnection(this@MainActivity)
                connectionHandler.postDelayed(this, CONNECTION_REFRESH_INTERVAL_MS)
            }
        }
    }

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
        val filter = IntentFilter(PhonePrefs.ACTION_UI_UPDATE)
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
        if (pendingMonitoringEnable) {
            pendingMonitoringEnable = false
            if (PhoneAudioController.hasNotificationPolicyAccess(this)) {
                PhoneStateCoordinator.startMonitoring(this)
                screen = Screen.HOME
                Toast.makeText(this, "Доступ разрешён, мониторинг включён", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Доступ не выдан. Режимы «Вибрация» и «Без звука» не будут переключаться.", Toast.LENGTH_LONG).show()
            }
        } else if (openedDndSettings &&
            PhoneAudioController.hasNotificationPolicyAccess(this) &&
            PhonePrefs.preferences(this).getBoolean(PhonePrefs.KEY_MONITORING, false)
        ) {
            val state = PhonePrefs.defaultState(this)
            PhoneAudioController.captureOriginalIfNeeded(this)
            PhoneAudioController.applyProfile(this, state)
            PhonePrefs.preferences(this).edit().putString(PhonePrefs.KEY_APPLIED_STATE, state).apply()
        }
        openedDndSettings = false
        PhoneStateCoordinator.refreshConnection(this)
        if (screen == Screen.SETTINGS) renderCurrentScreen()
        connectionHandler.removeCallbacks(connectionRefresh)
        val stateSource = PhonePrefs.preferences(this).getString(
            PhonePrefs.KEY_STATE_SOURCE,
            PhonePrefs.STATE_SOURCE_WEAR_SENSOR
        )
        if (stateSource != PhonePrefs.STATE_SOURCE_SAMSUNG_CMC) {
            connectionHandler.postDelayed(connectionRefresh, CONNECTION_REFRESH_INTERVAL_MS)
        }
    }

    override fun onPause() {
        connectionHandler.removeCallbacks(connectionRefresh)
        super.onPause()
    }

    override fun onDestroy() {
        toneGenerator?.release()
        toneGenerator = null
        super.onDestroy()
    }

    private fun renderCurrentScreen() {
        when (screen) {
            Screen.HOME -> showHome()
            Screen.SETTINGS -> showSettings()
            Screen.AUDIO -> showAudioControls()
        }
    }

    private fun showHome() {
        screen = Screen.HOME
        val content = newPage()
        addHeader(content)
        addSpace(content, 18)

        val prefs = PhonePrefs.preferences(this)
        val enabled = prefs.getBoolean(PhonePrefs.KEY_MONITORING, false)
        val connected = prefs.getBoolean(PhonePrefs.KEY_WATCH_CONNECTED, false)
        val watchRunning = prefs.getBoolean(PhonePrefs.KEY_WATCH_RUNNING, false)
        val useCmcLogcat = prefs.getString(
            PhonePrefs.KEY_STATE_SOURCE,
            PhonePrefs.STATE_SOURCE_WEAR_SENSOR
        ) == PhonePrefs.STATE_SOURCE_SAMSUNG_CMC
        val state = PhonePrefs.defaultState(this)
        val onWrist = state == PhonePrefs.STATE_ON_WRIST
        val ringPercent = prefs.getInt(
            if (onWrist) PhonePrefs.KEY_RING_ON else PhonePrefs.KEY_RING_OFF,
            if (onWrist) 0 else 80
        )

        content.addView(
            textView(
                if (enabled) "Автоматизация включена" else "Автоматизация выключена",
                18f,
                if (enabled) TEAL else MUTED,
                bold = true
            )
        )
        addSpace(content, 8)
        val watchError = prefs.getString(PhonePrefs.KEY_WATCH_ERROR, null)
        val stateText = when {
            !enabled -> "Запустите мониторинг, чтобы связать звук телефона с часами."
            useCmcLogcat && watchError == PhonePrefs.WATCH_ERROR_LOGCAT_PERMISSION -> "Samsung CMC LogCat выбран, но READ_LOGS не выдан. Нажмите кнопку ниже и выполните команду ADB на телефоне."
            useCmcLogcat && watchError == PhonePrefs.WATCH_ERROR_LOGCAT_START_FAILED -> "Не удалось читать Cmc/CmcController. Проверьте разрешение READ_LOGS и перезапустите мониторинг."
            useCmcLogcat && !watchRunning -> "Ожидаю событие Samsung CMC isWearing…"
            useCmcLogcat && onWrist -> "Samsung CMC: часы на руке — звук ${ringPercent}%"
            useCmcLogcat -> "Samsung CMC: часы сняты — звук ${ringPercent}%"
            !connected -> "Телефон не видит часы. Проверьте Galaxy Wearable и установите оба APK из одного GitHub Release."
            watchError == "permission" -> "Часам не хватает доступа к датчику. На Wear OS 6 он называется «Здоровье / Частота пульса»; откройте приложение на часах, выдайте доступ и повторите проверку."
            watchError == "launch" -> "Wear OS не разрешила запуск службы в фоне. Откройте Auto Sound Watch на часах и нажмите «Запустить мониторинг»."
            watchError == "sensor" -> "Мониторинг запущен, но датчик снятия не найден на часах."
            watchError == "start_failed" -> "Часы получили команду, но не смогли запустить службу мониторинга. Запустите её из приложения на часах."
            watchError == "idle" -> "Приложение часов отвечает, но мониторинг выключен. Откройте его на часах и нажмите «Запустить мониторинг»."
            watchError == "no_response" -> "Телефон видит часы, но приложение часов не ответило. Проверьте, что оба APK установлены из одного GitHub Release, затем запустите мониторинг на часах."
            !watchRunning -> "Часы подключены — ожидаю подтверждение приложения часов…"
            onWrist -> "Часы на руке — звук ${ringPercent}%"
            else -> "Часы сняты — звук ${ringPercent}%"
        }
        content.addView(textView(stateText, 15f, Color.WHITE))
        val sourceNotReady = if (useCmcLogcat) !watchRunning else (!connected || !watchRunning)
        if (enabled && sourceNotReady) {
            val retryLabel = if (useCmcLogcat) {
                when (watchError) {
                    PhonePrefs.WATCH_ERROR_LOGCAT_PERMISSION -> "Как выдать READ_LOGS"
                    PhonePrefs.WATCH_ERROR_LOGCAT_START_FAILED -> "Перезапустить LogCat"
                    else -> "Запустить LogCat"
                }
            } else {
                when (watchError) {
                    "permission" -> "Проверить после выдачи доступа"
                    "launch", "idle" -> "Проверить после запуска на часах"
                    else -> "Повторить команду часам"
                }
            }
            content.addView(
                capsuleButton(retryLabel) {
                    if (useCmcLogcat && watchError == PhonePrefs.WATCH_ERROR_LOGCAT_PERMISSION) {
                        showReadLogsPermissionDialog()
                    } else {
                        PhoneStateCoordinator.retryWatchStart(this)
                    }
                }, matchParentParams(top = 10)
            )
        }
        if (enabled && useCmcLogcat && watchRunning) {
            content.addView(
                capsuleButton("Перезапустить слушатель LogCat") {
                    PhoneStateCoordinator.retryWatchStart(this)
                }, matchParentParams(top = 10)
            )
        }

        val hasDndAccess = PhoneAudioController.hasNotificationPolicyAccess(this)
        if (!hasDndAccess) {
            addSpace(content, 10)
            content.addView(
                textView(
                    "Без доступа к «Не беспокоить» Android может не переключать режимы «Вибрация» и «Без звука».",
                    12f,
                    MUTED
                )
            )
            content.addView(
                capsuleButton("Разрешить переключение режимов") { openNotificationPolicySettings() },
                matchParentParams(top = 8)
            )
        } else if (enabled && watchRunning && (useCmcLogcat || connected)) {
            addSpace(content, 8)
            content.addView(textView("Профиль телефона применён", 12f, TEAL))
        }

        addSpace(content, 24)
        content.addView(
            capsuleButton(if (enabled) "Остановить" else "Запустить") {
                if (enabled) {
                    PhoneStateCoordinator.stopMonitoring(this)
                    renderCurrentScreen()
                } else {
                    enableMonitoringWithPermissionCheck()
                }
            }, matchParentParams(top = 8)
        )
        content.addView(
            capsuleButton("Звук устройства") {
                screen = Screen.AUDIO
                renderCurrentScreen()
            }, matchParentParams(top = 12)
        )
        content.addView(
            capsuleButton("Настройки") {
                screen = Screen.SETTINGS
                renderCurrentScreen()
            }, matchParentParams(top = 12)
        )
        addSpace(content, 22)
        content.addView(
            textView(
                if (useCmcLogcat) {
                    "Samsung LogCat слушается только при включённом мониторинге; постоянный низкоприоритетный индикатор показывает активность. События не опрашиваются."
                } else {
                    "Профили и задержка сохраняются на телефоне. Состояние поступает с off-body датчика Galaxy Watch; на телефоне нет периодического опроса."
                },
                12f,
                MUTED
            )
        )
        setPage(content)
    }

    private fun showSettings() {
        screen = Screen.SETTINGS
        val content = newPage()
        addBackButton(content, "Настройки") { screen = Screen.HOME; renderCurrentScreen() }
        addSpace(content, 12)

        val access = PhoneAudioController.hasNotificationPolicyAccess(this)
        content.addView(
            textView(
                "Доступ к Не беспокоить: ${if (access) "предоставлен" else "не предоставлен"}",
                14f,
                if (access) TEAL else MUTED,
                bold = true
            )
        )
        content.addView(
            capsuleButton("Открыть доступ к режиму Не беспокоить") {
                openNotificationPolicySettings()
            }, matchParentParams(top = 10)
        )

        val prefs = PhonePrefs.preferences(this)
        addSectionTitle(content, "Часы на руке")
        addPercentSlider(
            content,
            "Громкость звонка",
            PhonePrefs.KEY_RING_ON,
            0
        )
        addPercentSlider(
            content,
            "Громкость уведомлений",
            PhonePrefs.KEY_NOTIFICATION_ON,
            0
        )

        addSectionTitle(content, "Часы сняты")
        addPercentSlider(
            content,
            "Громкость звонка",
            PhonePrefs.KEY_RING_OFF,
            80
        )
        addPercentSlider(
            content,
            "Громкость уведомлений",
            PhonePrefs.KEY_NOTIFICATION_OFF,
            80
        )

        addSectionTitle(content, "Переключение")
        addDelaySlider(content)
        addStateSourceSelector(content, prefs)
        addSectionTitle(content, "Оповещение при смене режима")
        addSignalSelector(
            content,
            label = "Звуковой сигнал",
            prefKey = PhonePrefs.KEY_MODE_CHANGE_SOUND,
            options = listOf(
                PhonePrefs.SIGNAL_OFF to "Выключен",
                PhonePrefs.SIGNAL_BEEP to "Короткий сигнал",
                PhonePrefs.SIGNAL_DOUBLE_BEEP to "Двойной сигнал",
                PhonePrefs.SIGNAL_CHIME to "Мягкий тон"
            ),
            preview = { ModeChangeNotifier.previewSound(it) }
        )
        addSignalSelector(
            content,
            label = "Вибросигнал",
            prefKey = PhonePrefs.KEY_MODE_CHANGE_VIBRATION,
            options = listOf(
                PhonePrefs.SIGNAL_OFF to "Выключен",
                PhonePrefs.SIGNAL_SHORT_VIBRATION to "Короткая вибрация",
                PhonePrefs.SIGNAL_DOUBLE_VIBRATION to "Двойная вибрация",
                PhonePrefs.SIGNAL_LONG_VIBRATION to "Длинная вибрация"
            ),
            preview = { ModeChangeNotifier.previewVibration(this, it) }
        )
        content.addView(
            textView("Сигнал подаётся после применения нового профиля; звук воспроизводится через громкость мультимедиа. Выбор звука и вибрации независимый.", 11f, MUTED),
            matchParentParams(top = 6)
        )
        content.addView(
            checkBoxRow(
                "Вибрация при громкости профиля 0%",
                prefs.getBoolean(PhonePrefs.KEY_VIBRATE_AT_ZERO, false)
            ) { checked ->
                prefs.edit().putBoolean(PhonePrefs.KEY_VIBRATE_AT_ZERO, checked).apply()
            },
            matchParentParams(top = 8)
        )
        content.addView(
            checkBoxRow(
                "Восстанавливать прежний звук при потере связи или остановке",
                prefs.getBoolean(PhonePrefs.KEY_RESTORE_ON_DISCONNECT, true)
            ) { checked ->
                prefs.edit().putBoolean(PhonePrefs.KEY_RESTORE_ON_DISCONNECT, checked).apply()
            },
            matchParentParams(top = 4)
        )

        addSpace(content, 18)
        content.addView(
            capsuleButton("Сохранить и включить мониторинг") {
                enableMonitoringWithPermissionCheck()
            }, matchParentParams(top = 8)
        )
        addSpace(content, 24)
        setPage(content)
    }

    private fun enableMonitoringWithPermissionCheck() {
        if (PhoneAudioController.hasNotificationPolicyAccess(this) ||
            !PhoneAudioController.profilesNeedNotificationPolicyAccess(this)
        ) {
            startMonitoringNow()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Нужен доступ к режимам звука")
            .setMessage(
                "Для автоматического переключения «Вибрация» и «Без звука» Android требует отдельный доступ к режиму «Не беспокоить». Откройте системные настройки и разрешите Auto Sound Watch."
            )
            .setPositiveButton("Открыть настройки") { _, _ ->
                pendingMonitoringEnable = true
                openNotificationPolicySettings()
            }
            .setNegativeButton("Продолжить без доступа") { _, _ -> startMonitoringNow() }
            .setNeutralButton("Отмена", null)
            .show()
    }

    private fun startMonitoringNow() {
        PhoneStateCoordinator.startMonitoring(this)
        screen = Screen.HOME
        renderCurrentScreen()
        Toast.makeText(this, "Мониторинг включён", Toast.LENGTH_SHORT).show()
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
            pendingMonitoringEnable = false
            Toast.makeText(this, "Не удалось открыть настройки доступа. Проверьте раздел «Не беспокоить» вручную.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showReadLogsPermissionDialog() {
        val command = "adb shell pm grant $packageName android.permission.READ_LOGS"
        AlertDialog.Builder(this)
            .setTitle("Разрешить чтение LogCat")
            .setMessage(
                "Подключите телефон к компьютеру с Android platform-tools, включите USB-отладку и выполните команду ниже. Это одноразовое разрешение нужно только источнику Samsung CMC; оно сбрасывается при удалении приложения.\n\n$command"
            )
            .setPositiveButton("Скопировать команду") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("READ_LOGS command", command))
                Toast.makeText(this, "Команда скопирована", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Проверить снова") { _, _ ->
                PhoneStateCoordinator.retryWatchStart(this)
                renderCurrentScreen()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun showAudioControls() {
        screen = Screen.AUDIO
        val content = newPage()
        addBackButton(content, "Звук устройства") { screen = Screen.HOME; renderCurrentScreen() }
        addSpace(content, 10)
        content.addView(
            textView(
                "Быстрая проверка и ручная настройка громкости телефона.",
                13f,
                MUTED
            )
        )
        addSpace(content, 10)
        addAudioSlider(content, "Звонок", AudioManager.STREAM_RING)
        addAudioSlider(content, "Уведомления", AudioManager.STREAM_NOTIFICATION)
        addAudioSlider(content, "Медиа", AudioManager.STREAM_MUSIC)
        content.addView(
            capsuleButton("Тестовый звук") { playTestTone() },
            matchParentParams(top = 16)
        )
        addSpace(content, 12)
        content.addView(
            textView(
                "Если автоматика включена, следующий статус часов может снова применить профиль из настроек.",
                12f,
                MUTED
            )
        )
        addSpace(content, 24)
        setPage(content)
    }

    private fun addHeader(content: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val mark = TextView(this).apply {
            text = "◷"
            textSize = 30f
            setTextColor(TEAL)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF173038.toInt())
                setStroke(dp(1), BRONZE)
            }
        }
        row.addView(mark, LinearLayout.LayoutParams(dp(54), dp(54)))
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        titleBlock.addView(textView("Auto Sound Watch", 21f, Color.WHITE, bold = true))
        titleBlock.addView(textView("PHONE  ·  GALAXY WATCH", 10f, MUTED, bold = true))
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        if (!version.isNullOrBlank()) titleBlock.addView(textView("Версия $version", 9f, MUTED))
        row.addView(titleBlock, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(row)
    }

    private fun addBackButton(content: LinearLayout, title: String, onBack: () -> Unit) {
        content.addView(
            capsuleButton("‹   $title", onClick = onBack),
            matchParentParams(top = 0)
        )
    }

    private fun addSectionTitle(content: LinearLayout, value: String) {
        addSpace(content, 21)
        content.addView(textView(value, 16f, TEAL, bold = true))
        addSpace(content, 2)
    }

    private fun addPercentSlider(
        content: LinearLayout,
        label: String,
        prefKey: String,
        default: Int
    ) {
        val prefs = PhonePrefs.preferences(this)
        val initial = prefs.getInt(prefKey, default).coerceIn(0, 100)
        val line = sliderTitle(label, initial)
        content.addView(line.first, matchParentParams(top = 8))
        val seek = createSeekBar(100, initial)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                line.second.text = "$progress%"
                if (fromUser) prefs.edit().putInt(prefKey, progress).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        content.addView(seek, matchParentParams(top = 0))
    }

    private fun addDelaySlider(content: LinearLayout) {
        val prefs = PhonePrefs.preferences(this)
        val initial = prefs.getInt(PhonePrefs.KEY_DELAY_SECONDS, 3).coerceIn(0, 300)
        val line = sliderTitle("Задержка переключения", initial, suffix = " сек.")
        content.addView(line.first, matchParentParams(top = 8))
        val seek = createSeekBar(300, initial)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                line.second.text = "$progress сек."
                if (fromUser) prefs.edit().putInt(PhonePrefs.KEY_DELAY_SECONDS, progress).apply()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        content.addView(seek, matchParentParams(top = 0))
        content.addView(
            textView("Изменение профиля применяется только после того, как состояние стабильно в течение заданного времени.", 11f, MUTED),
            matchParentParams(top = 2)
        )
    }

    private fun addStateSourceSelector(content: LinearLayout, prefs: android.content.SharedPreferences) {
        val options = listOf(
            PhonePrefs.STATE_SOURCE_WEAR_SENSOR to "Датчик часов Wear OS",
            PhonePrefs.STATE_SOURCE_SAMSUNG_CMC to "Samsung CMC LogCat"
        )
        val selected = prefs.getString(
            PhonePrefs.KEY_STATE_SOURCE,
            PhonePrefs.STATE_SOURCE_WEAR_SENSOR
        ) ?: PhonePrefs.STATE_SOURCE_WEAR_SENSOR
        val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)

        content.addView(
            textView("Источник положения часов", 13f, Color.WHITE, bold = true),
            matchParentParams(top = 12)
        )
        content.addView(
            capsuleButton(options[selectedIndex].second) {
                AlertDialog.Builder(this)
                    .setTitle("Источник положения часов")
                    .setSingleChoiceItems(options.map { it.second }.toTypedArray(), selectedIndex) { dialog, index ->
                        val (value, _) = options[index]
                        prefs.edit().putString(PhonePrefs.KEY_STATE_SOURCE, value).apply()
                        dialog.dismiss()
                        if (prefs.getBoolean(PhonePrefs.KEY_MONITORING, false)) {
                            PhoneStateCoordinator.startMonitoring(this)
                        } else {
                            stopService(Intent(this, CmcLogcatListenerService::class.java))
                        }
                        renderCurrentScreen()
                    }
                    .setNegativeButton("Закрыть", null)
                    .show()
            },
            matchParentParams(top = 4)
        )
        content.addView(
            textView(
                "Samsung CMC слушает Cmc/CmcController: isWearing=true/false. Для него нужен одноразовый доступ READ_LOGS через ADB; при работе отображается постоянное уведомление, опроса нет.",
                11f,
                MUTED
            ),
            matchParentParams(top = 4)
        )
    }

    private fun addSignalSelector(
        content: LinearLayout,
        label: String,
        prefKey: String,
        options: List<Pair<String, String>>,
        preview: (String) -> Unit
    ) {
        val prefs = PhonePrefs.preferences(this)
        val selected = prefs.getString(prefKey, PhonePrefs.SIGNAL_OFF) ?: PhonePrefs.SIGNAL_OFF
        val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
        content.addView(textView(label, 13f, Color.WHITE, bold = true), matchParentParams(top = 10))
        content.addView(
            capsuleButton(options[selectedIndex].second) {
                AlertDialog.Builder(this)
                    .setTitle(label)
                    .setSingleChoiceItems(options.map { it.second }.toTypedArray(), selectedIndex) { dialog, index ->
                        val (value, _) = options[index]
                        prefs.edit().putString(prefKey, value).apply()
                        dialog.dismiss()
                        if (value != PhonePrefs.SIGNAL_OFF) preview(value)
                        renderCurrentScreen()
                    }
                    .setNegativeButton("Закрыть", null)
                    .show()
            },
            matchParentParams(top = 4)
        )
    }

    private fun addAudioSlider(content: LinearLayout, label: String, stream: Int) {
        val initial = PhoneAudioController.streamPercent(this, stream)
        val line = sliderTitle(label, initial)
        content.addView(line.first, matchParentParams(top = 14))
        val seek = createSeekBar(100, initial)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                line.second.text = "$progress%"
                if (fromUser) PhoneAudioController.setStreamPercent(this@MainActivity, stream, progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        content.addView(seek, matchParentParams(top = 0))
    }

    private fun sliderTitle(label: String, value: Int, suffix: String = "%"): Pair<LinearLayout, TextView> {
        val valueView = textView("$value$suffix", 13f, TEAL, bold = true).apply {
            gravity = Gravity.END
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(textView(label, 13f, Color.WHITE), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(valueView, LinearLayout.LayoutParams(dp(60), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return row to valueView
    }

    private fun checkBoxRow(label: String, checked: Boolean, onChanged: (Boolean) -> Unit): CheckBox {
        return CheckBox(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            buttonTintList = ColorStateList.valueOf(TEAL)
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
            minHeight = dp(48)
            setPadding(0, dp(3), 0, dp(3))
        }
    }

    private fun createSeekBar(max: Int, value: Int): SeekBar {
        return SeekBar(this).apply {
            this.max = max
            progress = value.coerceIn(0, max)
            progressTintList = ColorStateList.valueOf(TEAL)
            thumbTintList = ColorStateList.valueOf(TEAL)
            progressBackgroundTintList = ColorStateList.valueOf(0xFF526168.toInt())
            contentDescription = "Регулятор громкости"
        }
    }

    private fun newPage(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(26))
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
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setBackgroundColor(DEEP_BLUE)
        }
        setContentView(scroll)
    }

    private fun capsuleButton(text: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = dp(58)
            stateListAnimator = null
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF253138.toInt(), 0xFF182329.toInt())
            ).apply {
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), BRONZE)
            }
            setPadding(dp(16), dp(10), dp(16), dp(10))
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

    private fun playTestTone() {
        try {
            toneGenerator?.release()
            toneGenerator = ToneGenerator(AudioManager.STREAM_RING, 70).also {
                it.startTone(ToneGenerator.TONE_PROP_BEEP, 450)
            }
            Handler(Looper.getMainLooper()).postDelayed({
                toneGenerator?.stopTone()
                toneGenerator?.release()
                toneGenerator = null
            }, 600)
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Не удалось воспроизвести тестовый звук", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CONNECTION_REFRESH_INTERVAL_MS = 6_000L
        private val DEEP_BLUE = 0xFF09141A.toInt()
        private val TEAL = 0xFF5EEAD4.toInt()
        private val MUTED = 0xFFB0BEC5.toInt()
        private val BRONZE = 0xFF74664D.toInt()
    }
}
