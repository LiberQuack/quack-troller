package com.example.btgamepad

import com.example.btgamepad.layout.*
import org.junit.Assert.*
import org.junit.Test

class FlickOutTest {
    private val limit = 100f
    // Up, right, down, left
    private val fourWay = FlickOut(actions = listOf(GamepadInput.Y.action, GamepadInput.B.action, null, GamepadInput.X.action))

    /** Moves from the pivot to (x, y) in [steps] events [stepMs] apart, starting at [startMs]; the sections fired */
    private fun slide(detector: FlickOutDetector, x: Float, y: Float, steps: Int, stepMs: Long, startMs: Long = 0L, fromX: Float = 0f, fromY: Float = 0f): List<Int> {
        val fired = mutableListOf<Int>()
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            detector.move(startMs + i * stepMs, fromX + (x - fromX) * t, fromY + (y - fromY) * t)?.let { fired += it }
        }
        return fired
    }

    @Test
    fun aFastFlickPastTheEdgeFiresOnRelease() {
        val detector = FlickOutDetector(limit, fourWay)
        detector.move(0, 0f, 0f)
        // 140 px in 70 ms: 20 radii per second
        assertTrue(slide(detector, 140f, 0f, 7, 10).isEmpty())
        assertEquals(1, detector.release(80, 140f, 0f))
        assertTrue(detector.out)
        assertTrue(detector.measured >= fourWay.speed)
    }

    @Test
    fun driftingOutSlowlyOrStoppingFirstDoesNot() {
        val slow = FlickOutDetector(limit, fourWay)
        slow.move(0, 0f, 0f)
        // 140 px in 1.4 s
        slide(slow, 140f, 0f, 70, 20)
        assertNull(slow.release(1420, 140f, 0f))
        assertTrue(slow.measured < fourWay.speed)

        val stopped = FlickOutDetector(limit, fourWay)
        stopped.move(0, 0f, 0f)
        slide(stopped, 140f, 0f, 7, 10)
        // The finger rests (no moves) for 300 ms, then lifts
        assertNull(stopped.release(370, 140f, 0f))
    }

    @Test
    fun liftingBeforeThePastTheEdgeMarginDoesNot() {
        val detector = FlickOutDetector(limit, fourWay)
        detector.move(0, 0f, 0f)
        slide(detector, 110f, 0f, 5, 10)
        assertNull(detector.release(60, 110f, 0f))
        assertEquals(0f, detector.measured, 0f)
    }

    @Test
    fun theDistanceSetsHowFarPastTheEdgeAFlickMustGo() {
        val far = fourWay.copy(distance = 1f)
        val short = FlickOutDetector(limit, far)
        short.move(0, 0f, 0f)
        // 180 px: past the edge, not yet twice as far
        slide(short, 180f, 0f, 6, 10)
        assertNull(short.release(70, 180f, 0f))

        val long = FlickOutDetector(limit, far)
        long.move(0, 0f, 0f)
        slide(long, 210f, 0f, 7, 10)
        assertEquals(1, long.release(80, 210f, 0f))
    }

    @Test
    fun reachingTheFlickDistanceTicksLighterThanAPress() {
        val detector = FlickOutDetector(limit, fourWay)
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
        assertEquals(listOf(1f, GamepadInputAggregator.REACH_TICK, GamepadInputAggregator.REACH_TICK), ticks)
        // A press at the same moment ticks once, at full strength
        aggregator.updateWidget("pad", WidgetInputContribution(touched = true, buttonsMask = GamepadInput.B.buttonMask, reached = true))
        assertEquals(1f, ticks.last(), 0f)
        assertEquals(4, ticks.size)
    }

    @Test
    fun anEmptySectionNeverFires() {
        val detector = FlickOutDetector(limit, fourWay)
        detector.move(0, 0f, 0f)
        slide(detector, 0f, 140f, 7, 10)
        assertNull(detector.release(80, 0f, 140f))
    }

    @Test
    fun everyFlickOutFiresEachTimeItGoesBackAndForth() {
        val detector = FlickOutDetector(limit, fourWay.copy(trigger = FlickOutTrigger.CROSS))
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
        val detector = FlickOutDetector(limit, fourWay.copy(trigger = FlickOutTrigger.CROSS))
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
        val ends = FlickOut(actions = listOf(GamepadInput.LB.action, Action.PlayMacro("m1")))
        val slider = DefaultLayouts.createTemplateWidget(WidgetType.TWO_WAY_SLIDER).copy(flickOut = ends)
        // Side by side: low end left, high end right
        assertEquals(0, slider.activeFlickOut!!.sectionToward(-1f, 0f))
        assertEquals(1, slider.activeFlickOut!!.sectionToward(1f, 0f))
        // Stacked: low end on top
        assertEquals(0, slider.copy(vertical = true).activeFlickOut!!.sectionToward(0f, -1f))
        assertNull(slider.copy(mode = TouchInputMode.TAP).activeFlickOut)
        // A fixed stick still has it; nothing assigned means off
        val stick = DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK).copy(mode = TouchInputMode.TAP, flickOut = fourWay)
        assertNotNull(stick.activeFlickOut)
        assertNull(stick.copy(flickOut = FlickOut()).activeFlickOut)
    }

    @Test
    fun flickOutSurvivesSavingAndIsClamped() {
        val pad = DefaultLayouts.createTemplateWidget(WidgetType.BUTTON_PAD).copy(
            flickOut = fourWay.copy(trigger = FlickOutTrigger.CROSS, speed = 8f, rotation = 45f, widgetInput = FlickOutInput.HOLD, holdSeconds = 1.5f)
        )
        fun saved(widget: WidgetConfig): WidgetConfig {
            val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(widget))))
            return LayoutsDocument.fromJsonString(doc.toJsonString())!!.layouts.single().widgets.single()
        }
        assertEquals(pad.flickOut, saved(pad).flickOut)
        assertNull(saved(pad.copy(flickOut = null)).flickOut)
        assertTrue(saved(pad.copy(round = true)).round)
        // A slider keeps exactly its two ends; speed stays in range
        val slider = DefaultLayouts.createTemplateWidget(WidgetType.TWO_WAY_SLIDER).copy(flickOut = fourWay.copy(speed = 999f)).clamped()
        assertEquals(2, slider.flickOut!!.actions.size)
        assertEquals(FlickOut.SPEED_RANGE.endInclusive, slider.flickOut!!.speed, 0f)
    }

    @Test
    fun suppressionDefaultsToOffAndIsConfigurable() {
        val defaultFlickOut = FlickOut()
        assertEquals(FlickOutInput.KEEP, defaultFlickOut.widgetInput)
        assertFalse(defaultFlickOut.shouldSuppress(toggle = false))
        assertFalse(defaultFlickOut.shouldSuppress(toggle = true))

        val suppressed = defaultFlickOut.copy(widgetInput = FlickOutInput.LET_GO)
        assertTrue(suppressed.shouldSuppress(toggle = false))
        // Toggle always keeps the widget's value
        assertFalse(suppressed.shouldSuppress(toggle = true))

        val doc = LayoutsDocument(
            activeLayoutId = "l",
            layouts = listOf(
                GamepadLayout(
                    "l",
                    "L",
                    listOf(DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK).copy(flickOut = fourWay))
                )
            )
        )
        val parsed = LayoutsDocument.fromJsonString(doc.toJsonString())!!.layouts.single().widgets.single()
        assertEquals(FlickOutInput.KEEP, parsed.flickOut!!.widgetInput)
        // Layouts saved with the old "suppress widget input" switch still let go
        val legacy = doc.toJsonString().replace("\"widgetInput\":\"keep\"", "\"suppressInput\":true")
        assertEquals(FlickOutInput.LET_GO, LayoutsDocument.fromJsonString(legacy)!!.layouts.single().widgets.single().flickOut!!.widgetInput)
    }

    @Test
    fun aFlickOutSetToHoldKeepsTheInputOnlyWhenLiftingAfterAFlick() {
        val stick = DefaultLayouts.createTemplateWidget(WidgetType.ANALOG_STICK)
            .copy(flickOut = fourWay.copy(widgetInput = FlickOutInput.HOLD, holdSeconds = 1f))
        assertTrue(stick.holdsOnLift(flickedOut = true))
        assertFalse(stick.holdsOnLift(flickedOut = false))
        assertEquals(1f, stick.holdSeconds(), 0f)
        // Keep and let go never hold; 0 s doesn't either
        assertFalse(stick.copy(flickOut = fourWay).holdsOnLift(flickedOut = true))
        assertFalse(stick.copy(flickOut = fourWay.copy(widgetInput = FlickOutInput.HOLD, holdSeconds = 0f)).holdsOnLift(flickedOut = true))
        // Toggle holds on every lift, for its own auto-release
        val toggled = stick.copy(toggle = true, toggleTimeout = 3f)
        assertTrue(toggled.holdsOnLift(flickedOut = false))
        assertEquals(3f, toggled.holdSeconds(), 0f)
    }
}
