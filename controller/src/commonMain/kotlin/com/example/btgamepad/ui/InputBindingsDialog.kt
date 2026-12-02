package com.example.btgamepad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.btgamepad.layout.AxisTarget
import com.example.btgamepad.layout.GamepadInput
import com.example.btgamepad.layout.GamepadLayout
import com.example.btgamepad.layout.GyroActivation
import com.example.btgamepad.layout.GyroConfig
import com.example.btgamepad.layout.GyroMode
import com.example.btgamepad.layout.InputBindings
import com.example.btgamepad.layout.KeyAction
import com.example.btgamepad.layout.KeyBinding
import com.example.btgamepad.layout.LayoutRepository
import com.example.btgamepad.layout.LocalInputEnvironment
import com.example.btgamepad.layout.Macro
import com.example.btgamepad.layout.displayName
import com.example.btgamepad.layout.ShakeBinding
import com.example.btgamepad.layout.ShakeDirection
import kotlin.math.roundToInt

private val Accent = Color(0xFF81D4FA)
private val Muted = Color(0xFFB0B0C0)
private val Warning = Color(0xFFFFB74D)

// Physical keys, gyro and shake for one layout; every change is saved right away
@Composable
fun InputBindingsDialog(layout: GamepadLayout, repository: LayoutRepository, onDismiss: () -> Unit) {
    val doc by repository.document.collectAsState()
    val bindings = doc.layouts.firstOrNull { it.id == layout.id }?.bindings ?: layout.bindings
    val save = { next: InputBindings -> repository.updateBindings(layout.id, next) }

    ModalShell("Keys & Motion: ${layout.name}", onDismiss = onDismiss) {
        KeysSection(bindings.keys, doc.macros, repository::saveMacro) { save(bindings.copy(keys = it)) }
        GyroSection(bindings.gyro) { save(bindings.copy(gyro = it)) }
        ShakeSection(bindings.shakes, doc.macros, repository::saveMacro) { save(bindings.copy(shakes = it)) }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Note(text: String, color: Color = Muted) {
    Text(text, color = color, fontSize = 11.sp)
}

@Composable
private fun ListRow(title: String, detail: String, onClick: () -> Unit, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF2B2C3C))
            .clickable(onClick = onClick).padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(detail, color = Muted, fontSize = 12.sp)
        TextButton(onClick = onRemove) { Text("Remove", color = Color(0xFFEF5350), fontSize = 11.sp) }
    }
}

@Composable
private fun <T> ChoiceChips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { option ->
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option), fontSize = 11.sp) }, colors = chipColors)
        }
    }
}

@Composable
private fun LabeledSlider(label: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.LightGray, fontSize = 11.sp, modifier = Modifier.width(92.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
        Text(valueText, color = Color.White, fontSize = 11.sp, modifier = Modifier.width(64.dp).padding(start = 6.dp))
    }
}

@Composable
private fun KeysSection(keys: List<KeyBinding>, macros: List<Macro>, onSaveMacro: (Macro) -> Unit, onChange: (List<KeyBinding>) -> Unit) {
    val env = LocalInputEnvironment.current
    var capturing by remember { mutableStateOf(false) }
    var pendingKey by remember { mutableStateOf<String?>(null) }

    // Stop capturing if the dialog closes while waiting for a key
    DisposableEffect(env) { onDispose { env?.engine?.keyCapture = null } }

    Heading("Physical keys")
    env?.let { Note(it.keysNote) }
    keys.forEach { binding ->
        ListRow(binding.key, binding.actionName(macros), onClick = { pendingKey = binding.key }) {
            onChange(keys.filterNot { it.key == binding.key })
        }
    }
    if (env == null) {
        Note("Keys can be assigned from the app or the web controller.")
        return
    }
    if (capturing) {
        // Keys go to the dialog's window while it is open, so it listens itself
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.focusRequester(focus).focusable().onPreviewKeyEvent { event ->
                    val key = env.keyName(event) ?: return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown) {
                        env.engine.onKey(key, true)
                    }
                    true
                }
            ) { Note("Press the key to assign...", Warning) }
            TextButton(onClick = { capturing = false; env.engine.keyCapture = null }) { Text("Cancel", fontSize = 11.sp) }
        }
    } else {
        OutlinedButton(onClick = {
            capturing = true
            env.engine.keyCapture = { key -> capturing = false; pendingKey = key }
        }) { Text("+ Add key", fontSize = 12.sp) }
    }

    pendingKey?.let { key ->
        KeyActionPicker(key, macros, onSaveMacro, onDismiss = { pendingKey = null }) { action ->
            onChange(keys.filterNot { it.key == key } + KeyBinding(key, action))
            pendingKey = null
        }
    }
}

@Composable
private fun KeyActionPicker(key: String, macros: List<Macro>, onSaveMacro: (Macro) -> Unit, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    var pickingAction by remember { mutableStateOf(false) }
    ModalShell("$key does...", onDismiss = onDismiss) {
        KeyAction.entries.forEach { action ->
            PickerRow(action.displayName, "Gyro", Muted, false) { onSelect(action.id) }
        }
        PickerRow("A gamepad input or a macro...", "", Muted, false) { pickingAction = true }
    }
    if (pickingAction) {
        ActionPickerDialog("$key presses", false, null, macros, onSaveMacro, { pickingAction = false }) { chosen ->
            pickingAction = false
            chosen?.let { onSelect(it.id) }
        }
    }
}

