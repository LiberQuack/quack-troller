package com.example.btgamepad

import com.example.btgamepad.layout.*
import org.junit.Assert.*
import org.junit.Test

class LayoutSystemTest {

    @Test
    fun defaultLayoutHasAllOriginalControls() {
        val widgets = DefaultLayouts.defaultWidgets()
        assertEquals(10, widgets.size)

        val byId = widgets.associateBy { it.id }
        assertEquals(WidgetType.SINGLE_BUTTON, byId["w_view"]?.type)
        assertEquals(ButtonShape.RECTANGLE, byId["w_view"]?.shape)
        assertEquals(GamepadInput.VIEW, byId["w_view"]?.input)

        assertEquals(WidgetType.SHOULDER_GROUP, byId["w_l_shoulder"]?.type)
        assertEquals(ShoulderSideConfig.LEFT, byId["w_l_shoulder"]?.shoulderSide)
        assertEquals(TouchInputMode.GLIDE, byId["w_l_shoulder"]?.mode)

        assertEquals(WidgetType.DPAD, byId["w_dpad"]?.type)
        assertEquals(GamepadInput.DPAD_UP, byId["w_dpad"]?.slots?.top)

        assertEquals(WidgetType.ANALOG_STICK, byId["w_ls"]?.type)
        assertEquals(GamepadInput.L3, byId["w_ls"]?.doubleTapAction)
        assertEquals(GamepadInput.R3, byId["w_rs"]?.doubleTapAction)

        assertEquals(WidgetType.FOUR_BUTTON, byId["w_abxy"]?.type)
        assertEquals(GamepadInput.Y, byId["w_abxy"]?.slots?.top)
        assertEquals(GamepadInput.B, byId["w_abxy"]?.slots?.right)
        assertEquals(GamepadInput.A, byId["w_abxy"]?.slots?.bottom)
        assertEquals(GamepadInput.X, byId["w_abxy"]?.slots?.left)
    }

    @Test
    fun widgetClampingEnforcesAspectAndBounds() {
        val circleBtn = WidgetConfig(
            id = "c1",
            type = WidgetType.SINGLE_BUTTON,
            x = -0.5f,
            y = 1.8f,
            widthRatio = 0.9f,
            heightRatio = 0.25f,
            shape = ButtonShape.CIRCLE
        ).clamped()

        assertEquals(0f, circleBtn.x, 0.0001f)
        assertEquals(1f, circleBtn.y, 0.0001f)
        assertTrue(circleBtn.keepsSquareAspect())
        assertEquals(circleBtn.heightRatio, circleBtn.widthRatio, 0.0001f)

        val rectBtn = WidgetConfig(
            id = "r1",
            type = WidgetType.SINGLE_BUTTON,
            x = 0.5f,
            y = 0.5f,
            widthRatio = 0.4f,
            heightRatio = 0.12f,
            shape = ButtonShape.RECTANGLE
        ).clamped()

        assertFalse(rectBtn.keepsSquareAspect())
        assertEquals(0.4f, rectBtn.widthRatio, 0.0001f)
        assertEquals(0.12f, rectBtn.heightRatio, 0.0001f)
    }

    @Test
    fun fourSlotConfigSupportsPartialButtonsAndModes() {
        val slots = FourSlotConfig(top = GamepadInput.Y, bottom = GamepadInput.A)
        assertEquals(2, slots.assignedCount())
        assertEquals(GamepadInput.Y, slots.get(PadSlot.TOP))
        assertNull(slots.get(PadSlot.LEFT))

        val updated = slots.withSlot(PadSlot.RIGHT, GamepadInput.RT)
        assertEquals(3, updated.assignedCount())
        assertEquals(GamepadInput.RT, updated.get(PadSlot.RIGHT))

        assertEquals(TouchInputMode.TAP, TouchInputMode.fromId("simple"))
        assertEquals(TouchInputMode.TAP, TouchInputMode.fromId("tap"))
        assertEquals(TouchInputMode.GLIDE, TouchInputMode.fromId("drag"))
        assertEquals(TouchInputMode.GLIDE, TouchInputMode.fromId("glide"))
    }

    @Test
    fun aggregatorCombinesOverlappingButtonsAndFloatingTriggersSafely() {
        var latest = AggregatedGamepadState()
        val aggregator = GamepadInputAggregator { latest = it }

        // Press A on both a single button and the 4-button pad
        aggregator.updateWidget("btn_a", WidgetInputContribution.fromSingleInput(GamepadInput.A, true))
        aggregator.updateWidget("pad_abxy", WidgetInputContribution.fromSingleInput(GamepadInput.A, true))
        assertTrue((latest.buttons and BleGamepadServer.BTN_A) != 0)

        // Release one -> A remains pressed
        aggregator.updateWidget("btn_a", WidgetInputContribution())
        assertTrue((latest.buttons and BleGamepadServer.BTN_A) != 0)

        // Release second -> A is released
        aggregator.updateWidget("pad_abxy", WidgetInputContribution())
        assertEquals(0, latest.buttons and BleGamepadServer.BTN_A)

        // Combine floating LT (0.42f) with analog double-tap RT (1.0f) and partial RT (0.3f)
        aggregator.updateWidget("shoulder_l", WidgetInputContribution(lt = 0.42f))
        aggregator.updateWidget("shoulder_r", WidgetInputContribution(rt = 0.30f))
        aggregator.updateWidget("rs", WidgetInputContribution(rx = 0.8f, rt = 1.0f))

        assertEquals(0.42f, latest.lt, 0.0001f)
        assertEquals(1.0f, latest.rt, 0.0001f)
        assertEquals(0.8f, latest.rx, 0.0001f)

        // Deleting an active widget clears its held contribution
        aggregator.removeWidget("rs")
        assertEquals(0.30f, latest.rt, 0.0001f)
        assertEquals(0.0f, latest.rx, 0.0001f)

        aggregator.clearAll()
        assertEquals(AggregatedGamepadState(), latest)
    }

    @Test
    fun templateWidgetsCoverAllFiveTypes() {
        WidgetType.entries.forEach { type ->
            val widget = DefaultLayouts.createTemplateWidget(type)
            assertEquals(type, widget.type)
            assertTrue(widget.widthRatio > 0f)
            assertTrue(widget.heightRatio > 0f)
            assertTrue(widget.effectiveLabel().isNotBlank())
        }
    }
}
