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
        assertEquals(GamepadInput.VIEW.action, byId["w_view"]?.input)

        assertEquals(WidgetType.TWO_WAY_SLIDER, byId["w_l_shoulder"]?.type)
        assertEquals(listOf(GamepadInput.LT, GamepadInput.LB).map { it.action }, byId["w_l_shoulder"]?.buttons)
        assertEquals(listOf(GamepadInput.RB, GamepadInput.RT).map { it.action }, byId["w_r_shoulder"]?.buttons)
        assertEquals(TouchInputMode.GLIDE, byId["w_l_shoulder"]?.mode)

        assertEquals(WidgetType.DPAD, byId["w_dpad"]?.type)
        assertEquals(GamepadInput.DPAD_UP.action, byId["w_dpad"]?.buttons?.first())
        assertFalse(byId["w_dpad"]!!.eightWay)

        assertEquals(WidgetType.ANALOG_STICK, byId["w_ls"]?.type)
        assertEquals(GamepadInput.L3.action, byId["w_ls"]?.doubleTapAction)
        assertEquals(GamepadInput.R3.action, byId["w_rs"]?.doubleTapAction)

        assertEquals(WidgetType.BUTTON_PAD, byId["w_abxy"]?.type)
        assertEquals(listOf(GamepadInput.Y, GamepadInput.B, GamepadInput.A, GamepadInput.X).map { it.action }, byId["w_abxy"]?.buttons)
        assertEquals(0f, byId["w_abxy"]!!.rotation, 0.0001f)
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

    // Straight-line directions in screen coordinates
    private val up = 0f to -10f
    private val right = 10f to 0f
    private val down = 0f to 10f
    private val left = -10f to 0f

    private fun towards(degrees: Float): Pair<Float, Float> {
        val rad = Math.toRadians(degrees.toDouble())
        return (10 * Math.sin(rad)).toFloat() to (-10 * Math.cos(rad)).toFloat()
    }

    private fun slice(direction: Pair<Float, Float>, count: Int, rotation: Float): Int? =
        PadSlices.nearest(direction.first, direction.second, List(count) { GamepadInput.A }, rotation, 0f)

    @Test
    fun buttonPadSlicesFollowCountAndRotation() {
        // 4 buttons start at the top, clockwise: Y B A X
        assertEquals(0, slice(up, 4, 0f))
        assertEquals(1, slice(right, 4, 0f))
        assertEquals(3, slice(left, 4, 0f))
        // 2 buttons: top/bottom, or left/right after one 90° step
        assertEquals(90f, WidgetConfig.rotationStep(2), 0.0001f)
        assertEquals(1, slice(down, 2, 0f))
        assertEquals(0, slice(right, 2, 90f))
        assertEquals(1, slice(left, 2, 90f))
        // 5 buttons turn in 36° steps; one step puts a gap straight up, between the first and last buttons
        assertEquals(36f, WidgetConfig.rotationStep(5), 0.0001f)
        assertEquals(0, slice(towards(30f), 5, 36f))
        assertEquals(4, slice(towards(330f), 5, 36f))
        assertEquals(1, slice(towards(108f), 5, 36f))
        // 8 buttons: one every 45°
        assertEquals(2, slice(right, 8, 0f))
        assertEquals(22.5f, WidgetConfig.rotationStep(8), 0.0001f)
        // Inside the deadzone nothing is pressed
        assertNull(PadSlices.nearest(1f, 1f, List(4) { GamepadInput.A }, 0f, 5f))
    }

    @Test
    fun dpadDirectionsNeverPressOppositesTogether() {
        val dpad = List<GamepadInput?>(4) { GamepadInput.DPAD_UP }
        assertEquals(listOf(0, 1), PadSlices.eightWay(10f, -10f, dpad, 0f))
        assertEquals(listOf(3, 0), PadSlices.eightWay(-10f, -10f, dpad, 0f))
        val pressed = mutableListOf(0)
        PadSlices.addDpadDirection(pressed, 2)
        assertEquals(listOf(2), pressed)
        PadSlices.addDpadDirection(pressed, 1)
        PadSlices.addDpadDirection(pressed, 3)
        assertEquals(listOf(2, 3), pressed)
    }

    @Test
    fun widgetsAndLayoutsThisVersionCantReadAreDropped() {
        val unknown = """{"activeLayoutId":"l","layouts":[{"version":${GamepadLayout.VERSION},"id":"l","name":"L","widgets":[{"type":"four_button"},{"type":"single_button","id":"b"}]}]}"""
        assertEquals(listOf("b"), LayoutsDocument.fromJsonString(unknown)!!.layouts.single().widgets.map { it.id })
        val tooMany = WidgetConfig("p", WidgetType.BUTTON_PAD, 0.5f, 0.5f, 0.5f, 0.5f, buttons = List(9) { GamepadInput.A.action })
        assertFalse(tooMany.isValid())
        assertFalse(WidgetConfig("s", WidgetType.TWO_WAY_SLIDER, 0.5f, 0.5f, 0.5f, 0.2f, buttons = listOf(GamepadInput.LT).map { it.action }).isValid())

        // A layout from an older version is ignored; the document falls back to the default layout
        val old = """{"activeLayoutId":"old","layouts":[{"id":"old","name":"Old","widgets":[]}]}"""
        assertEquals(listOf(LayoutsDocument.DEFAULT_LAYOUT_ID), LayoutsDocument.fromJsonString(old)!!.layouts.map { it.id })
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

    private fun onlyWidget(json: String): WidgetConfig = LayoutsDocument.fromJsonString(json)!!.layouts.single().widgets.single()

    @Test
    fun verticalSliderPersistsAndClampsItsLongSide() {
        val shoulder = WidgetConfig("t", WidgetType.TWO_WAY_SLIDER, 0.5f, 0.5f, 0.3f, 1.0f, buttons = listOf(GamepadInput.LT, GamepadInput.RT).map { it.action }, vertical = true).clamped()
        assertEquals(1.0f, shoulder.heightRatio, 0.0001f)
        assertEquals(0.3f, shoulder.widthRatio, 0.0001f)
        assertEquals(0.45f, shoulder.copy(vertical = false).clamped().heightRatio, 0.0001f)

        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(shoulder))))
        val parsed = onlyWidget(doc.toJsonString())
        assertTrue(parsed.vertical)
        assertEquals(listOf(GamepadInput.LT, GamepadInput.RT).map { it.action }, parsed.buttons)
    }

    @Test
    fun glideGesturesFollowTheMode() {
        val pad = DefaultLayouts.createTemplateWidget(WidgetType.DPAD).copy(doubleTapAction = GamepadInput.A.action)
        assertEquals(GamepadInput.A.action, pad.activeDoubleTap)
        assertNull(pad.copy(mode = TouchInputMode.TAP).activeDoubleTap)

        val shoulder = DefaultLayouts.createTemplateWidget(WidgetType.TWO_WAY_SLIDER)
        assertTrue(shoulder.usesGlideGestures())
        assertFalse(shoulder.copy(mode = TouchInputMode.TAP).usesGlideGestures())

        // Sticks have the deadzone and the 2-clicks action in both modes
        val stick = DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK)
        assertEquals(TouchInputMode.TAP, stick.mode)
        assertEquals(GamepadInput.R3.action, stick.activeDoubleTap)
        assertFalse(DefaultLayouts.createTemplateWidget(WidgetType.SINGLE_BUTTON).usesGlideGestures())
    }

    @Test
    fun doubleTapActionAddsToWhatTheWidgetSends() {
        val bumper = WidgetInputContribution.fromSingleInput(GamepadInput.LB, true)
        val both = bumper.plus(GamepadInput.A, true)
        assertEquals(GamepadInput.LB.buttonMask or GamepadInput.A.buttonMask, both.buttonsMask)
        assertEquals(bumper, bumper.plus(GamepadInput.A, false))

        val trigger = WidgetInputContribution(lt = 0.4f).plus(GamepadInput.LT, true)
        assertEquals(1f, trigger.lt, 0.0001f)
    }

    @Test
    fun sliderEndsPressByHowFarTheyArePulled() {
        // Two triggers on one slider are both analog
        val triggers = WidgetInputContribution().plus(GamepadInput.LT, 0.4f).plus(GamepadInput.RT, 0.7f)
        assertEquals(0.4f, triggers.lt, 0.0001f)
        assertEquals(0.7f, triggers.rt, 0.0001f)
        // Any other input is simply pressed
        assertEquals(GamepadInput.LB.buttonMask, WidgetInputContribution().plus(GamepadInput.LB, 0.3f).buttonsMask)
        assertEquals(WidgetInputContribution(), WidgetInputContribution().plus(GamepadInput.LB, 0f))
    }

    @Test
    fun buttonPadPersistsItsButtonsAndRotation() {
        val pad = WidgetConfig("p", WidgetType.BUTTON_PAD, 0.5f, 0.5f, 0.5f, 0.5f, buttons = listOf(GamepadInput.A, GamepadInput.B, GamepadInput.X, GamepadInput.Y, GamepadInput.LB).map { it.action }, rotation = 396f).clamped()
        assertEquals(36f, pad.rotation, 0.0001f)
        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(pad))))
        assertEquals(pad, onlyWidget(doc.toJsonString()))
    }

    @Test
    fun toggleTapsLatchAndRelease() {
        // A tap latches, the next tap on it releases; others stay latched
        assertEquals(listOf(0), PadSlices.toggled(emptyList(), listOf(0), false))
        assertEquals(listOf(2), PadSlices.toggled(listOf(0, 2), listOf(0), false))
        assertEquals(emptyList<Int>(), PadSlices.toggled(listOf(1), listOf(1), false))
        // A D-pad never latches opposites: latching down releases up
        assertEquals(listOf(2), PadSlices.toggled(listOf(0), listOf(2), true))
        // An 8-way diagonal tap latches both directions, and a second one releases both
        assertEquals(listOf(0, 1), PadSlices.toggled(emptyList(), listOf(0, 1), true))
        assertEquals(emptyList<Int>(), PadSlices.toggled(listOf(0, 1), listOf(0, 1), true))
    }

    @Test
    fun toggleLatchesInTapModeAndHoldsWhenSliding() {
        val pad = DefaultLayouts.createTemplateWidget(WidgetType.BUTTON_PAD).copy(toggle = true)
        assertFalse(pad.holdsLastValue())
        assertTrue(pad.copy(mode = TouchInputMode.GLIDE).holdsLastValue())
        assertTrue(DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK).holdsLastValue())
        assertFalse(DefaultLayouts.createTemplateWidget(WidgetType.SINGLE_BUTTON).holdsLastValue())

        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(pad))))
        assertTrue(onlyWidget(doc.toJsonString()).toggle)
    }

    @Test
    fun curvesApplyToSticksAndSlidingTriggers() {
        assertTrue(DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK).hasAnalogOutput())
        val slider = DefaultLayouts.createTemplateWidget(WidgetType.TWO_WAY_SLIDER)
        assertTrue(slider.hasAnalogOutput())
        assertFalse(slider.copy(mode = TouchInputMode.TAP).hasAnalogOutput())
        assertFalse(slider.copy(buttons = listOf(GamepadInput.LB, GamepadInput.RB).map { it.action }).hasAnalogOutput())
        assertFalse(DefaultLayouts.createTemplateWidget(WidgetType.BUTTON_PAD).hasAnalogOutput())
    }

    @Test
    fun stickCurvesShapeTheOutput() {
        val stick = DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK)
        assertEquals(AnalogCurve.LINEAR, stick.curve)
        assertEquals(0.5f, stick.analogOutput(0.5f), 0.0001f)

        // Curve: full output at 25% by default, squared on the way there, then held at 100%
        val curve = stick.copy(curve = AnalogCurve.CURVE)
        assertEquals(0.25f, curve.analogOutput(0.125f), 0.0001f)
        assertEquals(1f, curve.analogOutput(0.25f), 0.0001f)
        assertEquals(1f, curve.analogOutput(0.8f), 0.0001f)
        // Exponent 1 is a straight shortened line; full at the edge with exponent 2 is plain squared
        assertEquals(0.5f, curve.copy(curveExponent = 1f).analogOutput(0.125f), 0.0001f)
        assertEquals(0.25f, curve.copy(curveReach = 1f).analogOutput(0.5f), 0.0001f)
        // Below 1 it rises quickly
        assertEquals(0.5f, curve.copy(curveReach = 1f, curveExponent = 0.5f).analogOutput(0.25f), 0.0001f)
        assertEquals(WidgetConfig.CURVE_EXPONENT_RANGE.endInclusive, curve.copy(curveExponent = 9f).clamped().curveExponent, 0.0001f)

        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(curve.copy(curveExponent = 3f, curveReach = 0.4f)))))
        val parsed = onlyWidget(doc.toJsonString())
        assertEquals(AnalogCurve.CURVE, parsed.curve)
        assertEquals(3f, parsed.curveExponent, 0.0001f)
        assertEquals(0.4f, parsed.curveReach, 0.0001f)
    }
}
