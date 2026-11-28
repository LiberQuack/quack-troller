package com.example.btgamepad.layout

import com.example.btgamepad.BleGamepadServer
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class GamepadInput(
    val id: String,
    val shortLabel: String,
    val displayName: String,
    val buttonMask: Int,
    val isLeftTrigger: Boolean = false,
    val isRightTrigger: Boolean = false,
    val defaultColorHex: Long
) {
    A("A", "A", "A Button", BleGamepadServer.BTN_A, defaultColorHex = 0xFF4CAF50),
    B("B", "B", "B Button", BleGamepadServer.BTN_B, defaultColorHex = 0xFFF44336),
    X("X", "X", "X Button", BleGamepadServer.BTN_X, defaultColorHex = 0xFF2196F3),
    Y("Y", "Y", "Y Button", BleGamepadServer.BTN_Y, defaultColorHex = 0xFFFFEB3B),
    LB("LB", "LB", "Left Bumper (LB)", BleGamepadServer.BTN_LB, defaultColorHex = 0xFF78909C),
    RB("RB", "RB", "Right Bumper (RB)", BleGamepadServer.BTN_RB, defaultColorHex = 0xFF78909C),
    LT("LT", "LT", "Left Trigger (LT)", 0, isLeftTrigger = true, defaultColorHex = 0xFFFF9800),
    RT("RT", "RT", "Right Trigger (RT)", 0, isRightTrigger = true, defaultColorHex = 0xFFFF9800),
    VIEW("VIEW", "VIEW", "View / Select", BleGamepadServer.BTN_VIEW, defaultColorHex = 0xFF7E57C2),
    MENU("MENU", "MENU", "Menu / Start", BleGamepadServer.BTN_MENU, defaultColorHex = 0xFF7E57C2),
    GUIDE("GUIDE", "GUIDE", "Guide / Home", BleGamepadServer.BTN_GUIDE, defaultColorHex = 0xFF00E676),
    SHARE("SHARE", "SHARE", "Share", BleGamepadServer.BTN_SHARE, defaultColorHex = 0xFF7E57C2),
    L3("L3", "L3", "Left Stick Click (L3)", BleGamepadServer.BTN_LSB, defaultColorHex = 0xFF3949AB),
    R3("R3", "R3", "Right Stick Click (R3)", BleGamepadServer.BTN_RSB, defaultColorHex = 0xFF3949AB),
    DPAD_UP("DPAD_UP", "▲", "D-Pad Up", BleGamepadServer.BTN_DPAD_UP, defaultColorHex = 0xFFEEEEEE),
    DPAD_DOWN("DPAD_DOWN", "▼", "D-Pad Down", BleGamepadServer.BTN_DPAD_DOWN, defaultColorHex = 0xFFEEEEEE),
    DPAD_LEFT("DPAD_LEFT", "◀", "D-Pad Left", BleGamepadServer.BTN_DPAD_LEFT, defaultColorHex = 0xFFA0A0A0),
    DPAD_RIGHT("DPAD_RIGHT", "▶", "D-Pad Right", BleGamepadServer.BTN_DPAD_RIGHT, defaultColorHex = 0xFFA0A0A0);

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

    fun toJson(): JSONObject = JSONObject().apply {
        put("top", top?.id ?: JSONObject.NULL)
        put("right", right?.id ?: JSONObject.NULL)
        put("bottom", bottom?.id ?: JSONObject.NULL)
        put("left", left?.id ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(obj: JSONObject?): FourSlotConfig {
            if (obj == null) return FourSlotConfig()
            val opt = { k: String -> GamepadInput.fromId(obj.optString(k, "").takeIf { !obj.isNull(k) }) }
            return FourSlotConfig(opt("top"), opt("right"), opt("bottom"), opt("left"))
        }
    }
}

data class WidgetConfig(
    val id: String = UUID.randomUUID().toString().take(8),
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
    val shoulderSide: ShoulderSideConfig = ShoulderSideConfig.LEFT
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
        return copy(x = x.coerceIn(0f, 1f), y = y.coerceIn(0f, 1f), widthRatio = w, heightRatio = h)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("type", type.id)
        put("x", x.toDouble()); put("y", y.toDouble())
        put("widthRatio", widthRatio.toDouble()); put("heightRatio", heightRatio.toDouble())
        put("shape", shape.id); put("mode", mode.id); put("label", label)
        put("input", input?.id ?: JSONObject.NULL)
        put("slots", slots.toJson())
        put("stickSide", stickSide.id)
        put("doubleTapAction", doubleTapAction?.id ?: JSONObject.NULL)
        put("shoulderSide", shoulderSide.id)
    }

    companion object {
        fun fromJson(obj: JSONObject): WidgetConfig {
            val type = WidgetType.fromId(obj.optString("type", "single_button"))
            val optIn = { k: String -> GamepadInput.fromId(obj.optString(k, "").takeIf { !obj.isNull(k) }) }
            return WidgetConfig(
                id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                type = type,
                x = obj.optDouble("x", 0.5).toFloat(),
                y = obj.optDouble("y", 0.5).toFloat(),
                widthRatio = obj.optDouble("widthRatio", 0.2).toFloat(),
                heightRatio = obj.optDouble("heightRatio", 0.2).toFloat(),
                shape = ButtonShape.fromId(obj.optString("shape", "circle")),
                mode = TouchInputMode.fromId(obj.optString("mode", if (type == WidgetType.SINGLE_BUTTON) "tap" else "glide")),
                label = obj.optString("label", ""),
                input = optIn("input"),
                slots = FourSlotConfig.fromJson(obj.optJSONObject("slots")),
                stickSide = StickSide.fromId(obj.optString("stickSide", "left")),
                doubleTapAction = optIn("doubleTapAction"),
                shoulderSide = ShoulderSideConfig.fromId(obj.optString("shoulderSide", "left"))
            ).clamped()
        }
    }
}

