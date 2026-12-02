package com.example.btgamepad.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.btgamepad.layout.*
import kotlin.math.hypot
import kotlin.math.roundToInt

private val Hint = Color(0xFFB0B0C0)
private val Row = Color(0xFF2B2C3C)

/** A row in a picker list: a name, a short label on the right, highlighted when selected */
@Composable
internal fun PickerRow(name: String, label: String, labelColor: Color, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (selected) Color(0xFF2979FF) else Row).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(name, color = Color.White, fontSize = 12.sp)
        Text(label, color = labelColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** Picks what a button does: a gamepad input, a macro from the library, or a new macro (assigned once saved) */
@Composable
fun ActionPickerDialog(
    title: String,
    allowNone: Boolean,
    current: Action?,
    macros: List<Macro>,
    onSaveMacro: (Macro) -> Unit,
    onDismiss: () -> Unit,
    onSelect: (Action?) -> Unit
) {
    var creating by remember { mutableStateOf<Macro?>(null) }
    ModalShell(title, onDismiss = onDismiss, scrollable = false) {
        LazyColumn(modifier = Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (allowNone) {
                item { PickerRow("None (Unassigned)", "", Color.White, current == null) { onSelect(null) } }
            }
            items(GamepadInput.entries) { input ->
                PickerRow(input.displayName, input.shortLabel, Color(input.defaultColorHex), current == input.action) { onSelect(input.action) }
            }
            item { Text("Macros", color = Color(0xFF81D4FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp)) }
            items(macros) { macro ->
                val action = Action.PlayMacro(macro.id)
                PickerRow(macro.name, "${macro.durationMs} ms", Color(Action.MACRO_COLOR), current == action) { onSelect(action) }
            }
            item { PickerRow("+ New macro", "", Color.White, false) { creating = newMacro(macros) } }
        }
    }
    creating?.let { macro ->
        MacroEditorDialog(macro, onDismiss = { creating = null }) { saved ->
            onSaveMacro(saved)
            creating = null
            onSelect(Action.PlayMacro(saved.id))
        }
    }
}

private fun newMacro(macros: List<Macro>) = Macro(
    name = "Macro ${macros.size + 1}",
    steps = listOf(MacroStep(0, MacroAction.Button(GamepadInput.A, true)), MacroStep(100, MacroAction.Button(GamepadInput.A, false)))
)

/** The shared macro library: every layout can assign these */
@Composable
fun MacroLibraryDialog(macros: List<Macro>, onSave: (Macro) -> Unit, onDelete: (String) -> Unit, onDismiss: () -> Unit) {
    var editing by remember { mutableStateOf<Macro?>(null) }
    var deleting by remember { mutableStateOf<Macro?>(null) }
    ModalShell("Macros", onDismiss = onDismiss, headerAction = {
        EditorChip("+ New", Color(0xFF2979FF), Color.White) { editing = newMacro(macros) }
    }) {
        Text("Shared by every layout. Assign one to a button from its input picker; it plays once per press.", color = Hint, fontSize = 10.sp)
        if (macros.isEmpty()) {
            Text("No macros yet", color = Color.Gray, fontSize = 12.sp)
        }
        macros.forEach { macro ->
            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Row).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(macro.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("${macro.steps.size} steps · ${macro.durationMs} ms", color = Hint, fontSize = 10.sp)
                }
                IconButton({ editing = macro }, Modifier.size(30.dp)) { Icon(Icons.Default.Edit, "Edit", tint = Color(0xFF00E5FF), modifier = Modifier.size(16.dp)) }
                EditorChip("Duplicate", Color(0xFF3A3A50), Color.White) { onSave(macro.copy(id = Macro(name = "").id, name = "${macro.name} copy")) }
                IconButton({ deleting = macro }, Modifier.size(30.dp)) { Icon(Icons.Default.Delete, "Delete", tint = Color(0xFFEF5350), modifier = Modifier.size(16.dp)) }
            }
        }
    }
    editing?.let { macro ->
        MacroEditorDialog(macro, onDismiss = { editing = null }) { saved ->
            onSave(saved)
            editing = null
        }
    }
    deleting?.let { macro ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Color(0xFF22222E),
            title = { Text("Delete “${macro.name}”?", color = Color.White) },
            text = { Text("Buttons assigned to it will do nothing until you reassign them.", color = Color(0xFFDDDDDD), fontSize = 13.sp) },
            confirmButton = {
                Button(onClick = { onDelete(macro.id); deleting = null }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))) { Text("Delete", color = Color.White) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel", color = Color.LightGray) } }
        )
    }
}

