package com.example.btgamepad.layout

import com.example.btgamepad.XboxButtons
import com.example.btgamepad.nowMs
import com.example.btgamepad.randomId
import kotlin.math.pow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// Lenient readers: a missing or mistyped value takes its default
internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.float(key: String, default: Float): Float = (this[key] as? JsonPrimitive)?.floatOrNull ?: default
internal fun JsonObject.bool(key: String, default: Boolean = false): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: default
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()

enum class GamepadInput(
    val id: String,
    val shortLabel: String,
    val displayName: String,
    val buttonMask: Int,
    val isLeftTrigger: Boolean = false,
    val isRightTrigger: Boolean = false,
    val defaultColorHex: Long
) {
    A("A", "A", "A Button", XboxButtons.A, defaultColorHex = 0xFF4CAF50),
    B("B", "B", "B Button", XboxButtons.B, defaultColorHex = 0xFFF44336),
    X("X", "X", "X Button", XboxButtons.X, defaultColorHex = 0xFF2196F3),
    Y("Y", "Y", "Y Button", XboxButtons.Y, defaultColorHex = 0xFFFFEB3B),
    LB("LB", "LB", "Left Bumper (LB)", XboxButtons.LB, defaultColorHex = 0xFF78909C),
    RB("RB", "RB", "Right Bumper (RB)", XboxButtons.RB, defaultColorHex = 0xFF78909C),
    LT("LT", "LT", "Left Trigger (LT)", 0, isLeftTrigger = true, defaultColorHex = 0xFFFF9800),
    RT("RT", "RT", "Right Trigger (RT)", 0, isRightTrigger = true, defaultColorHex = 0xFFFF9800),
    VIEW("VIEW", "VIEW", "View / Select", XboxButtons.VIEW, defaultColorHex = 0xFF7E57C2),
    MENU("MENU", "MENU", "Menu / Start", XboxButtons.MENU, defaultColorHex = 0xFF7E57C2),
    GUIDE("GUIDE", "GUIDE", "Guide / Home", XboxButtons.GUIDE, defaultColorHex = 0xFF00E676),
    SHARE("SHARE", "SHARE", "Share", XboxButtons.SHARE, defaultColorHex = 0xFF7E57C2),
    L3("L3", "L3", "Left Stick Click (L3)", XboxButtons.LSB, defaultColorHex = 0xFF3949AB),
    R3("R3", "R3", "Right Stick Click (R3)", XboxButtons.RSB, defaultColorHex = 0xFF3949AB),
    DPAD_UP("DPAD_UP", "▲", "D-Pad Up", XboxButtons.DPAD_UP, defaultColorHex = 0xFFEEEEEE),
    DPAD_DOWN("DPAD_DOWN", "▼", "D-Pad Down", XboxButtons.DPAD_DOWN, defaultColorHex = 0xFFEEEEEE),
    DPAD_LEFT("DPAD_LEFT", "◀", "D-Pad Left", XboxButtons.DPAD_LEFT, defaultColorHex = 0xFFA0A0A0),
    DPAD_RIGHT("DPAD_RIGHT", "▶", "D-Pad Right", XboxButtons.DPAD_RIGHT, defaultColorHex = 0xFFA0A0A0);

    companion object {
        fun fromId(id: String?): GamepadInput? =
            id?.takeIf { it.isNotBlank() }?.let { k -> entries.firstOrNull { it.id.equals(k, ignoreCase = true) } }
    }
}

enum class WidgetType(val id: String, val displayName: String, val description: String) {
    SINGLE_BUTTON("single_button", "1-Button", "Single button (circle, square, or rectangle)"),
    BUTTON_PAD("button_pad", "Button Pad", "1 to 8 assignable buttons around a circle"),
    DPAD("dpad", "D-Pad", "4-way directional pad (max 2 adjacent inputs)"),
    ANALOG_STICK("analog_stick", "Analog Stick", "Thumbstick with customizable 2-clicks & hold"),
    TWO_WAY_SLIDER("two_way_slider", "Two-Way Slider", "Two inputs, one at each end; triggers pull 0–100%");

    companion object {
        fun fromId(id: String?): WidgetType? = entries.firstOrNull { it.id == id }
    }
}

