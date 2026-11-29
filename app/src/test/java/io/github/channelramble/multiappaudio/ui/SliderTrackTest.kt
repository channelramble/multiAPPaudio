package io.github.channelramble.multiappaudio.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SliderTrackTest {

    private val left = 10f
    private val right = 310f

    private fun x(value: Int, rtl: Boolean, max: Int = 100) = SliderTrack.x(value, max, left, right, rtl)

    private fun value(x: Float, rtl: Boolean, max: Int = 100) = SliderTrack.value(x, max, left, right, rtl)

    @Test
    fun rightToLeftTheTrackStartsAtTheRight() {
        assertEquals(left, x(0, rtl = false), 0.001f)
        assertEquals(right, x(100, rtl = false), 0.001f)
        assertEquals(100f, x(30, rtl = false), 0.001f)
        assertEquals(right, x(0, rtl = true), 0.001f)
        assertEquals(left, x(100, rtl = true), 0.001f)
        assertEquals(220f, x(30, rtl = true), 0.001f)
    }

    @Test
    fun aTouchOnTheHandleReadsTheValueItIsDrawnAt() {
        // Drawn one way and read the other, touching YouTube's handle at 30% set 70% and it jumped.
        for (rtl in listOf(false, true)) {
            for (max in listOf(100, 200)) {
                for (v in 0..max) assertEquals("rtl=$rtl max=$max", v, value(x(v, rtl, max), rtl, max))
            }
        }
    }

    @Test
    fun theHandleFollowsTheFinger() {
        for (rtl in listOf(false, true)) {
            for (finger in listOf(10f, 47f, 160f, 233.3f, 310f)) {
                assertEquals("rtl=$rtl", finger, x(value(finger, rtl), rtl), (right - left) / 100 / 2 + 0.001f)
            }
        }
        // Dragging right turns it up, or down right to left, where the level grows to the left.
        assertTrue(value(200f, rtl = false) > value(100f, rtl = false))
        assertTrue(value(200f, rtl = true) < value(100f, rtl = true))
    }

    @Test
    fun pastEitherEndIsThatEndsValue() {
        assertEquals(0, value(0f, rtl = false))
        assertEquals(100, value(400f, rtl = false))
        // Right to left the right end is 0, and it's drawn as where the level starts.
        assertEquals(0, value(400f, rtl = true))
        assertEquals(100, value(0f, rtl = true))
        assertEquals(200, value(0f, rtl = true, max = 200))
    }

    @Test
    fun noRoomToSlideReadsZero() {
        assertEquals(0, SliderTrack.value(5f, 100, 10f, 10f, rtl = false))
        assertEquals(0, SliderTrack.value(5f, 100, 10f, 8f, rtl = true))
    }

    @Test
    fun arrowKeysMoveTheHandleTheWayTheyPoint() {
        for (rtl in listOf(false, true)) {
            val rightStep = SliderTrack.arrowStep(rightArrow = true, 5, rtl)
            val leftStep = SliderTrack.arrowStep(rightArrow = false, 5, rtl)
            assertTrue("rtl=$rtl", x(50 + rightStep, rtl) > x(50, rtl))
            assertTrue("rtl=$rtl", x(50 + leftStep, rtl) < x(50, rtl))
            assertEquals(5, abs(rightStep))
        }
    }
}
