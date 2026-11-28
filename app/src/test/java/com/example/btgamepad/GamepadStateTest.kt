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
        assertEquals(0x00.toByte(), report[11])
        assertEquals(0x00.toByte(), report[12])

        // Buttons at 0
        assertEquals(0x00.toByte(), report[13])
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

        // Byte 9: LT upper 2 bits (0x03) + 6 padding bits -> 0x03
        assertEquals(0x03.toByte(), report[9])

        // Byte 10: RT lower 8 bits -> 0xFF
        assertEquals(0xFF.toByte(), report[10])

        // Byte 11: RT upper 2 bits (0x03) + 6 padding bits -> 0x03
        assertEquals(0x03.toByte(), report[11])

        // Byte 12: Hat Switch (1 = North/Up) + 4 padding bits -> 0x01
        assertEquals(0x01.toByte(), report[12])
    }

    @Test
    fun testButtonBanks() {
        val state = GamepadState().apply {
            buttons = XboxButtons.A or
                    XboxButtons.B or
                    XboxButtons.X or
                    XboxButtons.Y or
                    XboxButtons.LB or
                    XboxButtons.RB or
                    XboxButtons.VIEW or
                    XboxButtons.MENU or
                    XboxButtons.GUIDE or
                    XboxButtons.LSB or
                    XboxButtons.RSB or
                    XboxButtons.SHARE
        }
        val report = state.buildReport()

        // Byte 13: Button 1 to 8: A(bit 0), B(bit 1), gap(2), X(bit 3), Y(bit 4), gap(5), LB(bit 6), RB(bit 7)
        // 1 | 2 | 8 | 16 | 64 | 128 = 219 (0xDB)
        assertEquals(0xDB.toByte(), report[13])

        // Byte 14: Button 9 to 15: gap(0), gap(1), View(bit 2), Menu(bit 3), Guide(bit 4), LSB(bit 5), RSB(bit 6)
        // 4 | 8 | 16 | 32 | 64 = 124 (0x7C)
        assertEquals(0x7C.toByte(), report[14])

        // Byte 15: Consumer Button: Share(bit 0) -> 1 (0x01)
        assertEquals(0x01.toByte(), report[15])
    }

    @Test
    fun testIndividualButtons() {
        // Individual test for X (bit 3 = 0x08) and Y (bit 4 = 0x10) matching Android CTS / xpadneo
        val stateX = GamepadState().apply { buttons = XboxButtons.X }
        assertEquals(0x08.toByte(), stateX.buildReport()[13])

        val stateY = GamepadState().apply { buttons = XboxButtons.Y }
        assertEquals(0x10.toByte(), stateY.buildReport()[13])

        val stateLB = GamepadState().apply { buttons = XboxButtons.LB }
        assertEquals(0x40.toByte(), stateLB.buildReport()[13])

        val stateRB = GamepadState().apply { buttons = XboxButtons.RB }
        assertEquals(0x80.toByte(), stateRB.buildReport()[13])

        // Test View (bit 2 = 0x04), Menu (bit 3 = 0x08), Guide (bit 4 = 0x10), L3 (bit 5 = 0x20), R3 (bit 6 = 0x40)
        val stateView = GamepadState().apply { buttons = XboxButtons.VIEW }
        assertEquals(0x04.toByte(), stateView.buildReport()[14])

        val stateMenu = GamepadState().apply { buttons = XboxButtons.MENU }
        assertEquals(0x08.toByte(), stateMenu.buildReport()[14])

        val stateGuide = GamepadState().apply { buttons = XboxButtons.GUIDE }
        assertEquals(0x10.toByte(), stateGuide.buildReport()[14])

        val stateLSB = GamepadState().apply { buttons = XboxButtons.LSB }
        assertEquals(0x20.toByte(), stateLSB.buildReport()[14])

        val stateRSB = GamepadState().apply { buttons = XboxButtons.RSB }
        assertEquals(0x40.toByte(), stateRSB.buildReport()[14])

        val stateShare = GamepadState().apply { buttons = XboxButtons.SHARE }
        assertEquals(0x01.toByte(), stateShare.buildReport()[15])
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

    // Same inputs and bytes as buildReport() in desktop-server/web/gamepad.js
    @Test
    fun testReportMatchesWebClient() {
        val buttons = XboxButtons.A or XboxButtons.X or XboxButtons.RB or XboxButtons.VIEW or
            XboxButtons.GUIDE or XboxButtons.RSB or XboxButtons.SHARE or XboxButtons.DPAD_UP or XboxButtons.DPAD_LEFT
        val report = GamepadState.fromInputs(buttons, -1f, 1f, 0.5f, 0f, 1f, 0.5f).buildReport()
        val hex = report.joinToString("") { "%02x".format(it) }
        assertEquals("0000ffffffbf0080ff03000208895401", hex)
    }
}
