package com.example.btgamepad.layout

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min

/** Screens grouped by aspect ratio: a layout can be adjusted once per shape and fits itself to the others */
enum class ScreenShape(val id: String, val displayName: String) {
    WIDE("wide", "wide screens"),
    STANDARD("standard", "standard screens"),
    SQUARE("square", "square screens");

    companion object {
        fun of(width: Float, height: Float): ScreenShape {
            val aspect = width / height.coerceAtLeast(1f)
            if (aspect >= 1.9f) {
                return WIDE
            }
            if (aspect >= 1.5f) {
                return STANDARD
            }
            return SQUARE
        }

        fun fromId(id: String?): ScreenShape? = entries.firstOrNull { it.id == id }
    }
}

/** A canvas size in dp: where a layout's main design was made */
data class DesignSize(val width: Float, val height: Float) {
    fun toJson(): JsonObject = buildJsonObject { put("width", width); put("height", height) }

    companion object {
        fun fromJson(obj: JsonObject?): DesignSize? {
            obj ?: return null
            return DesignSize(obj.float("width", 0f), obj.float("height", 0f)).takeIf { it.width > 0f && it.height > 0f }
        }
    }
}

/** A widget's position and size on one screen shape (same units as [WidgetConfig]) */
data class WidgetFrame(val x: Float, val y: Float, val widthRatio: Float, val heightRatio: Float) {
    fun toJson(): JsonObject = buildJsonObject { put("x", x); put("y", y); put("w", widthRatio); put("h", heightRatio) }

    companion object {
        fun fromJson(obj: JsonObject): WidgetFrame =
            WidgetFrame(obj.float("x", 0.5f), obj.float("y", 0.5f), obj.float("w", 0.2f), obj.float("h", 0.2f))
    }
}

fun WidgetConfig.frame(): WidgetFrame = WidgetFrame(x, y, widthRatio, heightRatio)

fun WidgetConfig.withFrame(frame: WidgetFrame): WidgetConfig =
    copy(x = frame.x, y = frame.y, widthRatio = frame.widthRatio, heightRatio = frame.heightRatio)

data class WidgetRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
    val centerX get() = left + width / 2f
    val centerY get() = top + height / 2f

    fun overlaps(other: WidgetRect): Boolean =
        min(right, other.right) - max(left, other.left) > 0.5f && min(bottom, other.bottom) - max(top, other.top) > 0.5f
}

/**
 * The area widgets are laid out on. Sizes are ratios of a reference height (the canvas height, or its width / 2.25
 * on narrow screens); x / y are fractions of the room left beside the widget, so 0 and 1 touch the edges.
 */
class CanvasMetrics(val width: Float, val height: Float) {
    val refH = min(height, width / 2.25f).coerceAtLeast(1f)

    fun rectOf(widget: WidgetConfig): WidgetRect {
        val rawW = widget.widthRatio * refH
        val rawH = widget.heightRatio * refH
        var w = rawW.coerceAtMost(width)
        var h = rawH.coerceAtMost(height)
        if (widget.keepsSquareAspect()) {
            w = min(rawW, rawH).coerceAtMost(width)
            h = w
        }
        return WidgetRect(widget.x * (width - w).coerceAtLeast(0f), widget.y * (height - h).coerceAtLeast(0f), w, h)
    }

    /** [widget] moved and sized to [rect] */
    fun place(widget: WidgetConfig, rect: WidgetRect): WidgetConfig {
        val roomX = width - rect.width
        val roomY = height - rect.height
        var x = widget.x
        var y = widget.y
        if (roomX > 0.5f) {
            x = (rect.left / roomX).coerceIn(0f, 1f)
        }
        if (roomY > 0.5f) {
            y = (rect.top / roomY).coerceIn(0f, 1f)
        }
        return widget.copy(x = x, y = y, widthRatio = rect.width / refH, heightRatio = rect.height / refH)
    }
}

/** Pushes overlapping widgets apart, then shrinks them (down to touchable minimums) when there's no room left */
object LayoutFit {
    private const val PUSH_ROUNDS = 60
    private const val SHRINK_ROUNDS = 30
    private const val SHRINK_STEP = 0.92f
    private const val GAP_DP = 2f

