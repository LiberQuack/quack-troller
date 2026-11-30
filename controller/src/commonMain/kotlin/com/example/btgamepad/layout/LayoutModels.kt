package com.example.btgamepad.layout

import com.example.btgamepad.XboxButtons
import com.example.btgamepad.nowMs
import com.example.btgamepad.randomId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// Lenient readers: saved layouts may come from older versions or the other client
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
    FOUR_BUTTON("four_button", "4-Button Pad", "Cluster of 1 to 4 assignable buttons"),
    DPAD("dpad", "D-Pad", "4-way directional pad (max 2 adjacent inputs)"),
    ANALOG_STICK("analog_stick", "Analog Stick", "Thumbstick with customizable 2-clicks & hold"),
    SHOULDER_GROUP("shoulder_group", "Trigger / Bumper", "Grouped LT/LB or RB/RT with analog glide");

    companion object {
        fun fromId(id: String?): WidgetType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SINGLE_BUTTON
    }
}

enum class ButtonShape(val id: String, val displayName: String) {
    CIRCLE("circle", "Circle"), SQUARE("square", "Square"), RECTANGLE("rectangle", "Rectangle");
    companion object {
        fun fromId(id: String?): ButtonShape = entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CIRCLE
    }
}

enum class TouchInputMode(val id: String, val displayName: String, val description: String) {
    TAP("tap", "Tap", "Direct press on each button zone"),
    GLIDE("glide", "Glide", "Touch & slide from dynamic pivot");
    companion object {
        fun fromId(id: String?): TouchInputMode = when (id?.lowercase()) {
            "tap", "simple" -> TAP
            else -> GLIDE
        }
    }
}

enum class StickSide(val id: String, val displayName: String) {
    LEFT("left", "Left Stick (LS)"), RIGHT("right", "Right Stick (RS)");
    companion object {
        fun fromId(id: String?): StickSide = entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: LEFT
    }
}

enum class ShoulderSideConfig(val id: String, val displayName: String) {
    LEFT("left", "Left (LT / LB)"), RIGHT("right", "Right (RB / RT)");
    companion object {
        fun fromId(id: String?): ShoulderSideConfig = entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: LEFT
    }
}

enum class PadSlot { TOP, RIGHT, BOTTOM, LEFT }

