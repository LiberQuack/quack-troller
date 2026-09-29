package com.example.btgamepad

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.geometry.Size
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
import kotlin.math.abs

enum class ShoulderSide {
    LEFT,
    RIGHT
}

enum class ShoulderTarget {
    BUMPER,
    TRIGGER
}

@Composable
fun ShoulderTouchpad(
    side: ShoulderSide,
    modifier: Modifier = Modifier,
    width: Dp = 262.5.dp, // 1.25x ABXY width (210dp * 1.25)
    height: Dp = 75.dp,   // 1.25x taller (60dp * 1.25)
    onBumperChange: (Boolean) -> Unit,
    onTriggerChange: (Boolean, Float) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val widthPx = with(density) { width.toPx() }
    val heightPx = with(density) { height.toPx() }
    val defaultCenter = Offset(widthPx / 2f, heightPx / 2f)
    val deadzonePx = 5f // 5px slide deadzone

    // Dynamic pivot point (animates back to center on release)
    var pivot by remember { mutableStateOf(defaultCenter) }
    var isTouching by remember { mutableStateOf(false) }

    // Active targets: can hold both BUMPER and TRIGGER simultaneously if user slides back and forth
    val activeTargets = remember { mutableStateListOf<ShoulderTarget>() }
    val relativeTrail = remember { mutableStateListOf<Offset>() }
    var clearHighlightJob by remember { mutableStateOf<Job?>(null) }

    val bumperLabel = if (side == ShoulderSide.LEFT) "LB ▶" else "◀ RB"
    val triggerLabel = if (side == ShoulderSide.LEFT) "◀ LT" else "RT ▶"

    val animatedPivotX by animateFloatAsState(
        targetValue = if (isTouching) pivot.x else defaultCenter.x,
        animationSpec = tween(durationMillis = if (isTouching) 0 else 250),
        label = "ShoulderPivotXAnim"
    )

    val animatedPivotY by animateFloatAsState(
        targetValue = if (isTouching) pivot.y else defaultCenter.y,
        animationSpec = tween(durationMillis = if (isTouching) 0 else 250),
        label = "ShoulderPivotYAnim"
    )

    val textMeasurer = rememberTextMeasurer()

    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF1B1C22))
            .border(2.dp, Color(0xFF333542), RoundedCornerShape(22.dp))
            .pointerInput(side) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val origin = down.position
                    val touchDownTime = System.currentTimeMillis()
                    pivot = origin
                    isTouching = true

                    clearHighlightJob?.cancel()
                    activeTargets.clear()
                    relativeTrail.clear()
                    relativeTrail.add(Offset.Zero)

                    val accumulatedCombo = mutableSetOf<ShoulderTarget>()

                    fun dispatchState(targets: Set<ShoulderTarget>) {
                        val hasBumper = targets.contains(ShoulderTarget.BUMPER)
                        val hasTrigger = targets.contains(ShoulderTarget.TRIGGER)
                        onBumperChange(hasBumper)
                        onTriggerChange(hasTrigger, if (hasTrigger) 1.0f else 0f)
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!pointer.pressed) break

                        val currentPos = pointer.position
                        relativeTrail.add(currentPos - origin)

                        val dx = currentPos.x - origin.x

                        if (abs(dx) >= deadzonePx) {
                            val target = if (side == ShoulderSide.LEFT) {
                                // Left widget: inwards is +X (to the right towards screen center) = LB
                                // outwards is -X (to the left towards outer bezel) = LT
                                if (dx > 0) ShoulderTarget.BUMPER else ShoulderTarget.TRIGGER
                            } else {
                                // Right widget: inwards is -X (to the left towards screen center) = RB
                                // outwards is +X (to the right towards outer bezel) = RT
                                if (dx < 0) ShoulderTarget.BUMPER else ShoulderTarget.TRIGGER
                            }

                            if (!accumulatedCombo.contains(target)) {
                                accumulatedCombo.add(target)
                                activeTargets.clear()
                                activeTargets.addAll(accumulatedCombo)
                                dispatchState(accumulatedCombo)
                            }
                        }
                    }

                    // Release
                    isTouching = false
                    val gestureDuration = System.currentTimeMillis() - touchDownTime

                    if (gestureDuration < 150 && accumulatedCombo.isNotEmpty()) {
                        // Quick flick pulse: 50ms tap duration to HID
                        val flickCombo = accumulatedCombo.toSet()
                        coroutineScope.launch {
                            dispatchState(flickCombo)
                            delay(50)
                            dispatchState(emptySet())
                        }
                    } else {
                        dispatchState(emptySet())
                    }

                    if (accumulatedCombo.isNotEmpty() || relativeTrail.isNotEmpty()) {
                        activeTargets.clear()
                        activeTargets.addAll(accumulatedCombo)
                        clearHighlightJob = coroutineScope.launch {
                            delay(500)
                            activeTargets.clear()
                            relativeTrail.clear()
                        }
                    } else {
                        activeTargets.clear()
                        relativeTrail.clear()
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val canvasW = size.width
            val canvasH = size.height
            val pivotX = animatedPivotX
            val center = Offset(animatedPivotX, animatedPivotY)

            clipRect {
                // 1. Zone Background Fills (0.50 opacity when active)
                val isBumperActive = activeTargets.contains(ShoulderTarget.BUMPER)
                val isTriggerActive = activeTargets.contains(ShoulderTarget.TRIGGER)

                val isLeftActive = if (side == ShoulderSide.LEFT) isTriggerActive else isBumperActive
                val isRightActive = if (side == ShoulderSide.LEFT) isBumperActive else isTriggerActive

                // Left Half Fill
                val leftColor = if (isLeftActive) {
                    Color(0xFFEEEEEE).copy(alpha = 0.50f)
                } else {
                    Color(0xFFEEEEEE).copy(alpha = 0.08f)
                }
                drawRect(
                    color = leftColor,
                    topLeft = Offset.Zero,
                    size = Size(pivotX, canvasH)
                )

                // Right Half Fill
                val rightColor = if (isRightActive) {
                    Color(0xFFA0A0A0).copy(alpha = 0.50f)
                } else {
                    Color(0xFFA0A0A0).copy(alpha = 0.05f)
                }
                drawRect(
                    color = rightColor,
                    topLeft = Offset(pivotX, 0f),
                    size = Size(canvasW - pivotX, canvasH)
                )

                // 2. Vertical Dashed Divider at pivotX
                val dividerColor = if (isTouching) Color(0xFF6C728A) else Color(0xFF383A48)
                drawLine(
                    color = dividerColor,
                    start = Offset(pivotX, 0f),
                    end = Offset(pivotX, canvasH),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                )

                // 3. Slide Trail
                if (relativeTrail.size >= 2) {
                    val trailPath = Path().apply {
                        val start = center + relativeTrail[0]
                        moveTo(start.x, start.y)
                        for (i in 1 until relativeTrail.size) {
                            val pt = center + relativeTrail[i]
                            lineTo(pt.x, pt.y)
                        }
                    }
                    // Outer glow
                    drawPath(
                        path = trailPath,
                        color = Color(0xFFB0BEC5).copy(alpha = 0.35f),
                        style = Stroke(
                            width = 6.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                    // Inner line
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

                // 4. Center Deadzone Pivot Indicator
                drawCircle(
                    color = if (isTouching) Color(0xFFEEEEEE) else Color(0xFF44475A),
                    radius = 5.dp.toPx(),
                    center = center
                )

                // 5. Labels & Visual Badges
                val leftText = if (side == ShoulderSide.LEFT) triggerLabel else bumperLabel
                val rightText = if (side == ShoulderSide.LEFT) bumperLabel else triggerLabel

                val leftTextColor = if (isLeftActive) Color.White else Color(0xFFB0B0C0)
                val rightTextColor = if (isRightActive) Color.White else Color(0xFFB0B0C0)

                val leftLayout = textMeasurer.measure(
                    text = leftText,
                    style = TextStyle(
                        color = leftTextColor,
                        fontSize = 18.sp,
                        fontWeight = if (isLeftActive) FontWeight.Bold else FontWeight.Medium
                    )
                )
                val rightLayout = textMeasurer.measure(
                    text = rightText,
                    style = TextStyle(
                        color = rightTextColor,
                        fontSize = 18.sp,
                        fontWeight = if (isRightActive) FontWeight.Bold else FontWeight.Medium
                    )
                )

                // Left text centered in left half [0..pivotX]
                val leftCenter = pivotX / 2f
                drawText(
                    textLayoutResult = leftLayout,
                    topLeft = Offset(
                        leftCenter - (leftLayout.size.width / 2f),
                        (canvasH - leftLayout.size.height) / 2f
                    )
                )

                // Right text centered in right half [pivotX..canvasW]
                val rightCenter = pivotX + (canvasW - pivotX) / 2f
                drawText(
                    textLayoutResult = rightLayout,
                    topLeft = Offset(
                        rightCenter - (rightLayout.size.width / 2f),
                        (canvasH - rightLayout.size.height) / 2f
                    )
                )
            }
        }
    }
}
