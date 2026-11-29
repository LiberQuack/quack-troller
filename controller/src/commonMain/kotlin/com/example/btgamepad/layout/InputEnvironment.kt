package com.example.btgamepad.layout

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.key.KeyEvent

// What this platform can do, so the bindings editor can capture keys and explain what is unavailable
class InputEnvironment(
    val engine: InputBindingsEngine,
    val motionUnavailableReason: String?,
    val keysNote: String,
    // Name for a key that reaches a focused editor (dialogs are their own window on Android); null when keys arrive elsewhere
    val keyName: (KeyEvent) -> String? = { null }
)

val LocalInputEnvironment = staticCompositionLocalOf<InputEnvironment?> { null }
