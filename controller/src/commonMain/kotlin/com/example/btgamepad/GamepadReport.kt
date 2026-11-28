package com.example.btgamepad

import kotlin.math.roundToInt

// Button bits match the Xbox Series X (PID 0x0B13) BLE report: bits 0-7 are report byte 13,
// bits 8-14 byte 14, bit 15 byte 15 (Share). The D-pad bits only feed the hat switch.
object XboxButtons {
    const val A          = 1 shl 0
    const val B          = 1 shl 1
    const val X          = 1 shl 3
    const val Y          = 1 shl 4
    const val LB         = 1 shl 6
    const val RB         = 1 shl 7
    const val VIEW       = 1 shl 10
    const val MENU       = 1 shl 11
    const val GUIDE      = 1 shl 12
    const val LSB        = 1 shl 13
    const val RSB        = 1 shl 14
    const val SHARE      = 1 shl 15
    const val DPAD_UP    = 1 shl 16
    const val DPAD_DOWN  = 1 shl 17
    const val DPAD_LEFT  = 1 shl 18
    const val DPAD_RIGHT = 1 shl 19
}

class GamepadState {
    var buttons: Int = 0
    var dpadHat: Byte = 0
    var leftStickX: Int = 32768
    var leftStickY: Int = 32768
    var rightStickX: Int = 32768
    var rightStickY: Int = 32768
    var leftTrigger: Int = 0
    var rightTrigger: Int = 0

    // 16-byte Xbox BLE HID input report: 4 sticks (u16 LE), 2 triggers (10-bit LE), hat, buttons
    fun buildReport(): ByteArray {
        val report = ByteArray(16)
        putU16(report, 0, leftStickX.coerceIn(0, 65535))
        putU16(report, 2, leftStickY.coerceIn(0, 65535))
        putU16(report, 4, rightStickX.coerceIn(0, 65535))
        putU16(report, 6, rightStickY.coerceIn(0, 65535))
        putU16(report, 8, leftTrigger.coerceIn(0, 1023))
        putU16(report, 10, rightTrigger.coerceIn(0, 1023))
        var hat = dpadHat.toInt() and 0x0F
        if (hat == 0) {
            hat = calculateHat(buttons).toInt()
        }
        report[12] = hat.toByte()
        report[13] = (buttons and 0xDB).toByte()
        report[14] = ((buttons shr 8) and 0x7C).toByte()
        report[15] = ((buttons shr 15) and 0x01).toByte()
        return report
    }

    companion object {
        // Sticks in [-1, 1], triggers in [0, 1]
        fun fromInputs(buttons: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float): GamepadState {
            return GamepadState().apply {
                this.buttons = buttons
                leftStickX = toStick16(lx)
                leftStickY = toStick16(ly)
                rightStickX = toStick16(rx)
                rightStickY = toStick16(ry)
                leftTrigger = toTrigger10(lt)
                rightTrigger = toTrigger10(rt)
            }
        }

        fun calculateHat(buttons: Int): Byte {
            val up = (buttons and XboxButtons.DPAD_UP) != 0
            val down = (buttons and XboxButtons.DPAD_DOWN) != 0
            val left = (buttons and XboxButtons.DPAD_LEFT) != 0
            val right = (buttons and XboxButtons.DPAD_RIGHT) != 0

            return when {
                up && right -> 2.toByte()
                down && right -> 4.toByte()
                down && left -> 6.toByte()
                up && left -> 8.toByte()
                up -> 1.toByte()
                right -> 3.toByte()
                down -> 5.toByte()
                left -> 7.toByte()
                else -> 0.toByte()
            }
        }

        private fun toStick16(v: Float): Int =
            ((v.coerceIn(-1f, 1f) * 32767.5f) + 32767.5f).roundToInt().coerceIn(0, 65535)

        private fun toTrigger10(v: Float): Int =
            (v.coerceIn(0f, 1f) * 1023f).roundToInt().coerceIn(0, 1023)

        private fun putU16(report: ByteArray, offset: Int, value: Int) {
            report[offset] = (value and 0xFF).toByte()
            report[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
    }
}