private enum class StepKind(val label: String) { PRESS("Press"), RELEASE("Release"), TRIGGER("Trigger"), TILT("Tilt") }

private fun MacroAction.kind(): StepKind = when (this) {
    is MacroAction.Button -> if (pressed) StepKind.PRESS else StepKind.RELEASE
    is MacroAction.Trigger -> StepKind.TRIGGER
    is MacroAction.Tilt -> StepKind.TILT
}

/** The step turned into another kind, keeping what still makes sense (the input of a press made a release) */
private fun MacroAction.asKind(kind: StepKind): MacroAction {
    val input = (this as? MacroAction.Button)?.input ?: GamepadInput.A
    return when (kind) {
        StepKind.PRESS -> MacroAction.Button(input, true)
        StepKind.RELEASE -> MacroAction.Button(input, false)
        StepKind.TRIGGER -> this as? MacroAction.Trigger ?: MacroAction.Trigger(GamepadInput.LT, 0.5f)
        StepKind.TILT -> this as? MacroAction.Tilt ?: MacroAction.Tilt(StickSide.LEFT, 0f, -1f)
    }
}

/** Edits a macro: its steps one after another, each after a wait in milliseconds */
@Composable
fun MacroEditorDialog(macro: Macro, onDismiss: () -> Unit, onSave: (Macro) -> Unit) {
    var draft by remember(macro) { mutableStateOf(macro) }
    var pickingInput by remember { mutableStateOf<Int?>(null) }
    fun update(index: Int, step: MacroStep) {
        draft = draft.copy(steps = draft.steps.mapIndexed { i, s -> if (i == index) step else s })
    }
    fun move(index: Int, by: Int) {
        val steps = draft.steps.toMutableList()
        val target = index + by
        if (target !in steps.indices) {
            return
        }
        steps.add(target, steps.removeAt(index))
        draft = draft.copy(steps = steps)
    }

    ModalShell("Edit macro", onDismiss = onDismiss) {
        OutlinedTextField(draft.name, { draft = draft.copy(name = it) }, label = { Text("Name") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth())
        SectionTitle("Timeline · ${draft.durationMs} ms")
        MacroTimeline(draft)
        SectionTitle("Steps")
        Text("Each step waits, then acts. Anything still held when it ends is let go.", color = Hint, fontSize = 10.sp)
        val starts = draft.timeline().map { it.first }
        draft.steps.forEachIndexed { index, step ->
            StepRow(
                index = index,
                at = starts[index],
                step = step,
                onChange = { update(index, it) },
                onPickInput = { pickingInput = index },
                onMove = { move(index, it) },
                onDelete = { draft = draft.copy(steps = draft.steps.filterIndexed { i, _ -> i != index }) }
            )
        }
        EditorChip("+ Add step", Color(0xFF2979FF), Color.White) {
            val last = draft.steps.lastOrNull()
            var action: MacroAction = MacroAction.Button(GamepadInput.A, true)
            if (last != null) {
                action = last.action
            }
            draft = draft.copy(steps = draft.steps + MacroStep(if (last == null) 0 else 50, action))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Cancel", color = Color.LightGray) }
            Button(onClick = { onSave(draft.copy(name = draft.name.trim().ifEmpty { "Macro" })) }) { Text("Save") }
        }
    }

    pickingInput?.let { index ->
        val step = draft.steps[index]
        val action = step.action as? MacroAction.Button ?: return@let
        InputPickerDialog("Input", false, action.input, { pickingInput = null }) { chosen ->
            if (chosen != null) {
                update(index, step.copy(action = action.copy(input = chosen)))
            }
            pickingInput = null
        }
    }
}

@Composable
private fun StepRow(
    index: Int,
    at: Int,
    step: MacroStep,
    onChange: (MacroStep) -> Unit,
    onPickInput: () -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Row).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${index + 1}", color = Hint, fontSize = 11.sp, modifier = Modifier.width(16.dp))
            Text("at $at ms", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(78.dp))
            Text("wait", color = Hint, fontSize = 11.sp)
            OutlinedTextField(
                value = step.waitMs.toString(),
                onValueChange = { text -> onChange(step.copy(waitMs = (text.filter(Char::isDigit).toIntOrNull() ?: 0).coerceAtMost(MacroStep.MAX_WAIT_MS))) },
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(92.dp).heightIn(min = 44.dp),
                suffix = { Text("ms", color = Hint, fontSize = 11.sp) }
            )
            Spacer(Modifier.weight(1f))
            EditorChip("▲", Color(0xFF3A3A50), Color.White) { onMove(-1) }
            EditorChip("▼", Color(0xFF3A3A50), Color.White) { onMove(1) }
            IconButton(onDelete, Modifier.size(28.dp)) { Icon(Icons.Default.Delete, "Delete step", tint = Color(0xFFEF5350), modifier = Modifier.size(15.dp)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            StepKind.entries.forEach { kind ->
                FilterChip(selected = step.action.kind() == kind, onClick = { onChange(step.copy(action = step.action.asKind(kind))) }, label = { Text(kind.label, fontSize = 11.sp) }, colors = chipColors)
            }
        }
        when (val action = step.action) {
            is MacroAction.Button -> PickerRow("Input", action.input.displayName, Color(action.input.defaultColorHex), false, onPickInput)
            is MacroAction.Trigger -> {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(GamepadInput.LT, GamepadInput.RT).forEach { trigger ->
                        FilterChip(selected = action.input == trigger, onClick = { onChange(step.copy(action = action.copy(input = trigger))) }, label = { Text(trigger.shortLabel, fontSize = 11.sp) }, colors = chipColors)
                    }
                }
                RatioSlider("Pull", action.amount, 0f..1f) { onChange(step.copy(action = action.copy(amount = (it * 100f).roundToInt() / 100f))) }
            }
            is MacroAction.Tilt -> {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StickSide.entries.forEach { side ->
                            FilterChip(selected = action.stick == side, onClick = { onChange(step.copy(action = action.copy(stick = side))) }, label = { Text(side.displayName, fontSize = 11.sp) }, colors = chipColors)
                        }
                        Text("x ${format(action.x)} · y ${format(action.y)}", color = Color.White, fontSize = 11.sp)
                        EditorChip("Center", Color(0xFF3A3A50), Color.White) { onChange(step.copy(action = action.copy(x = 0f, y = 0f))) }
                    }
                    TiltPad(action.x, action.y) { x, y -> onChange(step.copy(action = action.copy(x = x, y = y))) }
                }
            }
        }
    }
}

