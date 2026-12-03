package com.example.btgamepad.widgets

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

/** The macro library, for the names of buttons assigned to macros */
val LocalMacros = compositionLocalOf<List<Macro>> { emptyList() }

@Composable
fun RenderGamepadWidget(
    config: WidgetConfig,
    width: Dp,
    height: Dp,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    // Edit mode: a dashed wireframe where edge actions start counting (it shows around the finger while touching too)
    showEdgeReach: Boolean = false,
    onContribution: (WidgetInputContribution) -> Unit
) {
    val edgePress = rememberEdgePress(config.id)
    val edge = config.activeEdge
    val textMeasurer = rememberTextMeasurer()
    val macros = LocalMacros.current
    var outerWidth = width
    var outerHeight = height
    if (config.type != WidgetType.SINGLE_BUTTON && config.type != WidgetType.TWO_WAY_SLIDER) {
        outerWidth = minOf(width.value, height.value).dp
        outerHeight = outerWidth
    }
    // Edge actions: the widget shrinks inside a border that follows its shape, the area beyond its edge
    var band = 0.dp
    if (edge != null) {
        band = (minOf(outerWidth.value, outerHeight.value) * 0.09f).coerceIn(8f, 18f).dp
    }
    val innerWidth = outerWidth - band * 2
    val innerHeight = outerHeight - band * 2
    Box(modifier.size(outerWidth, outerHeight), contentAlignment = Alignment.Center) {
        if (edge != null) {
            Canvas(Modifier.fillMaxSize()) {
                drawEdgeBorder(edge, edgeOutline(config, innerWidth, innerHeight, band), band.toPx(), edgePress.lit, textMeasurer, macros)
            }
        }
        when (config.type) {
            WidgetType.SINGLE_BUTTON -> SingleButtonWidget(config, width, height, enabled, Modifier, activeState, onContribution)
            WidgetType.BUTTON_PAD -> PadWidget(config, innerWidth, enabled, isDpad = false, edgePress, Modifier, activeState, onContribution)
            WidgetType.DPAD -> PadWidget(config, innerWidth, enabled, isDpad = true, edgePress, Modifier, activeState, onContribution)
            WidgetType.ANALOG_STICK -> AnalogStickWidget(config, innerWidth, enabled, edgePress, Modifier, activeState, onContribution)
            WidgetType.TWO_WAY_SLIDER -> TwoWaySliderWidget(config, innerWidth, innerHeight, enabled, edgePress, Modifier, activeState, onContribution)
        }
        val touchAt = edgePress.touchAt
        if (edge != null && (showEdgeReach || touchAt != null)) {
            // Above the widget, free to reach past it
            Canvas(Modifier.matchParentSize()) {
                val inner = Offset(innerWidth.toPx(), innerHeight.toPx())
                val reach = edgeLimit(config, inner.x, inner.y) * (1f + edge.distance)
                val corner = Offset(band.toPx(), band.toPx())
                var center = corner + inner / 2f
                if (touchAt != null && config.type != WidgetType.TWO_WAY_SLIDER) {
                    center = corner + touchAt
                }
                if (touchAt != null && config.type == WidgetType.TWO_WAY_SLIDER) {
                    center = corner + Offset(touchAt.x, inner.y / 2f)
                    if (config.vertical) {
                        center = corner + Offset(inner.x / 2f, touchAt.y)
                    }
                }
                drawEdgeReach(config, center, reach, inner.x, inner.y)
            }
        }
    }
}

/** The outline the edge actions border follows: round, or a rounded box with the inner widget's corner radius (dp) */
private fun edgeOutline(config: WidgetConfig, innerWidth: Dp, innerHeight: Dp, band: Dp): EdgeOutline {
    if (config.type == WidgetType.ANALOG_STICK || (config.type == WidgetType.BUTTON_PAD && config.round)) {
        return EdgeOutline.Round
    }
    if (config.type == WidgetType.TWO_WAY_SLIDER) {
        val scale = ((if (config.vertical) innerWidth else innerHeight).value / 75f).coerceIn(0.6f, 1.8f)
        return EdgeOutline.Box(22f * scale + band.value)
    }
    return EdgeOutline.Box(32f * padScale(innerWidth) + band.value)
}