enum class ButtonShape(val id: String, val displayName: String) {
    CIRCLE("circle", "Circle"), SQUARE("square", "Square"), RECTANGLE("rectangle", "Rectangle");
    companion object {
        fun fromId(id: String?): ButtonShape = entries.firstOrNull { it.id == id } ?: CIRCLE
    }
}

enum class TouchInputMode(val id: String, val displayName: String, val description: String) {
    TAP("tap", "Tap", "Direct press on each button zone"),
    GLIDE("glide", "Glide", "Touch & slide from dynamic pivot");
    companion object {
        fun fromId(id: String?): TouchInputMode? = entries.firstOrNull { it.id == id }
    }
}

enum class StickSide(val id: String, val displayName: String) {
    LEFT("left", "Left Stick (LS)"), RIGHT("right", "Right Stick (RS)");
    companion object {
        fun fromId(id: String?): StickSide = entries.firstOrNull { it.id == id } ?: LEFT
    }
}

/** How far a stick is pushed (0..1) turns into how much it sends */
enum class AnalogCurve(val id: String, val displayName: String, val description: String) {
    LINEAR("linear", "Linear", "Sends exactly how far it's pushed"),
    CURVE("curve", "Curve", "Choose where it reaches full output and how it gets there");

    /**
     * Curve: full output once pushed [reach] of the way, shaped as a power curve by [exponent] (1 = straight,
     * 2 = squared for a finer center, below 1 rises quickly).
     */
    fun apply(amount: Float, reach: Float, exponent: Float): Float = when (this) {
        LINEAR -> amount
        CURVE -> (amount / reach).coerceAtMost(1f).pow(exponent)
    }

    companion object {
        fun fromId(id: String?): AnalogCurve = entries.firstOrNull { it.id == id } ?: LINEAR
    }
}

