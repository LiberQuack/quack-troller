package com.example.btgamepad

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.btgamepad.layout.LayoutsDocument
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// Short tick on every new press, scaled by the user's feedback slider
class PressHaptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    @Volatile
    var scale: Float = LayoutsDocument.DEFAULT_HAPTIC_SCALE

    fun tick() {
        val s = scale
        if (s <= 0f) return
        val vib = vibrator ?: return
        val durationMs = (10f * s).roundToLong().coerceIn(1L, 200L)
        val amplitude = if (vib.hasAmplitudeControl()) {
            (80f * s).roundToInt().coerceIn(1, 255)
        } else {
            VibrationEffect.DEFAULT_AMPLITUDE
        }
        vib.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
    }
}
