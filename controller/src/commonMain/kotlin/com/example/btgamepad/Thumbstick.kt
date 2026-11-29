package com.example.btgamepad

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

// Analog Thumbstick with radial deadzone, circle clamping, and customizable 2-clicks-and-hold action
@Composable
fun Thumbstick(
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 204.dp,
    enabled: Boolean = true,
    doubleTapLabel: String? = null,
    enableSingleTapClick: Boolean = false,
    externalX: Float = 0f,
    externalY: Float = 0f,
    externalDoubleTapPressed: Boolean = false,
    onTouchChange: (Boolean) -> Unit = {},
    onValueChange: (Float, Float) -> Unit,
    onL3Change: (Boolean) -> Unit = {},
    onDoubleTapActionChange: ((Boolean) -> Unit)? = null
) {
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val sizePx = with(density) { size.toPx() }
    val defaultCenter = Offset(sizePx / 2f, sizePx / 2f)
    val nubSize = size * (84f / 204f)
    val nubSizePx = with(density) { nubSize.toPx() }
    val maxRadius = ((sizePx - nubSizePx) / 2f).coerceAtLeast(1f)
    val deadzonePercent = 0.10f
    val deadzonePx = maxRadius * deadzonePercent

    var offset by remember { mutableStateOf(Offset.Zero) }
    var isTouching by remember { mutableStateOf(false) }
    var isClicked by remember { mutableStateOf(false) }
    var isDoubleTapHeld by remember { mutableStateOf(false) }
    var lastQuickTapUpTime by remember { mutableLongStateOf(0L) }
    var releaseDoubleTapJob by remember { mutableStateOf<Job?>(null) }

    val doubleTapCallback = onDoubleTapActionChange ?: onL3Change
    val hasDoubleTap = onDoubleTapActionChange != null || !doubleTapLabel.isNullOrBlank()

    // Reset state if disabled (e.g. entering edit mode)
    LaunchedEffect(enabled) {
        if (!enabled) {
            isTouching = false
            onTouchChange(false)
            offset = Offset.Zero
            isDoubleTapHeld = false
            isClicked = false
            onValueChange(0f, 0f)
            doubleTapCallback(false)
            if (enableSingleTapClick) onL3Change(false)
        }
    }

    val extMag = hypot(externalX, externalY)
    val extOffset = if (extMag > 0.001f) {
        val clamped = extMag.coerceAtMost(1f)
        Offset((externalX / extMag) * clamped * maxRadius, (externalY / extMag) * clamped * maxRadius)
    } else Offset.Zero
    val displayOffset = if (isTouching) offset else extOffset
    val effectiveDoubleTap = isDoubleTapHeld || externalDoubleTapPressed
    val isStickActive = isTouching || extMag > 0.001f

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Color(0xFF22222E))
            .border(
                width = 3.dp,
                color = when {
                    effectiveDoubleTap -> Color(0xFFFFB300)
                    isStickActive -> Color(0xFF5C6BC0)
                    else -> Color(0xFF333344)
                },
                shape = CircleShape
            )
            .then(
                if (enabled) {
                    Modifier.pointerInput(sizePx, hasDoubleTap, enableSingleTapClick) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downPos = down.position
                            val dragThreshold = maxOf(10f, viewConfiguration.touchSlop)
                            val touchDownTime = nowMs()
                            var hasDragged = false
                            isTouching = true
                            onTouchChange(true)

                            val isSecondTap = hasDoubleTap && (touchDownTime - lastQuickTapUpTime in 1..320L)
                            if (isSecondTap) {
                                releaseDoubleTapJob?.cancel()
                                lastQuickTapUpTime = 0L
                                isDoubleTapHeld = true
                                doubleTapCallback(true)
                            }

                            fun updateThumbPosition(currentPos: Offset) {
                                if (hypot(currentPos.x - downPos.x, currentPos.y - downPos.y) > dragThreshold) {
                                    hasDragged = true
                                }
                                val delta = currentPos - defaultCenter
                                val distance = hypot(delta.x, delta.y)

                                val clampedDist = distance.coerceAtMost(maxRadius)
                                offset = if (distance > 0f) {
                                    Offset((delta.x / distance) * clampedDist, (delta.y / distance) * clampedDist)
                                } else {
                                    Offset.Zero
                                }

                                if (distance < deadzonePx || distance == 0f) {
                                    onValueChange(0f, 0f)
                                } else {
                                    val normX = (delta.x / distance) * (clampedDist / maxRadius)
                                    val normY = (delta.y / distance) * (clampedDist / maxRadius)
                                    onValueChange(normX, normY)
                                }
                            }

                            try {
                                updateThumbPosition(down.position)

                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!pointer.pressed) break

                                    updateThumbPosition(pointer.position)
                                }
                            } finally {
                                isTouching = false
                                onTouchChange(false)
                            }

                            val duration = nowMs() - touchDownTime
                            if (isSecondTap) {
                                val remainingPulse = (70L - duration).coerceAtLeast(0L)
                                if (remainingPulse > 0L) {
                                    releaseDoubleTapJob = coroutineScope.launch {
                                        delay(remainingPulse)
                                        isDoubleTapHeld = false
                                        doubleTapCallback(false)
                                    }
                                } else {
                                    isDoubleTapHeld = false
                                    doubleTapCallback(false)
                                }
                            } else if (!hasDragged && duration < 250L) {
                                if (hasDoubleTap) {
                                    lastQuickTapUpTime = nowMs()
                                }
                                if (enableSingleTapClick) {
                                    coroutineScope.launch {
                                        isClicked = true
                                        onL3Change(true)
                                        delay(120)
                                        isClicked = false
                                        onL3Change(false)
                                    }
                                }
                            }

                            offset = Offset.Zero
                            onValueChange(0f, 0f)
                        }
                    }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (!doubleTapLabel.isNullOrBlank()) {
            Text(
                text = "2×$doubleTapLabel",
                color = if (effectiveDoubleTap) Color(0xFFFFD54F) else Color(0xFF70758E),
                fontSize = (10f * (size.value / 204f)).coerceIn(8f, 12f).sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = (size * 0.07f).coerceAtLeast(6.dp))
            )
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(displayOffset.x.roundToInt(), displayOffset.y.roundToInt()) }
                .size(nubSize)
                .clip(CircleShape)
                .background(
                    when {
                        effectiveDoubleTap -> Color(0xFFEF6C00)
                        isClicked -> Color(0xFF1E88E5)
                        isStickActive -> Color(0xFF5C6BC0)
                        else -> Color(0xFF3949AB)
                    }
                )
                .border(
                    width = 3.dp,
                    color = when {
                        effectiveDoubleTap -> Color(0xFFFFD54F)
                        isStickActive -> Color(0xFF9FA8DA)
                        else -> Color(0xFF5C6BC0)
                    },
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = Color.White,
                fontSize = (18f * (size.value / 204f)).coerceAtLeast(11f).sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