private fun padScale(size: Dp): Float = (size.value / 210f).coerceIn(0.45f, 1.8f)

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
    // Held down, or latched in toggle mode
    var isPressed by remember(config.id) { mutableStateOf(false) }
    val toggle = config.toggle
    val holdTimeout = rememberHoldTimeout(config.id)

    LaunchedEffect(enabled, toggle) {
        if (isPressed) {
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
    val accent = Color(config.input?.colorHex ?: 0xFF7E57C2)
    val fontSizeSp = (minOf(width.value, height.value) * 0.30f).coerceIn(10f, 22f).sp

    Box(
        modifier = modifier
            .size(width, height)
            .clip(shape)
            .background(if (active) accent else Color(0xFF282836))
            .border(2.dp, if (active) accent else Color(0xFF42445A), shape)
            .then(
                if (enabled) {
                    Modifier.pointerInput(config.id, config.input, toggle, config.toggleTimeout) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // Toggle mode: each tap flips it, and lifting the finger changes nothing
                            isPressed = !toggle || !isPressed
                            onContribution(WidgetInputContribution().plus(config.input, isPressed))
                            holdTimeout.cancel()
                            if (toggle && isPressed) {
                                holdTimeout.start(config.toggleTimeout) {
                                    isPressed = false
                                    onContribution(WidgetInputContribution())
                                }
                            }
                            while (true) {
                                val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!pointer.pressed) break
                            }
                            if (toggle) {
                                return@awaitEachGesture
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

/** A direction on screen for an angle in degrees, clockwise from straight up */
private fun direction(angle: Float): Offset {
    val rad = angle * PI.toFloat() / 180f
    return Offset(sin(rad), -cos(rad))
}

/** D-pad (4 or 8 directions) and button pad (1 to 8 buttons, any rotation): one slice of the circle per button */
@Composable
fun PadWidget(
    config: WidgetConfig,
    size: Dp,
    enabled: Boolean,
    isDpad: Boolean,
    edgePress: EdgePress,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val sizePx = with(LocalDensity.current) { size.toPx() }
    val defaultCenter = Offset(sizePx / 2f, sizePx / 2f)
    val scale = padScale(size)
    val buttons = config.buttons
    val rotation = if (isDpad) 0f else config.rotation
    val macros = LocalMacros.current

    var crossCenter by remember(config.id) { mutableStateOf(defaultCenter) }
    var isTouching by remember(config.id) { mutableStateOf(false) }
    val activeSlices = remember(config.id) { mutableStateListOf<Int>() }
    val relativeTrail = remember(config.id) { mutableStateListOf<Offset>() }
    var clearHighlightJob by remember { mutableStateOf<Job?>(null) }
    // What the pad presses right now (the highlight outlives it)
    var pressed by remember(config.id) { mutableStateOf(emptyList<Int>()) }
    // Toggle mode: the slices latched by taps
    var latched by remember(config.id) { mutableStateOf(emptyList<Int>()) }
    val toggle = config.toggle
    val holdTimeout = rememberHoldTimeout(config.id)

    val isGlide = config.mode == TouchInputMode.GLIDE
    val isEightWay = isDpad && config.eightWay
    val deadzonePx = config.deadzone * sizePx / 2f
    val doubleTapAction = config.activeDoubleTap
    val doubleTap = rememberDoubleTapHold(config.id)
    val edge = config.activeEdge
    // Overshot without toggle: the pad lets go of its buttons while past the edge
    var letGo by remember(config.id) { mutableStateOf(false) }
    val flickSpeed by rememberUpdatedState(LocalFlickSpeed.current)

    LaunchedEffect(enabled, config.mode, isEightWay, buttons, rotation) {
        if (!enabled) {
            isTouching = false
            activeSlices.clear()
            relativeTrail.clear()
            pressed = emptyList()
            latched = emptyList()
            letGo = false
            doubleTap.reset()
            edgePress.reset()
            onContribution(WidgetInputContribution())
        }
    }

    fun dispatch(slices: List<Int>) {
        pressed = slices
        var inputs = slices.mapNotNull { buttons.getOrNull(it) }
        if (letGo) {
            inputs = emptyList()
        }
        onContribution(WidgetInputContribution.fromActions(inputs).plus(doubleTapAction, doubleTap.held).plus(edgePress.action, true).copy(reached = edgePress.reached))
    }

    fun hit(from: Offset, to: Offset, deadzone: Float): List<Int> {
        val d = to - from
        if (isEightWay) {
            return PadSlices.eightWay(d.x, d.y, buttons, deadzone)
        }
        return listOfNotNull(PadSlices.nearest(d.x, d.y, buttons, rotation, deadzone))
    }

    val animatedCenter = animatedPivot(isGlide, isTouching, crossCenter, defaultCenter)
    val textMeasurer = rememberTextMeasurer()

    val gestureModifier = if (!enabled) {
        Modifier
    } else if (isGlide) {
        Modifier.pointerInput(config.id, buttons, rotation, sizePx, isDpad, isEightWay, deadzonePx, doubleTapAction, toggle, config.toggleTimeout, edge) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val origin = down.position
                val downMs = nowMs()
                holdTimeout.cancel()
                val detector = edge?.let { EdgeDetector(edgeLimit(config, sizePx, sizePx), it) }
                detector?.move(nowMs(), 0f, 0f)
                var firedOnRelease = false

                fun edge(section: Int?) {
                    section ?: return
                    edgePress.fire(edge!!, section) { dispatch(pressed) }
                }

                fun followEdge() {
                    val next = edge?.shouldSuppress(toggle) == true && detector?.out == true
                    val reached = detector?.reached == true
                    if (next == letGo && reached == edgePress.reached) {
                        return
                    }
                    letGo = next
                    edgePress.reached = reached
                    dispatch(pressed)
                }
                val isSecondTap = doubleTapAction != null && doubleTap.onDown(downMs)
                // Toggle: the next touch releases what the last slide left pressed
                val releasesHold = latched.isNotEmpty()
                latched = emptyList()
                if (isSecondTap || releasesHold) {
                    dispatch(emptyList())
                }
                crossCenter = origin
                isTouching = true
                edgePress.touchAt = origin.takeIf { edge != null }
                clearHighlightJob?.cancel()
                activeSlices.clear()
                relativeTrail.clear()
                relativeTrail.add(Offset.Zero)

                // What the slide presses now, and the path of slices it went through (sliding back releases)
                val combo = mutableListOf<Int>()
                var path = emptyList<Int>()
                while (true) {
                    val ptr = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    val moved = ptr.position - origin
                    if (!ptr.pressed) {
                        val section = detector?.release(nowMs(), moved.x, moved.y)
                        firedOnRelease = section != null
                        edge(section)
                        break
                    }
                    detector?.let { edge(it.move(nowMs(), moved.x, moved.y)) }
                    followEdge()
                    relativeTrail.add(moved)
                    val next = hit(origin, ptr.position, deadzonePx)
                    if (isEightWay) {
                        if (next != activeSlices.toList()) {
                            combo.clear()
                            combo.addAll(next)
                            activeSlices.clear()
                            activeSlices.addAll(next)
                            dispatch(next)
                        }
                        continue
                    }
                    // Sliding on adds buttons, sliding back releases them; a D-pad keeps two neighbours at most. The
                    // center (inside the deadzone) changes nothing
                    val slice = next.firstOrNull() ?: continue
                    val nextPath = PadSlices.slid(path, slice)
                    if (nextPath == path) {
                        continue
                    }
                    path = nextPath
                    var nowPressed = path
                    if (isDpad) {
                        nowPressed = PadSlices.dpadPressed(path)
                    }
                    combo.clear()
                    combo.addAll(nowPressed)
                    activeSlices.clear()
                    activeSlices.addAll(combo)
                    dispatch(combo.toList())
                }

                isTouching = false
                letGo = false
                edgePress.touchAt = null
                edgePress.reached = false
                detector?.let { flickSpeed?.invoke(it.measured) }
                val duration = nowMs() - downMs
                // A quick tap that never left the deadzone sends nothing: it may be the first half of a double tap
                doubleTap.onUp(isSecondTap, downMs, stayedStill = combo.isEmpty()) { dispatch(pressed) }
                if (firedOnRelease && edge?.shouldSuppress(toggle) == true) {
                    // Only the edge action fires, not the pad's own flick
                    combo.clear()
                }
                if (config.holdsOnLift(detector?.out == true) && !isSecondTap && combo.isNotEmpty()) {
                    // Toggle, or edge actions that hold: what the slide pressed stays pressed (and lit) for a while
                    latched = combo.toList()
                    dispatch(latched)
                    activeSlices.clear()
                    activeSlices.addAll(combo)
                    holdTimeout.start(config.holdSeconds()) {
                        latched = emptyList()
                        activeSlices.clear()
                        dispatch(emptyList())
                    }
                    clearHighlightJob = coroutineScope.launch {
                        delay(500)
                        relativeTrail.clear()
                    }
                    return@awaitEachGesture
                }
                if (!isSecondTap && duration < 150 && combo.isNotEmpty()) {
                    val flick = combo.toList()
                    coroutineScope.launch {
                        dispatch(flick)
                        delay(50)
                        dispatch(emptyList())
                    }
                } else {
                    dispatch(emptyList())
                }

                activeSlices.clear()
                activeSlices.addAll(combo)
                clearHighlightJob = coroutineScope.launch {
                    delay(500)
                    activeSlices.clear()
                    relativeTrail.clear()
                }
            }
        }
    } else {
        // TAP mode: each finger presses the slice it lands on; 8-way follows the finger across 8 equal sectors
        Modifier.pointerInput(config.id, buttons, rotation, sizePx, isDpad, isEightWay, toggle, config.toggleTimeout) {
            awaitPointerEventScope {
                val perPointer = mutableMapOf<PointerId, List<Int>>()
                while (true) {
                    val event = awaitPointerEvent()
                    for (c in event.changes) {
                        if (!c.pressed) {
                            perPointer.remove(c.id)
                            continue
                        }
                        if (toggle) {
                            // A finger landing flips what it touches; moving or lifting it changes nothing
                            if (c.id !in perPointer) {
                                val hits = hit(defaultCenter, c.position, if (isEightWay) sizePx * 0.08f else 2f)
                                perPointer[c.id] = hits
                                latched = PadSlices.toggled(latched, hits, isDpad)
                                holdTimeout.start(config.toggleTimeout) {
                                    latched = emptyList()
                                    activeSlices.clear()
                                    dispatch(emptyList())
                                }
                            }
                            continue
                        }
                        if (isEightWay) {
                            perPointer[c.id] = hit(defaultCenter, c.position, sizePx * 0.08f)
                            continue
                        }
                        if (c.id !in perPointer) {
                            perPointer[c.id] = hit(defaultCenter, c.position, 2f)
                        }
                    }
                    isTouching = perPointer.isNotEmpty()
                    var next = perPointer.values.flatten().distinct()
                    if (isDpad) {
                        next = mutableListOf<Int>().also { out -> perPointer.values.flatten().forEach { PadSlices.addDpadDirection(out, it) } }
                    }
                    if (toggle) {
                        next = latched
                    }
                    if (next != activeSlices.toList()) {
                        activeSlices.clear()
                        activeSlices.addAll(next)
                        dispatch(next)
                    }
                }
            }
        }
    }

    var corner: Shape = RoundedCornerShape((32f * scale).dp)
    if (config.round && !isDpad) {
        corner = CircleShape
    }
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
            val far = max(this.size.width, this.size.height) * 2f
            val count = buttons.size
            val sweep = 360f / count
            val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)

            fun isActive(i: Int): Boolean {
                val input = buttons.getOrNull(i) ?: return false
                return i in activeSlices || activeState.isPressed(input)
            }

            fun colorOf(i: Int): Color {
                if (isDpad) {
                    return if (i % 2 == 0) Color(0xFFEEEEEE) else Color(0xFFA0A0A0)
                }
                return Color(buttons[i]!!.colorHex)
            }

            // A slice of the circle from `from` to `to` degrees, reaching past the widget's corners
            fun wedge(from: Float, to: Float): Path = Path().apply {
                moveTo(center.x, center.y)
                for (k in 0..8) {
                    val p = center + direction(from + (to - from) * k / 8f) * far
                    lineTo(p.x, p.y)
                }
                close()
            }

            fun border(angle: Float) {
                drawLine(crossColor, center, center + direction(angle) * far, 2.dp.toPx(), pathEffect = dash)
            }

            // 8 directions: a lit diagonal needs both of its directions, a lit straight one neither neighbour
            fun litStraight(i: Int): Boolean {
                if (!isEightWay) {
                    return isActive(i)
                }
                return isActive(i) && !isActive((i + 1) % 4) && !isActive((i + 3) % 4)
            }

            clipRect {
                if (isEightWay) {
                    for (k in 0 until 8) {
                        val diagonal = k % 2 == 1
                        val first = k / 2
                        val second = (first + 1) % 4
                        if (buttons[first] == null || (diagonal && buttons[second] == null)) {
                            continue
                        }
                        val lit = if (diagonal) isActive(first) && isActive(second) else litStraight(first)
                        val base = if (diagonal) Color(0xFFB0BEC5) else Color(0xFFEEEEEE)
                        val alpha = if (lit) 0.48f else if (diagonal) 0.06f else 0.12f
                        drawPath(wedge(k * 45f - 22.5f, k * 45f + 22.5f), base.copy(alpha = alpha))
                    }
                    for (k in 0 until 8) {
                        border(k * 45f + 22.5f)
                    }
                }
                if (!isEightWay) {
                    for (i in buttons.indices) {
                        if (buttons[i] == null) continue
                        val active = isActive(i)
                        if (!isDpad && !active) continue
                        val alpha = if (active) 0.50f else 0.12f
                        val c = PadSlices.centerAngle(i, count, rotation)
                        drawPath(wedge(c - sweep / 2f, c + sweep / 2f), colorOf(i).copy(alpha = alpha))
                    }
                    if (count >= 2) {
                        for (i in buttons.indices) {
                            border(PadSlices.centerAngle(i, count, rotation) + sweep / 2f)
                        }
                    }
                }

                if (isGlide) {
                    drawGlowTrail(center, relativeTrail, if (isDpad) Color(0xFFB0BEC5) else Color(0xFF64B5F6))
                    drawDeadzoneRing(center, deadzonePx)
                }
            }

            drawCircle(
                color = if (isTouching) (if (isDpad) Color(0xFFEEEEEE) else Color(0xFF4A90E2)) else Color(0xFF44475A),
                radius = (7f * scale).dp.toPx(),
                center = center
            )

            val r = sizePx * (70f / 210f)
            val ring = (22f * scale).dp.toPx()
            for (i in buttons.indices) {
                val input = buttons[i] ?: continue
                val pos = center + direction(PadSlices.centerAngle(i, count, rotation)) * r
                val lit = litStraight(i)
                val base = colorOf(i)
                if (lit) {
                    drawCircle(base.copy(alpha = if (isDpad) 0.35f else 0.25f), ring, pos)
                    drawCircle(base, ring, pos, style = Stroke(2.5.dp.toPx()))
                }
                val txtColor = if (lit) Color.White else if (isDpad) Color(0xFF7E8197) else base.copy(alpha = 0.85f)
                val fontSp = (if (isDpad) 20f else 18f) * scale
                val tl = textMeasurer.measure(
                    text = input.shortLabel(macros),
                    style = TextStyle(color = txtColor, fontSize = fontSp.coerceIn(11f, 24f).sp, fontWeight = FontWeight.Bold)
                )
                drawText(tl, topLeft = Offset(pos.x - tl.size.width / 2f, pos.y - tl.size.height / 2f))
            }

            if (doubleTapAction != null) {
                drawDoubleTapLabel(textMeasurer, doubleTapAction.shortLabel(macros), doubleTap.held || activeState.isPressed(doubleTapAction), scale, (8f * scale).dp.toPx())
            }

            if (isEightWay) {
                val triH = (12.5f * scale).dp.toPx()
                val triHalfW = (4.5f * scale).dp.toPx()
                for (first in 0 until 4) {
                    val second = (first + 1) % 4
                    if (buttons[first] == null || buttons[second] == null) continue
                    val fwd = direction(first * 90f + 45f)
                    val perp = Offset(-fwd.y, fwd.x)
                    val pt = center + fwd * r
                    val on = isActive(first) && isActive(second)
                    if (on) {
                        drawCircle(Color(0xFFEEEEEE).copy(alpha = 0.35f), ring, pt)
                        drawCircle(Color(0xFFEEEEEE), ring, pt, style = Stroke(2.5.dp.toPx()))
                    }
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
    edgePress: EdgePress,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    val density = LocalDensity.current
    val sizePx = with(density) { size.toPx() }
    val rest = Offset(sizePx / 2f, sizePx / 2f)
    val nubRadius = sizePx * STICK_NUB_RATIO
    val maxRadius = edgeLimit(config, sizePx, sizePx)
    val deadzonePx = config.deadzone * maxRadius
    val isGlide = config.mode == TouchInputMode.GLIDE
    val isLeft = config.stickSide == StickSide.LEFT
    val doubleTapAction = config.activeDoubleTap
    val doubleTap = rememberDoubleTapHold(config.id)
    val toggle = config.toggle
    val holdTimeout = rememberHoldTimeout(config.id)
    val macros = LocalMacros.current
    val textMeasurer = rememberTextMeasurer()
    val scale = size.value / 204f
    val labelPadding = with(density) { (size * 0.07f).coerceAtLeast(6.dp).toPx() }

    // Fixed: the stick's center is the widget's. Glide: wherever the thumb lands.
    var pivot by remember(config.id) { mutableStateOf(rest) }
    // The nub's offset from the pivot (px) and the stick value it sends (-1..1)
    var thumb by remember(config.id) { mutableStateOf(Offset.Zero) }
    var value by remember(config.id) { mutableStateOf(Offset.Zero) }
    var isTouching by remember(config.id) { mutableStateOf(false) }
    val edge = config.activeEdge
    // Overshot without toggle: the stick lets go while past the edge
    var letGo by remember(config.id) { mutableStateOf(false) }
    val flickSpeed by rememberUpdatedState(LocalFlickSpeed.current)

    fun emit() {
        val touch = WidgetInputContribution(touched = isTouching)
        var sent = value
        if (letGo) {
            sent = Offset.Zero
        }
        var stick = touch.copy(rx = sent.x, ry = sent.y)
        if (isLeft) {
            stick = touch.copy(lx = sent.x, ly = sent.y)
        }
        onContribution(stick.plus(doubleTapAction, doubleTap.held).plus(edgePress.action, true).copy(reached = edgePress.reached))
    }

    LaunchedEffect(enabled, toggle) {
        if (!enabled || !toggle) {
            isTouching = false
            thumb = Offset.Zero
            value = Offset.Zero
            letGo = false
            doubleTap.reset()
            edgePress.reset()
            onContribution(WidgetInputContribution())
        }
    }

    val gestureModifier = if (!enabled) Modifier else Modifier.pointerInput(config.id, sizePx, isGlide, deadzonePx, doubleTapAction, isLeft, config.curve, config.curveReach, config.curveExponent, toggle, config.toggleTimeout, edge) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val downMs = nowMs()
            holdTimeout.cancel()
            val detector = edge?.let { EdgeDetector(maxRadius, it) }
            var firedOnRelease = false

            fun edge(section: Int?) {
                section ?: return
                edgePress.fire(edge!!, section) { emit() }
            }
            val dragThreshold = maxOf(10f, viewConfiguration.touchSlop)
            var stayedStill = true
            pivot = rest
            if (isGlide) {
                pivot = down.position
            }
            isTouching = true
            edgePress.touchAt = pivot.takeIf { edge != null }
            val isSecondTap = doubleTapAction != null && doubleTap.onDown(downMs)

            fun follow(position: Offset) {
                if ((position - down.position).getDistance() > dragThreshold) {
                    stayedStill = false
                }
                val delta = position - pivot
                val distance = delta.getDistance()
                thumb = delta
                if (distance > maxRadius) {
                    thumb = delta * (maxRadius / distance)
                }
                value = Offset.Zero
                if (distance > 0f && distance >= deadzonePx) {
                    // Same direction; the response curve sets how much it sends
                    val pushed = thumb.getDistance() / maxRadius
                    value = thumb / thumb.getDistance() * config.analogOutput(pushed)
                }
                letGo = edge?.shouldSuppress(toggle) == true && detector?.out == true
                edgePress.reached = detector?.reached == true
                emit()
            }

            detector?.move(nowMs(), down.position.x - pivot.x, down.position.y - pivot.y)
            follow(down.position)
            while (true) {
                val ptr = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                val delta = ptr.position - pivot
                if (!ptr.pressed) {
                    val section = detector?.release(nowMs(), delta.x, delta.y)
                    firedOnRelease = section != null
                    edge(section)
                    break
                }
                detector?.let { edge(it.move(nowMs(), delta.x, delta.y)) }
                follow(ptr.position)
            }
            isTouching = false
            letGo = false
            edgePress.touchAt = null
            edgePress.reached = false
            thumb = Offset.Zero
            detector?.let { flickSpeed?.invoke(it.measured) }
            // Toggle, or edge actions that hold: the stick stays tilted where it was left for a while; a quick tap
            // just releases it
            val quickTap = stayedStill && nowMs() - downMs < 250
            if (!config.holdsOnLift(detector?.out == true) || quickTap) {
                value = Offset.Zero
            }
            if (value != Offset.Zero) {
                holdTimeout.start(config.holdSeconds()) {
                    value = Offset.Zero
                    emit()
                }
            }
            emit()
            doubleTap.onUp(isSecondTap, downMs, stayedStill) { emit() }
        }
    }

    val center = animatedPivot(isGlide, isTouching, pivot, rest)
    // Keys, gyro and shake move the drawn stick too
    val external = Offset(if (isLeft) activeState.lx else activeState.rx, if (isLeft) activeState.ly else activeState.ry)
    val externalMagnitude = external.getDistance()
    var nub = thumb
    if (!isTouching && externalMagnitude > 0.001f) {
        nub = external * (externalMagnitude.coerceAtMost(1f) / externalMagnitude * maxRadius)
    }
    val held = doubleTap.held || activeState.isPressed(doubleTapAction)
    val active = isTouching || externalMagnitude > 0.001f
    // How much the stick sends (after deadzone and curve), 0..1
    var output = externalMagnitude.coerceAtMost(1f)
    if (isTouching) {
        output = if (letGo) 0f else value.getDistance().coerceAtMost(1f)
    }
    val label = config.effectiveLabel()

    Canvas(modifier = modifier.size(size).then(gestureModifier)) {
        val ring = when {
            held -> Color(0xFFFFB300)
            active -> Color(0xFF5C6BC0)
            else -> Color(0xFF333344)
        }
        drawCircle(Color(0xFF22222E), sizePx / 2f, rest)
        drawCircle(ring, sizePx / 2f - 1.5.dp.toPx(), rest, style = Stroke(3.dp.toPx()))
        if (isGlide && isTouching) {
            // How far the stick reaches from where the thumb landed
            drawCircle(Color.White.copy(alpha = 0.12f), maxRadius + nubRadius, center, style = Stroke(1.5.dp.toPx()))
        }
        drawDeadzoneRing(center, deadzonePx)
        if (doubleTapAction != null) {
            drawDoubleTapLabel(textMeasurer, doubleTapAction.shortLabel(macros), held, scale, labelPadding)
        }

        val nubCenter = center + nub
        val fill = when {
            held -> Color(0xFFEF6C00)
            active -> Color(0xFF5C6BC0)
            else -> Color(0xFF3949AB)
        }
        val edge = when {
            held -> Color(0xFFFFD54F)
            active -> Color(0xFF9FA8DA)
            else -> Color(0xFF5C6BC0)
        }
        drawCircle(fill, nubRadius, nubCenter)
        drawCircle(edge, nubRadius - 1.5.dp.toPx(), nubCenter, style = Stroke(3.dp.toPx()))
        // The output fills the circle from the center, above the nub so small values still show
        if (output > 0f) {
            val outputRadius = (sizePx / 2f - 3.dp.toPx()) * output
            drawCircle(Color(0xFF80DEEA).copy(alpha = 0.28f), outputRadius, center)
            drawCircle(Color(0xFF80DEEA).copy(alpha = 0.7f), outputRadius, center, style = Stroke(1.5.dp.toPx()))
        }
        val text = textMeasurer.measure(label, TextStyle(color = Color.White, fontSize = (18f * scale).coerceAtLeast(11f).sp, fontWeight = FontWeight.Bold))
        drawText(text, topLeft = Offset(nubCenter.x - text.size.width / 2f, nubCenter.y - text.size.height / 2f))
    }
}

/**
 * Two inputs, one at each end: left and right, or top and bottom when vertical. Glide: slide from where the finger
 * lands toward an end; a trigger there pulls 0–100% with the distance, any other input presses. Tap: press a half.
 */
@Composable
fun TwoWaySliderWidget(
    config: WidgetConfig,
    width: Dp,
    height: Dp,
    enabled: Boolean,
    edgePress: EdgePress,
    modifier: Modifier = Modifier,
    activeState: AggregatedGamepadState = AggregatedGamepadState(),
    onContribution: (WidgetInputContribution) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val widthPx = with(density) { width.toPx() }
    val heightPx = with(density) { height.toPx() }
    val rest = Offset(widthPx / 2f, heightPx / 2f)
    val isGlide = config.mode == TouchInputMode.GLIDE
    val vertical = config.vertical
    // The low end is the left (top) one, the high end the right (bottom) one
    val low = config.buttons[0]!!
    val high = config.buttons[1]!!
    val macros = LocalMacros.current
    fun along(o: Offset): Float = if (vertical) o.y else o.x
    val lengthPx = along(Offset(widthPx, heightPx))
    val scale = ((if (vertical) width else height).value / 75f).coerceIn(0.6f, 1.8f)
    val deadzonePx = config.deadzone * lengthPx / 2f
    val doubleTapAction = config.activeDoubleTap
    val doubleTap = rememberDoubleTapHold(config.id)

    var pivot by remember(config.id) { mutableStateOf(rest) }
    var isTouching by remember(config.id) { mutableStateOf(false) }
    // How far each end is pressed (0..1): what's lit (a flick stays lit briefly) and what's sent
    var lowLit by remember(config.id) { mutableFloatStateOf(0f) }
    var highLit by remember(config.id) { mutableFloatStateOf(0f) }
    var lowSent by remember(config.id) { mutableFloatStateOf(0f) }
    var highSent by remember(config.id) { mutableFloatStateOf(0f) }
    val relativeTrail = remember(config.id) { mutableStateListOf<Offset>() }
    var clearHighlightJob by remember { mutableStateOf<Job?>(null) }
    // Toggle mode: the ends latched by taps (0 the low end, 1 the high end)
    var latched by remember(config.id) { mutableStateOf(emptyList<Int>()) }
    val toggle = config.toggle
    val holdTimeout = rememberHoldTimeout(config.id)
    val edge = config.activeEdge
    // Overshot without toggle: the slider lets go of its ends while past them
    var letGo by remember(config.id) { mutableStateOf(false) }
    val flickSpeed by rememberUpdatedState(LocalFlickSpeed.current)
    // How far to slide for a trigger to pull all the way, past the deadzone; beyond that are its edge actions
    val pullRange = sliderPullRange(lengthPx)

    fun isAnalog(action: Action): Boolean = action.input?.isLeftTrigger == true || action.input?.isRightTrigger == true

    fun light(lowAmount: Float, highAmount: Float) {
        lowLit = lowAmount
        highLit = highAmount
    }

    fun emit(lowAmount: Float, highAmount: Float) {
        lowSent = lowAmount
        highSent = highAmount
        var sent = WidgetInputContribution().plus(low, lowAmount).plus(high, highAmount)
        if (letGo) {
            sent = WidgetInputContribution()
        }
        onContribution(sent.plus(doubleTapAction, doubleTap.held).plus(edgePress.action, true).copy(reached = edgePress.reached))
    }

    LaunchedEffect(enabled, config.mode, config.buttons, vertical) {
        if (!enabled) {
            isTouching = false
            light(0f, 0f)
            lowSent = 0f
            highSent = 0f
            latched = emptyList()
            letGo = false
            relativeTrail.clear()
            doubleTap.reset()
            edgePress.reset()
            onContribution(WidgetInputContribution())
        }
    }

    val center = animatedPivot(isGlide, isTouching, pivot, rest)
    val textMeasurer = rememberTextMeasurer()

    val gestureModifier = if (!enabled) Modifier else if (isGlide) {
        Modifier.pointerInput(config.id, config.buttons, widthPx, heightPx, vertical, deadzonePx, doubleTapAction, toggle, config.curve, config.curveReach, config.curveExponent, config.toggleTimeout, edge) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val origin = down.position
                val downMs = nowMs()
                holdTimeout.cancel()
                val detector = edge?.let { EdgeDetector(edgeLimit(config, widthPx, heightPx), it) }
                detector?.move(nowMs(), 0f, 0f)
                var firedOnRelease = false

                fun edge(section: Int?) {
                    section ?: return
                    edgePress.fire(edge!!, section) { emit(lowSent, highSent) }
                }

                // Only sliding along the slider counts toward its ends
                fun alongOnly(moved: Offset): Offset {
                    if (vertical) {
                        return Offset(0f, moved.y)
                    }
                    return Offset(moved.x, 0f)
                }
                val isSecondTap = doubleTapAction != null && doubleTap.onDown(downMs)
                pivot = origin
                isTouching = true
                edgePress.touchAt = origin.takeIf { edge != null }
                clearHighlightJob?.cancel()
                light(0f, 0f)
                relativeTrail.clear()
                relativeTrail.add(Offset.Zero)
                // Toggle: the next touch releases what the last slide left held
                val releasesHold = latched.isNotEmpty()
                latched = emptyList()
                if (isSecondTap || releasesHold) {
                    emit(0f, 0f)
                }

                // How far an end is pressed once the finger is `past` toward it
                fun amount(input: Action, past: Float): Float {
                    if (past <= deadzonePx) {
                        return 0f
                    }
                    if (!isAnalog(input)) {
                        return 1f
                    }
                    // The widget's response curve shapes the pull
                    return config.analogOutput(((past - deadzonePx) / pullRange).coerceIn(0f, 1f)).coerceAtLeast(0.05f)
                }
                var peakLow = 0f
                var peakHigh = 0f
                var stayedStill = true

                while (true) {
                    val ptr = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    val moved = ptr.position - origin
                    val toEnd = alongOnly(moved)
                    if (!ptr.pressed) {
                        val section = detector?.release(nowMs(), toEnd.x, toEnd.y)
                        firedOnRelease = section != null
                        edge(section)
                        break
                    }
                    detector?.let { edge(it.move(nowMs(), toEnd.x, toEnd.y)) }
                    val nextLetGo = edge?.shouldSuppress(toggle) == true && detector?.out == true
                    val reached = detector?.reached == true
                    if (nextLetGo != letGo || reached != edgePress.reached) {
                        letGo = nextLetGo
                        edgePress.reached = reached
                        emit(lowSent, highSent)
                    }
                    relativeTrail.add(moved)
                    if (moved.getDistance() > deadzonePx) {
                        stayedStill = false
                    }
                    val toHigh = along(moved)
                    val nextLow = amount(low, -toHigh)
                    val nextHigh = amount(high, toHigh)
                    peakLow = max(peakLow, nextLow)
                    peakHigh = max(peakHigh, nextHigh)
                    if (abs(nextLow - lowLit) > 0.01f || abs(nextHigh - highLit) > 0.01f) {
                        light(nextLow, nextHigh)
                        emit(nextLow, nextHigh)
                    }
                }

                isTouching = false
                letGo = false
                edgePress.touchAt = null
                edgePress.reached = false
                detector?.let { flickSpeed?.invoke(it.measured) }
                doubleTap.onUp(isSecondTap, downMs, stayedStill) { emit(lowSent, highSent) }
                if (firedOnRelease && edge?.shouldSuppress(toggle) == true) {
                    // Only the edge action fires, not the slider's own flick
                    peakLow = 0f
                    peakHigh = 0f
                }
                if (config.holdsOnLift(detector?.out == true) && !isSecondTap && (lowSent > 0f || highSent > 0f)) {
                    // Toggle, or edge actions that hold: the last values (a trigger's %) stay held, and lit, for a while
                    latched = listOfNotNull(0.takeIf { lowSent > 0f }, 1.takeIf { highSent > 0f })
                    holdTimeout.start(config.holdSeconds()) {
                        latched = emptyList()
                        light(0f, 0f)
                        emit(0f, 0f)
                    }
                    clearHighlightJob = coroutineScope.launch { delay(300); relativeTrail.clear() }
                    return@awaitEachGesture
                }
                if (!isSecondTap && nowMs() - downMs < 150 && (peakLow > 0f || peakHigh > 0f)) {
                    // A flick: pressed briefly, triggers nearly all the way
                    fun flick(input: Action, peak: Float): Float {
                        if (peak <= 0f || !isAnalog(input)) {
                            return peak
                        }
                        return peak.coerceAtLeast(0.85f)
                    }
                    val flickLow = flick(low, peakLow)
                    val flickHigh = flick(high, peakHigh)
                    light(flickLow, flickHigh)
                    coroutineScope.launch { emit(flickLow, flickHigh); delay(50); emit(0f, 0f) }
                    clearHighlightJob = coroutineScope.launch {
                        delay(400)
                        light(0f, 0f)
                        relativeTrail.clear()
                    }
                } else {
                    emit(0f, 0f)
                    light(0f, 0f)
                    clearHighlightJob = coroutineScope.launch { delay(300); relativeTrail.clear() }
                }
            }
        }
    } else {
        Modifier.pointerInput(config.id, config.buttons, widthPx, heightPx, vertical, toggle, config.toggleTimeout) {
            awaitPointerEventScope {
                val onLow = mutableMapOf<PointerId, Boolean>()
                while (true) {
                    val event = awaitPointerEvent()
                    for (c in event.changes) {
                        if (!c.pressed) {
                            onLow.remove(c.id)
                            continue
                        }
                        val low = along(c.position) < lengthPx / 2f
                        // Toggle mode: a finger landing flips the end it touches
                        if (toggle && c.id !in onLow) {
                            latched = PadSlices.toggled(latched, listOf(if (low) 0 else 1), false)
                            holdTimeout.start(config.toggleTimeout) {
                                latched = emptyList()
                                light(0f, 0f)
                                emit(0f, 0f)
                            }
                        }
                        onLow[c.id] = low
                    }
                    var nextLow = if (onLow.values.any { it }) 1f else 0f
                    var nextHigh = if (onLow.values.any { !it }) 1f else 0f
                    if (toggle) {
                        nextLow = if (0 in latched) 1f else 0f
                        nextHigh = if (1 in latched) 1f else 0f
                    }
                    if (nextLow != lowLit || nextHigh != highLit) {
                        light(nextLow, nextHigh)
                        emit(nextLow, nextHigh)
                    }
                }
            }
        }
    }

    // Keys, gyro and shake light the ends too
    fun external(action: Action): Float = when {
        action.input?.isLeftTrigger == true -> activeState.lt
        action.input?.isRightTrigger == true -> activeState.rt
        activeState.isPressed(action) -> 1f
        else -> 0f
    }
    val lowOn = max(lowLit, external(low))
    val highOn = max(highLit, external(high))
    fun withArrow(text: String, arrow: String): String {
        if (arrow == "▶") {
            return "$text ▶"
        }
        return "$arrow $text"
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
            val length = along(Offset(canvasW, canvasH))
            val split = if (isGlide) along(center) else length / 2f

            // A band across the widget, from `from` to `to` along its axis
            fun band(color: Color, from: Float, to: Float) {
                if (vertical) {
                    drawRect(color, Offset(0f, from), Size(canvasW, to - from))
                    return
                }
                drawRect(color, Offset(from, 0f), Size(to - from, canvasH))
            }
            fun across(at: Float): Pair<Offset, Offset> {
                if (vertical) {
                    return Offset(0f, at) to Offset(canvasW, at)
                }
                return Offset(at, 0f) to Offset(at, canvasH)
            }
            fun end(input: Action, on: Float, isLow: Boolean) {
                val from = if (isLow) 0f else split
                val to = if (isLow) split else length
                val analog = isAnalog(input)
                if (isGlide) {
                    band(Color(0xFFEEEEEE).copy(alpha = if (on > 0f) (if (analog) 0.14f else 0.50f) else 0.06f), from, to)
                    if (analog && on > 0f) {
                        // Fills from the split toward the end as the trigger is pulled
                        val fill = (to - from) * on
                        val color = Color(0xFFFF9800).copy(alpha = 0.25f + 0.40f * on)
                        if (isLow) {
                            band(color, split - fill, split)
                        }
                        if (!isLow) {
                            band(color, split, split + fill)
                        }
                    }
                }
                if (!isGlide) {
                    val idle = if (isLow) Color(0xFF252632) else Color(0xFF2B2C3A)
                    band(if (on > 0f) (if (analog) Color(0xFFEF6C00) else Color(0xFF5E6072)) else idle, from, to)
                }

                var text = input.shortLabel(macros)
                if (isGlide) {
                    val arrow = when {
                        vertical && isLow -> "▲"
                        vertical -> "▼"
                        isLow -> "◀"
                        else -> "▶"
                    }
                    text = withArrow(input.shortLabel(macros), arrow)
                }
                if (isGlide && analog && on > 0f) {
                    text = "${input.shortLabel(macros)} ${(on * 100f).roundToInt()}%"
                }
                val color = when {
                    on > 0f -> Color.White
                    !isGlide && analog -> Color(0xFFFFB74D)
                    else -> Color(0xFFB0B0C0)
                }
                val weight = if (on > 0f || !isGlide) FontWeight.Bold else FontWeight.Medium
                val layout = textMeasurer.measure(text, TextStyle(color = color, fontSize = (16f * scale).coerceIn(11f, 20f).sp, fontWeight = weight))
                var mid = Offset((from + to) / 2f, canvasH / 2f)
                if (vertical) {
                    mid = Offset(canvasW / 2f, (from + to) / 2f)
                }
                drawText(layout, topLeft = Offset(mid.x - layout.size.width / 2f, mid.y - layout.size.height / 2f))
            }

            clipRect {
                end(low, lowOn, true)
                end(high, highOn, false)
                val (splitStart, splitEnd) = across(split)
                if (isGlide) {
                    drawLine(
                        if (isTouching) Color(0xFF6C728A) else Color(0xFF383A48),
                        splitStart, splitEnd, 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    )
                    drawGlowTrail(center, relativeTrail, Color(0xFFB0BEC5))
                    drawCircle(if (isTouching) Color(0xFFEEEEEE) else Color(0xFF44475A), 5.dp.toPx(), center)
                }
                if (!isGlide) {
                    drawLine(Color(0xFF45475E), splitStart, splitEnd, 2.dp.toPx())
                }
                if (doubleTapAction != null) {
                    drawDoubleTapLabel(textMeasurer, doubleTapAction.shortLabel(macros), doubleTap.held || activeState.isPressed(doubleTapAction), scale, (5f * scale).dp.toPx())
                }
            }
        }
    }
}
