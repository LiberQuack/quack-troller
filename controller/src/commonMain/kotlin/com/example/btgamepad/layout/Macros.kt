package com.example.btgamepad.layout

import com.example.btgamepad.randomId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What a button (or key, or shake) does: press a gamepad input, or play a macro. Saved as the input's id or "macro:<id>" */
sealed interface Action {
    val id: String

    data class Press(val input: GamepadInput) : Action {
        override val id: String get() = input.id
    }

    data class PlayMacro(val macroId: String) : Action {
        override val id: String get() = "$MACRO_PREFIX$macroId"
    }

    companion object {
        private const val MACRO_PREFIX = "macro:"
        const val MACRO_COLOR = 0xFF26C6DAL

        fun fromId(id: String?): Action? {
            if (id == null) {
                return null
            }
            if (id.startsWith(MACRO_PREFIX)) {
                return PlayMacro(id.removePrefix(MACRO_PREFIX))
            }
            return GamepadInput.fromId(id)?.let(::Press)
        }
    }
}

val GamepadInput.action: Action get() = Action.Press(this)

/** The gamepad input this action presses, if it isn't a macro */
val Action?.input: GamepadInput? get() = (this as? Action.Press)?.input

val Action.colorHex: Long get() = input?.defaultColorHex ?: Action.MACRO_COLOR

/** A label for buttons: the input's, or the macro's name (looked up in [macros]) */
fun Action.shortLabel(macros: List<Macro>): String {
    val macroId = (this as? Action.PlayMacro)?.macroId ?: return input!!.shortLabel
    return macros.firstOrNull { it.id == macroId }?.name?.take(8) ?: "Macro"
}

fun Action.displayName(macros: List<Macro>): String {
    val macroId = (this as? Action.PlayMacro)?.macroId ?: return input!!.displayName
    return "Macro: ${macros.firstOrNull { it.id == macroId }?.name ?: "missing"}"
}

/** One thing a macro does, after waiting */
sealed interface MacroAction {
    /** Press or release a button (a trigger presses all the way) */
    data class Button(val input: GamepadInput, val pressed: Boolean) : MacroAction

    /** Set LT or RT to [amount] (0..1; 0 lets go) */
    data class Trigger(val input: GamepadInput, val amount: Float) : MacroAction

    /** Tilt a stick to x, y (-1..1 each; 0, 0 centers it) */
    data class Tilt(val stick: StickSide, val x: Float, val y: Float) : MacroAction
}

data class MacroStep(val waitMs: Int, val action: MacroAction) {
    fun toJson(): JsonObject = buildJsonObject {
        put("wait", waitMs)
        when (action) {
            is MacroAction.Button -> {
                put("do", "button"); put("input", action.input.id); put("pressed", action.pressed)
            }
            is MacroAction.Trigger -> {
                put("do", "trigger"); put("input", action.input.id); put("amount", action.amount)
            }
            is MacroAction.Tilt -> {
                put("do", "tilt"); put("stick", action.stick.id); put("x", action.x); put("y", action.y)
            }
        }
    }

    companion object {
        const val MAX_WAIT_MS = 60_000

        fun fromJson(obj: JsonObject): MacroStep? {
            val wait = obj.float("wait", 0f).toInt().coerceIn(0, MAX_WAIT_MS)
            val action = when (obj.str("do")) {
                "button" -> MacroAction.Button(GamepadInput.fromId(obj.str("input")) ?: return null, obj.bool("pressed"))
                "trigger" -> {
                    val input = GamepadInput.fromId(obj.str("input"))?.takeIf { it.isLeftTrigger || it.isRightTrigger } ?: return null
                    MacroAction.Trigger(input, obj.float("amount", 0f).coerceIn(0f, 1f))
                }
                "tilt" -> MacroAction.Tilt(StickSide.fromId(obj.str("stick")), obj.float("x", 0f).coerceIn(-1f, 1f), obj.float("y", 0f).coerceIn(-1f, 1f))
                else -> return null
            }
            return MacroStep(wait, action)
        }
    }
}

/** A named sequence of steps, shared by every layout; a button assigned to it plays it once per press */
data class Macro(val id: String = "m_${randomId(8)}", val name: String, val steps: List<MacroStep> = emptyList()) {
    val durationMs: Int get() = steps.sumOf { it.waitMs }

    fun toJson(): JsonObject = buildJsonObject {
        put("id", id); put("name", name)
        put("steps", JsonArray(steps.map { it.toJson() }))
    }

    companion object {
        fun fromJson(obj: JsonObject): Macro? {
            val id = obj.str("id") ?: return null
            return Macro(id, obj.str("name") ?: "Macro", obj.objects("steps").mapNotNull(MacroStep::fromJson))
        }
    }
}

/** What a macro holds down at some point of its run */
data class MacroState(
    val buttons: Set<GamepadInput> = emptySet(),
    val lt: Float = 0f,
    val rt: Float = 0f,
    val lx: Float = 0f,
    val ly: Float = 0f,
    val rx: Float = 0f,
    val ry: Float = 0f
) {
    fun after(action: MacroAction): MacroState = when (action) {
        is MacroAction.Button -> {
            val amount = if (action.pressed) 1f else 0f
            when {
                action.input.isLeftTrigger -> copy(lt = amount)
                action.input.isRightTrigger -> copy(rt = amount)
                action.pressed -> copy(buttons = buttons + action.input)
                else -> copy(buttons = buttons - action.input)
            }
        }
        is MacroAction.Trigger -> if (action.input.isLeftTrigger) copy(lt = action.amount) else copy(rt = action.amount)
        is MacroAction.Tilt -> if (action.stick == StickSide.LEFT) copy(lx = action.x, ly = action.y) else copy(rx = action.x, ry = action.y)
    }

    fun contribution(): WidgetInputContribution {
        var mask = 0
        for (input in buttons) {
            mask = mask or input.buttonMask
        }
        return WidgetInputContribution(buttonsMask = mask, lx = lx, ly = ly, rx = rx, ry = ry, lt = lt, rt = rt)
    }
}

/** Each step's start time and what's held from then on */
fun Macro.timeline(): List<Pair<Int, MacroState>> {
    var at = 0
    var state = MacroState()
    return steps.map { step ->
        at += step.waitMs
        state = state.after(step.action)
        at to state
    }
}

/** Plays macros once each: steps in order, waiting before each; anything still held is let go at the end */
class MacroPlayer(
    private val scope: CoroutineScope,
    private val macros: () -> List<Macro>,
    private val output: (sourceId: String, WidgetInputContribution) -> Unit
) {
    private val running = mutableMapOf<String, Job>()

    fun play(macroId: String) {
        val macro = macros().firstOrNull { it.id == macroId } ?: return
        val source = "macro:$macroId"
        // Pressing again restarts it
        running.remove(macroId)?.cancel()
        running[macroId] = scope.launch {
            var state = MacroState()
            try {
                for (step in macro.steps) {
                    if (step.waitMs > 0) {
                        delay(step.waitMs.toLong())
                    }
                    state = state.after(step.action)
                    output(source, state.contribution())
                }
            } finally {
                output(source, WidgetInputContribution())
            }
        }
    }
}
