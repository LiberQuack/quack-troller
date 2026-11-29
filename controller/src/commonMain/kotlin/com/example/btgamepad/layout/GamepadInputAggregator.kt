package com.example.btgamepad.layout

import com.example.btgamepad.GamepadState

data class WidgetInputContribution(
    val buttonsMask: Int = 0,
    val lx: Float = 0f,
    val ly: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f,
    val lt: Float = 0f,
    val rt: Float = 0f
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
    private var lastDispatched: AggregatedGamepadState = AggregatedGamepadState()

    fun updateWidget(widgetId: String, contribution: WidgetInputContribution) {
        if (contribution == WidgetInputContribution()) {
            contributions.remove(widgetId)
        } else {
            contributions[widgetId] = contribution
        }
        recomputeAndDispatch()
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
        if (next == lastDispatched) {
            return
        }
        // A button that wasn't held before, or a trigger leaving rest, is a new press worth a haptic tick
        val newButtons = next.buttons and lastDispatched.buttons.inv()
        val triggerPulled = (next.lt > 0f && lastDispatched.lt == 0f) || (next.rt > 0f && lastDispatched.rt == 0f)
        lastDispatched = next
        if (newButtons != 0 || triggerPulled) {
            onPress()
        }
        onStateChanged(next)
    }
}