@Composable
private fun GyroSection(gyro: GyroConfig, onChange: (GyroConfig) -> Unit) {
    val env = LocalInputEnvironment.current
    Heading("Gyro")
    env?.motionUnavailableReason?.let { Note("Unavailable here: $it", Warning) }
    ChoiceChips(GyroMode.entries, gyro.mode, { it.displayName }) { onChange(gyro.copy(mode = it)) }
    Note(gyro.mode.description)
    if (gyro.mode == GyroMode.OFF) {
        return
    }

    AxisRow("Turn like a wheel (roll)", gyro.roll, gyro.invertRoll,
        { onChange(gyro.copy(roll = it)) }, { onChange(gyro.copy(invertRoll = it)) })
    AxisRow("Tip forward/back (pitch)", gyro.pitch, gyro.invertPitch,
        { onChange(gyro.copy(pitch = it)) }, { onChange(gyro.copy(invertPitch = it)) })
    if (gyro.mode == GyroMode.RATE) {
        AxisRow("Turn left/right (yaw)", gyro.yaw, gyro.invertYaw,
            { onChange(gyro.copy(yaw = it)) }, { onChange(gyro.copy(invertYaw = it)) })
    }

    if (gyro.mode == GyroMode.TILT) {
        LabeledSlider("Full lock at", "${gyro.range.roundToInt()}°", gyro.range, 10f..90f) { onChange(gyro.copy(range = it)) }
    } else {
        LabeledSlider("Full speed at", "${gyro.range.roundToInt()}°/s", gyro.range, 30f..720f) { onChange(gyro.copy(range = it)) }
    }
    LabeledSlider("Deadzone", "${(gyro.deadzone * 100).roundToInt()}%", gyro.deadzone, 0f..0.3f) { onChange(gyro.copy(deadzone = it)) }
    LabeledSlider("Min output", "${(gyro.minOutput * 100).roundToInt()}%", gyro.minOutput, 0f..0.5f) { onChange(gyro.copy(minOutput = it)) }
    Note("Min output skips the game's own stick deadzone so small turns register (Steam suggests ~30% to start).")

    Text("Activation", color = Color.LightGray, fontSize = 11.sp)
    ChoiceChips(GyroActivation.entries, gyro.activation, { it.displayName }) { onChange(gyro.copy(activation = it)) }
    if (gyro.activation != GyroActivation.ALWAYS) {
        Note("Assign a key to \"Gyro button\" above.")
    }
    env?.let { e ->
        OutlinedButton(onClick = { e.engine.recenter() }) { Text("Recenter now", fontSize = 12.sp) }
    }
}

@Composable
private fun AxisRow(label: String, target: AxisTarget, inverted: Boolean, onTarget: (AxisTarget) -> Unit, onInvert: (Boolean) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.LightGray, fontSize = 11.sp, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { picking = true }) { Text(target.displayName, fontSize = 11.sp) }
        Checkbox(checked = inverted, onCheckedChange = onInvert)
        Text("Invert", color = Muted, fontSize = 11.sp)
    }
    if (picking) {
        ModalShell(label, onDismiss = { picking = false }) {
            AxisTarget.entries.forEach { option ->
                PickerRow(option.displayName, if (option == target) "✓" else "", Muted, false) { onTarget(option); picking = false }
            }
        }
    }
}

@Composable
private fun ShakeSection(shakes: List<ShakeBinding>, macros: List<Macro>, onSaveMacro: (Macro) -> Unit, onChange: (List<ShakeBinding>) -> Unit) {
    val env = LocalInputEnvironment.current
    var editing by remember { mutableStateOf<Int?>(null) }
    Heading("Shake")
    env?.motionUnavailableReason?.let { Note("Unavailable here: $it", Warning) }
    shakes.forEachIndexed { index, shake ->
        ListRow(shake.input.displayName(macros), "${shake.direction.displayName}, ${shake.threshold.roundToInt()} m/s²",
            onClick = { editing = index }) {
            onChange(shakes.filterIndexed { i, _ -> i != index })
        }
    }
    OutlinedButton(onClick = {
        onChange(shakes + ShakeBinding())
        editing = shakes.size
    }) { Text("+ Add shake", fontSize = 12.sp) }

    val index = editing ?: return
    val shake = shakes.getOrNull(index) ?: return
    val update = { next: ShakeBinding -> onChange(shakes.mapIndexed { i, s -> if (i == index) next else s }) }
    var pickingInput by remember { mutableStateOf(false) }
    ModalShell("Shake", onDismiss = { editing = null }) {
        Text("Direction", color = Color.LightGray, fontSize = 11.sp)
        ChoiceChips(ShakeDirection.entries, shake.direction, { it.displayName }) { update(shake.copy(direction = it)) }
        LabeledSlider("Strength", "${shake.threshold.roundToInt()} m/s²", shake.threshold, 8f..40f) { update(shake.copy(threshold = it)) }
        Note("Lower = a gentler shake triggers it.")
        Text("Presses", color = Color.LightGray, fontSize = 11.sp)
        OutlinedButton(onClick = { pickingInput = true }) { Text(shake.input.displayName(macros), fontSize = 12.sp) }
    }
    if (pickingInput) {
        ActionPickerDialog("Shake presses", false, shake.input, macros, onSaveMacro, { pickingInput = false }) { chosen ->
            chosen?.let { update(shake.copy(input = it)) }
            pickingInput = false
        }
    }
}
