package com.example.btgamepad.layout

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Button pads and D-pads split a circle into equal slices, one per button. Angles are in degrees, clockwise
 * from straight up (screen coordinates: y grows downward). A D-pad's slices are up, right, down, left.
 */
object PadSlices {
    fun angleOf(dx: Float, dy: Float): Float = ((atan2(dx, -dy) * 180f / PI.toFloat()) + 360f) % 360f

    fun centerAngle(index: Int, count: Int, rotation: Float): Float = rotation + index * 360f / count

    private fun gap(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return minOf(d, 360f - d)
    }

    /** The assigned slice nearest to the direction (dx, dy), or null while still inside [deadzone] */
    fun nearest(dx: Float, dy: Float, buttons: List<Any?>, rotation: Float, deadzone: Float): Int? {
        if (hypot(dx, dy) < deadzone) {
            return null
        }
        val angle = angleOf(dx, dy)
        return buttons.indices.filter { buttons[it] != null }.minByOrNull { gap(angle, centerAngle(it, buttons.size, rotation)) }
    }

    /** Which of [count] equal slices, the first centered on [rotation], the direction (dx, dy) falls in */
    fun sliceAt(dx: Float, dy: Float, count: Int, rotation: Float): Int {
        val sweep = 360f / count
        val turned = ((angleOf(dx, dy) - rotation + sweep / 2f) % 360f + 360f) % 360f
        return (turned / sweep).toInt().coerceAtMost(count - 1)
    }

    /** D-pad in 8 equal directions: diagonals press the two directions beside them */
    fun eightWay(dx: Float, dy: Float, buttons: List<Any?>, deadzone: Float): List<Int> {
        if (hypot(dx, dy) < deadzone) {
            return emptyList()
        }
        val sector = (((angleOf(dx, dy) + 22.5f) % 360f) / 45f).toInt()
        var directions = listOf(sector / 2)
        if (sector % 2 == 1) {
            directions = listOf(sector / 2, (sector / 2 + 1) % 4)
        }
        return directions.filter { buttons.getOrNull(it) != null }
    }

    /** Adds a D-pad direction: never two opposite ones, at most two at once. False if it was already pressed */
    fun addDpadDirection(pressed: MutableList<Int>, direction: Int): Boolean {
        if (direction in pressed) {
            return false
        }
        pressed.removeAll { (it + 2) % 4 == direction }
        while (pressed.size >= 2) {
            pressed.removeAt(0)
        }
        pressed.add(direction)
        return true
    }

    /**
     * Toggle mode: what's latched after a tap on [hits] (pad slices, D-pad directions, slider ends, or 0 for a
     * single button). A latched one is released; others latch, D-pad rules included.
     */
    fun toggled(latched: List<Int>, hits: List<Int>, dpad: Boolean): List<Int> {
        val next = latched.toMutableList()
        for (hit in hits) {
            if (hit in next) {
                next.remove(hit)
                continue
            }
            if (dpad) {
                addDpadDirection(next, hit)
                continue
            }
            next.add(hit)
        }
        return next
    }
}
