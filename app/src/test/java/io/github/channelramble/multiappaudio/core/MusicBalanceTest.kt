package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MusicBalanceTest {

    private var now = 10_000L
    private val step = 200L

    /** Plays [music] (the background app's level) under [video] for [ms], and returns the trim at the end. */
    private fun MusicBalance.play(ms: Long, music: Float?, video: Float? = null, pkg: String = "music"): Float {
        var trim = 0f
        repeat((ms / step).toInt()) {
            now += step
            trim = step(now, mapOf(pkg to music), video).getValue(pkg)
        }
        return trim
    }

    private fun near(expected: Float, actual: Float, within: Float = 0.5f) =
        assertTrue("expected about $expected, got $actual", abs(expected - actual) <= within)

    /** A balance whose reference for "music" stands already, at [ref]. */
    private fun settled(ref: Float = -14f) = MusicBalance(mapOf("music" to ref))

    // ------------------------------------------------------------------ the background's own loudness

    @Test
    fun turningItOnChangesNothingAtFirst() {
        val balance = MusicBalance()
        // The song that plays as it is turned on, quiet intro and all.
        assertEquals(0f, balance.play(4_000, music = -30f), 0.01f)
        near(0f, balance.play(20_000, music = -12f), 0.1f)
        assertEquals("no reference yet", emptyMap<String, Float>(), balance.refs())
    }

    @Test
    fun theLoudestItGetsInTheFirstStretchBecomesItsReference() {
        val balance = MusicBalance()
        balance.play(10_000, music = -20f)
        balance.play(55_000, music = -12f)
        near(-12f, balance.refs().getValue("music"), 0.2f)
        assertTrue(balance.changed)
    }

    @Test
    fun aLouderSongIsTakenDownWithinAboutASecond() {
        val balance = settled(-14f)
        balance.play(3_000, music = -14f)
        // 8 dB louder: most of it gone after a second, all of it soon after.
        assertTrue(balance.play(1_000, music = -6f) < -5f)
        near(-8f, balance.play(3_000, music = -6f))
    }

    @Test
    fun aQuieterSongComesUpSlowly() {
        val balance = settled(-14f)
        balance.play(3_000, music = -14f)
        val soon = balance.play(5_000, music = -20f)
        assertTrue("not a jump: $soon", soon in 0.5f..2.5f)
        near(6f, balance.play(90_000, music = -20f))
    }

    @Test
    fun aQuietBreakInASongIsNotTurnedUp() {
        val balance = settled(-14f)
        balance.play(3_000, music = -14f)
        // 20 dB down for four seconds: a breakdown before the chorus.
        near(0f, balance.play(4_000, music = -34f), 0.1f)
        near(0f, balance.play(2_000, music = -14f), 0.2f)
    }

    @Test
    fun aQuietPieceThatLastsIsBelievedInTheEnd() {
        val balance = settled(-14f)
        balance.play(3_000, music = -14f)
        assertTrue(balance.play(60_000, music = -34f) > 10f)
    }

    @Test
    fun theTrimStaysWithinItsLimits() {
        val quiet = settled(-14f)
        quiet.play(3_000, music = -14f)
        assertEquals(MusicBalance.MAX_TRIM_DB, quiet.play(300_000, music = -50f), 0.01f)
        // The other way: a reference found on something very quiet, then a full-scale sound.
        val loud = settled(-30f)
        assertEquals(MusicBalance.MIN_TRIM_DB, loud.play(10_000, music = 0f), 0.01f)
    }

    @Test
    fun nothingMovesBetweenSongs() {
        val balance = settled(-14f)
        balance.play(3_000, music = -8f)
        val trim = balance.trim("music")
        assertEquals(trim, balance.play(30_000, music = null), 0.001f)
        assertEquals(trim, balance.play(5_000, music = -90f), 0.001f) // as good as silence
        near(trim, balance.play(1_000, music = -8f), 0.3f)
    }

    @Test
    fun aRestartPicksUpWhereItWas() {
        val first = MusicBalance()
        first.play(65_000, music = -10f)
        val restarted = MusicBalance(first.refs(), first.primaryRef())
        // No second first stretch: a louder song is taken down straight away.
        assertTrue(restarted.play(2_000, music = -2f) < -6f)
    }

    @Test
    fun aRestartAlsoStartsFromWhereTheAppWasHeld() {
        // A loud song, held 10 dB down, when the helper is restarted mid-song.
        val restarted = MusicBalance(mapOf("music" to -14f), null, mapOf("music" to -10f, "gone" to -3f))
        assertEquals(-10f, restarted.trim("music"), 0f)
        assertEquals(0f, restarted.trim("gone"), 0f)
        near(-10f, restarted.play(2_000, music = -4f), 0.3f)
        assertEquals(setOf("music"), restarted.trims().keys)
    }

    @Test
    fun turnedOnAgainItFindsItsReferenceAnew() {
        val balance = settled(-14f)
        balance.reset("music")
        near(0f, balance.play(20_000, music = -4f), 0.1f)
    }

    @Test
    fun stepsThatStoppedForAWhileDoNotJump() {
        val balance = settled(-14f)
        balance.play(3_000, music = -14f)
        now += 60_000 // the app was paused: no steps
        val trim = balance.step(now, mapOf("music" to -4f), null).getValue("music")
        assertEquals(0f, trim, 0.01f)
        assertTrue(balance.play(1_000, music = -4f) < -5f)
    }

    @Test
    fun eachBackgroundAppHasItsOwn() {
        val balance = MusicBalance(mapOf("music" to -14f, "radio" to -20f))
        repeat(40) {
            now += step
            balance.step(now, mapOf("music" to -8f, "radio" to -20f), null)
        }
        near(-6f, balance.trim("music"))
        near(0f, balance.trim("radio"), 0.1f)
        balance.keep(setOf("radio"))
        assertEquals(0f, balance.trim("music"), 0f)
        assertEquals(setOf("radio"), balance.refs().keys)
    }

    // ------------------------------------------------------------------ the primary audio

    @Test
    fun theFirstPrimaryHeardIsTheReference() {
        val balance = settled(-14f)
        near(0f, balance.play(10_000, music = -14f, video = -22f), 0.1f)
        near(-22f, balance.primaryRef()!!, 0.3f)
    }

    @Test
    fun aQuieterVideoTakesTheMusicDownWithItByPartOfTheDifference() {
        val balance = settled(-14f)
        balance.play(10_000, music = -14f, video = -20f)
        // 10 dB quieter: the music follows by 7.
        near(-7f, balance.play(60_000, music = -14f, video = -30f))
    }

    @Test
    fun aLouderVideoLetsTheMusicUpWithinALimit() {
        val balance = settled(-14f)
        balance.play(10_000, music = -14f, video = -24f)
        near(4.2f, balance.play(60_000, music = -14f, video = -18f))
        near(MusicBalance.MAX_LIFT_DB, balance.play(60_000, music = -14f, video = -4f))
    }

    @Test
    fun thePausesInSpeechAreNotAQuieterVideo() {
        val balance = settled(-14f)
        balance.play(10_000, music = -14f, video = -20f)
        // Two seconds of room tone, or of nothing, between sentences.
        near(0f, balance.play(2_000, music = -14f, video = -45f), 0.2f)
        near(0f, balance.play(2_000, music = -14f, video = null), 0.2f)
        near(0f, balance.play(3_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun withTheVideoGoneTheMusicDriftsBackToWhereItWas() {
        val balance = settled(-14f)
        balance.play(10_000, music = -14f, video = -20f)
        balance.play(60_000, music = -14f, video = -30f)
        // Paused for a moment: stays down. Gone for minutes: back.
        near(-7f, balance.play(10_000, music = -14f, video = null))
        near(0f, balance.play(180_000, music = -14f, video = null))
    }

    @Test
    fun withoutAnyPrimaryOnlyTheSongsAreEvenedOut() {
        val balance = settled(-14f)
        near(-6f, balance.play(5_000, music = -8f, video = null))
        assertNull(balance.primaryRef())
    }

    @Test
    fun theWholeBalanceTurnedOnAgainLearnsThePrimaryAnew() {
        val balance = settled(-14f)
        balance.play(10_000, music = -14f, video = -20f)
        balance.resetPrimary()
        assertNull(balance.primaryRef())
        near(0f, balance.play(20_000, music = -14f, video = -32f), 0.1f)
    }

    // ------------------------------------------------------------------ odds and ends

    @Test
    fun levelsAddAsPowers() {
        assertEquals(-20f, MusicBalance.sum(-20f, null)!!, 0f)
        assertEquals(-17f, MusicBalance.sum(-20f, -20f)!!, 0.02f)
        assertEquals(-20f, MusicBalance.sum(-20f, -60f)!!, 0.01f)
        assertNull(MusicBalance.sum(null, null))
    }

    @Test
    fun whatIsWorthSavingIsFlagged() {
        val balance = MusicBalance()
        assertFalse(balance.changed)
        balance.play(MusicBalance.CALIBRATE_MS + 1_000, music = -12f, video = -20f)
        assertTrue(balance.changed)
        assertEquals(1, balance.summary().count { it.startsWith("music:") })
    }
}
