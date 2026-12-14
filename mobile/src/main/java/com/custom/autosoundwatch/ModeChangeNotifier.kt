package com.custom.autosoundwatch

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/** Plays the user's selected, short signal only after an actual profile transition. */
object ModeChangeNotifier {
    private const val TAG = "AutoSoundWatch"
    private val handler = Handler(Looper.getMainLooper())
    private val toneLock = Any()
    private var toneGenerator: ToneGenerator? = null
    private var pendingSecondTone: Runnable? = null
    private var pendingToneRelease: Runnable? = null

    fun notifyProfileChanged(context: Context, state: String) {
        val prefs = PhonePrefs.preferences(context)
        val sound = prefs.getString(PhonePrefs.KEY_MODE_CHANGE_SOUND, PhonePrefs.SIGNAL_OFF)
            ?: PhonePrefs.SIGNAL_OFF
        val vibration = prefs.getString(PhonePrefs.KEY_MODE_CHANGE_VIBRATION, PhonePrefs.SIGNAL_OFF)
            ?: PhonePrefs.SIGNAL_OFF
        playSound(sound)
        playVibration(context, vibration)

        Log.i(TAG, "Applied profile transition to $state; sound=$sound, vibration=$vibration")
    }

    fun previewSound(sound: String) {
        playSound(sound)
    }

    fun previewVibration(context: Context, vibration: String) {
        playVibration(context, vibration)
    }

    private fun playSound(sound: String) {
        if (sound == PhonePrefs.SIGNAL_OFF) return
        if (sound != PhonePrefs.SIGNAL_BEEP &&
            sound != PhonePrefs.SIGNAL_DOUBLE_BEEP &&
            sound != PhonePrefs.SIGNAL_CHIME
        ) return

        synchronized(toneLock) {
            pendingSecondTone?.let(handler::removeCallbacks)
            pendingSecondTone = null
            pendingToneRelease?.let(handler::removeCallbacks)
            pendingToneRelease = null
            toneGenerator?.let { previous ->
                runCatching {
                    previous.stopTone()
                    previous.release()
                }
            }
            toneGenerator = null

            val generator = runCatching {
                ToneGenerator(AudioManager.STREAM_MUSIC, 65)
            }.getOrElse { error ->
                Log.w(TAG, "Could not create profile-change tone", error)
                return
            }
            toneGenerator = generator

            val toneType = if (sound == PhonePrefs.SIGNAL_CHIME) {
                ToneGenerator.TONE_PROP_ACK
            } else {
                ToneGenerator.TONE_PROP_BEEP
            }
            generator.startTone(toneType, if (sound == PhonePrefs.SIGNAL_DOUBLE_BEEP) 110 else 240)

            val releaseTone = Runnable {
                synchronized(toneLock) {
                    if (toneGenerator === generator) {
                        generator.stopTone()
                        generator.release()
                        toneGenerator = null
                        pendingToneRelease = null
                        pendingSecondTone = null
                    }
                }
            }
            pendingToneRelease = releaseTone

            if (sound == PhonePrefs.SIGNAL_DOUBLE_BEEP) {
                val secondTone = Runnable {
                    synchronized(toneLock) {
                        if (toneGenerator === generator) {
                            generator.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
                        }
                        pendingSecondTone = null
                    }
                }
                pendingSecondTone = secondTone
                handler.postDelayed(secondTone, 210L)
                handler.postDelayed(releaseTone, 470L)
            } else {
                handler.postDelayed(releaseTone, 300L)
            }
        }
    }

    private fun playVibration(context: Context, vibration: String) {
        if (vibration == PhonePrefs.SIGNAL_OFF) return
        val timings = when (vibration) {
            PhonePrefs.SIGNAL_SHORT_VIBRATION -> longArrayOf(0L, 70L)
            PhonePrefs.SIGNAL_DOUBLE_VIBRATION -> longArrayOf(0L, 65L, 70L, 65L)
            PhonePrefs.SIGNAL_LONG_VIBRATION -> longArrayOf(0L, 220L)
            else -> return
        }

        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager)
                    .defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
            }
            if (vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
            }
        }.onFailure { error ->
            Log.w(TAG, "Could not play profile-change vibration", error)
        }
    }
}