    /** The smallest a widget may get, in dp: its side, or a slider's short side */
    fun minSideDp(widget: WidgetConfig): Float = when (widget.type) {
        WidgetType.SINGLE_BUTTON -> 44f
        WidgetType.TWO_WAY_SLIDER -> 48f
        else -> 120f
    }

    /** Pairs of widget ids that overlap in this arrangement */
    fun overlapping(widgets: List<WidgetConfig>, metrics: CanvasMetrics): Set<Pair<String, String>> {
        val rects = widgets.map { metrics.rectOf(it) }
        val pairs = mutableSetOf<Pair<String, String>>()
        for (i in widgets.indices) {
            for (j in i + 1 until widgets.size) {
                if (rects[i].overlaps(rects[j])) {
                    pairs += widgets[i].id to widgets[j].id
                }
            }
        }
        return pairs
    }

    /**
     * [widgets] without overlaps on [metrics] (px, with [pxPerDp]), except the pairs in [keep] (overlapping on
     * purpose). Widgets touching an edge stay on it; bigger widgets move less. Untouched widgets come back as is.
     */
    fun fit(widgets: List<WidgetConfig>, metrics: CanvasMetrics, pxPerDp: Float, keep: Set<Pair<String, String>>): List<WidgetConfig> {
        val rects = widgets.map { metrics.rectOf(it) }.toMutableList()
        val original = rects.toList()
        val pinX = widgets.map { it.x <= 0.001f || it.x >= 0.999f }
        val pinY = widgets.map { it.y <= 0.001f || it.y >= 0.999f }
        val gap = GAP_DP * pxPerDp

        fun conflicts(): List<Pair<Int, Int>> {
            val found = mutableListOf<Pair<Int, Int>>()
            for (i in widgets.indices) {
                for (j in i + 1 until widgets.size) {
                    if (!rects[i].overlaps(rects[j]) || (widgets[i].id to widgets[j].id) in keep || (widgets[j].id to widgets[i].id) in keep) {
                        continue
                    }
                    found += i to j
                }
            }
            return found
        }

        fun inside(r: WidgetRect): WidgetRect = r.copy(
            left = r.left.coerceIn(0f, (metrics.width - r.width).coerceAtLeast(0f)),
            top = r.top.coerceIn(0f, (metrics.height - r.height).coerceAtLeast(0f))
        )

        fun separate(i: Int, j: Int) {
            val a = rects[i]
            val b = rects[j]
            val overlapX = min(a.right, b.right) - max(a.left, b.left)
            val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
            // Along the smaller overlap, unless both are pinned to edges on that axis and free on the other
            var horizontal = overlapX < overlapY
            if (horizontal && pinX[i] && pinX[j] && !(pinY[i] && pinY[j])) {
                horizontal = false
            }
            if (!horizontal && pinY[i] && pinY[j] && !(pinX[i] && pinX[j])) {
                horizontal = true
            }
            val aPinned = if (horizontal) pinX[i] else pinY[i]
            val bPinned = if (horizontal) pinX[j] else pinY[j]
            val areaA = a.width * a.height
            val areaB = b.width * b.height
            var aShare = areaB / (areaA + areaB).coerceAtLeast(1f)
            if (aPinned && !bPinned) {
                aShare = 0f
            }
            if (bPinned && !aPinned) {
                aShare = 1f
            }
            var total = overlapY + gap
            var aFirst = a.centerY < b.centerY || (a.centerY == b.centerY && i < j)
            if (horizontal) {
                total = overlapX + gap
                aFirst = a.centerX < b.centerX || (a.centerX == b.centerX && i < j)
            }
            var sign = 1f
            if (aFirst) {
                sign = -1f
            }
            val moveA = sign * total * aShare
            val moveB = -sign * total * (1f - aShare)
            if (horizontal) {
                rects[i] = inside(a.copy(left = a.left + moveA))
                rects[j] = inside(b.copy(left = b.left + moveB))
                return
            }
            rects[i] = inside(a.copy(top = a.top + moveA))
            rects[j] = inside(b.copy(top = b.top + moveB))
        }

        fun minSide(i: Int): Float {
            val r = rects[i]
            if (widgets[i].type == WidgetType.TWO_WAY_SLIDER || widgets[i].type == WidgetType.SINGLE_BUTTON) {
                return min(r.width, r.height)
            }
            return r.width
        }

        for (shrinkRound in 0 until SHRINK_ROUNDS) {
            for (round in 0 until PUSH_ROUNDS) {
                val pairs = conflicts()
                if (pairs.isEmpty()) {
                    break
                }
                pairs.forEach { (i, j) -> separate(i, j) }
            }
            val left = conflicts()
            if (left.isEmpty()) {
                break
            }
            val shrinkable = left.flatMap { listOf(it.first, it.second) }.distinct().filter { minSide(it) > minSideDp(widgets[it]) * pxPerDp + 0.5f }
            if (shrinkable.isEmpty()) {
                break
            }
            for (i in shrinkable) {
                val r = rects[i]
                val factor = max(SHRINK_STEP, minSideDp(widgets[i]) * pxPerDp / minSide(i))
                val w = r.width * factor
                val h = r.height * factor
                // Shrinks toward the edges it's pinned to, around its center otherwise
                var left = r.centerX - w / 2f
                var top = r.centerY - h / 2f
                if (pinX[i]) {
                    left = if (widgets[i].x <= 0.5f) r.left else r.right - w
                }
                if (pinY[i]) {
                    top = if (widgets[i].y <= 0.5f) r.top else r.bottom - h
                }
                rects[i] = inside(WidgetRect(left, top, w, h))
            }
        }

        return widgets.mapIndexed { i, widget ->
            if (rects[i] == original[i]) {
                return@mapIndexed widget
            }
            metrics.place(widget, rects[i])
        }
    }
}