data class FourSlotConfig(
    val top: GamepadInput? = null,
    val right: GamepadInput? = null,
    val bottom: GamepadInput? = null,
    val left: GamepadInput? = null
) {
    fun get(slot: PadSlot): GamepadInput? = when (slot) {
        PadSlot.TOP -> top; PadSlot.RIGHT -> right; PadSlot.BOTTOM -> bottom; PadSlot.LEFT -> left
    }

    fun withSlot(slot: PadSlot, input: GamepadInput?): FourSlotConfig = when (slot) {
        PadSlot.TOP -> copy(top = input); PadSlot.RIGHT -> copy(right = input)
        PadSlot.BOTTOM -> copy(bottom = input); PadSlot.LEFT -> copy(left = input)
    }

    fun assignedCount(): Int = listOfNotNull(top, right, bottom, left).size

    fun toJson(): JsonObject = buildJsonObject {
        put("top", top?.id)
        put("right", right?.id)
        put("bottom", bottom?.id)
        put("left", left?.id)
    }

    companion object {
        fun fromJson(obj: JsonObject?): FourSlotConfig {
            if (obj == null) return FourSlotConfig()
            val opt = { k: String -> GamepadInput.fromId(obj.str(k)) }
            return FourSlotConfig(opt("top"), opt("right"), opt("bottom"), opt("left"))
        }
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
    val input: GamepadInput? = GamepadInput.A,
    val slots: FourSlotConfig = FourSlotConfig(GamepadInput.Y, GamepadInput.B, GamepadInput.A, GamepadInput.X),
    val stickSide: StickSide = StickSide.LEFT,
    val doubleTapAction: GamepadInput? = null,
    val shoulderSide: ShoulderSideConfig = ShoulderSideConfig.LEFT,
    val eightWay: Boolean = false,
    // Glide mode (D-pad, 4 buttons): how far, as a fraction of the widget's radius, a finger must slide from where it landed
    val deadzone: Float = DEFAULT_DEADZONE
) {
    fun keepsSquareAspect(): Boolean = when (type) {
        WidgetType.SINGLE_BUTTON -> shape != ButtonShape.RECTANGLE
        WidgetType.FOUR_BUTTON, WidgetType.DPAD, WidgetType.ANALOG_STICK -> true
        WidgetType.SHOULDER_GROUP -> false
    }

    fun effectiveLabel(): String = when (type) {
        WidgetType.SINGLE_BUTTON -> label.ifBlank { input?.shortLabel ?: "BTN" }
        WidgetType.ANALOG_STICK -> label.ifBlank { if (stickSide == StickSide.LEFT) "LS" else "RS" }
        WidgetType.FOUR_BUTTON -> label.ifBlank { "4-BTN" }
        WidgetType.DPAD -> label.ifBlank { "D-PAD" }
        WidgetType.SHOULDER_GROUP -> if (shoulderSide == ShoulderSideConfig.LEFT) "LT / LB" else "RB / RT"
    }

    fun clamped(): WidgetConfig {
        val minH = when (type) {
            WidgetType.SINGLE_BUTTON -> 0.08f
            WidgetType.SHOULDER_GROUP -> 0.14f
            else -> 0.25f
        }
        val maxH = if (type == WidgetType.SINGLE_BUTTON || type == WidgetType.SHOULDER_GROUP) 0.45f else 0.85f
        val h = heightRatio.coerceIn(minH, maxH)
        val w = if (keepsSquareAspect()) h else widthRatio.coerceIn(0.10f, 1.35f)
        return copy(
            x = x.coerceIn(0f, 1f), y = y.coerceIn(0f, 1f), widthRatio = w, heightRatio = h,
            deadzone = deadzone.coerceIn(0f, MAX_DEADZONE)
        )
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("id", id); put("type", type.id)
        put("x", x); put("y", y)
        put("widthRatio", widthRatio); put("heightRatio", heightRatio)
        put("shape", shape.id); put("mode", mode.id); put("label", label)
        put("input", input?.id)
        put("slots", slots.toJson())
        put("stickSide", stickSide.id)
        put("doubleTapAction", doubleTapAction?.id)
        put("shoulderSide", shoulderSide.id)
        put("eightWay", eightWay)
        put("deadzone", deadzone)
    }

    companion object {
        const val DEFAULT_DEADZONE = 0.10f
        const val MAX_DEADZONE = 0.5f

        fun fromJson(obj: JsonObject): WidgetConfig {
            val type = WidgetType.fromId(obj.str("type"))
            var defaultMode = "glide"
            if (type == WidgetType.SINGLE_BUTTON) {
                defaultMode = "tap"
            }
            val rawMode = obj.str("mode") ?: defaultMode
            val legacy8Way = rawMode.lowercase() in setOf("8way", "eight_way", "8-way")
            return WidgetConfig(
                id = obj.str("id") ?: randomId(8),
                type = type,
                x = obj.float("x", 0.5f),
                y = obj.float("y", 0.5f),
                widthRatio = obj.float("widthRatio", 0.2f),
                heightRatio = obj.float("heightRatio", 0.2f),
                shape = ButtonShape.fromId(obj.str("shape")),
                mode = TouchInputMode.fromId(rawMode),
                label = obj.str("label") ?: "",
                input = GamepadInput.fromId(obj.str("input")),
                slots = FourSlotConfig.fromJson(obj.obj("slots")),
                stickSide = StickSide.fromId(obj.str("stickSide")),
                doubleTapAction = GamepadInput.fromId(obj.str("doubleTapAction")),
                shoulderSide = ShoulderSideConfig.fromId(obj.str("shoulderSide")),
                eightWay = obj.bool("eightWay", legacy8Way),
                deadzone = obj.float("deadzone", DEFAULT_DEADZONE)
            ).clamped()
        }
    }
}

data class GamepadLayout(
    val id: String,
    val name: String,
    val widgets: List<WidgetConfig>,
    val bindings: InputBindings = InputBindings()
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id); put("name", name)
        put("widgets", JsonArray(widgets.map { it.toJson() }))
        put("bindings", bindings.toJson())
    }

    companion object {
        fun fromJson(obj: JsonObject): GamepadLayout = GamepadLayout(
            id = obj.str("id") ?: randomId(8),
            name = obj.str("name") ?: "Layout",
            widgets = obj.objects("widgets").map(WidgetConfig::fromJson),
            bindings = InputBindings.fromJson(obj.obj("bindings"))
        )
    }
}

data class LayoutsDocument(
    val version: Int = 1,
    val activeLayoutId: String = DEFAULT_LAYOUT_ID,
    val updatedAt: Long = nowMs(),
    val layouts: List<GamepadLayout> = listOf(DefaultLayouts.createDefaultLayout()),
    val hapticScale: Float = DEFAULT_HAPTIC_SCALE
) {
    fun activeLayout(): GamepadLayout = layouts.firstOrNull { it.id == activeLayoutId } ?: layouts.first()

    fun toJson(): JsonObject = buildJsonObject {
        put("version", version); put("activeLayoutId", activeLayoutId); put("updatedAt", updatedAt)
        put("layouts", JsonArray(layouts.map { it.toJson() }))
        put("hapticScale", hapticScale)
    }

    fun toJsonString(): String = toJson().toString()

    companion object {
        const val DEFAULT_LAYOUT_ID = "default"
        const val DEFAULT_HAPTIC_SCALE = 4f
        const val MAX_HAPTIC_SCALE = 8f

        fun fromJson(obj: JsonObject): LayoutsDocument {
            val layouts = obj.objects("layouts").map(GamepadLayout::fromJson).ifEmpty { listOf(DefaultLayouts.createDefaultLayout()) }
            val requestedId = obj.str("activeLayoutId")
            val activeId = layouts.firstOrNull { it.id == requestedId }?.id ?: layouts.first().id
            return LayoutsDocument(
                version = (obj["version"] as? JsonPrimitive)?.longOrNull?.toInt() ?: 1,
                activeLayoutId = activeId,
                updatedAt = (obj["updatedAt"] as? JsonPrimitive)?.longOrNull ?: nowMs(),
                layouts = layouts,
                hapticScale = obj.float("hapticScale", DEFAULT_HAPTIC_SCALE).coerceIn(0f, MAX_HAPTIC_SCALE)
            )
        }

        fun fromJsonString(json: String): LayoutsDocument? {
            val obj = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
            return fromJson(obj)
        }
    }
}

