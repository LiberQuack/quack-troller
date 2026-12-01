package com.example.btgamepad.widgets

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.btgamepad.Thumbstick
import com.example.btgamepad.nowMs
import com.example.btgamepad.layout.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun RenderGamepadWidget(
    config: WidgetConfig,
    width: Dp,
    height: Dp,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    val side = minOf(width.value, height.value).dp
    when (config.type) {
        WidgetType.SINGLE_BUTTON -> SingleButtonWidget(config, width, height, enabled, modifier, activeState, onContribution)
        WidgetType.FOUR_BUTTON -> PadWidget(config, side, enabled, isDpad = false, modifier, activeState, onContribution)
        WidgetType.DPAD -> PadWidget(config, side, enabled, isDpad = true, modifier, activeState, onContribution)
        WidgetType.ANALOG_STICK -> AnalogStickWidget(config, side, enabled, modifier, activeState, onContribution)
        WidgetType.SHOULDER_GROUP -> ShoulderGroupWidget(config, width, height, enabled, modifier, activeState, onContribution)
    }
}

@Composable
fun SingleButtonWidget(
    config: WidgetConfig,
    width: Dp,
    height: Dp,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    var isPressed by remember(config.id) { mutableStateOf(false) }

    LaunchedEffect(enabled) {
        if (!enabled && isPressed) {
            isPressed = false
            onContribution(WidgetInputContribution())
        }
    }

    val active = isPressed || activeState.isPressed(config.input)
    val shape = when (config.shape) {
        ButtonShape.CIRCLE -> CircleShape
        ButtonShape.SQUARE -> RoundedCornerShape(14.dp)
        ButtonShape.RECTANGLE -> RoundedCornerShape(10.dp)
    }
    val accent = Color(config.input?.defaultColorHex ?: 0xFF7E57C2)
    val fontSizeSp = (minOf(width.value, height.value) * 0.30f).coerceIn(10f, 22f).sp

    Box(
        modifier = modifier
            .size(width, height)
            .clip(shape)
            .background(if (active) accent else Color(0xFF282836))
            .border(2.dp, if (active) accent else Color(0xFF42445A), shape)
            .then(
                if (enabled) {
                    Modifier.pointerInput(config.id, config.input) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            isPressed = true
                            onContribution(WidgetInputContribution.fromSingleInput(config.input, true))
                            while (true) {
                                val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!pointer.pressed) break
                            }
                            isPressed = false
                            onContribution(WidgetInputContribution())
                        }
                    }
                } else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = config.effectiveLabel(),
            color = if (active) Color.White else accent.copy(alpha = 0.92f),
            fontSize = fontSizeSp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun slotAngleDeg(slot: PadSlot): Float = when (slot) {
    PadSlot.TOP -> -90f; PadSlot.RIGHT -> 0f; PadSlot.BOTTOM -> 90f; PadSlot.LEFT -> 180f
}

private fun resolveNearestSlot(slots: FourSlotConfig, origin: Offset, pt: Offset, deadzonePx: Float): PadSlot? {
    val dx = pt.x - origin.x
    val dy = pt.y - origin.y
    if (hypot(dx, dy) < deadzonePx) return null
    val assigned = PadSlot.entries.filter { slots.get(it) != null }
    if (assigned.size <= 1) return assigned.firstOrNull()
    val angle = (atan2(dy, dx) * 180f / PI.toFloat())
    return assigned.minByOrNull { slot ->
        var d = (angle - slotAngleDeg(slot)) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        abs(d)
    }
}

private fun isOppositeSlot(a: PadSlot, b: PadSlot): Boolean =
    (a == PadSlot.TOP && b == PadSlot.BOTTOM) || (a == PadSlot.BOTTOM && b == PadSlot.TOP) ||
        (a == PadSlot.LEFT && b == PadSlot.RIGHT) || (a == PadSlot.RIGHT && b == PadSlot.LEFT)

private fun addDpadSlot(list: MutableList<PadSlot>, slot: PadSlot): Boolean {
    if (list.contains(slot)) return false
    list.removeAll { isOppositeSlot(it, slot) }
    while (list.size >= 2) list.removeAt(0)
    list.add(slot)
    return true
}

