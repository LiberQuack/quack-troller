package com.example.btgamepad

import org.junit.Assert.assertEquals
import org.junit.Test

class GamepadStateTest {

    @Test
    fun testNeutralStateReport() {
        val state = GamepadState()
        val report = state.buildReport()

        assertEquals(16, report.size)

        // Neutral thumbsticks should center at 32768 (0x8000 -> LE [0x00, 0x80])
        assertEquals(0x00.toByte(), report[0])
        assertEquals(0x80.toByte(), report[1])
        assertEquals(0x00.toByte(), report[2])
        assertEquals(0x80.toByte(), report[3])
        assertEquals(0x00.toByte(), report[4])
        assertEquals(0x80.toByte(), report[5])
        assertEquals(0x00.toByte(), report[6])
        assertEquals(0x80.toByte(), report[7])

        // Triggers and Hat at 0
        assertEquals(0x00.toByte(), report[8])
        assertEquals(0x00.toByte(), report[9])
        assertEquals(0x00.toByte(), report[10])

        // Buttons at 0
        assertEquals(0x00.toByte(), report[11])
        assertEquals(0x00.toByte(), report[12])
        assertEquals(0x00.toByte(), report[13])

        // Telemetry
        assertEquals(0x00.toByte(), report[14])
        assertEquals(0x00.toByte(), report[15])
    }

    @Test
    fun testThumbsticksMinMax() {
        val state = GamepadState().apply {
            leftStickX = 0
            leftStickY = 65535
            rightStickX = 65535
            rightStickY = 0
        }
        val report = state.buildReport()

        // LX = 0 -> 0x00, 0x00
        assertEquals(0x00.toByte(), report[0])
        assertEquals(0x00.toByte(), report[1])

        // LY = 65535 -> 0xFF, 0xFF
        assertEquals(0xFF.toByte(), report[2])
        assertEquals(0xFF.toByte(), report[3])

        // RX = 65535 -> 0xFF, 0xFF
        assertEquals(0xFF.toByte(), report[4])
        assertEquals(0xFF.toByte(), report[5])

        // RY = 0 -> 0x00, 0x00
        assertEquals(0x00.toByte(), report[6])
        assertEquals(0x00.toByte(), report[7])
    }

    @Test
    fun testTriggersAndHatSwitchPacking() {
        // Test LT = 1023 (0x3FF), RT = 1023 (0x3FF), Hat = Up (1)
        val state = GamepadState().apply {
            leftTrigger = 1023
            rightTrigger = 1023
            dpadHat = 1
        }
        val report = state.buildReport()

        // Byte 8: LT lower 8 bits -> 0xFF
        assertEquals(0xFF.toByte(), report[8])

        // Byte 9: LT upper 2 bits (0x03) | RT lower 6 bits (0x3F << 2 = 0xFC) -> 0xFF
        assertEquals(0xFF.toByte(), report[9])

        // Byte 10: RT upper 4 bits (0x0F) | Hat (1 << 4 = 0x10) -> 0x1F
        assertEquals(0x1F.toByte(), report[10])
    }

    @Test
    fun testButtonBanks() {
        val state = GamepadState().apply {
            buttons = BleGamepadServer.BTN_A or
                    BleGamepadServer.BTN_B or
                    BleGamepadServer.BTN_X or
                    BleGamepadServer.BTN_Y or
                    BleGamepadServer.BTN_LB or
                    BleGamepadServer.BTN_RB or
                    BleGamepadServer.BTN_VIEW or
                    BleGamepadServer.BTN_MENU or
                    BleGamepadServer.BTN_GUIDE or
                    BleGamepadServer.BTN_LSB or
                    BleGamepadServer.BTN_RSB or
                    BleGamepadServer.BTN_SHARE
        }
        val report = state.buildReport()

        // Bank 1: A(bit 0), B(bit 1), X(bit 3), Y(bit 4), LB(bit 6), RB(bit 7)
        // 1 | 2 | 8 | 16 | 64 | 128 = 219 (0xDB)
        assertEquals(0xDB.toByte(), report[11])

        // Bank 2: View(bit 2), Menu(bit 3), Guide(bit 4), LSB(bit 5), RSB(bit 6)
        // 4 | 8 | 16 | 32 | 64 = 124 (0x7C)
        assertEquals(0x7C.toByte(), report[12])

        // Bank 3: Share(bit 0) -> 1
        assertEquals(0x01.toByte(), report[13])
    }

    @Test
    fun testDpadHatCalculation() {
        assertEquals(1.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_UP))
        assertEquals(2.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_UP or XboxButtons.DPAD_RIGHT))
        assertEquals(3.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_RIGHT))
        assertEquals(4.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_DOWN or XboxButtons.DPAD_RIGHT))
        assertEquals(5.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_DOWN))
        assertEquals(6.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_DOWN or XboxButtons.DPAD_LEFT))
        assertEquals(7.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_LEFT))
        assertEquals(8.toByte(), GamepadState.calculateHat(XboxButtons.DPAD_UP or XboxButtons.DPAD_LEFT))
        assertEquals(0.toByte(), GamepadState.calculateHat(0))
    }
}