object DefaultLayouts {
    private val dpadSlots = FourSlotConfig(GamepadInput.DPAD_UP, GamepadInput.DPAD_RIGHT, GamepadInput.DPAD_DOWN, GamepadInput.DPAD_LEFT)
    private val abxySlots = FourSlotConfig(GamepadInput.Y, GamepadInput.B, GamepadInput.A, GamepadInput.X)

    private fun topBtn(id: String, x: Float, w: Float, input: GamepadInput) = WidgetConfig(
        id = id, type = WidgetType.SINGLE_BUTTON, x = x, y = 0.01f, widthRatio = w, heightRatio = 0.095f,
        shape = ButtonShape.RECTANGLE, mode = TouchInputMode.TAP, label = input.shortLabel, input = input
    )

    fun defaultWidgets(): List<WidgetConfig> = listOf(
        topBtn("w_view", 0.37f, 0.16f, GamepadInput.VIEW),
        topBtn("w_guide", 0.455f, 0.15f, GamepadInput.GUIDE),
        topBtn("w_share", 0.545f, 0.16f, GamepadInput.SHARE),
        topBtn("w_menu", 0.63f, 0.16f, GamepadInput.MENU),
        WidgetConfig("w_l_shoulder", WidgetType.SHOULDER_GROUP, 0.02f, 0.16f, 0.72f, 0.22f, mode = TouchInputMode.GLIDE, shoulderSide = ShoulderSideConfig.LEFT),
        WidgetConfig("w_r_shoulder", WidgetType.SHOULDER_GROUP, 0.98f, 0.16f, 0.72f, 0.22f, mode = TouchInputMode.GLIDE, shoulderSide = ShoulderSideConfig.RIGHT),
        WidgetConfig("w_dpad", WidgetType.DPAD, 0.02f, 0.84f, 0.53f, 0.53f, mode = TouchInputMode.GLIDE, slots = dpadSlots),
        WidgetConfig("w_ls", WidgetType.ANALOG_STICK, 0.33f, 0.96f, 0.53f, 0.53f, label = "LS", stickSide = StickSide.LEFT, doubleTapAction = GamepadInput.L3),
        WidgetConfig("w_rs", WidgetType.ANALOG_STICK, 0.67f, 0.96f, 0.53f, 0.53f, label = "RS", stickSide = StickSide.RIGHT, doubleTapAction = GamepadInput.R3),
        WidgetConfig("w_abxy", WidgetType.FOUR_BUTTON, 0.98f, 0.84f, 0.53f, 0.53f, mode = TouchInputMode.GLIDE, slots = abxySlots)
    )

    fun createDefaultLayout(id: String = LayoutsDocument.DEFAULT_LAYOUT_ID, name: String = "Default") =
        GamepadLayout(id, name, defaultWidgets())

    fun createDefaultDocument() =
        LayoutsDocument(1, LayoutsDocument.DEFAULT_LAYOUT_ID, nowMs(), listOf(createDefaultLayout()))

    fun createTemplateWidget(type: WidgetType): WidgetConfig {
        val id = "w_${randomId(6)}"
        return when (type) {
            WidgetType.SINGLE_BUTTON -> WidgetConfig(id, type, 0.5f, 0.45f, 0.22f, 0.22f, ButtonShape.CIRCLE, TouchInputMode.TAP, "A", GamepadInput.A)
            WidgetType.FOUR_BUTTON -> WidgetConfig(id, type, 0.5f, 0.5f, 0.50f, 0.50f, mode = TouchInputMode.TAP, slots = abxySlots)
            WidgetType.DPAD -> WidgetConfig(id, type, 0.5f, 0.5f, 0.50f, 0.50f, mode = TouchInputMode.GLIDE, slots = dpadSlots)
            WidgetType.ANALOG_STICK -> WidgetConfig(id, type, 0.5f, 0.5f, 0.52f, 0.52f, label = "RS", stickSide = StickSide.RIGHT, doubleTapAction = GamepadInput.R3)
            WidgetType.SHOULDER_GROUP -> WidgetConfig(id, type, 0.5f, 0.35f, 0.70f, 0.22f, mode = TouchInputMode.GLIDE, shoulderSide = ShoulderSideConfig.RIGHT)
        }
    }
}
