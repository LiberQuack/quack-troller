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
    val touched: Boolean = false
) {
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

        fun fromSingleInput(input: GamepadInput?, pressed: Boolean): WidgetInputContribution {
            if (!pressed || input == null) return WidgetInputContribution()
            return fromInputs(listOf(input))
        }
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
    private val onPress: () -> Unit = {},
    private val onStateChanged: (AggregatedGamepadState) -> Unit
) {
    private val contributions = linkedMapOf<String, WidgetInputContribution>()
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
        if (isNewPress(previous, contribution)) {
            onPress()
        }
        recomputeAndDispatch()
    }

    // Haptic tick whenever the widget's highlight changes to something pressed: a touch starts, its pressed
    // buttons change (8-way diagonal -> straight counts), or a trigger leaves rest. Releasing never ticks.
    private fun isNewPress(previous: WidgetInputContribution, next: WidgetInputContribution): Boolean {
        if (next.touched && !previous.touched) {
            return true
        }
        if (next.buttonsMask != 0 && next.buttonsMask != previous.buttonsMask) {
            return true
        }
        return (next.lt > 0f && previous.lt == 0f) || (next.rt > 0f && previous.rt == 0f)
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
