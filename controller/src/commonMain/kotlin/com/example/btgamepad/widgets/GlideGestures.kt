package com.example.btgamepad.widgets

import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.btgamepad.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// What the glide widgets (D-pad, 4 buttons, trigger/bumper) and sticks share: a pivot where the finger lands,
// the 2-clicks & hold action, and how both are drawn

private const val SECOND_TAP_WINDOW_MS = 320L
private const val QUICK_TAP_MS = 250L
private const val MIN_PRESS_MS = 70L

/** Tap, then touch again within 320 ms and keep holding: presses the widget's 2-clicks & hold action */
@Stable
class DoubleTapHold(private val scope: CoroutineScope) {
    var held by mutableStateOf(false)
        private set
    private var lastQuickTapUp = 0L
    private var releaseJob: Job? = null

    /** On touch down; true when this touch is the second tap, which now holds the action */
    fun onDown(downMs: Long): Boolean {
        if (downMs - lastQuickTapUp !in 1..SECOND_TAP_WINDOW_MS) {
            return false
        }
        releaseJob?.cancel()
        lastQuickTapUp = 0L
        held = true
        return true
    }

    /**
     * On lift. A short touch that stayed still may be the first half of a double tap. The action stays held
     * at least 70 ms so a quick double tap still registers; [onRelease] runs once it's let go.
     */
    fun onUp(secondTap: Boolean, downMs: Long, stayedStill: Boolean, onRelease: () -> Unit) {
        val heldFor = nowMs() - downMs
        if (!secondTap) {
            if (stayedStill && heldFor < QUICK_TAP_MS) {
                lastQuickTapUp = nowMs()
            }
            return
        }
        releaseJob = scope.launch {
            delay((MIN_PRESS_MS - heldFor).coerceAtLeast(0L))
            held = false
            onRelease()
        }
    }

    fun reset() {
        releaseJob?.cancel()
        lastQuickTapUp = 0L
        held = false
    }
}

@Composable
fun rememberDoubleTapHold(key: Any): DoubleTapHold {
    val scope = rememberCoroutineScope()
    return remember(key) { DoubleTapHold(scope) }
}

/** In glide mode the widget's center jumps to where the finger landed, and eases back on release */
@Composable
fun animatedPivot(glide: Boolean, touching: Boolean, pivot: Offset, rest: Offset): Offset {
    val center by animateOffsetAsState(
        targetValue = if (glide && touching) pivot else rest,
        animationSpec = tween(if (touching) 0 else 250),
        label = "Pivot"
    )
    return center
}

fun DrawScope.drawGlowTrail(center: Offset, trail: List<Offset>, glowColor: Color) {
    if (trail.size < 2) {
        return
    }
    val path = Path().apply {
        val start = center + trail[0]
        moveTo(start.x, start.y)
        for (i in 1 until trail.size) {
            val pt = center + trail[i]
            lineTo(pt.x, pt.y)
        }
    }
    drawPath(path, glowColor.copy(alpha = 0.35f), style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(path, Color.White.copy(alpha = 0.9f), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Always shown, so players (and the editor's slider) see how far a slide must go */
fun DrawScope.drawDeadzoneRing(center: Offset, radius: Float) {
    if (radius <= 0f) {
        return
    }
    drawCircle(Color.White.copy(alpha = 0.22f), radius, center, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))))
}

/** "2×L3"-style hint at the widget's bottom center, lit while the action is held */
fun DrawScope.drawDoubleTapLabel(textMeasurer: TextMeasurer, label: String, held: Boolean, scale: Float, bottomPadding: Float) {
    var color = Color(0xFF70758E)
    if (held) {
        color = Color(0xFFFFD54F)
    }
    val label = textMeasurer.measure(
        text = "2×$label",
        style = TextStyle(color = color, fontSize = (10f * scale).coerceIn(8f, 12f).sp, fontWeight = FontWeight.SemiBold)
    )
    drawText(label, topLeft = Offset(size.width / 2f - label.size.width / 2f, size.height - bottomPadding - label.size.height))
}
