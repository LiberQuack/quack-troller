package com.example.btgamepad

import com.example.btgamepad.layout.*
import org.junit.Assert.*
import org.junit.Test

class EdgeActionsTest {
    private val limit = 100f
    // Up, right, down, left
    // Up, right, down, left; flick out unless a test says otherwise
    private val fourWay = EdgeActions(firesOn = EdgeFiresOn.FLICK, actions = listOf(GamepadInput.Y.action, GamepadInput.B.action, null, GamepadInput.X.action))
    private val reach = fourWay.copy(firesOn = EdgeFiresOn.REACH)

    /** Moves from the pivot to (x, y) in [steps] events [stepMs] apart, starting at [startMs]; the sections fired */
    private fun slide(detector: EdgeDetector, x: Float, y: Float, steps: Int, stepMs: Long, startMs: Long = 0L, fromX: Float = 0f, fromY: Float = 0f): List<Int> {
        val fired = mutableListOf<Int>()
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            detector.move(startMs + i * stepMs, fromX + (x - fromX) * t, fromY + (y - fromY) * t)?.let { fired += it }
        }
        return fired
    }

    @Test
    fun aFastFlickPastTheEdgeFiresOnRelease() {
        val detector = EdgeDetector(limit, fourWay)
        detector.move(0, 0f, 0f)
        // 140 px in 70 ms: 20 radii per second
        assertTrue(slide(detector, 140f, 0f, 7, 10).isEmpty())
        assertEquals(1, detector.release(80, 140f, 0f))
        assertTrue(detector.out)
        assertTrue(detector.measured >= fourWay.speed)
    }

    @Test
    fun driftingOutSlowlyOrStoppingFirstDoesNot() {
        val slow = EdgeDetector(limit, fourWay)
        slow.move(0, 0f, 0f)
        // 140 px in 1.4 s
        slide(slow, 140f, 0f, 70, 20)
        assertNull(slow.release(1420, 140f, 0f))
        assertTrue(slow.measured < fourWay.speed)

        val stopped = EdgeDetector(limit, fourWay)
        stopped.move(0, 0f, 0f)
        slide(stopped, 140f, 0f, 7, 10)
        // The finger rests (no moves) for 300 ms, then lifts
        assertNull(stopped.release(370, 140f, 0f))
    }

    @Test
    fun liftingBeforeThePastTheEdgeMarginDoesNot() {
        val detector = EdgeDetector(limit, fourWay)
        detector.move(0, 0f, 0f)
        slide(detector, 110f, 0f, 5, 10)
        assertNull(detector.release(60, 110f, 0f))
        assertEquals(0f, detector.measured, 0f)
    }

    @Test
    fun theDistanceSetsHowFarPastTheEdgeAFlickMustGo() {
        val far = fourWay.copy(distance = 1f)
        val short = EdgeDetector(limit, far)
        short.move(0, 0f, 0f)
        // 180 px: past the edge, not yet twice as far
        slide(short, 180f, 0f, 6, 10)
        assertNull(short.release(70, 180f, 0f))

        val long = EdgeDetector(limit, far)
        long.move(0, 0f, 0f)
        slide(long, 210f, 0f, 7, 10)
        assertEquals(1, long.release(80, 210f, 0f))
    }

    @Test
    fun reachingTheFlickDistanceTicksLighterThanAPress() {
        val detector = EdgeDetector(limit, fourWay)
        detector.move(0, 0f, 0f)
        slide(detector, 120f, 0f, 40, 25)
        assertFalse(detector.reached)
        // Slowly past the line (130 px): reached, though not a flick
        slide(detector, 140f, 0f, 10, 25, startMs = 1000, fromX = 120f)
        assertTrue(detector.reached)

        val ticks = mutableListOf<Float>()
        val aggregator = GamepadInputAggregator(onPress = { ticks += it }) { }
        val touching = WidgetInputContribution(touched = true)
        aggregator.updateWidget("stick", touching)
        aggregator.updateWidget("stick", touching.copy(rx = 1f, reached = true))
        aggregator.updateWidget("stick", touching.copy(rx = 0.9f, reached = true))
        aggregator.updateWidget("stick", touching.copy(rx = 1f))
        aggregator.updateWidget("stick", touching.copy(rx = 1f, reached = true))
        assertEquals(listOf(1f, GamepadInputAggregator.LIGHT_TICK, GamepadInputAggregator.LIGHT_TICK), ticks)
        // A press at the same moment ticks once, at full strength
        aggregator.updateWidget("pad", WidgetInputContribution(touched = true, buttonsMask = GamepadInput.B.buttonMask, reached = true))
        assertEquals(1f, ticks.last(), 0f)
        assertEquals(4, ticks.size)
    }

    @Test
    fun reachOnReleaseFiresAtAnySpeedEvenAfterStopping() {
        val drift = EdgeDetector(limit, reach)
        drift.move(0, 0f, 0f)
        // Slowly out past the line (130 px), rests 300 ms, then lifts
        slide(drift, 140f, 0f, 70, 20)
        assertEquals(1, drift.release(1700, 140f, 0f))
        assertTrue(drift.out)
        assertTrue(drift.measured > 0f)

        val short = EdgeDetector(limit, reach)
        short.move(0, 0f, 0f)
        slide(short, 120f, 0f, 60, 20)
        assertNull(short.release(1300, 120f, 0f))
        assertEquals(0f, short.measured, 0f)
    }

    @Test
    fun reachEveryTimeOutFiresOnSlowCrossingsAndReArms() {
        val detector = EdgeDetector(limit, reach.copy(trigger = EdgeTrigger.CROSS))
        detector.move(0, 0f, 0f)
        assertEquals(listOf(1), slide(detector, 140f, 0f, 70, 20))
        // Back inside, then slowly out to the left
        assertTrue(slide(detector, 0f, 0f, 70, 20, startMs = 1400, fromX = 140f).isEmpty())
        assertEquals(listOf(3), slide(detector, -140f, 0f, 70, 20, startMs = 2800))
        assertNull(detector.release(4300, -140f, 0f))
    }

    @Test
    fun newEdgeActionsFireOnReachAndOldFlickOutLayoutsStayFlicks() {
        assertEquals(EdgeFiresOn.REACH, EdgeActions().firesOn)
        assertEquals(EdgeTrigger.RELEASE, EdgeActions().trigger)
        val pad = DefaultLayouts.createTemplateWidget(WidgetType.BUTTON_PAD).copy(edge = fourWay.copy(speed = 9f))
        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(pad))))
        // Before edge actions: saved as "flickOut", with no firesOn
        val old = doc.toJsonString().replace("\"edgeActions\"", "\"flickOut\"").replace("\"firesOn\":\"flick\",", "")
        val parsed = LayoutsDocument.fromJsonString(old)!!.layouts.single().widgets.single().edge!!
        assertEquals(EdgeFiresOn.FLICK, parsed.firesOn)
        assertEquals(9f, parsed.speed, 0f)
        assertEquals(fourWay.actions, parsed.actions)
    }

    @Test
    fun anEmptySectionNeverFires() {
        val detector = EdgeDetector(limit, fourWay)
        detector.move(0, 0f, 0f)
        slide(detector, 0f, 140f, 7, 10)
        assertNull(detector.release(80, 0f, 140f))
    }

    @Test
    fun everyFlickOutFiresEachTimeItGoesBackAndForth() {
        val detector = EdgeDetector(limit, fourWay.copy(trigger = EdgeTrigger.CROSS))
        detector.move(0, 0f, 0f)
        assertEquals(listOf(1), slide(detector, 140f, 0f, 7, 10))
        // Staying out fires nothing more
        assertTrue(slide(detector, 160f, 0f, 2, 10, startMs = 70, fromX = 140f).isEmpty())
        // Back in, then out again to the left
        assertTrue(slide(detector, 0f, 0f, 8, 10, startMs = 90, fromX = 160f).isEmpty())
        assertFalse(detector.out)
        assertEquals(listOf(3), slide(detector, -140f, 0f, 7, 10, startMs = 170))
        // Lifting doesn't fire again
        assertNull(detector.release(250, -140f, 0f))
    }

    @Test
    fun slowOrSidewaysMovesNeverFire() {
        val detector = EdgeDetector(limit, fourWay.copy(trigger = EdgeTrigger.CROSS))
        detector.move(0, 0f, 0f)
        assertTrue(slide(detector, 140f, 0f, 70, 20).isEmpty())
        // Sliding fast along the edge, outside it: not leaving, so no flick
        assertTrue(slide(detector, 0f, 140f, 7, 10, startMs = 1400, fromX = 140f).isEmpty())
    }

    @Test
    fun sectionsFollowTheRotation() {
        assertEquals(0, PadSlices.sliceAt(0f, -1f, 4, 0f))
        assertEquals(1, PadSlices.sliceAt(1f, 0f, 4, 0f))
        assertEquals(3, PadSlices.sliceAt(-1f, -0.1f, 4, 0f))
        // Turned 45°: straight up sits on the border, slightly right of it is the first section
        assertEquals(0, PadSlices.sliceAt(1f, -0.9f, 4, 45f))
        assertEquals(0, PadSlices.sliceAt(-1f, 0f, 1, 0f))
    }

    @Test
    fun itPlaysOnlyOnGlideGesturesAndASliderPointsAlongItsEnds() {
        val ends = EdgeActions(actions = listOf(GamepadInput.LB.action, Action.PlayMacro("m1")))
        val slider = DefaultLayouts.createTemplateWidget(WidgetType.TWO_WAY_SLIDER).copy(edge = ends)
        // Side by side: low end left, high end right
        assertEquals(0, slider.activeEdge!!.sectionToward(-1f, 0f))
        assertEquals(1, slider.activeEdge!!.sectionToward(1f, 0f))
        // Stacked: low end on top
        assertEquals(0, slider.copy(vertical = true).activeEdge!!.sectionToward(0f, -1f))
        assertNull(slider.copy(mode = TouchInputMode.TAP).activeEdge)
        // A fixed stick still has it; nothing assigned means off
        val stick = DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK).copy(mode = TouchInputMode.TAP, edge = fourWay)
        assertNotNull(stick.activeEdge)
        assertNull(stick.copy(edge = EdgeActions()).activeEdge)
    }

    @Test
    fun edgeSurvivesSavingAndIsClamped() {
        val pad = DefaultLayouts.createTemplateWidget(WidgetType.BUTTON_PAD).copy(
            edge = fourWay.copy(trigger = EdgeTrigger.CROSS, speed = 8f, rotation = 45f, widgetInput = EdgeWidgetInput.HOLD, holdSeconds = 1.5f)
        )
        fun saved(widget: WidgetConfig): WidgetConfig {
            val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(widget))))
            return LayoutsDocument.fromJsonString(doc.toJsonString())!!.layouts.single().widgets.single()
        }
        assertEquals(pad.edge, saved(pad).edge)
        assertNull(saved(pad.copy(edge = null)).edge)
        assertTrue(saved(pad.copy(round = true)).round)
        // A slider keeps exactly its two ends; speed stays in range
        val slider = DefaultLayouts.createTemplateWidget(WidgetType.TWO_WAY_SLIDER).copy(edge = fourWay.copy(speed = 999f)).clamped()
        assertEquals(2, slider.edge!!.actions.size)
        assertEquals(EdgeActions.SPEED_RANGE.endInclusive, slider.edge!!.speed, 0f)
    }

    @Test
    fun suppressionDefaultsToOffAndIsConfigurable() {
        val defaultEdge = EdgeActions()
        assertEquals(EdgeWidgetInput.KEEP, defaultEdge.widgetInput)
        assertFalse(defaultEdge.shouldSuppress(toggle = false))
        assertFalse(defaultEdge.shouldSuppress(toggle = true))

        val suppressed = defaultEdge.copy(widgetInput = EdgeWidgetInput.LET_GO)
        assertTrue(suppressed.shouldSuppress(toggle = false))
        // Toggle always keeps the widget's value
        assertFalse(suppressed.shouldSuppress(toggle = true))

        val doc = LayoutsDocument(
            activeLayoutId = "l",
            layouts = listOf(
                GamepadLayout(
                    "l",
                    "L",
                    listOf(DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK).copy(edge = fourWay))
                )
            )
        )
        val parsed = LayoutsDocument.fromJsonString(doc.toJsonString())!!.layouts.single().widgets.single()
        assertEquals(EdgeWidgetInput.KEEP, parsed.edge!!.widgetInput)
        // Layouts saved with the old "suppress widget input" switch still let go
        val legacy = doc.toJsonString().replace("\"widgetInput\":\"keep\"", "\"suppressInput\":true")
        assertEquals(EdgeWidgetInput.LET_GO, LayoutsDocument.fromJsonString(legacy)!!.layouts.single().widgets.single().edge!!.widgetInput)
    }

    @Test
    fun aFlickOutSetToHoldKeepsTheInputOnlyWhenLiftingAfterAFlick() {
        val stick = DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK)
            .copy(edge = fourWay.copy(widgetInput = EdgeWidgetInput.HOLD, holdSeconds = 1f))
        assertTrue(stick.holdsOnLift(fired = true))
        assertFalse(stick.holdsOnLift(fired = false))
        assertEquals(1f, stick.holdSeconds(), 0f)
        // Keep and let go never hold; 0 s doesn't either
        assertFalse(stick.copy(edge = fourWay).holdsOnLift(fired = true))
        assertFalse(stick.copy(edge = fourWay.copy(widgetInput = EdgeWidgetInput.HOLD, holdSeconds = 0f)).holdsOnLift(fired = true))
        // Toggle holds on every lift, for its own auto-release
        val toggled = stick.copy(toggle = true, toggleTimeout = 3f)
        assertTrue(toggled.holdsOnLift(fired = false))
        assertEquals(3f, toggled.holdSeconds(), 0f)
    }
}