private fun hit8WaySlots(slots: FourSlotConfig, center: Offset, pt: Offset, deadzonePx: Float): List<PadSlot> {
    val dx = pt.x - center.x
    val dy = pt.y - center.y
    if (hypot(dx, dy) < deadzonePx) return emptyList()
    val deg = (atan2(dy, dx) * 180f / PI.toFloat())
    val candidates = when {
        deg in -112.5f..-67.5f -> listOf(PadSlot.TOP)
        deg in -67.5f..-22.5f -> listOf(PadSlot.TOP, PadSlot.RIGHT)
        deg in -22.5f..22.5f -> listOf(PadSlot.RIGHT)
        deg in 22.5f..67.5f -> listOf(PadSlot.RIGHT, PadSlot.BOTTOM)
        deg in 67.5f..112.5f -> listOf(PadSlot.BOTTOM)
        deg in 112.5f..157.5f -> listOf(PadSlot.BOTTOM, PadSlot.LEFT)
        deg in -157.5f..-112.5f -> listOf(PadSlot.LEFT, PadSlot.TOP)
        else -> listOf(PadSlot.LEFT)
    }
    return candidates.filter { slots.get(it) != null }
}

private fun DrawScope.drawGlowTrail(center: Offset, trail: List<Offset>, glowColor: Color) {
    if (trail.size < 2) return
    val path = Path().apply {
        val s = center + trail[0]
        moveTo(s.x, s.y)
        for (i in 1 until trail.size) {
            val pt = center + trail[i]
            lineTo(pt.x, pt.y)
        }
    }
    drawPath(path, glowColor.copy(alpha = 0.35f), style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(path, Color.White.copy(alpha = 0.9f), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun PadWidget(
    config: WidgetConfig,
    size: Dp,
    enabled: Boolean,
    isDpad: Boolean,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val sizePx = with(LocalDensity.current) { size.toPx() }
    val defaultCenter = Offset(sizePx / 2f, sizePx / 2f)
    val scale = (size.value / 210f).coerceIn(0.45f, 1.8f)

    var crossCenter by remember(config.id) { mutableStateOf(defaultCenter) }
    var isTouching by remember(config.id) { mutableStateOf(false) }
    val activeSlots = remember(config.id) { mutableStateListOf<PadSlot>() }
    val relativeTrail = remember(config.id) { mutableStateListOf<Offset>() }
    var clearHighlightJob by remember { mutableStateOf<Job?>(null) }

    val isGlide = config.mode == TouchInputMode.GLIDE
    val isEightWay = isDpad && config.eightWay
    val deadzonePx = config.deadzone * sizePx / 2f
    // Glide only: tap, then touch again within 320 ms and hold to press the double-tap action (like a stick's 2×L3)
    val doubleTapAction = config.doubleTapAction.takeIf { isGlide }
    var doubleTapHeld by remember(config.id) { mutableStateOf(false) }
    var lastQuickTapUp by remember(config.id) { mutableStateOf(0L) }
    var releaseDoubleTapJob by remember(config.id) { mutableStateOf<Job?>(null) }

    LaunchedEffect(enabled, config.mode, isEightWay, config.slots) {
        if (!enabled) {
            isTouching = false
            activeSlots.clear()
            relativeTrail.clear()
            onContribution(WidgetInputContribution())
        }
    }

    fun dispatchSlots(slots: Collection<PadSlot>) {
        val inputs = slots.mapNotNull { config.slots.get(it) } + listOfNotNull(doubleTapAction.takeIf { doubleTapHeld })
        onContribution(WidgetInputContribution.fromInputs(inputs))
    }

    val animatedCenter by animateOffsetAsState(
        targetValue = if (isGlide && isTouching) crossCenter else defaultCenter,
        animationSpec = tween(if (isTouching) 0 else 250),
        label = "PadCenter"
    )
    val textMeasurer = rememberTextMeasurer()

    val gestureModifier = if (!enabled) {
        Modifier
    } else if (isGlide) {
        Modifier.pointerInput(config.id, config.slots, sizePx, isDpad, isEightWay, deadzonePx, doubleTapAction) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val origin = down.position
                val downMs = nowMs()
                val isSecondTap = doubleTapAction != null && downMs - lastQuickTapUp in 1..320L
                if (isSecondTap) {
                    releaseDoubleTapJob?.cancel()
                    lastQuickTapUp = 0L
                    doubleTapHeld = true
                    dispatchSlots(emptyList())
                }
                crossCenter = origin
                isTouching = true
                clearHighlightJob?.cancel()
                activeSlots.clear()
                relativeTrail.clear()
                relativeTrail.add(Offset.Zero)

                val combo = mutableListOf<PadSlot>()
                while (true) {
                    val ptr = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!ptr.pressed) break
                    relativeTrail.add(ptr.position - origin)
                    if (isEightWay) {
                        val next = hit8WaySlots(config.slots, origin, ptr.position, deadzonePx)
                        if (next != activeSlots.toList()) {
                            combo.clear()
                            combo.addAll(next)
                            activeSlots.clear()
                            activeSlots.addAll(next)
                            dispatchSlots(next)
                        }
                    } else {
                        val slot = resolveNearestSlot(config.slots, origin, ptr.position, deadzonePx)
                        val added = if (slot != null) {
                            if (isDpad) addDpadSlot(combo, slot)
                            else if (!combo.contains(slot)) combo.add(slot) else false
                        } else false
                        if (added) {
                            activeSlots.clear()
                            activeSlots.addAll(combo)
                            dispatchSlots(combo)
                        }
                    }
                }

                isTouching = false
                val duration = nowMs() - downMs
                if (isSecondTap) {
                    // Hold at least 70 ms so a quick double tap still registers as a press
                    val remaining = (70L - duration).coerceAtLeast(0L)
                    releaseDoubleTapJob = coroutineScope.launch {
                        delay(remaining)
                        doubleTapHeld = false
                        onContribution(WidgetInputContribution())
                    }
                }
                // A quick tap that never left the deadzone sends nothing: it may be the first half of a double tap
                if (!isSecondTap && doubleTapAction != null && combo.isEmpty() && duration < 250) {
                    lastQuickTapUp = nowMs()
                }
                if (!isSecondTap && duration < 150 && combo.isNotEmpty()) {
                    val flick = combo.toList()
                    coroutineScope.launch {
                        dispatchSlots(flick)
                        delay(50)
                        onContribution(WidgetInputContribution())
                    }
                }
                if (!isSecondTap && (duration >= 150 || combo.isEmpty())) {
                    onContribution(WidgetInputContribution())
                }

                if (combo.isNotEmpty() || relativeTrail.isNotEmpty()) {
                    activeSlots.clear()
                    activeSlots.addAll(combo)
                    clearHighlightJob = coroutineScope.launch {
                        delay(500)
                        activeSlots.clear()
                        relativeTrail.clear()
                    }
                } else {
                    activeSlots.clear()
                    relativeTrail.clear()
                }
            }
        }
    } else {
        // TAP mode: direct fixed-zone presses; 8-way tracks continuous position across 8 equal sectors
        Modifier.pointerInput(config.id, config.slots, sizePx, isDpad, isEightWay) {
            awaitPointerEventScope {
                val ptrSlots = mutableMapOf<PointerId, List<PadSlot>>()
                while (true) {
                    val event = awaitPointerEvent()
                    for (c in event.changes) {
                        if (!c.pressed) {
                            ptrSlots.remove(c.id)
                        } else if (isEightWay) {
                            ptrSlots[c.id] = hit8WaySlots(config.slots, defaultCenter, c.position, sizePx * 0.08f)
                        } else if (!ptrSlots.containsKey(c.id)) {
                            ptrSlots[c.id] = listOfNotNull(resolveNearestSlot(config.slots, defaultCenter, c.position, 2f))
                        }
                    }
                    isTouching = ptrSlots.isNotEmpty()
                    val next = if (isDpad) {
                        mutableListOf<PadSlot>().also { out -> ptrSlots.values.flatten().forEach { addDpadSlot(out, it) } }
                    } else {
                        ptrSlots.values.flatten().distinct()
                    }
                    if (next != activeSlots.toList()) {
                        activeSlots.clear()
                        activeSlots.addAll(next)
                        dispatchSlots(next)
                    }
                }
            }
        }
    }

    val corner = RoundedCornerShape((32f * scale).dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(corner)
            .background(Color(0xFF1B1C22))
            .border(2.dp, Color(0xFF333542), corner)
            .then(gestureModifier)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = animatedCenter
            val crossColor = if (isTouching) Color(0xFF6C728A) else Color(0xFF383A48)
            val canvasW = this.size.width
            val canvasH = this.size.height

            fun isSlotActive(slot: PadSlot): Boolean {
                val input = config.slots.get(slot) ?: return false
                return activeSlots.contains(slot) || activeState.isPressed(input)
            }

            val topOn = isSlotActive(PadSlot.TOP)
            val rightOn = isSlotActive(PadSlot.RIGHT)
            val bottomOn = isSlotActive(PadSlot.BOTTOM)
            val leftOn = isSlotActive(PadSlot.LEFT)

            fun isCardinalHighlighted(slot: PadSlot): Boolean = when {
                !isEightWay -> isSlotActive(slot)
                slot == PadSlot.TOP -> topOn && !leftOn && !rightOn
                slot == PadSlot.RIGHT -> rightOn && !topOn && !bottomOn
                slot == PadSlot.BOTTOM -> bottomOn && !leftOn && !rightOn
                else -> leftOn && !topOn && !bottomOn
            }

            clipRect {
                val l = max(canvasW, canvasH) * 2f
                val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                if (isEightWay) {
                    data class Sector(val startDeg: Float, val endDeg: Float, val active: Boolean, val diagonal: Boolean, val visible: Boolean)
                    val sectors = listOf(
                        Sector(-112.5f, -67.5f, topOn && !leftOn && !rightOn, false, config.slots.get(PadSlot.TOP) != null),
                        Sector(-67.5f, -22.5f, topOn && rightOn, true, config.slots.get(PadSlot.TOP) != null && config.slots.get(PadSlot.RIGHT) != null),
                        Sector(-22.5f, 22.5f, rightOn && !topOn && !bottomOn, false, config.slots.get(PadSlot.RIGHT) != null),
                        Sector(22.5f, 67.5f, rightOn && bottomOn, true, config.slots.get(PadSlot.RIGHT) != null && config.slots.get(PadSlot.BOTTOM) != null),
                        Sector(67.5f, 112.5f, bottomOn && !leftOn && !rightOn, false, config.slots.get(PadSlot.BOTTOM) != null),
                        Sector(112.5f, 157.5f, bottomOn && leftOn, true, config.slots.get(PadSlot.BOTTOM) != null && config.slots.get(PadSlot.LEFT) != null),
                        Sector(157.5f, 202.5f, leftOn && !topOn && !bottomOn, false, config.slots.get(PadSlot.LEFT) != null),
                        Sector(-157.5f, -112.5f, leftOn && topOn, true, config.slots.get(PadSlot.LEFT) != null && config.slots.get(PadSlot.TOP) != null)
                    )
                    for (s in sectors) {
                        if (!s.visible) continue
                        val a1 = s.startDeg * PI.toFloat() / 180f
                        val a2 = s.endDeg * PI.toFloat() / 180f
                        val path = Path().apply {
                            moveTo(center.x, center.y)
                            lineTo(center.x + cos(a1) * l, center.y + sin(a1) * l)
                            lineTo(center.x + cos(a2) * l, center.y + sin(a2) * l)
                            close()
                        }
                        val base = if (s.diagonal) Color(0xFFB0BEC5) else Color(0xFFEEEEEE)
                        val alpha = if (s.active) 0.48f else if (s.diagonal) 0.06f else 0.12f
                        drawPath(path, base.copy(alpha = alpha))
                    }
                    val d = hypot(canvasW, canvasH)
                    for (deg in listOf(22.5f, 67.5f, 112.5f, 157.5f)) {
                        val rad = deg * PI.toFloat() / 180f
                        val dx = cos(rad) * d
                        val dy = sin(rad) * d
                        drawLine(crossColor, Offset(center.x - dx, center.y - dy), Offset(center.x + dx, center.y + dy), 2.dp.toPx(), pathEffect = dash)
                    }
                } else {
                    for (slot in PadSlot.entries) {
                        val input = config.slots.get(slot) ?: continue
                        val isActive = isSlotActive(slot)
                        if (!isDpad && !isActive) continue
                        val base = if (isDpad) {
                            if (slot == PadSlot.TOP || slot == PadSlot.BOTTOM) Color(0xFFEEEEEE) else Color(0xFFA0A0A0)
                        } else Color(input.defaultColorHex)
                        val alpha = if (isActive) (if (isDpad) 0.50f else 0.48f) else 0.12f
                        val path = Path().apply {
                            moveTo(center.x, center.y)
                            when (slot) {
                                PadSlot.TOP -> { lineTo(center.x - l, center.y - l); lineTo(center.x + l, center.y - l) }
                                PadSlot.BOTTOM -> { lineTo(center.x - l, center.y + l); lineTo(center.x + l, center.y + l) }
                                PadSlot.LEFT -> { lineTo(center.x - l, center.y - l); lineTo(center.x - l, center.y + l) }
                                PadSlot.RIGHT -> { lineTo(center.x + l, center.y - l); lineTo(center.x + l, center.y + l) }
                            }
                            close()
                        }
                        drawPath(path, base.copy(alpha = alpha))
                    }

                    val d = hypot(canvasW, canvasH) * 1.5f * 0.70710678f
                    drawLine(crossColor, Offset(center.x - d, center.y - d), Offset(center.x + d, center.y + d), 2.dp.toPx(), pathEffect = dash)
                    drawLine(crossColor, Offset(center.x - d, center.y + d), Offset(center.x + d, center.y - d), 2.dp.toPx(), pathEffect = dash)
                }

                if (isGlide) {
                    drawGlowTrail(center, relativeTrail, if (isDpad) Color(0xFFB0BEC5) else Color(0xFF64B5F6))
                    // Always shown, so players (and the editor's slider) see how far a slide must go
                    if (deadzonePx > 0f) {
                        drawCircle(Color.White.copy(alpha = 0.22f), deadzonePx, center, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))))
                    }
                }
            }

            drawCircle(
                color = if (isTouching) (if (isDpad) Color(0xFFEEEEEE) else Color(0xFF4A90E2)) else Color(0xFF44475A),
                radius = (7f * scale).dp.toPx(),
                center = center
            )

            val r = sizePx * (70f / 210f)
            for (slot in PadSlot.entries) {
                val input = config.slots.get(slot) ?: continue
                val pos = when (slot) {
                    PadSlot.TOP -> Offset(center.x, center.y - r)
                    PadSlot.BOTTOM -> Offset(center.x, center.y + r)
                    PadSlot.LEFT -> Offset(center.x - r, center.y)
                    PadSlot.RIGHT -> Offset(center.x + r, center.y)
                }
                val isActive = isCardinalHighlighted(slot)
                val baseColor = if (isDpad) {
                    if (slot == PadSlot.TOP || slot == PadSlot.BOTTOM) Color(0xFFEEEEEE) else Color(0xFFA0A0A0)
                } else Color(input.defaultColorHex)

                if (isActive) {
                    drawCircle(baseColor.copy(alpha = if (isDpad) 0.35f else 0.25f), (22f * scale).dp.toPx(), pos)
                    drawCircle(baseColor, (22f * scale).dp.toPx(), pos, style = Stroke(2.5.dp.toPx()))
                }

                val txtColor = if (isActive) Color.White else if (isDpad) Color(0xFF7E8197) else baseColor.copy(alpha = 0.85f)
                val fontSp = (if (isDpad) 20f else 18f) * scale
                val tl = textMeasurer.measure(
                    text = input.shortLabel,
                    style = TextStyle(color = txtColor, fontSize = fontSp.coerceIn(11f, 24f).sp, fontWeight = FontWeight.Bold)
                )
                drawText(tl, topLeft = Offset(pos.x - tl.size.width / 2f, pos.y - tl.size.height / 2f))
            }

            if (doubleTapAction != null) {
                val held = doubleTapHeld || activeState.isPressed(doubleTapAction)
                val label = textMeasurer.measure(
                    text = "2×${doubleTapAction.shortLabel}",
                    style = TextStyle(
                        color = if (held) Color(0xFFFFD54F) else Color(0xFF70758E),
                        fontSize = (10f * scale).coerceIn(8f, 12f).sp,
                        fontWeight = FontWeight.SemiBold
                    )
                )
                val bottom = canvasH - (8f * scale).dp.toPx()
                drawText(label, topLeft = Offset(canvasW / 2f - label.size.width / 2f, bottom - label.size.height))
            }

            if (isEightWay) {
                val triH = (12.5f * scale).dp.toPx()
                val triHalfW = (4.5f * scale).dp.toPx()
                val diagPairs = listOf(
                    Triple(-45f, PadSlot.TOP, PadSlot.RIGHT),
                    Triple(45f, PadSlot.RIGHT, PadSlot.BOTTOM),
                    Triple(135f, PadSlot.BOTTOM, PadSlot.LEFT),
                    Triple(-135f, PadSlot.LEFT, PadSlot.TOP)
                )
                for ((deg, s1, s2) in diagPairs) {
                    if (config.slots.get(s1) == null || config.slots.get(s2) == null) continue
                    val rad = deg * PI.toFloat() / 180f
                    val cosA = cos(rad)
                    val sinA = sin(rad)
                    val pt = Offset(center.x + cosA * r, center.y + sinA * r)
                    val on = isSlotActive(s1) && isSlotActive(s2)
                    val diagColor = Color(0xFFEEEEEE)
                    if (on) {
                        drawCircle(diagColor.copy(alpha = 0.35f), (22f * scale).dp.toPx(), pt)
                        drawCircle(diagColor, (22f * scale).dp.toPx(), pt, style = Stroke(2.5.dp.toPx()))
                    }
                    val fwd = Offset(cosA, sinA)
                    val perp = Offset(-sinA, cosA)
                    val arrow = Path().apply {
                        val tip = pt + fwd * (triH * 0.52f)
                        val b1 = pt - fwd * (triH * 0.42f) + perp * triHalfW
                        val b2 = pt - fwd * (triH * 0.42f) - perp * triHalfW
                        moveTo(tip.x, tip.y)
                        lineTo(b1.x, b1.y)
                        lineTo(b2.x, b2.y)
                        close()
                    }
                    drawPath(arrow, if (on) Color.White else Color(0xFF7E8197))
                }
            }
        }
    }
}

