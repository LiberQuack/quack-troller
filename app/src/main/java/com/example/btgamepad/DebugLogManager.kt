package com.example.btgamepad

import android.util.Log

// Read with: adb logcat -s BleGamepadServer MainActivity GamepadOverlayService
object DebugLogManager {
    const val TAG = "QuackTroller"

    fun d(tag: String = TAG, message: String) = Log.d(tag, message)
    fun i(tag: String = TAG, message: String) = Log.i(tag, message)
    fun w(tag: String = TAG, message: String) = Log.w(tag, message)
    fun e(tag: String = TAG, message: String, tr: Throwable? = null) = Log.e(tag, message, tr)
}