data class GamepadLayout(val id: String, val name: String, val widgets: List<WidgetConfig>) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name)
        put("widgets", JSONArray().apply { widgets.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(obj: JSONObject): GamepadLayout {
            val arr = obj.optJSONArray("widgets") ?: JSONArray()
            val list = List(arr.length()) { i -> arr.optJSONObject(i) }.mapNotNull { it?.let(WidgetConfig::fromJson) }
            return GamepadLayout(
                id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                name = obj.optString("name", "Layout"),
                widgets = list
            )
        }
    }
}

data class LayoutsDocument(
    val version: Int = 1,
    val activeLayoutId: String = DEFAULT_LAYOUT_ID,
    val updatedAt: Long = System.currentTimeMillis(),
    val layouts: List<GamepadLayout> = listOf(DefaultLayouts.createDefaultLayout())
) {
    fun activeLayout(): GamepadLayout = layouts.firstOrNull { it.id == activeLayoutId } ?: layouts.first()

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", version); put("activeLayoutId", activeLayoutId); put("updatedAt", updatedAt)
        put("layouts", JSONArray().apply { layouts.forEach { put(it.toJson()) } })
    }

    companion object {
        const val DEFAULT_LAYOUT_ID = "default"

        fun fromJson(obj: JSONObject): LayoutsDocument {
            val arr = obj.optJSONArray("layouts") ?: JSONArray()
            val parsed = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(GamepadLayout::fromJson) }
            val safe = parsed.ifEmpty { listOf(DefaultLayouts.createDefaultLayout()) }
            val req = obj.optString("activeLayoutId", safe.first().id)
            return LayoutsDocument(
                version = obj.optInt("version", 1),
                activeLayoutId = if (safe.any { it.id == req }) req else safe.first().id,
                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                layouts = safe
            )
        }

        fun fromJsonString(json: String): LayoutsDocument? =
            try { fromJson(JSONObject(json)) } catch (_: Exception) { null }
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
        LayoutsDocument(1, LayoutsDocument.DEFAULT_LAYOUT_ID, System.currentTimeMillis(), listOf(createDefaultLayout()))

    fun createTemplateWidget(type: WidgetType): WidgetConfig {
        val id = "w_${UUID.randomUUID().toString().take(6)}"
        return when (type) {
            WidgetType.SINGLE_BUTTON -> WidgetConfig(id, type, 0.5f, 0.45f, 0.22f, 0.22f, ButtonShape.CIRCLE, TouchInputMode.TAP, "A", GamepadInput.A)
            WidgetType.FOUR_BUTTON -> WidgetConfig(id, type, 0.5f, 0.5f, 0.50f, 0.50f, mode = TouchInputMode.TAP, slots = abxySlots)
            WidgetType.DPAD -> WidgetConfig(id, type, 0.5f, 0.5f, 0.50f, 0.50f, mode = TouchInputMode.GLIDE, slots = dpadSlots)
            WidgetType.ANALOG_STICK -> WidgetConfig(id, type, 0.5f, 0.5f, 0.52f, 0.52f, label = "RS", stickSide = StickSide.RIGHT, doubleTapAction = GamepadInput.R3)
            WidgetType.SHOULDER_GROUP -> WidgetConfig(id, type, 0.5f, 0.35f, 0.70f, 0.22f, mode = TouchInputMode.GLIDE, shoulderSide = ShoulderSideConfig.RIGHT)
        }
    }
}
