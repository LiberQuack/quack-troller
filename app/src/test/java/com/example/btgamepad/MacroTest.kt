package com.example.btgamepad

import com.example.btgamepad.layout.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MacroTest {
    private val combo = Macro(
        id = "m1",
        name = "Combo",
        steps = listOf(
            MacroStep(0, MacroAction.Button(GamepadInput.A, true)),
            MacroStep(40, MacroAction.Trigger(GamepadInput.LT, 0.4f)),
            MacroStep(20, MacroAction.Tilt(StickSide.RIGHT, 0.5f, -1f)),
            MacroStep(30, MacroAction.Button(GamepadInput.A, false))
        )
    )

    @Test
    fun actionsAreSavedAsInputIdsOrMacroIds() {
        assertEquals(GamepadInput.A.action, Action.fromId("A"))
        assertEquals(Action.PlayMacro("m1"), Action.fromId("macro:m1"))
        assertEquals("macro:m1", Action.PlayMacro("m1").id)
        assertNull(Action.fromId("nope"))
    }

    @Test
    fun macrosAndMacroAssignmentsSurviveSaving() {
        val pad = DefaultLayouts.createTemplateWidget(WidgetType.BUTTON_PAD).copy(buttons = listOf(GamepadInput.A.action, Action.PlayMacro("m1")))
        val doc = LayoutsDocument(activeLayoutId = "l", layouts = listOf(GamepadLayout("l", "L", listOf(pad))), macros = listOf(combo))
        val parsed = LayoutsDocument.fromJsonString(doc.toJsonString())!!
        assertEquals(listOf(combo), parsed.macros)
        assertEquals(Action.PlayMacro("m1"), parsed.layouts.single().widgets.single().buttons[1])
    }

    @Test
    fun theTimelineAddsUpWaits() {
        assertEquals(90, combo.durationMs)
        val timeline = combo.timeline()
        assertEquals(listOf(0, 40, 60, 90), timeline.map { it.first })
        val (_, atTilt) = timeline[2]
        assertEquals(setOf(GamepadInput.A), atTilt.buttons)
        assertEquals(0.4f, atTilt.lt, 0.0001f)
        assertEquals(0.5f, atTilt.rx, 0.0001f)
        assertEquals(-1f, atTilt.ry, 0.0001f)
        // The release lets go of A, the trigger and tilt stay
        val (_, last) = timeline[3]
        assertEquals(0, last.contribution().buttonsMask)
        assertEquals(0.4f, last.contribution().lt, 0.0001f)
    }

    @Test
    fun pressingAMacroStartsItOncePerPress() {
        val started = mutableListOf<String>()
        val aggregator = GamepadInputAggregator { }
        aggregator.onMacroPress = { started += it }
        val pressed = WidgetInputContribution().plus(Action.PlayMacro("m1"), true)
        aggregator.updateWidget("pad", pressed)
        aggregator.updateWidget("pad", pressed.plus(GamepadInput.B.action, true))
        assertEquals(listOf("m1"), started)
        aggregator.updateWidget("pad", WidgetInputContribution())
        aggregator.updateWidget("pad", pressed)
        assertEquals(listOf("m1", "m1"), started)
    }

    @Test
    fun thePlayerSendsEachStepAndLetsGoAtTheEnd() = runBlocking {
        val sent = mutableListOf<WidgetInputContribution>()
        val player = MacroPlayer(this, { listOf(combo) }, { source, contribution ->
            assertEquals("macro:m1", source)
            sent += contribution
        })
        player.play("m1")
        player.play("missing")
        delay(400)
        assertEquals(5, sent.size)
        assertEquals(GamepadInput.A.buttonMask, sent[0].buttonsMask)
        assertEquals(0.4f, sent[1].lt, 0.0001f)
        assertEquals(-1f, sent[2].ry, 0.0001f)
        assertEquals(WidgetInputContribution(), sent.last())
    }
}
