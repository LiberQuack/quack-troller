package com.example.btgamepad

import com.example.btgamepad.layout.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class InputBindingsEngineTest {
    private var state = AggregatedGamepadState()
    private var presses = 0
    private lateinit var engine: InputBindingsEngine

    @Before
    fun setUp() {
        val aggregator = GamepadInputAggregator(onPress = { presses++ }) { state = it }
        engine = InputBindingsEngine(aggregator, CoroutineScope(Dispatchers.Unconfined))
    }

    // Phone upright in landscape, turned clockwise (as seen by the player) by `degrees`
    private fun wheel(degrees: Double, rotation: Vec3 = Vec3(0f, 0f, 0f), linear: Vec3 = Vec3(0f, 0f, 0f)): MotionSample {
        val r = Math.toRadians(degrees)
        return MotionSample(Vec3((-sin(r) * 9.81).toFloat(), (cos(r) * 9.81).toFloat(), 0f), rotation, linear)
    }

    @Test
    fun boundKeyPressesAndReleasesInput() {
        engine.bindings = InputBindings(keys = listOf(KeyBinding("VOLUME_UP", "A")))

        assertTrue(engine.onKey("VOLUME_UP", true))
        assertTrue((state.buttons and XboxButtons.A) != 0)
        assertEquals(1, presses)

        assertTrue(engine.onKey("VOLUME_UP", false))
        assertEquals(0, state.buttons)
        assertFalse(engine.onKey("VOLUME_DOWN", true))
    }

    @Test
    fun tiltSteersLeftStickFromWhereGyroStarted() {
        engine.bindings = InputBindings(gyro = GyroConfig(mode = GyroMode.TILT, range = 45f, deadzone = 0f))

        // Held at 10° when gyro starts: that becomes center
        engine.onMotion(wheel(10.0))
        assertEquals(0f, state.lx, 0.01f)

        engine.onMotion(wheel(10.0 + 22.5))
        assertEquals(0.5f, state.lx, 0.02f)

        engine.onMotion(wheel(10.0 - 90.0))
        assertEquals(-1f, state.lx, 0.001f)
    }

    @Test
    fun turnSpeedMapsClockwiseRollToPositive() {
        engine.bindings = InputBindings(gyro = GyroConfig(mode = GyroMode.RATE, roll = AxisTarget.RIGHT_X, range = 100f, deadzone = 0f))

        // Clockwise as seen by the player is a negative rotation around the screen's z axis
        engine.onMotion(wheel(0.0, rotation = Vec3(0f, 0f, -50f)))
        assertEquals(0.5f, state.rx, 0.01f)

        engine.onMotion(wheel(0.0))
        assertEquals(0f, state.rx, 0.001f)
    }

    @Test
    fun deadzoneAndMinimumOutput() {
        engine.bindings = InputBindings(gyro = GyroConfig(mode = GyroMode.TILT, range = 100f, deadzone = 0.1f, minOutput = 0.3f))
        engine.onMotion(wheel(0.0))

        engine.onMotion(wheel(5.0))
        assertEquals(0f, state.lx, 0.001f)

        // Just past the deadzone jumps to the minimum output
        engine.onMotion(wheel(11.0))
        assertEquals(0.3f, state.lx, 0.02f)
    }

    @Test
    fun holdActivationOnlyWhileGyroButtonHeld() {
        engine.bindings = InputBindings(
            keys = listOf(KeyBinding("VOLUME_DOWN", KeyAction.GYRO_BUTTON.id)),
            gyro = GyroConfig(mode = GyroMode.TILT, range = 45f, deadzone = 0f, activation = GyroActivation.HOLD)
        )
        engine.onMotion(wheel(30.0))
        assertEquals(0f, state.lx, 0.001f)

        engine.onKey("VOLUME_DOWN", true)
        engine.onMotion(wheel(30.0))
        engine.onMotion(wheel(52.5))
        assertEquals(0.5f, state.lx, 0.02f)

        engine.onKey("VOLUME_DOWN", false)
        engine.onMotion(wheel(52.5))
        assertEquals(0f, state.lx, 0.001f)
    }

    @Test
    fun shakePressesBoundInput() {
        engine.bindings = InputBindings(shakes = listOf(ShakeBinding(ShakeDirection.LEFT_RIGHT, 15f, GamepadInput.B.action)))

        engine.onMotion(wheel(0.0, linear = Vec3(0f, 25f, 0f)))
        assertEquals(0, state.buttons)

        engine.onMotion(wheel(0.0, linear = Vec3(20f, 0f, 0f)))
        assertTrue((state.buttons and XboxButtons.B) != 0)
    }

    @Test
    fun bindingsSurviveJsonRoundTrip() {
        val bindings = InputBindings(
            keys = listOf(KeyBinding("VOLUME_UP", "A"), KeyBinding("CAMERA", KeyAction.GYRO_RECENTER.id)),
            gyro = GyroConfig(mode = GyroMode.RATE, roll = AxisTarget.NONE, yaw = AxisTarget.RIGHT_X, range = 240f, invertYaw = true,
                activation = GyroActivation.TOGGLE),
            shakes = listOf(ShakeBinding(ShakeDirection.UP_DOWN, 22f, GamepadInput.Y.action))
        )
        val layout = GamepadLayout("l1", "Racing", emptyList(), bindings)
        val doc = LayoutsDocument(activeLayoutId = "l1", updatedAt = 1L, layouts = listOf(layout))
        assertEquals(doc, LayoutsDocument.fromJsonString(doc.toJsonString()))
    }
}
