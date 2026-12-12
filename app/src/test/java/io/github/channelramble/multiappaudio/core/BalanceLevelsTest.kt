package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BalanceLevelsTest {

    @Test
    fun normalIsTheBalanceAsItComesLowATadUnderItAndLowestAGoodWay() {
        assertEquals(listOf("Normal", "Low", "Lowest"), BalanceLevels.NAMES)
        assertEquals(0, BalanceLevels.DOWN_DB[0])
        assertTrue(BalanceLevels.DOWN_DB[1] in 3..5)
        assertTrue(BalanceLevels.DOWN_DB[2] in 9..12)
        for (level in 0..2) assertEquals(BalanceLevels.DOWN_DB[level], BalanceLevels.downDb(level, custom = false, customDb = 7))
        // A level that isn't one (a damaged setting) is the nearest that is.
        assertEquals(0, BalanceLevels.downDb(-3, custom = false, customDb = 7))
        assertEquals(BalanceLevels.DOWN_DB[2], BalanceLevels.downDb(9, custom = false, customDb = 7))
    }

    @Test
    fun whileTheSliderIsInUseItSaysHowLoud() {
        assertEquals(7, BalanceLevels.downDb(0, custom = true, customDb = 7))
        assertEquals(-2, BalanceLevels.downDb(2, custom = true, customDb = -2))
        // Within its ends, whatever was saved.
        assertEquals(BalanceLevels.QUIETEST_DB, BalanceLevels.downDb(0, custom = true, customDb = 90))
        assertEquals(BalanceLevels.LOUDEST_DB, BalanceLevels.downDb(0, custom = true, customDb = -90))
    }

    @Test
    fun furtherRightOnTheSliderIsLouderAsOnAnyVolumeSlider() {
        assertEquals(0, BalanceLevels.sliderOf(BalanceLevels.QUIETEST_DB))
        assertEquals(BalanceLevels.SLIDER_MAX, BalanceLevels.sliderOf(BalanceLevels.LOUDEST_DB))
        for (slider in 0..BalanceLevels.SLIDER_MAX) assertEquals(slider, BalanceLevels.sliderOf(BalanceLevels.downOf(slider)))
        for (slider in 1..BalanceLevels.SLIDER_MAX) assertTrue(BalanceLevels.downOf(slider) < BalanceLevels.downOf(slider - 1))
        assertEquals(BalanceLevels.QUIETEST_DB, BalanceLevels.downOf(-5))
        assertEquals(BalanceLevels.LOUDEST_DB, BalanceLevels.downOf(500))
    }

    @Test
    fun theThreeLevelsAreMarkedOnTheSliderWithRoomAroundThem() {
        assertEquals(BalanceLevels.DOWN_DB.map(BalanceLevels::sliderOf), BalanceLevels.MARKS)
        // Lowest, Low, Normal from left to right, none at an end, none on top of another.
        val marks = BalanceLevels.MARKS
        assertTrue(marks[2] < marks[1] && marks[1] < marks[0])
        assertTrue(marks.all { it in 1 until BalanceLevels.SLIDER_MAX })
        assertTrue(marks[0] - marks[1] >= 3 && marks[1] - marks[2] >= 3)
    }

    @Test
    fun saysWhereItStandsInWords() {
        assertEquals("Normal", BalanceLevels.describe(0))
        assertEquals("Low", BalanceLevels.describe(BalanceLevels.DOWN_DB[1]))
        assertEquals("Lowest", BalanceLevels.describe(BalanceLevels.DOWN_DB[2]))
        assertEquals("2 dB quieter than Normal", BalanceLevels.describe(2))
        assertEquals("3 dB louder than Normal", BalanceLevels.describe(-3))
        // On the card: nothing for Normal, which is how it comes.
        assertNull(BalanceLevels.label(0))
        assertEquals("kept low", BalanceLevels.label(BalanceLevels.DOWN_DB[1]))
        assertEquals("kept lowest", BalanceLevels.label(BalanceLevels.DOWN_DB[2]))
        assertEquals("kept 7 dB quieter than Normal", BalanceLevels.label(7))
        assertEquals("kept 1 dB louder than Normal", BalanceLevels.label(-1))
    }

    @Test
    fun theSliderSwitchedOffLeavesTheNearestLevel() {
        assertEquals(0, BalanceLevels.nearest(0))
        assertEquals(0, BalanceLevels.nearest(-3))
        assertEquals(0, BalanceLevels.nearest(1))
        assertEquals(1, BalanceLevels.nearest(3))
        assertEquals(1, BalanceLevels.nearest(6))
        assertEquals(2, BalanceLevels.nearest(8))
        assertEquals(2, BalanceLevels.nearest(16))
        // Half way between two, the quieter: a level must not come out louder than it was asked for.
        assertEquals(1, BalanceLevels.nearest(2))
        assertEquals(2, BalanceLevels.nearest(7))
        for (level in 0..2) assertEquals(level, BalanceLevels.nearest(BalanceLevels.DOWN_DB[level]))
    }
}
