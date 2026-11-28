package com.example.btgamepad

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Plays the host's force-feedback output report (Report ID 3) on the phone's vibrator
class Haptics(private val context: Context) {
    private val vibrator: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    fun onOutputReport(data: ByteArray) {
        if (data.size < 5) return
        val motorMask = data[0].toInt() and 0xFF
        val ltMag = data[1].toInt() and 0xFF
        val rtMag = data[2].toInt() and 0xFF
        val leftGrip = data[3].toInt() and 0xFF
        val rightGrip = data[4].toInt() and 0xFF
        val duration10ms = if (data.size >= 6) (data[5].toInt() and 0xFF) else 5
        val durationMs = if (duration10ms > 0) duration10ms * 10L else 50L

        DebugLogManager.d(TAG, "Haptic Output Report: mask=0x${Integer.toHexString(motorMask)}, LT=$ltMag, RT=$rtMag, LG=$leftGrip, RG=$rightGrip, dur=${durationMs}ms")

        CoroutineScope(Dispatchers.Default).launch {
            triggerHapticVibration(motorMask, ltMag, rtMag, leftGrip, rightGrip, durationMs)
        }
    }

    private fun triggerHapticVibration(
        motorMask: Int,
        ltMag: Int,
        rtMag: Int,
        leftGrip: Int,
        rightGrip: Int,
        durationMs: Long
    ) {
        try {
            val maxIntensity = maxOf(ltMag, rtMag, leftGrip, rightGrip)
            if (maxIntensity <= 0 && motorMask == 0) {
                vibrator?.cancel()
                return
            }

            val vib = vibrator ?: return
            if (!vib.hasVibrator()) return

            val amplitude = ((maxIntensity / 100f) * 255).roundToInt().coerceIn(1, 255)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = if (vib.hasAmplitudeControl()) {
                    VibrationEffect.createOneShot(durationMs.coerceIn(10L, 5000L), amplitude)
                } else {
                    VibrationEffect.createOneShot(durationMs.coerceIn(10L, 5000L), VibrationEffect.DEFAULT_AMPLITUDE)
                }
                vib.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(durationMs.coerceIn(10L, 5000L))
            }
        } catch (e: Exception) {
            DebugLogManager.w(TAG, "Haptic vibration error: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "Haptics"
    }
}
