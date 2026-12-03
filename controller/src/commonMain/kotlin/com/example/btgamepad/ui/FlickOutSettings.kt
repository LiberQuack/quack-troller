package com.example.btgamepad.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.btgamepad.layout.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The config dialog's tabs, side by side */
@Composable
internal fun ConfigTabs(tabs: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF2B2C3C)).padding(3.dp)) {
        tabs.forEachIndexed { i, name ->
            var background = Color.Transparent
            var text = Color(0xFFD0D0DC)
            if (i == selected) {
                background = Color(0xFF2979FF)
                text = Color.White
            }
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(background).clickable { onSelect(i) }.padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(name, color = text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Flick out: on or off, how it triggers, what each direction fires; [onTry] tunes distance and speed on the controller */
@Composable
internal fun FlickOutSettings(draft: WidgetConfig, last: FlickOut, macros: List<Macro>, onChange: (WidgetConfig) -> Unit, onTry: () -> Unit, onPick: (Int) -> Unit) {
    val flickOut = draft.flickOut
    SwitchRow("Flick Out", "Flick out past the edge to press one more input or play a macro", flickOut != null) { on ->
        onChange(draft.copy(flickOut = last.takeIf { on }))
    }
    flickOut ?: return

    OptionCards("Trigger", FlickOutTrigger.entries, flickOut.trigger, { it.displayName }, { it.description }) {
        onChange(draft.copy(flickOut = flickOut.copy(trigger = it)))
    }

    if (draft.type == WidgetType.TWO_WAY_SLIDER) {
        SectionTitle("Ends")
        flickOut.actions.forEachIndexed { i, action -> InputRow(flickOutSlotTitle(draft, i), action?.displayName(macros)) { onPick(i) } }
    }
    if (draft.type != WidgetType.TWO_WAY_SLIDER) {
        SectionTitle("Directions")
        FlickOutDonut(
            flickOut,
            macros,
            onPick = onPick,
            onRotate = { steps -> onChange(draft.copy(flickOut = flickOut.copy(rotation = flickOut.rotation + steps * WidgetConfig.rotationStep(flickOut.actions.size))).clamped()) },
            onCount = { count -> onChange(draft.copy(flickOut = withSectionCount(flickOut, count)).clamped()) }
        )
        flickOut.actions.forEachIndexed { i, action -> InputRow(flickOutSlotTitle(draft, i), action?.displayName(macros)) { onPick(i) } }
    }

    SectionTitle("Distance & Speed")
    val speed = (flickOut.speed * 10f).roundToInt() / 10f
    Text("+${(flickOut.distance * 100f).roundToInt()}% past the edge, at $speed/s or faster", color = Color.White, fontSize = 12.sp)
    Button(onClick = onTry, modifier = Modifier.fillMaxWidth()) { Text("Try it on the controller") }
    Text("Flick the real widget and tune distance and speed while you do; your changes here are kept", color = Color(0xFFB0B0C0), fontSize = 10.sp)

    OptionCards("Widget input on a flick", FlickOutInput.entries, flickOut.widgetInput, { it.displayName }, { it.description }) {
        onChange(draft.copy(flickOut = flickOut.copy(widgetInput = it)))
    }
    if (flickOut.widgetInput == FlickOutInput.HOLD) {
        SecondsSetting("Hold for", flickOut.holdSeconds) { onChange(draft.copy(flickOut = flickOut.copy(holdSeconds = it)).clamped()) }
        Text("Only when you lift past the edge after a flick; touching the widget again lets go sooner. 0 s doesn't hold", color = Color(0xFFB0B0C0), fontSize = 10.sp)
    }
    if (draft.toggle) {
        Text("Toggle is on (General): the widget keeps its value while flicking out and holds it after every lift, so this choice doesn't apply", color = Color(0xFFFFD54F), fontSize = 10.sp)
    }
}

internal fun flickOutSlotTitle(widget: WidgetConfig, index: Int): String {
    if (widget.type == WidgetType.TWO_WAY_SLIDER) {
        if (widget.vertical) {
            return listOf("Past the top end", "Past the bottom end")[index]
        }
        return listOf("Past the left end", "Past the right end")[index]
    }
    val flickOut = widget.flickOut ?: return ""
    if (flickOut.actions.size == 1) {
        return "Any direction"
    }
    return "Section ${index + 1} · ${degrees(PadSlices.centerAngle(index, flickOut.actions.size, flickOut.rotation) % 360f)}"
}

/** Sections added empty or dropped from the end; the rotation snaps to the new steps */
private fun withSectionCount(flickOut: FlickOut, count: Int): FlickOut {
    var actions = flickOut.actions.take(count)
    while (actions.size < count) {
        actions = actions + null
    }
    val step = WidgetConfig.rotationStep(count)
    return flickOut.copy(actions = actions, rotation = (flickOut.rotation / step).roundToInt() * step)
}

/** The donut as the widget shows it: tap a section to assign it, turn it in steps, add or remove sections */
@Composable
private fun FlickOutDonut(flickOut: FlickOut, macros: List<Macro>, onPick: (Int) -> Unit, onRotate: (Int) -> Unit, onCount: (Int) -> Unit) {
    val count = flickOut.actions.size
    val step = degrees(WidgetConfig.rotationStep(count))
    val textMeasurer = rememberTextMeasurer()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (count > 1) {
                EditorChip("−$step", Color(0xFF3A3A50), Color.White) { onRotate(-1) }
            }
            Canvas(
                Modifier.size(150.dp).pointerInput(flickOut) {
                    detectTapGestures { pos ->
                        val c = size.width / 2f
                        onPick(PadSlices.sliceAt(pos.x - c, pos.y - c, count, flickOut.rotation))
                    }
                }
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val width = 26.dp.toPx()
                val radius = size.width / 2f - width / 2f
                val sweep = 360f / count
                var gap = 0f
                if (count > 1) {
                    gap = 3f
                }
                drawCircle(Color(0xFF1B1C22), size.width / 2f - width, center)
                for (i in 0 until count) {
                    val action = flickOut.actions[i]
                    var color = Color.White.copy(alpha = 0.10f)
                    if (action != null) {
                        color = Color(action.colorHex).copy(alpha = 0.6f)
                    }
                    val mid = PadSlices.centerAngle(i, count, flickOut.rotation)
                    drawArc(
                        color, mid - sweep / 2f + gap / 2f - 90f, sweep - gap, useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius), size = Size(radius * 2f, radius * 2f), style = Stroke(width)
                    )
                    var label = "—"
                    if (action != null) {
                        label = action.shortLabel(macros)
                    }
                    val text = textMeasurer.measure(label, TextStyle(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold))
                    val rad = mid * PI.toFloat() / 180f
                    val at = center + Offset(sin(rad), -cos(rad)) * radius
                    drawText(text, topLeft = Offset(at.x - text.size.width / 2f, at.y - text.size.height / 2f))
                }
            }
            if (count > 1) {
                EditorChip("+$step", Color(0xFF3A3A50), Color.White) { onRotate(1) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (count > 1) {
                EditorChip("−", Color(0xFF3A3A50), Color.White) { onCount(count - 1) }
            }
            var sections = "sections"
            if (count == 1) {
                sections = "section"
            }
            Text("$count $sections · ${degrees(flickOut.rotation)}", color = Color.White, fontSize = 12.sp)
            if (count < FlickOut.MAX_SECTIONS) {
                EditorChip("+", Color(0xFF3A3A50), Color.White) { onCount(count + 1) }
            }
        }
        Text("Tap a section to assign it; empty ones don't fire", color = Color(0xFFB0B0C0), fontSize = 10.sp)
    }
}

/**
 * Distance and speed, tuned while flicking the real widget: shows how the last flick measured up. [flick] is the
 * last flick's speed (radii per second), null before the first.
 */
@Composable
internal fun FlickOutTuning(widget: WidgetConfig, flick: Float?, onChange: (WidgetConfig) -> Unit, onBack: () -> Unit) {
    val flickOut = widget.flickOut ?: return
    Surface(
        color = Color(0xF222222E),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF00E5FF)),
        modifier = Modifier.width(300.dp)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Flick Out · ${widget.effectiveLabel()}", color = Color(0xFF00E5FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            RatioSlider("Distance", flickOut.distance, FlickOut.DISTANCE_RANGE, "+${(flickOut.distance * 100f).roundToInt()}%") {
                onChange(widget.copy(flickOut = flickOut.copy(distance = it)).clamped())
            }
            Text("Past the edge, from where the finger lands (the dashed line)", color = Color(0xFFB0B0C0), fontSize = 10.sp)
            val speed = (flickOut.speed * 10f).roundToInt() / 10f
            RatioSlider("Speed", flickOut.speed, FlickOut.SPEED_RANGE, "$speed/s") {
                onChange(widget.copy(flickOut = flickOut.copy(speed = it)).clamped())
            }
            Text("Widget sizes (center to edge) per second", color = Color(0xFFB0B0C0), fontSize = 10.sp)
            Text(flickVerdict(flick, flickOut.speed), color = Color.White, fontSize = 11.sp)
            Button(onClick = onBack, modifier = Modifier.fillMaxWidth().height(34.dp), contentPadding = PaddingValues(0.dp)) {
                Text("Back to settings", fontSize = 12.sp)
            }
        }
    }
}

