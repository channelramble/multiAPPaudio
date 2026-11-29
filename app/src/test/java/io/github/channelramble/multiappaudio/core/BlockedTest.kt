package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedTest {

    @Test
    fun nothingToSayWhenEveryAppCanBeAdjusted() {
        assertNull(Blocked.advice(emptyList()))
    }

    @Test
    fun lowLatencyAudioIsNotToldToReopen() {
        val advice = Blocked.advice(listOf("Asphalt" to Blocked.LOW_LATENCY))!!
        assertEquals(
            "Asphalt uses low-latency audio, which can't take a volume effect. Use its own volume setting instead.",
            advice,
        )
        assertFalse(advice.contains("reopen"))
    }

    @Test
    fun anEqualizerThatTookOverIsNamedAsTheCause() {
        val advice = Blocked.advice(listOf("YouTube" to Blocked.TAKEN_OVER))!!
        assertTrue(advice.contains("equalizer"))
        assertTrue(advice.contains("YouTube"))
        assertFalse(advice.contains("reopen"))
    }

    @Test
    fun afterARestartReopeningFixesIt() {
        assertEquals(
            "The volume control can't reach YouTube yet. Closing and reopening it fixes this.",
            Blocked.advice(listOf("YouTube" to Blocked.AFTER_RESTART)),
        )
    }

    @Test
    fun anUnknownCauseCoversEachPossibleOne() {
        val advice = Blocked.advice(listOf("YouTube" to null))!!
        assertTrue(advice.startsWith("The volume control can't reach YouTube."))
        assertTrue(advice.contains("reopening it usually fixes this"))
        assertTrue(advice.contains("low-latency"))
        assertTrue(advice.contains("equalizer"))
    }

    @Test
    fun namesAppsTogetherByCauseKnownCausesFirst() {
        val advice = Blocked.advice(
            listOf("Spotify" to null, "Asphalt" to Blocked.LOW_LATENCY, "YouTube" to null, "Pocket Racing" to Blocked.LOW_LATENCY)
        )!!
        assertTrue(advice.startsWith("Asphalt and Pocket Racing use low-latency audio"))
        assertTrue(advice.contains("Use their own volume setting"))
        assertTrue(advice.contains("The volume control can't reach Spotify and YouTube. Closing and reopening them"))
        assertTrue(advice.contains("unless they use low-latency audio"))
        assertEquals(
            "The volume control can't reach A, B and C yet. Closing and reopening them fixes this.",
            Blocked.advice(listOf("A" to Blocked.AFTER_RESTART, "B" to Blocked.AFTER_RESTART, "C" to Blocked.AFTER_RESTART)),
        )
    }
}
