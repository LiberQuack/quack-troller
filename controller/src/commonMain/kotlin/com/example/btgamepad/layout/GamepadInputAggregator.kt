package com.example.btgamepad.layout

import com.example.btgamepad.GamepadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WidgetInputContribution(
    val buttonsMask: Int = 0,
    val lx: Float = 0f,
    val ly: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f,
    val lt: Float = 0f,
    val rt: Float = 0f,
    // A finger is on the widget even if it sends nothing yet (stick inside its deadzone)
    val touched: Boolean = false,
    // Macros held down: each one starts playing when it's first pressed
    val macros: Set<String> = emptySet(),
    // The finger is past the flick out distance: a lighter tick tells the player they reached it
    val reached: Boolean = false
) {
    /** Adds an action pressed by [amount]: its input (see the other [plus]), or its macro while pressed at all */
    fun plus(action: Action?, amount: Float): WidgetInputContribution {
        if (amount <= 0f || action == null) {
            return this
        }
        if (action is Action.PlayMacro) {
            return copy(macros = macros + action.macroId)
        }
        return plus(action.input, amount)
    }

    fun plus(action: Action?, pressed: Boolean): WidgetInputContribution = plus(action, if (pressed) 1f else 0f)

    /** Adds [input] (a widget's 2-clicks & hold action, triggers included) while [pressed] */
    fun plus(input: GamepadInput?, pressed: Boolean): WidgetInputContribution = plus(input, if (pressed) 1f else 0f)

    /** Adds [input] pressed by [amount] (0..1): how far a trigger is pulled; any other input is simply pressed */
    fun plus(input: GamepadInput?, amount: Float): WidgetInputContribution {
        if (amount <= 0f || input == null) {
            return this
        }
        if (input.isLeftTrigger) {
            return copy(lt = maxOf(lt, amount))
        }
        if (input.isRightTrigger) {
            return copy(rt = maxOf(rt, amount))
        }
        return copy(buttonsMask = buttonsMask or input.buttonMask)
    }

    companion object {
        fun fromInputs(inputs: Collection<GamepadInput>): WidgetInputContribution {
            var mask = 0
            var lt = 0f
            var rt = 0f
            for (input in inputs) {
                if (input.isLeftTrigger) {
                    lt = 1f
                } else if (input.isRightTrigger) {
                    rt = 1f
                } else {
                    mask = mask or input.buttonMask
                }
            }
            return WidgetInputContribution(buttonsMask = mask, lt = lt, rt = rt)
        }

        fun fromSingleInput(input: GamepadInput?, pressed: Boolean): WidgetInputContribution = WidgetInputContribution().plus(input, pressed)

        fun fromActions(actions: Collection<Action>): WidgetInputContribution =
            actions.fold(WidgetInputContribution()) { contribution, action -> contribution.plus(action, 1f) }
    }
}

data class AggregatedGamepadState(
    val buttons: Int = 0,
    val lx: Float = 0f,
    val ly: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f,
    val lt: Float = 0f,
    val rt: Float = 0f
) {
    fun isPressed(action: Action?): Boolean = isPressed(action.input)

    fun isPressed(input: GamepadInput?): Boolean = when {
        input == null -> false
        input.isLeftTrigger -> lt > 0f
        input.isRightTrigger -> rt > 0f
        else -> (buttons and input.buttonMask) != 0
    }

    fun toReport(): ByteArray = GamepadState.fromInputs(buttons, lx, ly, rx, ry, lt, rt).buildReport()
}

/**
 * Combines per-widget input contributions so multiple widgets mapped to the same
 * button, stick, or trigger never clobber each other.
 */
class GamepadInputAggregator(
    // A haptic tick, at full [strength] (1) for presses
    private val onPress: (strength: Float) -> Unit = {},
    private val onStateChanged: (AggregatedGamepadState) -> Unit
) {
    private val contributions = linkedMapOf<String, WidgetInputContribution>()
    // Plays a macro the moment something presses it (see [MacroPlayer])
    var onMacroPress: (macroId: String) -> Unit = {}
    // What the widgets highlight, so presses from keys, gyro or shake show up too
    private val _state = MutableStateFlow(AggregatedGamepadState())
    val state: StateFlow<AggregatedGamepadState> = _state.asStateFlow()

    fun updateWidget(widgetId: String, contribution: WidgetInputContribution) {
        val previous = contributions[widgetId] ?: WidgetInputContribution()
        if (contribution == WidgetInputContribution()) {
            contributions.remove(widgetId)
        } else {
            contributions[widgetId] = contribution
        }
        val strength = tickStrength(previous, contribution)
        if (strength > 0f) {
            onPress(strength)
        }
        (contribution.macros - previous.macros).forEach { onMacroPress(it) }
        recomputeAndDispatch()
    }

    // A full tick when something new is pressed. A lighter one when some buttons let go while others stay held
    // (sliding back along a pad, an 8-way diagonal back to straight), or on reaching the edge actions' line.
    // Letting go of everything never ticks.
    private fun tickStrength(previous: WidgetInputContribution, next: WidgetInputContribution): Float {
        if (isNewPress(previous, next)) {
            return 1f
        }
        if (next.buttonsMask != 0 && (previous.buttonsMask and next.buttonsMask.inv()) != 0) {
            return LIGHT_TICK
        }
        if (next.reached && !previous.reached) {
            return LIGHT_TICK
        }
        return 0f
    }

    // A touch starts, a button is added, a macro is pressed, or a trigger leaves rest
    private fun isNewPress(previous: WidgetInputContribution, next: WidgetInputContribution): Boolean {
        if (next.touched && !previous.touched) {
            return true
        }
        if ((next.buttonsMask and previous.buttonsMask.inv()) != 0) {
            return true
        }
        if ((next.macros - previous.macros).isNotEmpty()) {
            return true
        }
        return (next.lt > 0f && previous.lt == 0f) || (next.rt > 0f && previous.rt == 0f)
    }

    companion object {
        // Releasing part of what's held, or reaching the edge actions' line, ticks half as strong as a press
        const val LIGHT_TICK = 0.5f
    }

    fun removeWidget(widgetId: String) {
        if (contributions.remove(widgetId) != null) {
            recomputeAndDispatch()
        }
    }

    fun clearAll() {
        contributions.clear()
        recomputeAndDispatch()
    }

    private fun recomputeAndDispatch() {
        var buttons = 0
        var lx = 0f
        var ly = 0f
        var rx = 0f
        var ry = 0f
        var lt = 0f
        var rt = 0f

        for (c in contributions.values) {
            buttons = buttons or c.buttonsMask
            lx += c.lx
            ly += c.ly
            rx += c.rx
            ry += c.ry
            if (c.lt > lt) lt = c.lt
            if (c.rt > rt) rt = c.rt
        }

        val next = AggregatedGamepadState(
            buttons = buttons,
            lx = lx.coerceIn(-1f, 1f),
            ly = ly.coerceIn(-1f, 1f),
            rx = rx.coerceIn(-1f, 1f),
            ry = ry.coerceIn(-1f, 1f),
            lt = lt.coerceIn(0f, 1f),
            rt = rt.coerceIn(0f, 1f)
        )
        if (next == _state.value) {
            return
        }
        _state.value = next
        onStateChanged(next)
    }
}