private fun flickVerdict(flick: Float?, speed: Float): String {
    if (flick == null) {
        return "Flick past the dashed line to try it"
    }
    if (flick <= 0f) {
        return "That one didn't reach the dashed line"
    }
    val shown = (flick * 10f).roundToInt() / 10f
    if (flick < speed) {
        return "Last flick: $shown/s, too slow"
    }
    return "Last flick: $shown/s, fast enough"
}

/**
 * The tuning panel beside the widget being tried ([rect], canvas px): below it when there's room, else above, to the
 * right or to the left, kept inside the canvas.
 */
@Composable
internal fun FlickOutTuningPopup(widget: WidgetConfig, rect: WidgetRect, flick: Float?, onChange: (WidgetConfig) -> Unit, onBack: () -> Unit) {
    Box(
        Modifier.fillMaxSize().zIndex(30f).layout { measurable, constraints ->
            val panel = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            val gap = 12.dp.roundToPx()
            val maxX = (constraints.maxWidth - panel.width).coerceAtLeast(0)
            val maxY = (constraints.maxHeight - panel.height).coerceAtLeast(0)
            val besideX = (rect.centerX - panel.width / 2f).roundToInt().coerceIn(0, maxX)
            val besideY = (rect.centerY - panel.height / 2f).roundToInt().coerceIn(0, maxY)
            var x = besideX
            var y = 0
            when {
                rect.bottom + gap + panel.height <= constraints.maxHeight -> y = (rect.bottom + gap).roundToInt()
                rect.top - gap - panel.height >= 0 -> y = (rect.top - gap - panel.height).roundToInt()
                rect.right + gap + panel.width <= constraints.maxWidth -> {
                    x = (rect.right + gap).roundToInt()
                    y = besideY
                }
                rect.left - gap - panel.width >= 0 -> {
                    x = (rect.left - gap - panel.width).roundToInt()
                    y = besideY
                }
            }
            layout(constraints.maxWidth, constraints.maxHeight) {
                panel.place(x, y)
            }
        }
    ) {
        FlickOutTuning(widget, flick, onChange, onBack)
    }
}
