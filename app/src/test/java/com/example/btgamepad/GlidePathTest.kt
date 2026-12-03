package com.example.btgamepad

import com.example.btgamepad.layout.*
import org.junit.Assert.*
import org.junit.Test

class GlidePathTest {
    // A button pad: A, X, Y as slices 0, 1, 2
    private fun slide(vararg slices: Int): List<Int> = slices.fold(emptyList<Int>()) { path, slice -> PadSlices.slid(path, slice) }

    @Test
    fun slidingOnChainsButtonsAndSlidingBackReleasesThem() {
        assertEquals(listOf(0, 1, 2), slide(0, 1, 2))
        // Back to X releases Y, back to A releases X
        assertEquals(listOf(0, 1), slide(0, 1, 2, 1))
        assertEquals(listOf(0), slide(0, 1, 2, 1, 0))
        // Straight back to A (across the center) releases both at once
        assertEquals(listOf(0), slide(0, 1, 2, 0))
        // A released button joins again
        assertEquals(listOf(0, 1, 2), slide(0, 1, 2, 1, 2))
    }

    @Test
    fun aDpadPressesItsLastDirectionAndANeighbourBeforeIt() {
        // Up, right, down, left: 0, 1, 2, 3
        assertEquals(listOf(0, 1), PadSlices.dpadPressed(slide(0, 1)))
        assertEquals(listOf(0), PadSlices.dpadPressed(slide(0, 1, 0)))
        assertEquals(listOf(1, 2), PadSlices.dpadPressed(slide(0, 1, 2)))
        // Across the center to the opposite side: never two opposites
        assertEquals(listOf(2), PadSlices.dpadPressed(slide(0, 2)))
        assertEquals(emptyList<Int>(), PadSlices.dpadPressed(emptyList()))
    }

    @Test
    fun releasingPartOfWhatsHeldTicksLighter() {
        val ticks = mutableListOf<Float>()
        val aggregator = GamepadInputAggregator(onPress = { ticks += it }) { }
        fun pad(vararg inputs: GamepadInput) = WidgetInputContribution.fromInputs(inputs.toList()).copy(touched = true)
        aggregator.updateWidget("pad", pad(GamepadInput.A))
        aggregator.updateWidget("pad", pad(GamepadInput.A, GamepadInput.X))
        aggregator.updateWidget("pad", pad(GamepadInput.A, GamepadInput.X, GamepadInput.Y))
        aggregator.updateWidget("pad", pad(GamepadInput.A, GamepadInput.X))
        aggregator.updateWidget("pad", pad(GamepadInput.A))
        // Lifting lets go of everything: no tick
        aggregator.updateWidget("pad", WidgetInputContribution())
        val light = GamepadInputAggregator.LIGHT_TICK
        assertEquals(listOf(1f, 1f, 1f, light, light), ticks)
    }
}