@Composable
fun AnalogStickWidget(
    config: WidgetConfig,
    size: Dp,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    var stickOffset by remember(config.id) { mutableStateOf(Offset.Zero) }
    var stickTouched by remember(config.id) { mutableStateOf(false) }
    var doubleTapPressed by remember(config.id) { mutableStateOf(false) }

    fun emit(offset: Offset, touched: Boolean, dtPressed: Boolean) {
        val dt = WidgetInputContribution.fromSingleInput(config.doubleTapAction, dtPressed)
        onContribution(
            if (config.stickSide == StickSide.LEFT) {
                dt.copy(lx = offset.x, ly = offset.y, touched = touched)
            } else {
                dt.copy(rx = offset.x, ry = offset.y, touched = touched)
            }
        )
    }

    LaunchedEffect(enabled) {
        if (!enabled) {
            stickOffset = Offset.Zero
            stickTouched = false
            doubleTapPressed = false
            onContribution(WidgetInputContribution())
        }
    }

    val extX = if (config.stickSide == StickSide.LEFT) activeState.lx else activeState.rx
    val extY = if (config.stickSide == StickSide.LEFT) activeState.ly else activeState.ry

    Thumbstick(
        label = config.effectiveLabel(),
        modifier = modifier,
        size = size,
        enabled = enabled,
        doubleTapLabel = config.doubleTapAction?.shortLabel,
        enableSingleTapClick = false,
        externalX = extX,
        externalY = extY,
        externalDoubleTapPressed = activeState.isPressed(config.doubleTapAction),
        onTouchChange = { touched ->
            stickTouched = touched
            if (!touched) {
                emit(stickOffset, false, doubleTapPressed)
            }
        },
        onValueChange = { nx, ny ->
            stickOffset = Offset(nx, ny)
            emit(stickOffset, stickTouched, doubleTapPressed)
        },
        onDoubleTapActionChange = if (config.doubleTapAction != null) {
            { pressed ->
                doubleTapPressed = pressed
                emit(stickOffset, stickTouched, pressed)
            }
        } else null
    )
}

