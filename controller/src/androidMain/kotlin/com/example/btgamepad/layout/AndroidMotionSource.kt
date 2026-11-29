package com.example.btgamepad.layout

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface

// Gravity (fused, no drift), gyroscope and linear acceleration, rotated into screen coordinates
class AndroidMotionSource(context: Context, private val onSample: (MotionSample) -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
        .getDisplay(Display.DEFAULT_DISPLAY)
    private var gravity = Vec3(0f, 9.81f, 0f)
    private var rotation = Vec3(0f, 0f, 0f)
    private var linear = Vec3(0f, 0f, 0f)
    private var running = false

    // Null when usable, otherwise why gyro can't work on this phone
    val unavailableReason: String? = if (sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) == null) {
        "This phone has no gyroscope"
    } else {
        null
    }

    fun start() {
        if (running) {
            return
        }
        running = true
        listOf(Sensor.TYPE_GRAVITY, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_LINEAR_ACCELERATION).forEach { type ->
            sensors.getDefaultSensor(type)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    fun stop() {
        if (!running) {
            return
        }
        running = false
        sensors.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = toScreen(event.values[0], event.values[1], event.values[2])
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> gravity = v
            Sensor.TYPE_LINEAR_ACCELERATION -> linear = v
            Sensor.TYPE_GYROSCOPE -> {
                rotation = Vec3(v.x * RAD_TO_DEG, v.y * RAD_TO_DEG, v.z * RAD_TO_DEG)
                onSample(MotionSample(gravity, rotation, linear))
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun toScreen(x: Float, y: Float, z: Float): Vec3 = when (display?.rotation) {
        Surface.ROTATION_90 -> Vec3(y, -x, z)
        Surface.ROTATION_180 -> Vec3(-x, -y, z)
        Surface.ROTATION_270 -> Vec3(-y, x, z)
        else -> Vec3(x, y, z)
    }

    private companion object {
        const val RAD_TO_DEG = 57.29578f
    }
}