private fun format(value: Float): String = "${(value * 100f).roundToInt() / 100f}"

/** Drag or tap the dot to set a stick's tilt (snapped to steps of 0.05, kept inside the circle) */
@Composable
private fun TiltPad(x: Float, y: Float, onChange: (Float, Float) -> Unit) {
    fun set(position: Offset, size: Float) {
        val radius = size / 2f
        var dx = (position.x - radius) / radius
        var dy = (position.y - radius) / radius
        val length = hypot(dx, dy)
        if (length > 1f) {
            dx /= length
            dy /= length
        }
        onChange((dx * 20f).roundToInt() / 20f, (dy * 20f).roundToInt() / 20f)
    }
    Canvas(
        Modifier.size(96.dp)
            .pointerInput(Unit) { detectTapGestures { set(it, size.width.toFloat()) } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> set(change.position, size.width.toFloat()) } }
    ) {
        val radius = size.width / 2f
        val center = Offset(radius, radius)
        drawCircle(Color(0xFF22222E), radius, center)
        drawCircle(Color(0xFF5C6BC0), radius - 1.dp.toPx(), center, style = Stroke(2.dp.toPx()))
        drawLine(Color.White.copy(alpha = 0.15f), Offset(0f, radius), Offset(size.width, radius), 1.dp.toPx())
        drawLine(Color.White.copy(alpha = 0.15f), Offset(radius, 0f), Offset(radius, size.height), 1.dp.toPx())
        drawCircle(Color(0xFF00E5FF), 7.dp.toPx(), center + Offset(x, y) * radius)
    }
}

