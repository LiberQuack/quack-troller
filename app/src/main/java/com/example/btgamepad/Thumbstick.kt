package com.example.btgamepad

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

// Analog Thumbstick with L3/R3 click support, radial deadzone & circle clamping
@Composable
fun Thumbstick(
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 204.dp,
    onValueChange: (Float, Float) -> Unit,
    onL3Change: (Boolean) -> Unit = {}
) {
    val coroutineScope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val sizePx = with(density) { size.toPx() }
    val defaultCenter = Offset(sizePx / 2f, sizePx / 2f)
    val nubSize = size * (84f / 204f)
    val nubSizePx = with(density) { nubSize.toPx() }
    val maxRadius = (sizePx - nubSizePx) / 2f
    val deadzonePercent = 0.10f
    val deadzonePx = maxRadius * deadzonePercent

    var offset by remember { mutableStateOf(Offset.Zero) }
    var isClicked by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Color(0xFF22222E))
            .border(3.dp, Color(0xFF333344), CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val touchDownTime = System.currentTimeMillis()
                    var hasDragged = false

                    fun updateThumbPosition(currentPos: Offset) {
                        val delta = currentPos - defaultCenter
                        val distance = hypot(delta.x, delta.y)
                        if (distance > 10f) {
                            hasDragged = true
                        }

                        val clampedDist = distance.coerceAtMost(maxRadius)
                        offset = if (distance > 0f) {
                            Offset((delta.x / distance) * clampedDist, (delta.y / distance) * clampedDist)
                        } else {
                            Offset.Zero
                        }

                        if (distance < deadzonePx) {
                            onValueChange(0f, 0f)
                        } else {
                            val normX = (delta.x / distance) * (clampedDist / maxRadius)
                            val normY = (delta.y / distance) * (clampedDist / maxRadius)
                            onValueChange(normX, normY)
                        }
                    }

                    updateThumbPosition(down.position)

                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!pointer.pressed) break

                        updateThumbPosition(pointer.position)
                    }

                    val duration = System.currentTimeMillis() - touchDownTime
                    if (!hasDragged && duration < 250) {
                        coroutineScope.launch {
                            isClicked = true
                            onL3Change(true)
                            delay(120)
                            isClicked = false
                            onL3Change(false)
                        }
                    }

                    offset = Offset.Zero
                    onValueChange(0f, 0f)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                .size(nubSize)
                .clip(CircleShape)
                .background(if (isClicked) Color(0xFF1E88E5) else Color(0xFF3949AB))
                .border(3.dp, Color(0xFF5C6BC0), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                label,
                color = Color.White,
                fontSize = (18f * (size.value / 204f)).coerceAtLeast(12f).sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
        }
    }
}