data class WidgetConfig(
    val id: String = randomId(8),
    val type: WidgetType,
    val x: Float,
    val y: Float,
    val widthRatio: Float,
    val heightRatio: Float,
    val shape: ButtonShape = ButtonShape.CIRCLE,
    val mode: TouchInputMode = TouchInputMode.GLIDE,
    val label: String = "",
    val input: Action? = GamepadInput.A.action,
    // Button pad: 1 to 8, clockwise from [rotation] degrees (0 = straight up). D-pad: up, right, down, left (any
    // may be empty). Two-way slider: its left (top when vertical) and right (bottom) ends.
    val buttons: List<Action?> = emptyList(),
    val rotation: Float = 0f,
    val stickSide: StickSide = StickSide.LEFT,
    val doubleTapAction: Action? = null,
    val eightWay: Boolean = false,
    // Button pad drawn as a circle instead of a rounded square
    val round: Boolean = false,
    // How far, as a fraction of the widget's radius (half its length for a slider), a finger must move
    val deadzone: Float = DEFAULT_DEADZONE,
    // Two-way slider stacked top to bottom instead of side by side
    val vertical: Boolean = false,
    // Tap mode: a tap latches a button until the next tap; sliding: what was left pressed stays until the next touch
    val toggle: Boolean = false,
    // Toggle: what stays pressed is let go after this many seconds (0: only by the next touch)
    val toggleTimeout: Float = 0f,
    // Response of analog values (sticks, sliding triggers), and the curve's settings
    val curve: AnalogCurve = AnalogCurve.LINEAR,
    val curveReach: Float = DEFAULT_CURVE_REACH,
    val curveExponent: Float = DEFAULT_CURVE_EXPONENT,
    // Edge actions: going past the edge presses more inputs (glide widgets and sticks); kept while in tap mode, but off
    val edge: EdgeActions? = null
) {
    fun analogOutput(amount: Float): Float = curve.apply(amount, curveReach, curveExponent)

    /** Toggle in tap mode latches each button; when sliding (glide, sticks) it holds whatever was left pressed */
    fun holdsLastValue(): Boolean = type == WidgetType.ANALOG_STICK || (type != WidgetType.SINGLE_BUTTON && mode == TouchInputMode.GLIDE)

    /** Sends values between 0 and 1 (a stick, or a sliding trigger), so the response curve applies */
    fun hasAnalogOutput(): Boolean = type == WidgetType.ANALOG_STICK ||
        (type == WidgetType.TWO_WAY_SLIDER && mode == TouchInputMode.GLIDE && buttons.any { it.input?.isLeftTrigger == true || it.input?.isRightTrigger == true })

    /** Deadzone and 2-clicks & hold action: glide widgets have them, and sticks in both modes */
    fun usesGlideGestures(): Boolean = when (type) {
        WidgetType.SINGLE_BUTTON -> false
        WidgetType.ANALOG_STICK -> true
        else -> mode == TouchInputMode.GLIDE
    }

    val activeDoubleTap: Action? get() = doubleTapAction.takeIf { usesGlideGestures() }

    /** Edge actions as they play: only on glide gestures, with something assigned. A slider's ends point along it. */
    val activeEdge: EdgeActions?
        get() {
            val active = edge?.takeIf { usesGlideGestures() && it.actions.any { action -> action != null } } ?: return null
            if (type != WidgetType.TWO_WAY_SLIDER) {
                return active
            }
            if (vertical) {
                return active.copy(rotation = 0f)
            }
            return active.copy(rotation = 270f)
        }

    /** Whether lifting keeps what the widget left pressed: always with toggle, else after edge actions set to hold fired */
    fun holdsOnLift(fired: Boolean): Boolean = toggle || (fired && activeEdge?.holdsAfterFiring(toggle) == true)

    /** How long [holdsOnLift] holds before letting go; 0 waits for the next touch */
    fun holdSeconds(): Float {
        if (toggle) {
            return toggleTimeout
        }
        return activeEdge?.holdSeconds ?: 0f
    }

    /** How many edge action sections it may have: a slider one per end */
    fun edgeSections(): IntRange {
        if (type == WidgetType.TWO_WAY_SLIDER) {
            return 2..2
        }
        return 1..EdgeActions.MAX_SECTIONS
    }

    fun isValid(): Boolean = when (type) {
        WidgetType.BUTTON_PAD -> buttons.size in 1..MAX_PAD_BUTTONS && buttons.none { it == null }
        WidgetType.DPAD -> buttons.size == 4 && buttons.any { it != null }
        WidgetType.TWO_WAY_SLIDER -> buttons.size == 2 && buttons.none { it == null }
        else -> true
    }

    /** Allowed width and height ratios; widgets that keep a square aspect use the height range for both */
    fun sizeRanges(): Pair<ClosedFloatingPointRange<Float>, ClosedFloatingPointRange<Float>> {
        val long = 0.10f..1.35f
        return when (type) {
            WidgetType.SINGLE_BUTTON -> long to 0.08f..0.45f
            WidgetType.TWO_WAY_SLIDER -> {
                val short = 0.14f..0.45f
                if (vertical) {
                    return short to long
                }
                long to short
            }
            else -> 0.25f..0.85f to 0.25f..0.85f
        }
    }

    fun keepsSquareAspect(): Boolean = when (type) {
        WidgetType.SINGLE_BUTTON -> shape != ButtonShape.RECTANGLE
        WidgetType.TWO_WAY_SLIDER -> false
        else -> true
    }

    fun effectiveLabel(): String = when (type) {
        WidgetType.SINGLE_BUTTON -> label.ifBlank { input.input?.shortLabel ?: "BTN" }
        WidgetType.ANALOG_STICK -> label.ifBlank { if (stickSide == StickSide.LEFT) "LS" else "RS" }
        WidgetType.BUTTON_PAD -> label.ifBlank { "PAD" }
        WidgetType.DPAD -> label.ifBlank { "D-PAD" }
        WidgetType.TWO_WAY_SLIDER -> buttons.joinToString(" / ") { it.input?.shortLabel ?: "Macro" }
    }

    fun clamped(): WidgetConfig {
        val (widthRange, heightRange) = sizeRanges()
        val h = heightRatio.coerceIn(heightRange)
        var w = widthRatio.coerceIn(widthRange)
        if (keepsSquareAspect()) {
            w = h
        }
        return copy(
            x = x.coerceIn(0f, 1f), y = y.coerceIn(0f, 1f), widthRatio = w, heightRatio = h,
            deadzone = deadzone.coerceIn(0f, MAX_DEADZONE), rotation = (rotation % 360f + 360f) % 360f,
            toggleTimeout = toggleTimeout.coerceIn(0f, MAX_TOGGLE_TIMEOUT),
            curveReach = curveReach.coerceIn(CURVE_REACH_RANGE), curveExponent = curveExponent.coerceIn(CURVE_EXPONENT_RANGE),
            edge = edge?.clamped(edgeSections())
        )
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("id", id); put("type", type.id)
        put("x", x); put("y", y)
        put("widthRatio", widthRatio); put("heightRatio", heightRatio)
        put("shape", shape.id); put("mode", mode.id); put("label", label)
        put("input", input?.id)
        put("buttons", JsonArray(buttons.map { JsonPrimitive(it?.id) }))
        put("rotation", rotation)
        put("stickSide", stickSide.id)
        put("doubleTapAction", doubleTapAction?.id)
        put("eightWay", eightWay)
        put("round", round)
        put("deadzone", deadzone)
        put("vertical", vertical)
        put("toggle", toggle)
        put("toggleTimeout", toggleTimeout)
        put("curve", curve.id)
        put("curveReach", curveReach)
        put("curveExponent", curveExponent)
        edge?.let { put("edgeActions", it.toJson()) }
    }

    companion object {
        const val DEFAULT_DEADZONE = 0.10f
        const val MAX_DEADZONE = 0.5f
        const val MAX_PAD_BUTTONS = 8
        const val MAX_TOGGLE_TIMEOUT = 3600f
        const val DEFAULT_CURVE_REACH = 0.25f
        const val DEFAULT_CURVE_EXPONENT = 2f
        val CURVE_REACH_RANGE = 0.10f..1f
        val CURVE_EXPONENT_RANGE = 0.5f..4f

        /** A button pad turns in half-button steps: a button or a gap straight up, then around the circle */
        fun rotationStep(buttonCount: Int): Float = 180f / buttonCount.coerceAtLeast(1)

        /** Null when it isn't a widget this version knows */
        fun fromJson(obj: JsonObject): WidgetConfig? {
            val type = WidgetType.fromId(obj.str("type")) ?: return null
            var defaultMode = TouchInputMode.GLIDE
            if (type == WidgetType.SINGLE_BUTTON) {
                defaultMode = TouchInputMode.TAP
            }
            val buttons = (obj["buttons"] as? JsonArray).orEmpty().map { Action.fromId((it as? JsonPrimitive)?.contentOrNull) }
            return WidgetConfig(
                id = obj.str("id") ?: randomId(8),
                type = type,
                x = obj.float("x", 0.5f),
                y = obj.float("y", 0.5f),
                widthRatio = obj.float("widthRatio", 0.2f),
                heightRatio = obj.float("heightRatio", 0.2f),
                shape = ButtonShape.fromId(obj.str("shape")),
                mode = TouchInputMode.fromId(obj.str("mode")) ?: defaultMode,
                label = obj.str("label") ?: "",
                input = Action.fromId(obj.str("input")),
                buttons = buttons,
                rotation = obj.float("rotation", 0f),
                stickSide = StickSide.fromId(obj.str("stickSide")),
                doubleTapAction = Action.fromId(obj.str("doubleTapAction")),
                eightWay = obj.bool("eightWay"),
                round = obj.bool("round"),
                deadzone = obj.float("deadzone", DEFAULT_DEADZONE),
                vertical = obj.bool("vertical"),
                toggle = obj.bool("toggle"),
                toggleTimeout = obj.float("toggleTimeout", 0f),
                curve = AnalogCurve.fromId(obj.str("curve")),
                curveReach = obj.float("curveReach", DEFAULT_CURVE_REACH),
                curveExponent = obj.float("curveExponent", DEFAULT_CURVE_EXPONENT),
                // Saved as "flickOut" before edge actions could fire on reach
                edge = (obj.obj("edgeActions") ?: obj.obj("flickOut"))?.let(EdgeActions::fromJson)
            ).clamped().takeIf { it.isValid() }
        }
    }
}

