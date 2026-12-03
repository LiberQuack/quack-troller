package com.example.btgamepad.layout

import kotlin.math.hypot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class FlickOutTrigger(val id: String, val displayName: String, val description: String) {
    RELEASE("release", "Flick out & release", "Flick out past the edge and lift: fires once. Drifting out slowly or stopping there doesn't count"),
    CROSS("cross", "Every flick out", "Fires each time the finger flicks past the edge; come back in to fire again");

    companion object {
        fun fromId(id: String?): FlickOutTrigger = entries.firstOrNull { it.id == id } ?: RELEASE
    }
}

/** What the widget's own input does when it flicks out */
enum class FlickOutInput(val id: String, val displayName: String, val description: String) {
    KEEP("keep", "Keep", "The widget keeps working alongside the flick, and lets go when you lift"),
    LET_GO("let_go", "Let go", "Once it flicks out, the widget lets go so only the flick out fires"),
    HOLD("hold", "Hold", "Lifting after a flick keeps the widget's input for a while (a stick stays tilted)");

    companion object {
        fun fromId(id: String?): FlickOutInput? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Flicking past a glide widget's edge presses an extra action: one per section around the widget (any may be
 * empty), clockwise from [rotation] like a button pad. A two-way slider has two, one past each end.
 */
data class FlickOut(
    val trigger: FlickOutTrigger = FlickOutTrigger.RELEASE,
    // How fast the finger must be leaving, in widget radii (half a slider's pull) per second
    val speed: Float = DEFAULT_SPEED,
    // How far past the edge the finger must go before a flick counts, as a fraction of the edge's distance
    val distance: Float = DEFAULT_DISTANCE,
    val actions: List<Action?> = listOf(null),
    val rotation: Float = 0f,
    // What the widget's own input does on a flick, and how long it holds after you lift (for HOLD)
    val widgetInput: FlickOutInput = FlickOutInput.KEEP,
    val holdSeconds: Float = DEFAULT_HOLD_SECONDS
) {
    /** Whether the widget lets go of its own input on flick out (toggle always keeps the widget's value) */
    fun shouldSuppress(toggle: Boolean): Boolean = widgetInput == FlickOutInput.LET_GO && !toggle

    /** Whether lifting after a flick holds the widget's input for [holdSeconds] (toggle holds on every lift already) */
    fun holdsAfterFlick(toggle: Boolean): Boolean = widgetInput == FlickOutInput.HOLD && !toggle && holdSeconds > 0f

    /** The action for a flick toward (dx, dy) and its section, null when that section is empty */
    fun sectionToward(dx: Float, dy: Float): Int? = PadSlices.sliceAt(dx, dy, actions.size, rotation).takeIf { actions[it] != null }

    fun clamped(sections: IntRange): FlickOut {
        var next = actions.take(sections.last)
        while (next.size < sections.first) {
            next = next + null
        }
        return copy(
            actions = next,
            speed = speed.coerceIn(SPEED_RANGE),
            distance = distance.coerceIn(DISTANCE_RANGE),
            holdSeconds = holdSeconds.coerceIn(0f, WidgetConfig.MAX_TOGGLE_TIMEOUT),
            rotation = (rotation % 360f + 360f) % 360f
        )
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("trigger", trigger.id)
        put("speed", speed)
        put("distance", distance)
        put("actions", JsonArray(actions.map { JsonPrimitive(it?.id) }))
        put("rotation", rotation)
        put("widgetInput", widgetInput.id)
        put("holdSeconds", holdSeconds)
    }

    companion object {
        const val DEFAULT_SPEED = 5f
        val SPEED_RANGE = 2f..100f
        const val DEFAULT_DISTANCE = 0.3f
        const val DEFAULT_HOLD_SECONDS = 1f
        val DISTANCE_RANGE = 0f..2f
        const val MAX_SECTIONS = 8

        fun fromJson(obj: JsonObject): FlickOut = FlickOut(
            trigger = FlickOutTrigger.fromId(obj.str("trigger")),
            speed = obj.float("speed", DEFAULT_SPEED),
            distance = obj.float("distance", DEFAULT_DISTANCE),
            actions = (obj["actions"] as? JsonArray).orEmpty().map { Action.fromId((it as? JsonPrimitive)?.contentOrNull) }.ifEmpty { listOf(null) },
            rotation = obj.float("rotation", 0f),
            // Older layouts only had a "suppress widget input" switch
            widgetInput = FlickOutInput.fromId(obj.str("widgetInput")) ?: legacyWidgetInput(obj),
            holdSeconds = obj.float("holdSeconds", DEFAULT_HOLD_SECONDS)
        )

        private fun legacyWidgetInput(obj: JsonObject): FlickOutInput {
            if (obj.bool("suppressInput")) {
                return FlickOutInput.LET_GO
            }
            return FlickOutInput.KEEP
        }
    }
}

/**
 * Watches one touch, positions relative to the widget's pivot, for flicks past [limit] (px) at [FlickOut.speed].
 * Only the outward part of the speed counts, so sliding fast along the edge doesn't.
 */
class FlickOutDetector(private val limit: Float, private val flickOut: FlickOut) {
    private class Sample(val ms: Long, val x: Float, val y: Float)

    private val samples = ArrayDeque<Sample>()
    private var armed = true
    // Fired and still past the edge (every flick out), or fired on release
    var out = false
        private set
    // The speed the trigger judged, to calibrate with: the fastest past the edge, or when lifting past it
    var measured = 0f
        private set
    // The finger is past the flick distance (the dashed line), fast or not
    var reached = false
        private set

    /** A finger move; the section to fire now, for "every flick out" */
    fun move(ms: Long, x: Float, y: Float): Int? {
        val speed = track(ms, x, y)
        val distance = hypot(x, y)
        if (distance < limit) {
            armed = true
            out = false
            return null
        }
        if (flickOut.trigger != FlickOutTrigger.CROSS || !armed || !isPast(distance) || speed < flickOut.speed) {
            return null
        }
        armed = false
        return fire(x, y)
    }

    /** The finger lifts; the section to fire now, for "flick & release" */
    fun release(ms: Long, x: Float, y: Float): Int? {
        val speed = track(ms, x, y)
        if (flickOut.trigger != FlickOutTrigger.RELEASE || !isPast(hypot(x, y))) {
            return null
        }
        measured = speed.coerceAtLeast(0.01f)
        if (speed < flickOut.speed) {
            return null
        }
        return fire(x, y)
    }

    private fun fire(x: Float, y: Float): Int? {
        val section = flickOut.sectionToward(x, y) ?: return null
        out = true
        return section
    }

    private fun isPast(distance: Float): Boolean = distance >= limit * (1f + flickOut.distance)

    // Outward speed over the last moments, in limits per second. A finger resting still sends no moves, so the
    // last sample before the window still counts: lifting after a stop measures as slow.
    private fun track(ms: Long, x: Float, y: Float): Float {
        while (samples.size > 1 && ms - samples[1].ms >= WINDOW_MS) {
            samples.removeFirst()
        }
        samples.addLast(Sample(ms, x, y))
        val from = samples.first()
        val distance = hypot(x, y)
        reached = isPast(distance)
        val elapsed = ms - from.ms
        if (elapsed <= 0 || distance <= 0f) {
            return 0f
        }
        val outward = ((x - from.x) * x + (y - from.y) * y) / distance
        val speed = outward / limit * 1000f / elapsed
        if (flickOut.trigger == FlickOutTrigger.CROSS && isPast(distance)) {
            measured = maxOf(measured, speed)
        }
        return speed
    }

    companion object {
        const val WINDOW_MS = 60L
    }
}
