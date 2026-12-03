package com.example.btgamepad.widgets

import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.btgamepad.layout.Action
import com.example.btgamepad.layout.EdgeActions
import com.example.btgamepad.layout.Macro
import com.example.btgamepad.layout.shortLabel
import com.example.btgamepad.layout.PadSlices
import com.example.btgamepad.layout.WidgetConfig
import com.example.btgamepad.layout.WidgetType
import com.example.btgamepad.layout.colorHex
import com.example.btgamepad.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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

private const val EDGE_PRESS_MS = 80L
private const val EDGE_FLASH_MS = 300L

/** Hears each touch's speed past the dashed line (radii per second, 0 if it never got there): the tuning popup */
val LocalFlickSpeed = compositionLocalOf<((Float) -> Unit)?> { null }

/** An edge action fires: it's pressed briefly and its section flashes */
@Stable
class EdgePress(private val scope: CoroutineScope) {
    var action by mutableStateOf<Action?>(null)
        private set
    var lit by mutableStateOf<Int?>(null)
        private set
    // Where the finger landed (the pivot, in the widget's own pixels) while it's on the widget
    var touchAt by mutableStateOf<Offset?>(null)
    // The finger is past the dashed line: sent along so the player feels a lighter tick on reaching it
    var reached = false
    private var job: Job? = null

    /** Presses [section]'s action; [emit] resends the widget's contribution, which includes [action] */
    fun fire(edge: EdgeActions, section: Int, emit: () -> Unit) {
        job?.cancel()
        job = scope.launch {
            // Let go first, so firing the same action again is a new press
            if (action != null) {
                action = null
                emit()
            }
            action = edge.actions[section]
            lit = section
            emit()
            delay(EDGE_PRESS_MS)
            action = null
            emit()
            delay(EDGE_FLASH_MS - EDGE_PRESS_MS)
            lit = null
        }
    }

    fun reset() {
        job?.cancel()
        action = null
        lit = null
    }
}

@Composable
fun rememberEdgePress(key: Any): EdgePress {
    val scope = rememberCoroutineScope()
    return remember(key) { EdgePress(scope) }
}

// A stick's nub, against the stick's size
const val STICK_NUB_RATIO = 42f / 204f

/** How far a two-way slider slides past its deadzone for a trigger to pull all the way */
fun sliderPullRange(length: Float): Float = (length * 0.35f).coerceAtLeast(24f)

/**
 * How far from the pivot (px) the edge actions' distance counts from: a pad's edge, a stick's full tilt, a slider's
 * full pull. The widget measures [widthPx] by [heightPx] (inside its edge actions border).
 */
fun edgeLimit(config: WidgetConfig, widthPx: Float, heightPx: Float): Float = when (config.type) {
    WidgetType.ANALOG_STICK -> (widthPx / 2f - widthPx * STICK_NUB_RATIO).coerceAtLeast(1f)
    WidgetType.TWO_WAY_SLIDER -> {
        var length = widthPx
        if (config.vertical) {
            length = heightPx
        }
        config.deadzone * length / 2f + sliderPullRange(length)
    }
    else -> minOf(widthPx, heightPx) / 2f
}

/** Lets go of what a widget holds (toggle, or edge actions' hold) once its time passes; the next touch cancels it */
@Stable
class HoldTimeout(private val scope: CoroutineScope) {
    private var job: Job? = null

    /** Restarts the countdown; no timeout (0 s) waits for the next touch */
    fun start(seconds: Float, release: () -> Unit) {
        job?.cancel()
        if (seconds <= 0f) {
            return
        }
        job = scope.launch {
            delay((seconds * 1000f).toLong())
            release()
        }
    }

    fun cancel() {
        job?.cancel()
    }
}

@Composable
fun rememberHoldTimeout(key: Any): HoldTimeout {
    val scope = rememberCoroutineScope()
    return remember(key) { HoldTimeout(scope) }
}

/**
 * Where edge actions start counting from a finger at [center]: a dashed circle, or a dashed line past each end of a
 * slider ([widthPx] by [heightPx]). May reach beyond the widget.
 */
