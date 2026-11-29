package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.AppVolumes.Block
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
    fun anEqualizerThatTookOverIsNamedAsTheCause() {
        assertEquals(
            "Another sound app, such as an equalizer, has taken over the volume control on YouTube. " +
                "Turn its effect off for YouTube to adjust it here.",
            Blocked.advice(listOf("YouTube" to Block.TAKEN_OVER)),
        )
    }

    @Test
    fun aSharedSoundPlayerIsNotToldToReopen() {
        // SoundPool's tracks have no session of their own: nothing the app or the user does helps.
        val advice = Blocked.advice(listOf("White Noise" to Block.NO_SESSION))!!
        assertEquals(
            "White Noise plays through a shared sound player (SoundPool), which Android doesn't let other apps " +
                "adjust. Use its own volume setting instead.",
            advice,
        )
        assertFalse(advice.contains("reopen"))
    }

    @Test
    fun aRefusedEffectNamesLowLatencyAudioAndARestart() {
        val advice = Blocked.advice(listOf("Asphalt" to Block.REFUSED))!!
        assertTrue(advice, advice.startsWith("Android refuses the volume effect on Asphalt: low-latency audio"))
        assertTrue(advice, advice.contains("right after an update or a restart"))
        assertTrue(advice, advice.endsWith("Closing and reopening Asphalt sometimes helps."))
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
            listOf(
                "Spotify" to null, "Asphalt" to Block.REFUSED, "YouTube" to null, "Pocket Racing" to Block.REFUSED,
                "Calm" to Block.NO_SESSION,
            )
        )!!
        assertTrue(advice, advice.startsWith("Android refuses the volume effect on Asphalt and Pocket Racing:"))
        assertTrue(advice, advice.contains("Closing and reopening Asphalt and Pocket Racing sometimes helps."))
        assertTrue(advice, advice.contains("Calm plays through a shared sound player"))
        assertTrue(advice, advice.endsWith("unless they use low-latency audio, as many games do, or an equalizer app has taken over."))
        assertTrue(advice, advice.contains("The volume control can't reach Spotify and YouTube. Closing and reopening them"))
        assertEquals(
            "Another sound app, such as an equalizer, has taken over the volume control on A, B and C. " +
                "Turn its effect off for A, B and C to adjust them here.",
            Blocked.advice(listOf("A" to Block.TAKEN_OVER, "B" to Block.TAKEN_OVER, "C" to Block.TAKEN_OVER)),
        )
        assertEquals(
            "A and B play through a shared sound player (SoundPool), which Android doesn't let other apps adjust. " +
                "Use their own volume setting instead.",
            Blocked.advice(listOf("A" to Block.NO_SESSION, "B" to Block.NO_SESSION)),
        )
    }
}