data class GamepadLayout(
    val id: String,
    val name: String,
    val widgets: List<WidgetConfig>,
    val bindings: InputBindings = InputBindings(),
    // The screen shape [widgets] are arranged for (none marked yet: every shape fits itself) and its canvas
    val mainShape: ScreenShape? = null,
    val design: DesignSize? = null,
    // Positions and sizes adjusted on other shapes, by widget id
    val shapes: Map<ScreenShape, Map<String, WidgetFrame>> = emptyMap()
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("version", VERSION)
        put("id", id); put("name", name)
        put("widgets", JsonArray(widgets.map { it.toJson() }))
        put("bindings", bindings.toJson())
        put("mainShape", mainShape?.id)
        design?.let { put("design", it.toJson()) }
        put("shapes", buildJsonObject {
            for ((shape, frames) in shapes) {
                put(shape.id, JsonObject(frames.mapValues { it.value.toJson() }))
            }
        })
    }

    companion object {
        // Bumped on any change saved layouts can't be read with; layouts of other versions are dropped
        const val VERSION = 2

        fun isCurrent(obj: JsonObject): Boolean = obj.float("version", 0f).toInt() == VERSION

        fun fromJson(obj: JsonObject): GamepadLayout {
            val widgets = obj.objects("widgets").mapNotNull(WidgetConfig::fromJson)
            val ids = widgets.map { it.id }.toSet()
            val shapes = obj.obj("shapes").orEmpty().mapNotNull { (key, value) ->
                val shape = ScreenShape.fromId(key) ?: return@mapNotNull null
                val frames = (value as? JsonObject).orEmpty()
                    .filterKeys { it in ids }
                    .mapNotNull { (id, frame) -> (frame as? JsonObject)?.let { id to WidgetFrame.fromJson(it) } }
                    .toMap()
                shape to frames
            }.toMap()
            return GamepadLayout(
                id = obj.str("id") ?: randomId(8),
                name = obj.str("name") ?: "Layout",
                widgets = widgets,
                bindings = InputBindings.fromJson(obj.obj("bindings")),
                mainShape = ScreenShape.fromId(obj.str("mainShape")),
                design = DesignSize.fromJson(obj.obj("design")),
                shapes = shapes
            )
        }
    }
}

