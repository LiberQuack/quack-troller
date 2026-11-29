package com.example.btgamepad.layout

import com.example.btgamepad.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sign
import kotlin.math.sqrt

data class Vec3(val x: Float, val y: Float, val z: Float)

// Screen coordinates (x right, y up, z out of the screen), already corrected for display rotation.
// gravity and linear in m/s² (gravity points up when the phone rests, like Android's sensors); rotation in deg/s
data class MotionSample(val gravity: Vec3, val rotation: Vec3, val linear: Vec3)

private const val GYRO_ID = "gyro"
private const val SHAKE_PRESS_MS = 150L
private const val SHAKE_COOLDOWN_MS = 400L

// Turns physical keys, gyro and shake into aggregator contributions, like on-screen widgets
class InputBindingsEngine(
    private val aggregator: GamepadInputAggregator,
    private val scope: CoroutineScope
) {
    var bindings: InputBindings = InputBindings()
        set(value) {
            if (field == value) {
                return
            }
            field = value
            reset()
        }

    // While set, the next key press is handed to the editor instead of being played
    var keyCapture: ((String) -> Unit)? = null

    private var gyroButtonHeld = false
    private var gyroToggledOn = false
    private var wasGyroActive = false
    private var baseRoll = 0f
    private var basePitch = 0f
    private var lastGravity: Vec3? = null
    private val lastShakeAt = mutableMapOf<Int, Long>()

    fun isBound(key: String): Boolean = keyCapture != null || bindings.keys.any { it.key == key }

    // Returns true when the key was used, so the platform can swallow it
    fun onKey(key: String, down: Boolean): Boolean {
        val capture = keyCapture
        if (capture != null) {
            if (down) {
                keyCapture = null
                capture(key)
            }
            return true
        }
        val binding = bindings.keys.firstOrNull { it.key == key } ?: return false
        val input = binding.input
        if (input != null) {
            aggregator.updateWidget("key:$key", WidgetInputContribution.fromSingleInput(input, down))
            return true
        }
        when (binding.keyAction) {
            KeyAction.GYRO_BUTTON -> {
                gyroButtonHeld = down
                if (down) {
                    gyroToggledOn = !gyroToggledOn
                }
            }
            KeyAction.GYRO_RECENTER -> if (down) recenter()
            null -> return false
        }
        return true
    }

    fun recenter() {
        val g = lastGravity ?: return
        baseRoll = rollAngle(g)
        basePitch = pitchAngle(g)
    }

    fun onMotion(sample: MotionSample) {
        lastGravity = sample.gravity
        applyGyro(sample)
        detectShakes(sample.linear)
    }

    private fun isGyroActive(): Boolean = when (bindings.gyro.activation) {
        GyroActivation.ALWAYS -> true
        GyroActivation.HOLD -> gyroButtonHeld
        GyroActivation.SUPPRESS -> !gyroButtonHeld
        GyroActivation.TOGGLE -> gyroToggledOn
    }

    private fun applyGyro(sample: MotionSample) {
        val gyro = bindings.gyro
        val active = gyro.mode != GyroMode.OFF && isGyroActive()
        if (!active) {
            if (wasGyroActive) {
                aggregator.removeWidget(GYRO_ID)
            }
            wasGyroActive = false
            return
        }
        // Wherever the phone is when the gyro switches on becomes the center, like a mouse lifted and put down
        if (!wasGyroActive) {
            recenter()
        }
        wasGyroActive = true

        val values = when (gyro.mode) {
            GyroMode.TILT -> Triple(
                wrapDegrees(rollAngle(sample.gravity) - baseRoll),
                wrapDegrees(pitchAngle(sample.gravity) - basePitch),
                0f // gravity can't see turning flat, so yaw only works in turn-speed mode
            )
            // Clockwise roll and tipping the top away are negative rotations around z and x
            else -> Triple(-sample.rotation.z, -sample.rotation.x, -sample.rotation.y)
        }
        var contribution = WidgetInputContribution()
        contribution = contribution.plus(gyro.roll, shape(values.first, gyro, gyro.invertRoll))
        contribution = contribution.plus(gyro.pitch, shape(values.second, gyro, gyro.invertPitch))
        contribution = contribution.plus(gyro.yaw, shape(values.third, gyro, gyro.invertYaw))
        aggregator.updateWidget(GYRO_ID, contribution)
    }

    private fun detectShakes(linear: Vec3) {
        val now = nowMs()
        bindings.shakes.forEachIndexed { index, shake ->
            val strength = when (shake.direction) {
                ShakeDirection.ANY -> sqrt(linear.x * linear.x + linear.y * linear.y + linear.z * linear.z)
                ShakeDirection.LEFT_RIGHT -> abs(linear.x)
                ShakeDirection.UP_DOWN -> abs(linear.y)
                ShakeDirection.FORWARD_BACK -> abs(linear.z)
            }
            if (strength < shake.threshold) {
                return@forEachIndexed
            }
            if (now - (lastShakeAt[index] ?: 0L) < SHAKE_COOLDOWN_MS) {
                return@forEachIndexed
            }
            lastShakeAt[index] = now
            val id = "shake:$index"
            aggregator.updateWidget(id, WidgetInputContribution.fromSingleInput(shake.input, true))
            scope.launch {
                delay(SHAKE_PRESS_MS)
                aggregator.removeWidget(id)
            }
        }
    }

    private fun reset() {
        aggregator.removeWidget(GYRO_ID)
        bindings.keys.forEach { aggregator.removeWidget("key:${it.key}") }
        wasGyroActive = false
        gyroButtonHeld = false
        gyroToggledOn = false
    }
}

// Wheel angle: turning the phone clockwise (as seen by the player) is positive
private fun rollAngle(g: Vec3): Float = degrees(atan2(-g.x, g.y))

// Tipping the top edge away from the player is positive
private fun pitchAngle(g: Vec3): Float = degrees(atan2(g.z, g.y))

private fun degrees(radians: Float): Float = radians * 180f / PI.toFloat()

private fun wrapDegrees(angle: Float): Float {
    var a = angle
    while (a > 180f) a -= 360f
    while (a < -180f) a += 360f
    return a
}

// Value in [-1, 1] after range, deadzone, minimum output and invert
private fun shape(raw: Float, gyro: GyroConfig, invert: Boolean): Float {
    var v = (raw / gyro.range).coerceIn(-1f, 1f)
    if (invert) {
        v = -v
    }
    val magnitude = abs(v)
    if (magnitude <= gyro.deadzone) {
        return 0f
    }
    val scaled = (magnitude - gyro.deadzone) / (1f - gyro.deadzone)
    return sign(v) * (gyro.minOutput + (1f - gyro.minOutput) * scaled)
}

private fun WidgetInputContribution.plus(target: AxisTarget, v: Float): WidgetInputContribution = when (target) {
    AxisTarget.NONE -> this
    AxisTarget.LEFT_X -> copy(lx = lx + v)
    AxisTarget.LEFT_Y -> copy(ly = ly + v)
    AxisTarget.RIGHT_X -> copy(rx = rx + v)
    AxisTarget.RIGHT_Y -> copy(ry = ry + v)
    AxisTarget.LEFT_TRIGGER -> copy(lt = maxOf(lt, v))
    AxisTarget.RIGHT_TRIGGER -> copy(rt = maxOf(rt, v))
}
