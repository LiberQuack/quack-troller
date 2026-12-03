package com.example.btgamepad

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.btgamepad.layout.LayoutsDocument
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// Short tick on every new press, scaled by the user's feedback slider; [tick]'s strength makes it weaker
class PressHaptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    @Volatile
    var scale: Float = LayoutsDocument.DEFAULT_HAPTIC_SCALE

    fun tick(strength: Float = 1f) {
        val s = scale
        if (s <= 0f) return
        val vib = vibrator ?: return
        if (!vib.hasAmplitudeControl()) {
            // Without amplitude control, a weaker tick is a shorter one
            val durationMs = (10f * s * strength).roundToLong().coerceIn(1L, 200L)
            vib.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
            return
        }
        val durationMs = (10f * s).roundToLong().coerceIn(1L, 200L)
        val amplitude = (80f * s * strength).roundToInt().coerceIn(1, 255)
        vib.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
    }
}