fun DrawScope.drawEdgeReach(config: WidgetConfig, center: Offset, reach: Float, widthPx: Float, heightPx: Float) {
    val color = Color(0xFF80DEEA).copy(alpha = 0.7f)
    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
    val stroke = 1.5.dp.toPx()
    if (config.type != WidgetType.TWO_WAY_SLIDER) {
        drawCircle(color, reach, center, style = Stroke(stroke, pathEffect = dash))
        return
    }
    for (side in listOf(-1f, 1f)) {
        if (config.vertical) {
            val y = center.y + side * reach
            drawLine(color, Offset(center.x - widthPx / 2f, y), Offset(center.x + widthPx / 2f, y), stroke, pathEffect = dash)
            continue
        }
        val x = center.x + side * reach
        drawLine(color, Offset(x, center.y - heightPx / 2f), Offset(x, center.y + heightPx / 2f), stroke, pathEffect = dash)
    }
}

/** The shape the edge actions border follows */
sealed interface EdgeOutline {
    data object Round : EdgeOutline

    /** A rounded box, [corner] its outer corner radius in dp */
    data class Box(val corner: Float) : EdgeOutline
}

private fun edgeColor(action: Action?, lit: Boolean): Color {
    if (action == null) {
        return Color.White.copy(alpha = 0.05f)
    }
    if (lit) {
        return Color(action.colorHex)
    }
    return Color(action.colorHex).copy(alpha = 0.30f)
}

/**
 * The edge actions border: a band all around the widget's outline (the area beyond its edge), split into one
 * section per direction like a donut. Empty sections are faint; the one that fired lights up.
 */
fun DrawScope.drawEdgeBorder(edge: EdgeActions, outline: EdgeOutline, band: Float, lit: Int?, textMeasurer: TextMeasurer, macros: List<Macro>) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val ring = Path().apply {
        fillType = PathFillType.EvenOdd
        if (outline is EdgeOutline.Box) {
            val corner = outline.corner.dp.toPx()
            val innerCorner = (corner - band).coerceAtLeast(2.dp.toPx())
            addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(corner)))
            addRoundRect(RoundRect(band, band, size.width - band, size.height - band, CornerRadius(innerCorner)))
            return@apply
        }
        val radius = minOf(size.width, size.height) / 2f
        addOval(Rect(center, radius))
        addOval(Rect(center, radius - band))
    }
    val count = edge.actions.size
    val sweep = 360f / count
    val far = maxOf(size.width, size.height)
    for (i in 0 until count) {
        val color = edgeColor(edge.actions[i], lit == i)
        if (count == 1) {
            drawPath(ring, color)
            continue
        }
        // This section's slice of the band, with a small gap on each side
        val mid = PadSlices.centerAngle(i, count, edge.rotation)
        val from = mid - sweep / 2f + 1.5f
        val to = mid + sweep / 2f - 1.5f
        val wedge = Path().apply {
            moveTo(center.x, center.y)
            for (k in 0..16) {
                val rad = (from + (to - from) * k / 16f) * PI.toFloat() / 180f
                lineTo(center.x + sin(rad) * far, center.y - cos(rad) * far)
            }
            close()
        }
        clipPath(wedge) {
            drawPath(ring, color)
        }
    }
    drawPath(ring, Color.White.copy(alpha = 0.14f), style = Stroke(1.dp.toPx()))

    // Each assigned section's input, in the middle of its stretch of the band
    val fontSize = (band.toDp().value * 0.62f).coerceIn(7f, 11f).sp
    for (i in 0 until count) {
        val action = edge.actions[i] ?: continue
        val rad = PadSlices.centerAngle(i, count, edge.rotation) * PI.toFloat() / 180f
        val at = center + Offset(sin(rad), -cos(rad)) * edgeLabelDistance(Offset(sin(rad), -cos(rad)), outline, band)
        var color = Color.White
        if (lit == i) {
            color = Color.Black
        }
        val text = textMeasurer.measure(action.shortLabel(macros), TextStyle(color = color, fontSize = fontSize, fontWeight = FontWeight.Bold), maxLines = 1)
        drawText(text, topLeft = at - Offset(text.size.width / 2f, text.size.height / 2f))
    }
}

/** How far from the center, toward [direction], the middle of the band is */
private fun DrawScope.edgeLabelDistance(direction: Offset, outline: EdgeOutline, band: Float): Float {
    if (outline !is EdgeOutline.Box) {
        return minOf(size.width, size.height) / 2f - band / 2f
    }
    val halfWidth = size.width / 2f - band / 2f
    val halfHeight = size.height / 2f - band / 2f
    var distance = Float.MAX_VALUE
    if (direction.x != 0f) {
        distance = halfWidth / abs(direction.x)
    }
    if (direction.y != 0f) {
        distance = minOf(distance, halfHeight / abs(direction.y))
    }
    return distance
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