/** One lane per input the macro touches, with a bar for each stretch it's held (brighter = pulled or tilted further) */
@Composable
private fun MacroTimeline(macro: Macro) {
    data class Bar(val lane: String, val start: Int, val end: Int, val strength: Float)
    val textMeasurer = rememberTextMeasurer()
    val total = macro.durationMs.coerceAtLeast(1)
    val bars = mutableListOf<Bar>()
    val since = mutableMapOf<String, Pair<Int, Float>>()
    var previous = MacroState()
    fun lanes(state: MacroState): Map<String, Float> {
        val held = state.buttons.associate { it.shortLabel to 1f }.toMutableMap()
        if (state.lt > 0f) held["LT"] = state.lt
        if (state.rt > 0f) held["RT"] = state.rt
        if (state.lx != 0f || state.ly != 0f) held["LS"] = hypot(state.lx, state.ly).coerceAtMost(1f)
        if (state.rx != 0f || state.ry != 0f) held["RS"] = hypot(state.rx, state.ry).coerceAtMost(1f)
        return held
    }
    for ((at, state) in macro.timeline() + (total to MacroState())) {
        val before = lanes(previous)
        val now = lanes(state)
        for ((lane, strength) in before) {
            if (now[lane] == strength) continue
            val (start, s) = since.remove(lane) ?: continue
            bars += Bar(lane, start, at, s)
        }
        for ((lane, strength) in now) {
            if (before[lane] == strength) continue
            since[lane] = at to strength
        }
        previous = state
    }
    val laneNames = bars.map { it.lane }.distinct()
    if (laneNames.isEmpty()) {
        Text("Nothing pressed yet", color = Color.Gray, fontSize = 11.sp)
        return
    }
    Canvas(Modifier.fillMaxWidth().height((laneNames.size * 18 + 16).dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1B1C22)).border(1.dp, Color(0xFF333542), RoundedCornerShape(8.dp))) {
        val labelWidth = 40.dp.toPx()
        val laneHeight = 18.dp.toPx()
        val width = size.width - labelWidth - 8.dp.toPx()
        laneNames.forEachIndexed { i, lane ->
            val top = 4.dp.toPx() + i * laneHeight
            val label = textMeasurer.measure(lane, TextStyle(color = Hint, fontSize = 10.sp, fontWeight = FontWeight.SemiBold))
            drawText(label, topLeft = Offset(6.dp.toPx(), top + (laneHeight - label.size.height) / 2f))
            for (bar in bars.filter { it.lane == lane }) {
                val left = labelWidth + width * bar.start / total
                val barWidth = (width * (bar.end - bar.start) / total).coerceAtLeast(3.dp.toPx())
                drawRect(Color(0xFF26C6DA).copy(alpha = 0.35f + 0.6f * bar.strength), Offset(left, top + 3.dp.toPx()), Size(barWidth, laneHeight - 6.dp.toPx()))
            }
        }
        val end = textMeasurer.measure("$total ms", TextStyle(color = Hint, fontSize = 9.sp))
        drawText(end, topLeft = Offset(size.width - end.size.width - 6.dp.toPx(), size.height - end.size.height - 1.dp.toPx()))
    }
}
