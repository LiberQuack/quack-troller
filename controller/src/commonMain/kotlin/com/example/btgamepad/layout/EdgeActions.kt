package com.example.btgamepad.layout

import kotlin.math.hypot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** What it takes to fire: getting past the dashed line, or leaving the edge fast past it */
enum class EdgeFiresOn(val id: String, val displayName: String, val description: String) {
    REACH("reach", "Reach", "Getting past the dashed line, at any speed"),
    FLICK("flick", "Flick out", "Leaving the edge fast past the dashed line, at the speed you set");

    companion object {
        fun fromId(id: String?): EdgeFiresOn? = entries.firstOrNull { it.id == id }
    }
}

/** When it fires: as the finger lifts past the line, or each time it crosses the line outward */
enum class EdgeTrigger(val id: String, val displayName: String, val description: String) {
    RELEASE("release", "On release", "Fires once when you lift past the line. For flick out, only if you were still moving fast"),
    CROSS("cross", "Every time out", "Fires each time the finger crosses the line outward; come back in to fire again");

    companion object {
        fun fromId(id: String?): EdgeTrigger = entries.firstOrNull { it.id == id } ?: RELEASE
    }
}

/** What the widget's own input does when an edge action fires */
enum class EdgeWidgetInput(val id: String, val displayName: String, val description: String) {
    KEEP("keep", "Keep", "The widget keeps working alongside the edge action, and lets go when you lift"),
    LET_GO("let_go", "Let go", "Once an edge action fires, the widget lets go so only the edge action is sent"),
    HOLD("hold", "Hold", "Lifting after an edge action keeps the widget's input for a while (a stick stays tilted)");

    companion object {
        fun fromId(id: String?): EdgeWidgetInput? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Going past a glide widget's edge presses an extra action: one per section around the widget (any may be
 * empty), clockwise from [rotation] like a button pad. A two-way slider has two, one past each end.
 */
data class EdgeActions(
    val firesOn: EdgeFiresOn = EdgeFiresOn.REACH,
    val trigger: EdgeTrigger = EdgeTrigger.RELEASE,
    // Flick out: how fast the finger must be leaving, in widget radii (half a slider's pull) per second
    val speed: Float = DEFAULT_SPEED,
    // How far past the edge the finger must go (the dashed line), as a fraction of the edge's distance
    val distance: Float = DEFAULT_DISTANCE,
    val actions: List<Action?> = listOf(null),
    val rotation: Float = 0f,
    // What the widget's own input does when it fires, and how long it holds after you lift (for HOLD)
    val widgetInput: EdgeWidgetInput = EdgeWidgetInput.KEEP,
    val holdSeconds: Float = DEFAULT_HOLD_SECONDS
) {
    /** Whether the widget lets go of its own input once it fires (toggle always keeps the widget's value) */
    fun shouldSuppress(toggle: Boolean): Boolean = widgetInput == EdgeWidgetInput.LET_GO && !toggle

    /** Whether lifting after it fired holds the widget's input for [holdSeconds] (toggle holds on every lift already) */
    fun holdsAfterFiring(toggle: Boolean): Boolean = widgetInput == EdgeWidgetInput.HOLD && !toggle && holdSeconds > 0f

    /** Whether a finger leaving at [outwardSpeed] fires: reach takes any speed, flick out its own */
    fun fastEnough(outwardSpeed: Float): Boolean = firesOn == EdgeFiresOn.REACH || outwardSpeed >= speed

    /** The section toward (dx, dy), null when it's empty */
    fun sectionToward(dx: Float, dy: Float): Int? = PadSlices.sliceAt(dx, dy, actions.size, rotation).takeIf { actions[it] != null }

    fun clamped(sections: IntRange): EdgeActions {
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
        put("firesOn", firesOn.id)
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

        fun fromJson(obj: JsonObject): EdgeActions = EdgeActions(
            // Older layouts only had flick out
            firesOn = EdgeFiresOn.fromId(obj.str("firesOn")) ?: EdgeFiresOn.FLICK,
            trigger = EdgeTrigger.fromId(obj.str("trigger")),
            speed = obj.float("speed", DEFAULT_SPEED),
            distance = obj.float("distance", DEFAULT_DISTANCE),
            actions = (obj["actions"] as? JsonArray).orEmpty().map { Action.fromId((it as? JsonPrimitive)?.contentOrNull) }.ifEmpty { listOf(null) },
            rotation = obj.float("rotation", 0f),
            // Older layouts only had a "suppress widget input" switch
            widgetInput = EdgeWidgetInput.fromId(obj.str("widgetInput")) ?: legacyWidgetInput(obj),
            holdSeconds = obj.float("holdSeconds", DEFAULT_HOLD_SECONDS)
        )

        private fun legacyWidgetInput(obj: JsonObject): EdgeWidgetInput {
            if (obj.bool("suppressInput")) {
                return EdgeWidgetInput.LET_GO
            }
            return EdgeWidgetInput.KEEP
        }
    }
}

/**
 * Watches one touch, positions relative to the widget's pivot, for the finger getting past the dashed line ([limit]
 * px, plus the edge actions' distance). Flick out also needs [EdgeActions.speed]: only the outward part of the speed
 * counts, so sliding fast along the edge doesn't.
 */
class EdgeDetector(private val limit: Float, private val edge: EdgeActions) {
    private class Sample(val ms: Long, val x: Float, val y: Float)

    private val samples = ArrayDeque<Sample>()
    private var armed = true
    // Fired and still past the edge (every time out), or fired on release
    var out = false
        private set
    // The speed the trigger judged, to calibrate with: the fastest past the line, or when lifting past it (0 when it
    // never got past the line)
    var measured = 0f
        private set
    // The finger is past the dashed line, fast or not
    var reached = false
        private set

    /** A finger move; the section to fire now, for "every time out" */
    fun move(ms: Long, x: Float, y: Float): Int? {
        val speed = track(ms, x, y)
        val distance = hypot(x, y)
        if (distance < limit) {
            armed = true
            out = false
            return null
        }
        if (edge.trigger != EdgeTrigger.CROSS || !armed || !isPast(distance) || !edge.fastEnough(speed)) {
            return null
        }
        armed = false
        return fire(x, y)
    }

    /** The finger lifts; the section to fire now, for "on release" */
    fun release(ms: Long, x: Float, y: Float): Int? {
        val speed = track(ms, x, y)
        if (edge.trigger != EdgeTrigger.RELEASE || !isPast(hypot(x, y))) {
            return null
        }
        measured = speed.coerceAtLeast(0.01f)
        if (!edge.fastEnough(speed)) {
            return null
        }
        return fire(x, y)
    }

    private fun fire(x: Float, y: Float): Int? {
        val section = edge.sectionToward(x, y) ?: return null
        out = true
        return section
    }

    private fun isPast(distance: Float): Boolean = distance >= limit * (1f + edge.distance)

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
        if (edge.trigger == EdgeTrigger.CROSS && isPast(distance)) {
            measured = maxOf(measured, speed.coerceAtLeast(0.01f))
        }
        return speed
    }

    companion object {
        const val WINDOW_MS = 60L
    }
}
