package com.example.btgamepad

import android.view.KeyEvent

// Name a key binding stores: KEYCODE_VOLUME_UP -> VOLUME_UP (matches the web client's names)
fun androidKeyName(keyCode: Int): String = KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")

// Keys the overlay can read straight from the phone's input devices (Linux key codes), by binding name
val OVERLAY_KEY_CODES = mapOf(
    "VOLUME_UP" to 115,
    "VOLUME_DOWN" to 114,
    "VOLUME_MUTE" to 113,
    "CAMERA" to 212,
    "MEDIA_PLAY_PAUSE" to 164,
    "MEDIA_NEXT" to 163,
    "MEDIA_PREVIOUS" to 165,
    "HEADSETHOOK" to 226
)
