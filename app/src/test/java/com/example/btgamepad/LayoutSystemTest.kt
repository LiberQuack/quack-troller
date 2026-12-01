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
        assertFalse(byId["w_dpad"]!!.eightWay)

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
    fun eightWayDpadSettingIsIsolatedFromTapAndGlideAndPersists() {
        val tap8 = DefaultLayouts.createTemplateWidget(WidgetType.DPAD).copy(
            id = "d_tap8",
            mode = TouchInputMode.TAP,
            eightWay = true
        )
        val glide8 = DefaultLayouts.createTemplateWidget(WidgetType.DPAD).copy(
            id = "d_glide8",
            mode = TouchInputMode.GLIDE,
            eightWay = true
        )
        val tap4 = DefaultLayouts.createTemplateWidget(WidgetType.DPAD).copy(
            id = "d_tap4",
            mode = TouchInputMode.TAP,
            eightWay = false
        )
        val layout = GamepadLayout(id = "l8", name = "8Way Layout", widgets = listOf(tap8, glide8, tap4))
        val doc = LayoutsDocument(activeLayoutId = "l8", layouts = listOf(layout))

        val parsed = LayoutsDocument.fromJsonString(doc.toJsonString())!!.activeLayout().widgets.associateBy { it.id }
        assertEquals(TouchInputMode.TAP, parsed["d_tap8"]?.mode)
        assertTrue(parsed["d_tap8"]!!.eightWay)
        assertEquals(TouchInputMode.GLIDE, parsed["d_glide8"]?.mode)
        assertTrue(parsed["d_glide8"]!!.eightWay)
        assertEquals(TouchInputMode.TAP, parsed["d_tap4"]?.mode)
        assertFalse(parsed["d_tap4"]!!.eightWay)
    }

    private fun layout(id: String, name: String) = DefaultLayouts.createDefaultLayout().copy(id = id, name = name)

    private fun doc(vararg layouts: GamepadLayout) = LayoutsDocument(activeLayoutId = layouts.first().id, layouts = layouts.toList())

    @Test
    fun deviceLayoutsFollowThePcUnlessCustomized() {
        val a = layout("a", "A")
        val b = layout("b", "B")
        val bases = mapOf("a" to LayoutMerge.json(a), "b" to LayoutMerge.json(b))
        val local = doc(a, b.copy(name = "B mine"))
        val server = doc(a.copy(name = "A new"), b.copy(name = "B new"), layout("c", "C"))

        val (merged, nextBases) = LayoutMerge.merge(local, bases, server)
        val byId = merged.layouts.associateBy { it.id }
        assertEquals("A new", byId["a"]!!.name)
        assertEquals("B mine", byId["b"]!!.name)
        assertEquals("C", byId["c"]!!.name)
        assertEquals(LayoutMerge.json(server.layouts[0]), nextBases["a"])
        assertEquals(bases["b"], nextBases["b"])

        assertEquals(LayoutSyncStatus.SYNCED, LayoutMerge.status(byId["a"], nextBases["a"], server.layouts[0]))
        assertEquals(LayoutSyncStatus.UPDATE_AVAILABLE, LayoutMerge.status(byId["b"], nextBases["b"], server.layouts[1]))
        assertEquals(LayoutSyncStatus.CHANGED_HERE, LayoutMerge.status(byId["b"], nextBases["b"], b))
        assertEquals(LayoutSyncStatus.ONLY_HERE, LayoutMerge.status(layout("d", "D"), null, null))
    }

    @Test
    fun deletionsStickOnTheDeviceAndFollowThePc() {
        val a = layout("a", "A")
        val b = layout("b", "B")
        // "b" was deleted on this device: its base remains, so the PC's copy isn't added back
        val bases = mapOf("a" to LayoutMerge.json(a), "b" to LayoutMerge.json(b))
        val (merged, _) = LayoutMerge.merge(doc(a), bases, doc(a, b))
        assertEquals(listOf("a"), merged.layouts.map { it.id })

        // Removed on the PC: an untouched copy goes, a customized one stays
        val local = doc(a, b.copy(name = "B mine"))
        val (afterRemoval, nextBases) = LayoutMerge.merge(local, bases, doc(layout("z", "Z")))
        assertEquals(listOf("b", "z"), afterRemoval.layouts.map { it.id })
        assertFalse(nextBases.containsKey("a"))
    }

    @Test
    fun savedLayoutsDontLookChangedAfterReloading() {
        val original = doc(layout("a", "A"))
        val reloaded = LayoutsDocument.fromJsonString(original.toJsonString())!!
        assertEquals(LayoutMerge.json(original.layouts[0]), LayoutMerge.json(reloaded.layouts[0]))
    }

    @Test
    fun glideDeadzonePersistsDefaultsAndClamps() {
        val dpad = DefaultLayouts.defaultWidgets().first { it.type == WidgetType.DPAD }
        assertEquals(WidgetConfig.DEFAULT_DEADZONE, dpad.deadzone, 0.0001f)

        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(dpad.copy(deadzone = 0.3f)))))
        val parsed = LayoutsDocument.fromJsonString(doc.toJsonString())!!.activeLayout().widgets.first()
        assertEquals(0.3f, parsed.deadzone, 0.0001f)

        assertEquals(WidgetConfig.MAX_DEADZONE, dpad.copy(deadzone = 3f).clamped().deadzone, 0.0001f)
        assertEquals(0f, dpad.copy(deadzone = -1f).clamped().deadzone, 0.0001f)
    }

    @Test
    fun eightWayDpadVibratesWhenMovingFromDiagonalToStraight() {
        var presses = 0
        var latest = AggregatedGamepadState()
        val aggregator = GamepadInputAggregator(onPress = { presses++ }) { latest = it }

        // Idle -> Straight UP (+1)
        aggregator.updateWidget("w_dpad", WidgetInputContribution.fromInputs(listOf(GamepadInput.DPAD_UP)))
        assertEquals(1, presses)

        // Straight UP -> Diagonal UP+RIGHT (+1)
        aggregator.updateWidget("w_dpad", WidgetInputContribution.fromInputs(listOf(GamepadInput.DPAD_UP, GamepadInput.DPAD_RIGHT)))
        assertEquals(2, presses)

        // Diagonal UP+RIGHT -> Straight UP (+1)
        aggregator.updateWidget("w_dpad", WidgetInputContribution.fromInputs(listOf(GamepadInput.DPAD_UP)))
        assertEquals(3, presses)
        assertEquals(XboxButtons.DPAD_UP, latest.buttons)

        // Diagonal UP+RIGHT -> Straight RIGHT (+1)
        aggregator.updateWidget("w_dpad", WidgetInputContribution.fromInputs(listOf(GamepadInput.DPAD_UP, GamepadInput.DPAD_RIGHT)))
        assertEquals(4, presses)
        aggregator.updateWidget("w_dpad", WidgetInputContribution.fromInputs(listOf(GamepadInput.DPAD_RIGHT)))
        assertEquals(5, presses)
        assertEquals(XboxButtons.DPAD_RIGHT, latest.buttons)

        // Release to neutral -> no extra vibration
        aggregator.updateWidget("w_dpad", WidgetInputContribution())
        assertEquals(5, presses)
        assertEquals(0, latest.buttons)
    }

    @Test
    fun analogSticksTriggerSingleVibrationPerEngagement() {
        var presses = 0
        var stateChanges = 0
        val aggregator = GamepadInputAggregator(onPress = { presses++ }) { stateChanges++ }

        // Touch in deadzone engages stick highlight and vibrates once without extra drag buzz
        aggregator.updateWidget("w_ls", WidgetInputContribution(lx = 0f, ly = 0f, touched = true))
        assertEquals(1, presses)
        assertEquals(0, stateChanges)

        // Moving outside deadzone and continuing to move updates HID state without re-buzzing
        aggregator.updateWidget("w_ls", WidgetInputContribution(lx = 0.4f, ly = 0.2f, touched = true))
        assertEquals(1, presses)
        assertEquals(1, stateChanges)
        aggregator.updateWidget("w_ls", WidgetInputContribution(lx = 0.8f, ly = -0.3f, touched = true))
        assertEquals(1, presses)
        assertEquals(2, stateChanges)

        // Release does not buzz; re-engaging off-center buzzes once
        aggregator.updateWidget("w_ls", WidgetInputContribution())
        assertEquals(1, presses)
        aggregator.updateWidget("w_ls", WidgetInputContribution(lx = -0.5f, ly = 0.5f, touched = true))
        assertEquals(2, presses)

        // Simultaneous double-tap L3 + touch emits one haptic tick
        aggregator.updateWidget("w_ls", WidgetInputContribution())
        aggregator.updateWidget("w_ls", WidgetInputContribution(buttonsMask = XboxButtons.LSB, touched = true))
        assertEquals(3, presses)

        // Gyro moving the stick is not a touch: steering through center must not buzz
        aggregator.updateWidget("gyro", WidgetInputContribution(rx = 0.35f))
        aggregator.updateWidget("gyro", WidgetInputContribution())
        aggregator.updateWidget("gyro", WidgetInputContribution(rx = -0.4f))
        assertEquals(3, presses)
    }

    @Test
    fun aggregatorCombinesOverlappingButtonsAndFloatingTriggersSafely() {
        var latest = AggregatedGamepadState()
        val aggregator = GamepadInputAggregator { latest = it }

        // Press A on both a single button and the 4-button pad
        aggregator.updateWidget("btn_a", WidgetInputContribution.fromSingleInput(GamepadInput.A, true))
        aggregator.updateWidget("pad_abxy", WidgetInputContribution.fromSingleInput(GamepadInput.A, true))
        assertTrue((latest.buttons and XboxButtons.A) != 0)
        assertTrue(aggregator.state.value.isPressed(GamepadInput.A))
        assertFalse(aggregator.state.value.isPressed(GamepadInput.B))

        // Release one -> A remains pressed
        aggregator.updateWidget("btn_a", WidgetInputContribution())
        assertTrue((latest.buttons and XboxButtons.A) != 0)
        assertTrue(aggregator.state.value.isPressed(GamepadInput.A))

        // Release second -> A is released
        aggregator.updateWidget("pad_abxy", WidgetInputContribution())
        assertEquals(0, latest.buttons and XboxButtons.A)
        assertFalse(aggregator.state.value.isPressed(GamepadInput.A))

        // Combine floating LT (0.42f) with analog double-tap RT (1.0f) and partial RT (0.3f)
        aggregator.updateWidget("shoulder_l", WidgetInputContribution(lt = 0.42f))
        aggregator.updateWidget("shoulder_r", WidgetInputContribution(rt = 0.30f))
        aggregator.updateWidget("rs", WidgetInputContribution(rx = 0.8f, rt = 1.0f))

        assertEquals(0.42f, latest.lt, 0.0001f)
        assertEquals(1.0f, latest.rt, 0.0001f)
        assertEquals(0.8f, latest.rx, 0.0001f)
        assertTrue(aggregator.state.value.isPressed(GamepadInput.LT))
        assertTrue(aggregator.state.value.isPressed(GamepadInput.RT))

        // Deleting an active widget clears its held contribution
        aggregator.removeWidget("rs")
        assertEquals(0.30f, latest.rt, 0.0001f)
        assertEquals(0.0f, latest.rx, 0.0001f)

        aggregator.clearAll()
        assertEquals(AggregatedGamepadState(), latest)
        assertEquals(AggregatedGamepadState(), aggregator.state.value)
    }

    @Test
    fun hapticScaleDefaultsToFourXAndPersists() {
        var savedJson: String? = null
        val repo = LayoutRepository(object : LayoutStore {
            override fun load(): String? = savedJson
            override fun save(json: String) { savedJson = json }
        })

        assertEquals(4f, repo.document.value.hapticScale, 0.0001f)

        repo.setHapticScale(2.5f)
        assertEquals(2.5f, repo.document.value.hapticScale, 0.0001f)
        val reloaded = LayoutsDocument.fromJsonString(savedJson!!)!!
        assertEquals(2.5f, reloaded.hapticScale, 0.0001f)

        repo.setHapticScale(99f)
        assertEquals(LayoutsDocument.MAX_HAPTIC_SCALE, repo.document.value.hapticScale, 0.0001f)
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
