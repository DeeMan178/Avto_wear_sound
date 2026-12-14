package com.custom.autosoundwatch

import android.content.Context
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Applies the last stable watch state even if Android kills the app process in the background. */
class PhoneProfileApplyWorker(
    context: Context,
    workerParams: WorkerParameters
) : Worker(context, workerParams) {
    override fun doWork(): Result {
        val state = inputData.getString(INPUT_STATE)
        if (state != PhonePrefs.STATE_ON_WRIST && state != PhonePrefs.STATE_OFF_WRIST) {
            return Result.failure()
        }

        return try {
            if (PhoneStateCoordinator.applyProfileIfCurrent(applicationContext, state)) {
                PhonePrefs.notifyUi(applicationContext)
            }
            Result.success()
        } catch (error: RuntimeException) {
            Log.e(TAG, "Could not apply phone profile in background", error)
            Result.retry()
        }
    }

    companion object {
        const val INPUT_STATE = "input_watch_state"
        private const val TAG = "AutoSoundWatch"
    }
}
