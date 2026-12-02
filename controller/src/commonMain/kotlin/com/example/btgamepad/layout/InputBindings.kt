package com.example.btgamepad.layout

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put

// Gamepad axis a phone rotation can drive; triggers only use the positive direction
enum class AxisTarget(val id: String, val displayName: String) {
    NONE("none", "None"),
    LEFT_X("lx", "Left stick X"),
    LEFT_Y("ly", "Left stick Y"),
    RIGHT_X("rx", "Right stick X"),
    RIGHT_Y("ry", "Right stick Y"),
    LEFT_TRIGGER("lt", "Left trigger"),
    RIGHT_TRIGGER("rt", "Right trigger");

    companion object {
        fun fromId(id: String?): AxisTarget = entries.firstOrNull { it.id == id } ?: NONE
    }
}

// Same two joystick modes Steam Input offers for gyro
enum class GyroMode(val id: String, val displayName: String, val description: String) {
    OFF("off", "Off", "Gyro not used"),
    TILT("tilt", "Tilt (steering)", "Stick follows how far the phone is turned from where it was centered"),
    RATE("rate", "Turn speed (camera)", "Stick follows how fast the phone turns; holding still returns to center");

    companion object {
        fun fromId(id: String?): GyroMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}

// How a key bound to the "Gyro button" action affects the gyro (Steam: Enable / Suppress / Toggle)
enum class GyroActivation(val id: String, val displayName: String) {
    ALWAYS("always", "Always on"),
    HOLD("hold", "On while gyro button held"),
    SUPPRESS("suppress", "Off while gyro button held"),
    TOGGLE("toggle", "Gyro button toggles");

    companion object {
        fun fromId(id: String?): GyroActivation = entries.firstOrNull { it.id == id } ?: ALWAYS
    }
}

data class GyroConfig(
    val mode: GyroMode = GyroMode.OFF,
    val roll: AxisTarget = AxisTarget.LEFT_X,
    val pitch: AxisTarget = AxisTarget.NONE,
    val yaw: AxisTarget = AxisTarget.NONE,
    // Tilt: degrees of turn for full deflection. Turn speed: degrees per second for full deflection
    val range: Float = 45f,
    val deadzone: Float = 0.05f,
    // Steam's "Minimum Joystick Output": jumps past the game's own stick deadzone
    val minOutput: Float = 0f,
    val invertRoll: Boolean = false,
    val invertPitch: Boolean = false,
    val invertYaw: Boolean = false,
    val activation: GyroActivation = GyroActivation.ALWAYS
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("mode", mode.id); put("roll", roll.id); put("pitch", pitch.id); put("yaw", yaw.id)
        put("range", range); put("deadzone", deadzone); put("minOutput", minOutput)
        put("invertRoll", invertRoll); put("invertPitch", invertPitch); put("invertYaw", invertYaw)
        put("activation", activation.id)
    }

    companion object {
        fun fromJson(obj: JsonObject?): GyroConfig {
            if (obj == null) return GyroConfig()
            val d = GyroConfig()
            return GyroConfig(
                mode = GyroMode.fromId(obj.str("mode")),
                roll = AxisTarget.fromId(obj.str("roll")),
                pitch = AxisTarget.fromId(obj.str("pitch")),
                yaw = AxisTarget.fromId(obj.str("yaw")),
                range = obj.num("range") ?: d.range,
                deadzone = obj.num("deadzone") ?: d.deadzone,
                minOutput = obj.num("minOutput") ?: d.minOutput,
                invertRoll = obj.bool("invertRoll"),
                invertPitch = obj.bool("invertPitch"),
                invertYaw = obj.bool("invertYaw"),
                activation = GyroActivation.fromId(obj.str("activation"))
            )
        }
    }
}

enum class ShakeDirection(val id: String, val displayName: String) {
    ANY("any", "Any direction"),
    LEFT_RIGHT("x", "Left / right"),
    UP_DOWN("y", "Up / down"),
    FORWARD_BACK("z", "Toward / away");

    companion object {
        fun fromId(id: String?): ShakeDirection = entries.firstOrNull { it.id == id } ?: ANY
    }
}

// threshold: linear acceleration in m/s² that counts as a shake
data class ShakeBinding(
    val direction: ShakeDirection = ShakeDirection.ANY,
    val threshold: Float = 18f,
    val input: Action = GamepadInput.A.action
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("direction", direction.id); put("threshold", threshold); put("input", input.id)
    }

    companion object {
        fun fromJson(obj: JsonObject): ShakeBinding? {
            val input = Action.fromId(obj.str("input")) ?: return null
            return ShakeBinding(ShakeDirection.fromId(obj.str("direction")), obj.num("threshold") ?: 18f, input)
        }
    }
}

// What a physical key does besides pressing a gamepad input
enum class KeyAction(val id: String, val displayName: String) {
    GYRO_BUTTON("GYRO", "Gyro button"),
    GYRO_RECENTER("GYRO_RECENTER", "Recenter gyro");

    companion object {
        fun fromId(id: String?): KeyAction? = entries.firstOrNull { it.id == id }
    }
}

// key: platform key name, e.g. VOLUME_UP, A, SPACE. action: an [Action] id (an input or a macro) or a KeyAction id
data class KeyBinding(val key: String, val action: String) {
    val press: Action? get() = Action.fromId(action)
    val keyAction: KeyAction? get() = KeyAction.fromId(action)

    fun actionName(macros: List<Macro>): String = press?.displayName(macros) ?: keyAction?.displayName ?: action

    fun toJson(): JsonObject = buildJsonObject { put("key", key); put("action", action) }

    companion object {
        fun fromJson(obj: JsonObject): KeyBinding? {
            val key = obj.str("key") ?: return null
            val action = obj.str("action") ?: return null
            return KeyBinding(key, action)
        }
    }
}

// Physical keys, gyro and shake for one layout
data class InputBindings(
    val keys: List<KeyBinding> = emptyList(),
    val gyro: GyroConfig = GyroConfig(),
    val shakes: List<ShakeBinding> = emptyList()
) {
    val usesMotion: Boolean get() = gyro.mode != GyroMode.OFF || shakes.isNotEmpty()

    fun toJson(): JsonObject = buildJsonObject {
        put("keys", JsonArray(keys.map { it.toJson() }))
        put("gyro", gyro.toJson())
        put("shakes", JsonArray(shakes.map { it.toJson() }))
    }

    companion object {
        fun fromJson(obj: JsonObject?): InputBindings {
            if (obj == null) return InputBindings()
            return InputBindings(
                keys = obj.objects("keys").mapNotNull(KeyBinding::fromJson),
                gyro = GyroConfig.fromJson(obj.obj("gyro")),
                shakes = obj.objects("shakes").mapNotNull(ShakeBinding::fromJson)
            )
        }
    }
}

private fun JsonObject.num(key: String): Float? = (this[key] as? JsonPrimitive)?.floatOrNull
private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