/**
 * The widgets as this screen shows them: positions saved for its shape if it has them, else the main design;
 * either way fitted so nothing overlaps that didn't overlap where it was arranged.
 */
fun GamepadLayout.widgetsFor(metrics: CanvasMetrics, pxPerDp: Float): List<WidgetConfig> {
    val frames = shapes[ScreenShape.of(metrics.width, metrics.height)]
    if (frames != null) {
        val placed = widgets.map { widget -> frames[widget.id]?.let(widget::withFrame) ?: widget }
        val keep = LayoutFit.overlapping(placed.filter { it.id in frames }, metrics)
        return LayoutFit.fit(placed, metrics, pxPerDp, keep)
    }
    var keep = emptySet<Pair<String, String>>()
    if (design != null) {
        keep = LayoutFit.overlapping(widgets, CanvasMetrics(design.width, design.height))
    }
    return LayoutFit.fit(widgets, metrics, pxPerDp, keep)
}

/**
 * Saves widgets edited on a [shape] screen. On the main design's shape this edits the layout itself; on any
 * other, only that shape's positions and sizes change (other settings are shared by every shape).
 */
fun GamepadLayout.withEdits(shape: ScreenShape, edited: List<WidgetConfig>, canvas: DesignSize): GamepadLayout {
    val ids = edited.map { it.id }.toSet()
    val others = shapes.mapValues { (_, frames) -> frames.filterKeys { it in ids } }
    if (shape == mainShape) {
        return copy(widgets = edited.map { it.clamped() }, design = canvas, shapes = others)
    }
    val main = widgets.associateBy { it.id }
    val merged = edited.map { widget -> main[widget.id]?.let { widget.withFrame(it.frame()) } ?: widget }
    return copy(widgets = merged.map { it.clamped() }, shapes = others + (shape to edited.associate { it.id to it.frame() }))
}

/** Makes what a [shape] screen shows the main design; the previous main design is kept as its shape's positions */
fun GamepadLayout.asMainDesign(shape: ScreenShape, shown: List<WidgetConfig>, canvas: DesignSize): GamepadLayout {
    var next = shapes - shape
    val previous = mainShape
    if (previous != null && previous != shape) {
        next = next + (previous to widgets.associate { it.id to it.frame() })
    }
    return copy(widgets = shown.map { it.clamped() }, mainShape = shape, design = canvas, shapes = next)
}

fun GamepadLayout.withoutWidget(widgetId: String): GamepadLayout =
    copy(widgets = widgets.filterNot { it.id == widgetId }, shapes = shapes.mapValues { (_, frames) -> frames - widgetId })
