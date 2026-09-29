package com.example.btgamepad

import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

enum class PadButton(val mask: Int, val label: String) {
    A(BleGamepadServer.BTN_A, "A"),
    B(BleGamepadServer.BTN_B, "B"),
    X(BleGamepadServer.BTN_X, "X"),
    Y(BleGamepadServer.BTN_Y, "Y")
}

@Composable
fun XboxTouchpad(
    modifier: Modifier = Modifier,
    size: Dp = 210.dp,
    onButtonsUpdated: (activeMask: Int) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val sizePx = with(density) { size.toPx() }
    val defaultCenter = Offset(sizePx / 2f, sizePx / 2f)
    val deadzonePx = 5f // Exact 5px slide deadzone

    // Dynamic cross position (animates back to center on finger release)
    var crossCenter by remember { mutableStateOf(defaultCenter) }
    var isTouching by remember { mutableStateOf(false) }

    // Visual highlights and finger slide trail
    val activeButtons = remember { mutableStateListOf<PadButton>() }
    val relativeTrail = remember { mutableStateListOf<Offset>() }
    var clearHighlightJob by remember { mutableStateOf<Job?>(null) }

    // Pure 45-degree quadrant sector detection relative to touch-down point
    fun getSector(origin: Offset, current: Offset): PadButton? {
        val dx = current.x - origin.x
        val dy = current.y - origin.y
        val dist = hypot(dx, dy)
        if (dist < deadzonePx) return null // Within 5px deadzone

        val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        return when {
            angleDeg in -45f..45f -> PadButton.B     // B zone: -45° to +45°
            angleDeg in 45f..135f -> PadButton.A     // A zone: +45° to +135°
            angleDeg in -135f..-45f -> PadButton.Y   // Y zone: -135° to -45°
            else -> PadButton.X                     // X zone: +135° to 180° and -180° to -135°
        }
    }

    val animatedCrossCenter by animateOffsetAsState(
        targetValue = if (isTouching) crossCenter else defaultCenter,
        animationSpec = tween(durationMillis = if (isTouching) 0 else 250),
        label = "CrossCenterAnim"
    )

    val textMeasurer = rememberTextMeasurer()

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(32.dp))
            .background(Color(0xFF1B1C22))
            .border(2.dp, Color(0xFF333542), RoundedCornerShape(32.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    // 1. TOUCH DOWN: Must begin inside touchpad area
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val origin = down.position
                    val touchDownTime = System.currentTimeMillis()
                    crossCenter = origin
                    isTouching = true

                    // Reset previous highlight timer and trail immediately on new gesture
                    clearHighlightJob?.cancel()
                    activeButtons.clear()
                    relativeTrail.clear()
                    relativeTrail.add(Offset.Zero)

                    val accumulatedCombo = linkedSetOf<PadButton>()

                    // Touching down anywhere NEVER triggers any button instantly.
                    // What drives button presses is strictly the slide from the touch origin (> 5px).

                    // 2. MOVE LOOP: Captured continuously even if dragged outside touchpad bounds
                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!pointer.pressed) break // Finger lifted

                        val currentPointerPos = pointer.position
                        relativeTrail.add(currentPointerPos - origin)

                        val sector = getSector(origin, currentPointerPos)
                        if (sector != null && accumulatedCombo.add(sector)) {
                            activeButtons.clear()
                            activeButtons.addAll(accumulatedCombo)
                            val comboMask = accumulatedCombo.fold(0) { acc, btn -> acc or btn.mask }
                            onButtonsUpdated(comboMask)
                        }
                    }

                    // 3. TOUCH UP / RELEASE
                    isTouching = false
                    val gestureDuration = System.currentTimeMillis() - touchDownTime

                    if (gestureDuration < 150) {
                        // Quick flick / swipe completed before 150ms:
                        val comboMask = accumulatedCombo.fold(0) { acc, btn -> acc or btn.mask }
                        coroutineScope.launch {
                            onButtonsUpdated(comboMask)
                            delay(50) // 50ms tap duration to HID
                            onButtonsUpdated(0)
                        }
                    } else {
                        // Was holding: release immediately on finger lift
                        onButtonsUpdated(0)
                    }

                    // Keep visual highlight, sector backgrounds, and trail for 500ms (or until next touch)
                    if (accumulatedCombo.isNotEmpty() || relativeTrail.isNotEmpty()) {
                        activeButtons.clear()
                        activeButtons.addAll(accumulatedCombo)

                        clearHighlightJob = coroutineScope.launch {
                            delay(500)
                            activeButtons.clear()
                            relativeTrail.clear()
                        }
                    } else {
                        activeButtons.clear()
                        relativeTrail.clear()
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val center = animatedCrossCenter
            val crossColor = if (isTouching) Color(0xFF6C728A) else Color(0xFF383A48)
            val strokeWidth = 2.dp.toPx()
            val canvasW = this.size.width
            val canvasH = this.size.height

            clipRect {
                val l = max(canvasW, canvasH) * 2f

                // 1. Sector Background Highlights (Opacity 0.5 matching active button color)
                for (btn in activeButtons) {
                    val sectorColor = when (btn) {
                        PadButton.A -> Color(0xFF4CAF50).copy(alpha = 0.5f) // Green
                        PadButton.B -> Color(0xFFF44336).copy(alpha = 0.5f) // Red
                        PadButton.X -> Color(0xFF2196F3).copy(alpha = 0.5f) // Blue
                        PadButton.Y -> Color(0xFFFFEB3B).copy(alpha = 0.5f) // Yellow
                    }

                    val sectorPath = Path().apply {
                        moveTo(center.x, center.y)
                        when (btn) {
                            PadButton.Y -> { // Top quadrant (-135° to -45°)
                                lineTo(center.x - l, center.y - l)
                                lineTo(center.x + l, center.y - l)
                            }
                            PadButton.A -> { // Bottom quadrant (+45° to +135°)
                                lineTo(center.x - l, center.y + l)
                                lineTo(center.x + l, center.y + l)
                            }
                            PadButton.X -> { // Left quadrant (+135° to -135°)
                                lineTo(center.x - l, center.y - l)
                                lineTo(center.x - l, center.y + l)
                            }
                            PadButton.B -> { // Right quadrant (-45° to +45°)
                                lineTo(center.x + l, center.y - l)
                                lineTo(center.x + l, center.y + l)
                            }
                        }
                        close()
                    }

                    drawPath(
                        path = sectorPath,
                        color = sectorColor
                    )
                }

                // 2. Dynamic Cross Divider rotated 45 degrees (centered at animatedCrossCenter)
                val diagonalLength = hypot(canvasW, canvasH) * 1.5f
                val cos45 = 0.70710678f
                val sin45 = 0.70710678f
                val dx = diagonalLength * cos45
                val dy = diagonalLength * sin45

                // Diagonal 1: Top-Left to Bottom-Right through center
                drawLine(
                    color = crossColor,
                    start = Offset(center.x - dx, center.y - dy),
                    end = Offset(center.x + dx, center.y + dy),
                    strokeWidth = strokeWidth,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                )

                // Diagonal 2: Bottom-Left to Top-Right through center
                drawLine(
                    color = crossColor,
                    start = Offset(center.x - dx, center.y + dy),
                    end = Offset(center.x + dx, center.y - dy),
                    strokeWidth = strokeWidth,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
                )

                // 3. Line Trail of finger slide (moves back to center with cross and buttons)
                if (relativeTrail.size >= 2) {
                    val trailPath = Path().apply {
                        val start = center + relativeTrail[0]
                        moveTo(start.x, start.y)
                        for (i in 1 until relativeTrail.size) {
                            val pt = center + relativeTrail[i]
                            lineTo(pt.x, pt.y)
                        }
                    }
                    // Outer subtle glow
                    drawPath(
                        path = trailPath,
                        color = Color(0xFF64B5F6).copy(alpha = 0.35f),
                        style = Stroke(
                            width = 6.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                    // Inner crisp line
                    drawPath(
                        path = trailPath,
                        color = Color.White.copy(alpha = 0.9f),
                        style = Stroke(
                            width = 2.5.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }
            }

            // 4. Center Deadzone Pivot Point
            drawCircle(
                color = if (isTouching) Color(0xFF4A90E2) else Color(0xFF44475A),
                radius = 7.dp.toPx(),
                center = center
            )

            // 5. Render ABXY quadrant markers (positioned dynamically relative to animated center)
            val buttonRadius = with(density) { 70.dp.toPx() }
            val labels = listOf(
                PadButton.Y to Offset(center.x, center.y - buttonRadius),
                PadButton.A to Offset(center.x, center.y + buttonRadius),
                PadButton.X to Offset(center.x - buttonRadius, center.y),
                PadButton.B to Offset(center.x + buttonRadius, center.y)
            )

            for ((btn, pos) in labels) {
                val isActive = activeButtons.contains(btn)
                val color = when {
                    isActive -> when (btn) {
                        PadButton.A -> Color(0xFF4CAF50) // Green
                        PadButton.B -> Color(0xFFF44336) // Red
                        PadButton.X -> Color(0xFF2196F3) // Blue
                        PadButton.Y -> Color(0xFFFFEB3B) // Yellow
                    }
                    else -> Color(0xFF6E7187)
                }

                // Halo ring for actively registered buttons
                if (isActive) {
                    drawCircle(
                        color = color.copy(alpha = 0.25f),
                        radius = 22.dp.toPx(),
                        center = pos
                    )
                    drawCircle(
                        color = color,
                        radius = 22.dp.toPx(),
                        center = pos,
                        style = Stroke(width = 2.5.dp.toPx())
                    )
                }

                val textLayout = textMeasurer.measure(
                    text = btn.label,
                    style = TextStyle(
                        color = if (isActive) Color.White else color,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                )

                drawText(
                    textLayoutResult = textLayout,
                    topLeft = Offset(
                        pos.x - (textLayout.size.width / 2f),
                        pos.y - (textLayout.size.height / 2f)
                    )
                )
            }
        }
    }
}
