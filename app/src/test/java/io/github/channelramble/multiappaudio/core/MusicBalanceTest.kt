package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MusicBalanceTest {

    private var now = 10_000L
    private val step = 200L

    /**
     * Plays [music] (the background app's sound; its own level is [own]) under [video] for
     * [ms], and returns where the music is held at the end: null for its own level.
     */
    private fun MusicBalance.play(
        ms: Long, music: Float?, video: Float? = null, own: Float = 0f, pkg: String = "music", measured: Boolean = true,
    ): Float? {
        var gain: Float? = null
        repeat((ms / step).toInt()) {
            now += step
            gain = step(now, mapOf(pkg to MusicBalance.Sound(music, own, measured)), video)[pkg]
        }
        return gain
    }

    /** Time passes with no step: nothing plays, or the helper isn't running. */
    private fun pass(ms: Long) {
        now += ms
    }

    private fun near(expected: Float, actual: Float?, within: Float = 0.5f) {
        assertNotNull("expected about $expected, got its own level", actual)
        assertTrue("expected about $expected, got $actual", abs(expected - actual!!) <= within)
    }

    /** Where music at -14 dB is held under a video at -20 dB when nobody has said how far under. */
    private val usual = -20f - MusicBalance.DEFAULT_OFFSET_DB + 14f

    /** Music at -14 dB held under a video at -20 dB for a while, 8 dB under it: at -14 dB. */
    private fun held(): MusicBalance = MusicBalance(offsets = mapOf("music" to 8f)).also {
        it.play(2_000, music = -14f)
        it.play(40_000, music = -14f, video = -20f)
    }

    // ------------------------------------------------------------------ alone

    @Test
    fun aloneItPlaysAtItsOwnLevel() {
        val balance = MusicBalance()
        assertNull(balance.play(60_000, music = -14f))
        assertNull(balance.play(10_000, music = -6f))
        assertFalse(balance.busy)
        assertEquals(emptyMap<String, Float>(), balance.holds())
        assertEquals("nothing learned that is worth saving", emptyMap<String, Float>(), balance.offsets())
        assertFalse(balance.changed)
    }

    @Test
    fun soundTooFaintToBeAnythingIsNothing() {
        val balance = MusicBalance()
        balance.play(2_000, music = -14f)
        assertNull(balance.play(10_000, music = -14f, video = -70f))
        assertFalse(balance.busy)
    }

    // ------------------------------------------------------------------ under something

    @Test
    fun aVideoStartsAndTheMusicDipsUnderItWithinASecond() {
        val balance = MusicBalance()
        balance.play(5_000, music = -14f)
        // The usual distance under the video's -20, less the music's own -14.
        val soon = balance.play(1_000, music = -14f, video = -20f)
        near(usual, soon, 1f)
        near(usual, balance.play(10_000, music = -14f, video = -20f), 0.2f)
        assertTrue(balance.busy)
        assertEquals(mapOf("music" to MusicBalance.DEFAULT_OFFSET_DB), balance.offsets())
        assertTrue("an offset to save", balance.changed)
    }

    @Test
    fun onItsWayDownTheStepsAreToComeSooner() {
        val balance = MusicBalance()
        balance.play(2_000, music = -14f)
        balance.play(200, music = -14f, video = -20f)
        assertTrue(balance.hurry)
        balance.play(5_000, music = -14f, video = -20f)
        assertFalse(balance.hurry)
    }

    @Test
    fun aLouderSongIsTakenDownWithinAboutASecond() {
        val balance = held()
        // 8 dB louder: most of it gone after a second, all of it soon after.
        assertTrue(balance.play(1_000, music = -6f, video = -20f)!! < -19f)
        near(-22f, balance.play(3_000, music = -6f, video = -20f))
    }

    @Test
    fun aQuieterSongComesUpSlowly() {
        val balance = held()
        val soon = balance.play(5_000, music = -20f, video = -20f)!!
        assertTrue("not a jump: $soon", soon in -13.5f..-11f)
        near(-8f, balance.play(90_000, music = -20f, video = -20f))
    }

    @Test
    fun aQuietBreakInASongIsNotTurnedUp() {
        val balance = held()
        // A break of a few seconds, 20 dB down: the song comes back as loud as it was.
        near(-14f, balance.play(4_000, music = -34f, video = -20f), 0.3f)
        near(-14f, balance.play(2_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun betweenSongsNothingMoves() {
        val balance = held()
        near(-14f, balance.play(8_000, music = null, video = -20f), 0.1f)
        near(-14f, balance.play(8_000, music = -90f, video = -20f), 0.1f)
    }

    @Test
    fun theMusicGoesDownWithAQuieterVideo() {
        val balance = held()
        // The next video is 10 dB quieter: so is the music under it, after a while.
        val soon = balance.play(3_000, music = -14f, video = -30f)!!
        assertTrue("not at once: $soon", soon > -19f)
        near(-24f, balance.play(60_000, music = -14f, video = -30f))
    }

    @Test
    fun theMusicComesUpWithALouderVideoButNeverAboveItsOwnLevel() {
        val balance = held()
        near(-8f, balance.play(60_000, music = -14f, video = -14f))
        // A video so loud that 8 dB under it is louder than the music is: its own level, no more.
        near(0f, balance.play(60_000, music = -14f, video = -2f), 0.01f)
        assertEquals(0f, balance.held("music")!!, 0.01f)
    }

    @Test
    fun aNewQuieterVideoIsFoundWithinSeconds() {
        val balance = held()
        // The next one starts right away, 10 dB quieter: the music is well on its way
        // under it after a few seconds, not after half a minute.
        balance.primaryStarted()
        near(-14f, balance.play(400, music = -14f, video = -30f), 0.1f) // its first moment proves nothing
        // For its first seconds, which may only be its quiet beginning, part of the way,
        near(-14f - MusicBalance.EARLY_DROP_DB, balance.play(3_000, music = -14f, video = -30f), 0.3f)
        // and all of it once it has gone on like that.
        near(-24f, balance.play(MusicBalance.EARLY_MS, music = -14f, video = -30f), 1f)
        near(-24f, balance.play(20_000, music = -14f, video = -30f))
    }

    @Test
    fun soundAfterALongSilenceIsFoundQuicklyToo() {
        val balance = held()
        balance.play(MusicBalance.REACQUIRE_GAP_MS + 1_000, music = -14f)
        near(-14f - MusicBalance.EARLY_DROP_DB, balance.play(3_000, music = -14f, video = -30f), 0.3f)
        near(-24f, balance.play(MusicBalance.EARLY_MS, music = -14f, video = -30f), 1f)
    }

    @Test
    fun aQuietFirstSecondDoesNotTakeTheMusicAway() {
        val balance = held()
        balance.play(60_000, music = -14f)
        pass(600_000)
        // The next video opens on a second of room tone before the first word. Without a
        // limit the music would be taken 25 dB down at once, and be ten seconds coming back.
        val quiet = balance.play(1_000, music = -14f, video = -50f)!!
        assertTrue("no further than a little under where it was last held: $quiet", quiet >= -14f - MusicBalance.EARLY_DROP_DB - 0.1f)
        near(-14f, balance.play(5_000, music = -14f, video = -20f), 1f)
    }

    @Test
    fun aVideosFirstMomentDoesNotTakeTheMusicPastWhereItWasLastHeld() {
        val balance = held()
        balance.play(60_000, music = -14f)
        pass(600_000)
        // The same video again; its first readings are of a meter that is still filling.
        val first = balance.play(400, music = -14f, video = -40f)!!
        assertTrue("on its way to where it was, no further: $first", first >= -14.05f)
        near(-14f, balance.play(3_000, music = -14f, video = -20f), 0.5f)
    }

    @Test
    fun theVeryFirstTimeAQuietBeginningIsLimitedToo() {
        val balance = MusicBalance()
        balance.play(2_000, music = -14f)
        val quiet = balance.play(1_000, music = -14f, video = -50f)!!
        assertTrue("$quiet", quiet >= -MusicBalance.FIRST_ANCHOR_DB - MusicBalance.EARLY_DROP_DB - 0.1f)
    }

    @Test
    fun aPauseBetweenSentencesIsNotAQuieterVideo() {
        val balance = held()
        // Speech: two seconds on, a second of nothing but the room, for a minute.
        repeat(20) {
            balance.play(2_000, music = -14f, video = -20f)
            balance.play(1_000, music = -14f, video = -50f)
        }
        near(-14f, balance.held("music"), 1f)
    }

    @Test
    fun aVeryFaintVideoDoesNotTakeTheMusicToNothing() {
        val balance = held()
        // Faint counts as -45 dB at the least: 8 under it, the music's -14 off: -39.
        near(-39f, balance.play(120_000, music = -14f, video = -60f), 0.6f)
        assertTrue(balance.play(60_000, music = -6f, video = -60f)!! >= MusicBalance.MIN_GAIN_DB)
    }

    @Test
    fun itIsNeverPlayedLouderThanItsOwnLevel() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f))
        balance.play(2_000, music = -14f, own = -20f)
        // 8 under the video would be -14 dB of gain; its own level is -20.
        near(-20f, balance.play(20_000, music = -14f, video = -20f, own = -20f), 0.01f)
        // A louder song is still taken down from there.
        near(-26f, balance.play(5_000, music = -2f, video = -20f, own = -20f))
    }

    @Test
    fun aMutedAppIsKeptWhereItWouldBeHeld() {
        val balance = held()
        // A much louder song plays while it is muted: nobody hears it, and it is where it
        // belongs for when it is unmuted.
        near(-26f, balance.play(10_000, music = -2f, video = -20f, own = AppVolumes.MIN_DB), 0.3f)
        // It isn't kept held once the video is long gone.
        assertNull(balance.play(40_000, music = -2f, own = AppVolumes.MIN_DB))
        assertFalse(balance.busy)
    }

    @Test
    fun unmutedUnderAVideoItIsUnderItAlready() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f))
        // Muted before the video began, and through its beginning.
        balance.play(2_000, music = -14f, own = AppVolumes.MIN_DB)
        near(-14f, balance.play(5_000, music = -14f, video = -20f, own = AppVolumes.MIN_DB), 0.3f)
        // Unmuted: no moment at its own level first.
        near(-14f, balance.play(200, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun aMutedAppThatWasNeverHeldIsNotDecidedFor() {
        // How far under it belongs may yet be what the user had set by hand: not while muted.
        val balance = MusicBalance()
        assertNull(balance.play(20_000, music = -14f, video = -20f, own = AppVolumes.MIN_DB))
        assertEquals(emptyMap<String, Float>(), balance.offsets())
    }

    @Test
    fun whileItIsNotMeasuredItDoesNotJumpUp() {
        val balance = held()
        // A quiet song, still on its way up when the track changes and its meter is new.
        val before = balance.play(2_000, music = -24f, video = -20f)!!
        val after = balance.play(200, music = null, video = -20f, measured = false)!!
        assertTrue("a small step at most: $before -> $after", after - before <= 0.5f)
        // Measured and silent, nobody hears it move.
        val silent = held()
        silent.play(15_000, music = -24f, video = -20f)
        val lagging = silent.held("music")!!
        assertTrue(silent.play(200, music = null, video = -20f)!! >= lagging)
    }

    @Test
    fun anAppThatCantBeMeasuredIsNotTakenDown() {
        val balance = MusicBalance()
        assertNull(balance.play(20_000, music = null, video = -20f))
        assertFalse(balance.busy)
    }

    @Test
    fun aVideoThatStartsBetweenSongsFindsTheMusicUnderItAlready() {
        val balance = held()
        balance.play(60_000, music = null)
        assertNull("let go long ago", balance.held("music"))
        // Nothing sounds on the music's side as the video starts: it is put there, not slid.
        near(-14f, balance.play(1_000, music = null, video = -20f), 0.5f)
    }

    @Test
    fun twoBackgroundAppsAreEachHeldByTheirOwnSound() {
        val balance = MusicBalance()
        repeat(100) {
            now += step
            balance.step(
                now, mapOf("music" to MusicBalance.Sound(-14f, 0f), "radio" to MusicBalance.Sound(-8f, 0f)), -20f,
            )
        }
        near(usual, balance.held("music"), 0.3f)
        near(usual - 6f, balance.held("radio"), 0.3f)
    }

    // ------------------------------------------------------------------ and back

    @Test
    fun aVideoPausedForAMomentChangesNothing() {
        val balance = held()
        near(-14f, balance.play(20_000, music = -14f), 0.1f)
        near(-14f, balance.play(5_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun aLouderSongWhileTheVideoIsPausedIsStillTakenDown() {
        val balance = held()
        near(-22f, balance.play(8_000, music = -6f))
    }

    @Test
    fun halfAMinuteAfterTheVideoTheMusicComesBackGently() {
        val balance = held()
        near(-14f, balance.play(29_000, music = -14f), 0.1f)
        // 2 dB a second from there.
        near(-8f, balance.play(4_000, music = -14f), 1f)
        assertNull(balance.play(5_000, music = -14f))
        assertFalse(balance.busy)
        assertEquals("how far under it is held is kept", 8f, balance.offsets().getValue("music"), 0.01f)
    }

    @Test
    fun aShortSoundDoesNotKeepTheMusicDownForLong() {
        val balance = MusicBalance()
        balance.play(2_000, music = -14f)
        // A second of something: the music dips,
        assertNotNull(balance.play(1_000, music = -14f, video = -20f))
        // and is on its way back a few seconds later, not half a minute.
        balance.play(MusicBalance.MIN_HOLD_MS, music = -14f)
        assertNull(balance.play(8_000, music = -14f))
    }

    @Test
    fun soundOfTenSecondsHoldsItForTenSeconds() {
        val balance = MusicBalance()
        balance.play(2_000, music = -14f)
        balance.play(10_000, music = -14f, video = -20f)
        near(usual, balance.play(9_000, music = -14f), 0.2f)
        assertNull(balance.play(10_000, music = -14f))
    }

    @Test
    fun theNextVideoIsFoundAnew() {
        val balance = held()
        balance.play(60_000, music = -14f)
        // A much louder one, an hour later: not measured against the old one's loudness.
        pass(3_600_000)
        near(-4f, balance.play(4_000, music = -14f, video = -10f), 1f)
    }

    @Test
    fun anAppThatOnlyWaitsDoesNotMakeAShortSoundALongOne() {
        // Two background apps chosen; only the music plays. The radio is put where it was
        // last held while the other app sounds, as it would be, but it never plays.
        val balance = MusicBalance(offsets = mapOf("music" to 8f, "radio" to 8f), last = mapOf("radio" to -12f))
        balance.play(2_000, music = -14f)
        balance.prime(listOf("radio"))
        assertNotNull(balance.play(1_000, music = -14f, video = -20f))
        balance.prime(listOf("radio"))
        balance.play(MusicBalance.MIN_HOLD_MS, music = -14f)
        assertNull("back within seconds, not half a minute", balance.play(8_000, music = -14f))
    }

    @Test
    fun anAppThatStartsUnderALongPlayingVideoIsHeldLikeOne() {
        val balance = held()
        balance.play(60_000, music = -14f)
        pass(600_000)
        balance.prime(listOf("music"))
        // It has only played under the video for two seconds when the video pauses,
        balance.play(2_000, music = -14f, video = -20f)
        // but the video had been going for long: no passing sound.
        near(-14f, balance.play(20_000, music = -14f), 0.3f)
    }

    @Test
    fun anAppThatPlaysInBurstsIsLetGoAllTheSame() {
        // Held when the other app turned out silent; it plays two seconds at a time.
        val balance = MusicBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f), held = setOf("music"))
        repeat(8) {
            balance.play(2_000, music = -14f)
            pass(10_000)
        }
        assertNull(balance.held("music"))
    }

    @Test
    fun whatDoesntPlayIsLetGoWithTheRest() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f, "radio" to 8f), last = mapOf("radio" to -12f))
        balance.prime(listOf("radio"))
        assertEquals(-12f, balance.held("radio")!!, 0.01f)
        // Only the music plays, alone: the radio that was waiting is let go too.
        balance.play(5_000, music = -14f)
        assertNull(balance.held("radio"))
        assertFalse(balance.busy)
    }

    // ------------------------------------------------------------------ turned down by hand before

    @Test
    fun anAppTurnedDownByHandBeforehandKeepsThatRelation() {
        val balance = MusicBalance()
        val own = -10.5f // 30%
        balance.play(2_000, music = -14f, own = own)
        // Nothing moves while it finds out: the user's level is the user's.
        assertNull(balance.play(8_000, music = -14f, video = -18f, own = own))
        near(own, balance.play(8_000, music = -14f, video = -18f, own = own), 0.01f)
        // The video's -18, less the music's -14 at -10.5: 6.5 dB under it.
        near(6.5f, balance.offsets().getValue("music"), 0.3f)
        assertTrue(balance.changed)
        // From then on a louder song is taken down from there.
        near(own - 8f, balance.play(5_000, music = -6f, video = -18f, own = own))
    }

    @Test
    fun anAppBarelyTurnedDownIsHeldLikeAnyOther() {
        val balance = MusicBalance()
        val own = -2f // 80%: louder than the video still
        balance.play(2_000, music = -14f, own = own)
        near(usual, balance.play(20_000, music = -14f, video = -20f, own = own), 0.3f)
        assertEquals(MusicBalance.DEFAULT_OFFSET_DB, balance.offsets().getValue("music"), 0.01f)
    }

    @Test
    fun aLevelChangedWhileItFindsOutIsTheOneThatCounts() {
        val balance = MusicBalance()
        balance.play(2_000, music = -14f, own = -6f)
        balance.play(5_000, music = -14f, video = -18f, own = -6f)
        // The user turns it down further in the meantime.
        balance.play(10_000, music = -14f, video = -18f, own = -12f)
        near(8f, balance.offsets().getValue("music"), 0.3f)
    }

    // ------------------------------------------------------------------ set by hand while held

    @Test
    fun whereTheUserPutsItIsHowFarUnderItStays() {
        val balance = held()
        balance.changed = false
        balance.setByHand("music", -6f)
        assertEquals("at once", -6f, balance.held("music")!!, 0.01f)
        near(-6f, balance.play(10_000, music = -14f, video = -20f), 0.1f)
        // The video's -20 less the music's -14 at -6: level with it.
        near(0f, balance.offsets().getValue("music"), 0.3f)
        assertTrue(balance.changed)
        // A louder song is held to that from now on.
        near(-14f, balance.play(5_000, music = -6f, video = -20f))
    }

    @Test
    fun setByHandWhileItIsPausedItWaitsThereUntilBothCanBeHeard() {
        val balance = held()
        pass(10_000) // the music is paused
        balance.setByHand("music", -20f)
        assertEquals(-20f, balance.held("music")!!, 0.01f)
        // Back on: it starts where it was put, and that becomes how far under it stays.
        near(-20f, balance.play(600, music = -14f, video = -20f), 0.01f)
        near(-20f, balance.play(10_000, music = -14f, video = -20f), 0.1f)
        near(14f, balance.offsets().getValue("music"), 0.3f)
    }

    @Test
    fun backToTheUsualDistanceAtOnce() {
        val balance = MusicBalance(offsets = mapOf("music" to 20f))
        balance.play(2_000, music = -14f)
        near(-26f, balance.play(20_000, music = -14f, video = -20f))
        balance.changed = false
        balance.resetOffset("music")
        assertTrue(balance.changed)
        // Up all the way in one step: the user asked for it.
        near(usual, balance.play(200, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun letGoByHandItStaysAtItsOwnLevelUntilTheVideoIsHeardAgain() {
        val balance = held()
        // The video has stopped; the user pulls the music back up.
        balance.play(5_000, music = -14f)
        balance.release("music")
        assertNull(balance.held("music"))
        assertFalse(balance.busy)
        // Not taken down again while the video stays silent,
        assertNull(balance.play(10_000, music = -14f))
        // but under it again as soon as it plays on.
        near(-14f, balance.play(2_000, music = -14f, video = -20f), 0.5f)
    }

    // ------------------------------------------------------------------ before its first sound

    @Test
    fun anAppThatDoesntPlayWaitsWhereItWasLastHeld() {
        val balance = held()
        balance.play(60_000, music = -14f)
        assertNull(balance.held("music"))
        pass(600_000)
        // A video plays; the music doesn't yet.
        balance.prime(listOf("music"))
        near(-14f, balance.held("music"), 0.1f)
        // Its first song starts there, and stays there once the video is heard.
        near(-14f, balance.play(400, music = -14f, video = -20f), 0.1f)
        near(-14f, balance.play(10_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun anAppNeverHeldHasNowhereToWait() {
        val balance = MusicBalance()
        balance.prime(listOf("music"))
        assertNull(balance.held("music"))
    }

    @Test
    fun whenTheOtherAppTurnsOutSilentItIsLetGoAfterAMoment() {
        val balance = held()
        balance.play(60_000, music = -14f)
        pass(600_000)
        balance.prime(listOf("music"))
        // The other app plays, but nothing comes out of it (a video on mute).
        near(-14f, balance.play(MusicBalance.GRACE_MS - 200, music = -14f), 0.1f)
        assertNull(balance.play(10_000, music = -14f))
    }

    @Test
    fun aRestartedHelperHoldsItWhereItWas() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f), held = setOf("music"))
        assertEquals(-14f, balance.held("music")!!, 0.01f)
        assertTrue(balance.busy)
        near(-14f, balance.play(600, music = -14f, video = -20f), 0.1f)
        near(-14f, balance.play(10_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun aRestartedHelperLetsGoWhatNothingPlaysOver() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f), held = setOf("music"))
        assertNull(balance.play(15_000, music = -14f))
    }

    @Test
    fun whatWasNotHeldStartsAtItsOwnLevel() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f))
        assertNull(balance.held("music"))
        assertEquals(mapOf("music" to -14f), balance.last())
    }

    @Test
    fun whenTheBackgroundAppsChangeWhatWasHeardIsForgotten() {
        // The radio was what the music was held under; now the radio is a background app too.
        val balance = held()
        balance.forgetPrimary(now)
        near(-14f, balance.play(MusicBalance.GRACE_MS - 200, music = -14f), 0.1f)
        assertNull(balance.play(10_000, music = -14f))
        // With a video still playing it is heard again at once, and nothing moves.
        val other = held()
        other.forgetPrimary(now)
        near(-14f, other.play(3_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun letGoAltogether() {
        val balance = held()
        balance.releaseAll()
        assertFalse(balance.busy)
        assertNull(balance.play(5_000, music = -14f))
        near(-14f, balance.last().getValue("music"), 0.3f)
    }

    // ------------------------------------------------------------------ the rest

    @Test
    fun aLongGapBetweenStepsIsNotSmoothedOver() {
        val balance = held()
        pass(600_000)
        // The first step after it moves nothing by ten minutes' worth.
        near(-14f, balance.play(200, music = -14f, video = -20f), 0.1f)
    }

    @Test
    fun itSaysWhatItHolds() {
        val balance = held()
        val lines = balance.summary(now)
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].startsWith("music: loudness -14.0 dB, held 8.0 dB under the rest, at -14.0 dB"))
        assertTrue(lines[1], lines[1].startsWith("primary audio: loudness -20.0 dB, last heard 0 s ago"))
        assertTrue(MusicBalance().summary(now).single().contains("never heard"))
    }

    @Test
    fun whetherAnAppIsHeldUnderSomethingHeard() {
        val balance = held()
        assertTrue(balance.holding("music", now))
        // Through a pause in the video, for as long as it is held for it.
        balance.play(10_000, music = -14f)
        assertTrue(balance.holding("music", now))
        balance.play(21_000, music = -14f)
        assertFalse("on its way back up", balance.holding("music", now))
        // Put where it was before it has played under anything: a guess, so far.
        val guessed = held()
        guessed.play(60_000, music = -14f)
        pass(600_000)
        guessed.prime(listOf("music"))
        assertNotNull(guessed.held("music"))
        assertFalse(guessed.holding("music", now))
        assertFalse(MusicBalance().holding("music", now))
    }

    @Test
    fun setByHandAfterBeingLetGoItIsHeldAgain() {
        val balance = held()
        balance.play(5_000, music = -14f)
        balance.release("music")
        balance.setByHand("music", -10f)
        near(-10f, balance.play(2_000, music = -14f), 0.1f)
    }

    @Test
    fun whetherTheOtherAppWasJustHeard() {
        val balance = held()
        assertTrue(balance.heardWithin(now, 2_000))
        pass(3_000)
        assertFalse(balance.heardWithin(now, 2_000))
        assertFalse(MusicBalance().heardWithin(now, 2_000))
    }

    @Test
    fun soundsAddAsPowers() {
        assertNull(MusicBalance.sum(null, null))
        assertEquals(-20f, MusicBalance.sum(-20f, null)!!, 0.001f)
        assertEquals(-20f, MusicBalance.sum(null, -20f)!!, 0.001f)
        assertEquals(-17f, MusicBalance.sum(-20f, -20f)!!, 0.02f)
        assertEquals(-10f, MusicBalance.sum(-10f, -40f)!!, 0.01f)
    }
}