@Composable
fun ShoulderGroupWidget(
    config: WidgetConfig,
    width: Dp,
    height: Dp,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val widthPx = with(LocalDensity.current) { width.toPx() }
    val heightPx = with(LocalDensity.current) { height.toPx() }
    val defaultCenter = Offset(widthPx / 2f, heightPx / 2f)
    val isLeftSide = config.shoulderSide == ShoulderSideConfig.LEFT
    val isGlide = config.mode == TouchInputMode.GLIDE
    val scale = (height.value / 75f).coerceIn(0.6f, 1.8f)
    val bumperInput = if (isLeftSide) GamepadInput.LB else GamepadInput.RB

    var pivot by remember(config.id) { mutableStateOf(defaultCenter) }
    var isTouching by remember(config.id) { mutableStateOf(false) }
    var bumperActive by remember(config.id) { mutableStateOf(false) }
    var triggerFloat by remember(config.id) { mutableFloatStateOf(0f) }
    val relativeTrail = remember(config.id) { mutableStateListOf<Offset>() }
    var clearHighlightJob by remember { mutableStateOf<Job?>(null) }

    fun emitShoulder(bumper: Boolean, trigger: Float) = onContribution(
        WidgetInputContribution(
            buttonsMask = if (bumper) bumperInput.buttonMask else 0,
            lt = if (isLeftSide) trigger else 0f,
            rt = if (!isLeftSide) trigger else 0f
        )
    )

    LaunchedEffect(enabled, config.mode, config.shoulderSide) {
        if (!enabled) {
            isTouching = false; bumperActive = false; triggerFloat = 0f; relativeTrail.clear()
            onContribution(WidgetInputContribution())
        }
    }

    val animX by animateFloatAsState(if (isGlide && isTouching) pivot.x else defaultCenter.x, tween(if (isTouching) 0 else 250), label = "SX")
    val animY by animateFloatAsState(if (isGlide && isTouching) pivot.y else defaultCenter.y, tween(if (isTouching) 0 else 250), label = "SY")
    val textMeasurer = rememberTextMeasurer()

    val gestureModifier = if (!enabled) Modifier else if (isGlide) {
        Modifier.pointerInput(config.id, config.shoulderSide, widthPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val origin = down.position
                val downMs = nowMs()
                pivot = origin; isTouching = true
                clearHighlightJob?.cancel()
                bumperActive = false; triggerFloat = 0f; relativeTrail.clear(); relativeTrail.add(Offset.Zero)

                val pullRange = (widthPx * 0.35f).coerceAtLeast(24f)
                var peakBumper = false
                var peakTrigger = 0f

                while (true) {
                    val ptr = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!ptr.pressed) break
                    relativeTrail.add(ptr.position - origin)
                    val dx = ptr.position.x - origin.x
                    val nextB = if (isLeftSide) dx > 5f else dx < -5f
                    val outward = if (isLeftSide) dx < -5f else dx > 5f
                    val nextT = if (outward) ((abs(dx) - 5f) / pullRange).coerceIn(0.05f, 1.0f) else 0f
                    if (nextB) peakBumper = true
                    if (nextT > peakTrigger) peakTrigger = nextT
                    if (nextB != bumperActive || abs(nextT - triggerFloat) > 0.01f) {
                        bumperActive = nextB; triggerFloat = nextT
                        emitShoulder(nextB, nextT)
                    }
                }

                isTouching = false
                if (nowMs() - downMs < 150 && (peakBumper || peakTrigger > 0f)) {
                    val pB = peakBumper
                    val pT = if (peakTrigger > 0f) peakTrigger.coerceAtLeast(0.85f) else 0f
                    bumperActive = pB; triggerFloat = pT
                    coroutineScope.launch { emitShoulder(pB, pT); delay(50); emitShoulder(false, 0f) }
                    clearHighlightJob = coroutineScope.launch {
                        delay(400); bumperActive = false; triggerFloat = 0f; relativeTrail.clear()
                    }
                } else {
                    emitShoulder(false, 0f); bumperActive = false; triggerFloat = 0f
                    clearHighlightJob = coroutineScope.launch { delay(300); relativeTrail.clear() }
                }
            }
        }
    } else {
        Modifier.pointerInput(config.id, config.shoulderSide, widthPx) {
            awaitPointerEventScope {
                val ptrSides = mutableMapOf<PointerId, Boolean>() // true = left half
                while (true) {
                    val event = awaitPointerEvent()
                    for (c in event.changes) {
                        if (!c.pressed) ptrSides.remove(c.id) else ptrSides[c.id] = c.position.x < widthPx / 2f
                    }
                    val leftOn = ptrSides.values.any { it }
                    val rightOn = ptrSides.values.any { !it }
                    val nextT = if ((isLeftSide && leftOn) || (!isLeftSide && rightOn)) 1.0f else 0f
                    val nextB = if (isLeftSide) rightOn else leftOn
                    if (nextB != bumperActive || nextT != triggerFloat) {
                        bumperActive = nextB; triggerFloat = nextT
                        emitShoulder(nextB, nextT)
                    }
                }
            }
        }
    }

    val shape = RoundedCornerShape(((if (isGlide) 22f else 18f) * scale).dp)
    Box(
        modifier = modifier
            .size(width, height)
            .clip(shape)
            .background(Color(0xFF1B1C22))
            .border(2.dp, Color(0xFF333542), shape)
            .then(gestureModifier)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val canvasW = this.size.width
            val canvasH = this.size.height
            val splitX = if (isGlide) animX else canvasW / 2f
            val center = Offset(splitX, animY)
            val effectiveBumper = bumperActive || activeState.isPressed(bumperInput)
            val effectiveTrigger = maxOf(triggerFloat, if (isLeftSide) activeState.lt else activeState.rt)
            val leftActive = if (isLeftSide) effectiveTrigger > 0f else effectiveBumper
            val rightActive = if (isLeftSide) effectiveBumper else effectiveTrigger > 0f

            clipRect {
                if (isGlide) {
                    drawRect(Color(0xFFEEEEEE).copy(alpha = if (leftActive) (if (isLeftSide) 0.14f else 0.50f) else 0.08f), Offset.Zero, Size(splitX, canvasH))
                    drawRect(Color(0xFFA0A0A0).copy(alpha = if (rightActive) (if (!isLeftSide) 0.14f else 0.50f) else 0.05f), Offset(splitX, 0f), Size(canvasW - splitX, canvasH))
                    if (effectiveTrigger > 0f) {
                        val trigW = if (isLeftSide) splitX else (canvasW - splitX)
                        val trigL = if (isLeftSide) 0f else splitX
                        val fillW = trigW * effectiveTrigger
                        val fillX = if (isLeftSide) (splitX - fillW) else splitX
                        drawRect(Color(0xFFFF9800).copy(alpha = 0.25f + 0.40f * effectiveTrigger), Offset(fillX.coerceAtLeast(trigL), 0f), Size(fillW.coerceAtMost(trigW), canvasH))
                    }
                    drawLine(
                        if (isTouching) Color(0xFF6C728A) else Color(0xFF383A48),
                        Offset(splitX, 0f), Offset(splitX, canvasH), 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    )
                    drawGlowTrail(center, relativeTrail, Color(0xFFB0BEC5))
                    drawCircle(if (isTouching) Color(0xFFEEEEEE) else Color(0xFF44475A), 5.dp.toPx(), center)
                } else {
                    drawRect(if (leftActive) (if (isLeftSide) Color(0xFFEF6C00) else Color(0xFF5E6072)) else Color(0xFF252632), Offset.Zero, Size(splitX, canvasH))
                    drawRect(if (rightActive) (if (isLeftSide) Color(0xFF5E6072) else Color(0xFFEF6C00)) else Color(0xFF2B2C3A), Offset(splitX, 0f), Size(canvasW - splitX, canvasH))
                    drawLine(Color(0xFF45475E), Offset(splitX, 0f), Offset(splitX, canvasH), 2.dp.toPx())
                }

                val trigText = when {
                    isGlide && effectiveTrigger > 0f -> "${if (isLeftSide) "LT" else "RT"} ${(effectiveTrigger * 100f).roundToInt()}%"
                    isGlide -> if (isLeftSide) "◀ LT" else "RT ▶"
                    else -> if (isLeftSide) "LT" else "RT"
                }
                val bumpText = when {
                    isGlide -> if (isLeftSide) "LB ▶" else "◀ RB"
                    else -> if (isLeftSide) "LB" else "RB"
                }
                val lText = if (isLeftSide) trigText else bumpText
                val rText = if (isLeftSide) bumpText else trigText
                val fontSp = (16f * scale).coerceIn(11f, 20f).sp

                val lLayout = textMeasurer.measure(lText, TextStyle(color = if (leftActive) Color.White else if (!isGlide && isLeftSide) Color(0xFFFFB74D) else Color(0xFFB0B0C0), fontSize = fontSp, fontWeight = if (leftActive || !isGlide) FontWeight.Bold else FontWeight.Medium))
                val rLayout = textMeasurer.measure(rText, TextStyle(color = if (rightActive) Color.White else if (!isGlide && !isLeftSide) Color(0xFFFFB74D) else Color(0xFFB0B0C0), fontSize = fontSp, fontWeight = if (rightActive || !isGlide) FontWeight.Bold else FontWeight.Medium))

                drawText(lLayout, topLeft = Offset((splitX / 2f) - lLayout.size.width / 2f, (canvasH - lLayout.size.height) / 2f))
                drawText(rLayout, topLeft = Offset(splitX + (canvasW - splitX) / 2f - rLayout.size.width / 2f, (canvasH - rLayout.size.height) / 2f))
            }
        }
    }
}
