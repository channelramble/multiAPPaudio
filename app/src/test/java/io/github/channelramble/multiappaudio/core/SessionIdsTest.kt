package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionIdsTest {

    @Test
    fun theIdsHandedOutBetweenTwoOfOurOwn() {
        // As on a Pixel 10 Pro Fold: YouTube Music took 329, and this app was given 337 right after.
        assertEquals(listOf(329), SessionIds.between(previous = 321, newest = 337))
        assertEquals(listOf(345, 353), SessionIds.between(previous = 337, newest = 361))
    }

    @Test
    fun nothingWasHandedOutBetweenTwoInARow() {
        assertEquals(emptyList<Int>(), SessionIds.between(previous = 337, newest = 345))
    }

    @Test
    fun withoutAnEarlierIdOnlyTheOneJustBefore() {
        assertEquals(listOf(329), SessionIds.between(previous = 0, newest = 337))
        assertEquals(listOf(329), SessionIds.between(previous = 9_001, newest = 337)) // the audio server restarted
        assertEquals(emptyList<Int>(), SessionIds.between(previous = 0, newest = 1))
    }

    @Test
    fun onlyTheLatestOfALongRun() {
        assertEquals(listOf(289, 297, 305, 313, 321, 329), SessionIds.between(previous = 17, newest = 337))
    }

    @Test
    fun idsThatDontFitTheCounterTellNothing() {
        assertEquals(emptyList<Int>(), SessionIds.between(previous = 330, newest = 337))
    }
}