data class LayoutsDocument(
    val version: Int = 1,
    val activeLayoutId: String = DEFAULT_LAYOUT_ID,
    val updatedAt: Long = nowMs(),
    val layouts: List<GamepadLayout> = listOf(DefaultLayouts.createDefaultLayout()),
    val hapticScale: Float = DEFAULT_HAPTIC_SCALE,
    // Shared by every layout
    val macros: List<Macro> = emptyList()
) {
    fun activeLayout(): GamepadLayout = layouts.firstOrNull { it.id == activeLayoutId } ?: layouts.first()

    fun toJson(): JsonObject = buildJsonObject {
        put("version", version); put("activeLayoutId", activeLayoutId); put("updatedAt", updatedAt)
        put("layouts", JsonArray(layouts.map { it.toJson() }))
        put("hapticScale", hapticScale)
        put("macros", JsonArray(macros.map { it.toJson() }))
    }

    fun toJsonString(): String = toJson().toString()

    companion object {
        const val DEFAULT_LAYOUT_ID = "default"
        const val DEFAULT_HAPTIC_SCALE = 4f
        const val MAX_HAPTIC_SCALE = 8f

        /** Null when it holds no layouts this version can read */
        fun fromJsonIfAny(obj: JsonObject): LayoutsDocument? {
            if (obj.objects("layouts").none(GamepadLayout::isCurrent)) {
                return null
            }
            return fromJson(obj)
        }

        fun fromJson(obj: JsonObject): LayoutsDocument {
            val layouts = obj.objects("layouts").filter(GamepadLayout::isCurrent).map(GamepadLayout::fromJson)
                .ifEmpty { listOf(DefaultLayouts.createDefaultLayout()) }
            val requestedId = obj.str("activeLayoutId")
            val activeId = layouts.firstOrNull { it.id == requestedId }?.id ?: layouts.first().id
            return LayoutsDocument(
                version = (obj["version"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 1,
                activeLayoutId = activeId,
                updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: nowMs(),
                layouts = layouts,
                hapticScale = obj.float("hapticScale", DEFAULT_HAPTIC_SCALE).coerceIn(0f, MAX_HAPTIC_SCALE),
                macros = macrosOf(obj)
            )
        }

        fun macrosOf(obj: JsonObject): List<Macro> = obj.objects("macros").mapNotNull(Macro::fromJson)

        fun fromJsonString(json: String): LayoutsDocument? {
            val obj = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
            return fromJson(obj)
        }
    }
}

object DefaultLayouts {
    private val dpadButtons = listOf(GamepadInput.DPAD_UP, GamepadInput.DPAD_RIGHT, GamepadInput.DPAD_DOWN, GamepadInput.DPAD_LEFT).map { it.action }
    private val abxy = listOf(GamepadInput.Y, GamepadInput.B, GamepadInput.A, GamepadInput.X).map { it.action }
    private val leftShoulder = listOf(GamepadInput.LT, GamepadInput.LB).map { it.action }
    private val rightShoulder = listOf(GamepadInput.RB, GamepadInput.RT).map { it.action }

    private fun topBtn(id: String, x: Float, w: Float, input: GamepadInput) = WidgetConfig(
        id = id, type = WidgetType.SINGLE_BUTTON, x = x, y = 0.01f, widthRatio = w, heightRatio = 0.095f,
        shape = ButtonShape.RECTANGLE, mode = TouchInputMode.TAP, label = input.shortLabel, input = input.action
    )

    fun defaultWidgets(): List<WidgetConfig> = listOf(
        topBtn("w_view", 0.37f, 0.16f, GamepadInput.VIEW),
        topBtn("w_guide", 0.455f, 0.15f, GamepadInput.GUIDE),
        topBtn("w_share", 0.545f, 0.16f, GamepadInput.SHARE),
        topBtn("w_menu", 0.63f, 0.16f, GamepadInput.MENU),
        WidgetConfig("w_l_shoulder", WidgetType.TWO_WAY_SLIDER, 0.02f, 0.16f, 0.72f, 0.22f, buttons = leftShoulder),
        WidgetConfig("w_r_shoulder", WidgetType.TWO_WAY_SLIDER, 0.98f, 0.16f, 0.72f, 0.22f, buttons = rightShoulder),
        WidgetConfig("w_dpad", WidgetType.DPAD, 0.02f, 0.84f, 0.53f, 0.53f, buttons = dpadButtons),
        WidgetConfig("w_ls", WidgetType.ANALOG_STICK, 0.33f, 0.96f, 0.53f, 0.53f, mode = TouchInputMode.TAP, label = "LS", stickSide = StickSide.LEFT, doubleTapAction = GamepadInput.L3.action),
        WidgetConfig("w_rs", WidgetType.ANALOG_STICK, 0.67f, 0.96f, 0.53f, 0.53f, mode = TouchInputMode.TAP, label = "RS", stickSide = StickSide.RIGHT, doubleTapAction = GamepadInput.R3.action),
        WidgetConfig("w_abxy", WidgetType.BUTTON_PAD, 0.98f, 0.84f, 0.53f, 0.53f, buttons = abxy)
    )

    fun createDefaultLayout(id: String = LayoutsDocument.DEFAULT_LAYOUT_ID, name: String = "Default") =
        GamepadLayout(id, name, defaultWidgets())

    fun createDefaultDocument() =
        LayoutsDocument(1, LayoutsDocument.DEFAULT_LAYOUT_ID, nowMs(), listOf(createDefaultLayout()))

    fun createTemplateWidget(type: WidgetType): WidgetConfig {
        val id = "w_${randomId(6)}"
        return when (type) {
            WidgetType.SINGLE_BUTTON -> WidgetConfig(id, type, 0.5f, 0.45f, 0.22f, 0.22f, ButtonShape.CIRCLE, TouchInputMode.TAP, "A", GamepadInput.A.action)
            WidgetType.BUTTON_PAD -> WidgetConfig(id, type, 0.5f, 0.5f, 0.50f, 0.50f, mode = TouchInputMode.TAP, buttons = abxy)
            WidgetType.DPAD -> WidgetConfig(id, type, 0.5f, 0.5f, 0.50f, 0.50f, buttons = dpadButtons)
            WidgetType.ANALOG_STICK -> WidgetConfig(id, type, 0.5f, 0.5f, 0.52f, 0.52f, mode = TouchInputMode.TAP, label = "RS", stickSide = StickSide.RIGHT, doubleTapAction = GamepadInput.R3.action)
            WidgetType.TWO_WAY_SLIDER -> WidgetConfig(id, type, 0.5f, 0.35f, 0.70f, 0.22f, buttons = rightShoulder)
        }
    }
}
