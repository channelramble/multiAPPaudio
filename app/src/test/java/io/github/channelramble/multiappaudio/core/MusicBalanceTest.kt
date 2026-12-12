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

    /** Plays like [play], and returns the lowest and the highest the music was held at meanwhile (its own level for none). */
    private fun MusicBalance.range(ms: Long, music: Float?, video: Float? = null, own: Float = 0f): Pair<Float, Float> {
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        repeat((ms / step).toInt()) {
            now += step
            val gain = step(now, mapOf("music" to MusicBalance.Sound(music, own)), video)["music"] ?: own
            low = minOf(low, gain)
            high = maxOf(high, gain)
        }
        return low to high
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
    fun aQuieterSongComesUpOverAMinuteOrTwoTheFirstTime() {
        val balance = held()
        // The next track, never heard before, 6 dB quieter all the way through: 4 dB a minute.
        balance.trackChanged("music", "next", known = null)
        // Not at all in its first half minute, which may be its intro,
        near(-14f, balance.play(30_000, music = -20f, video = -20f), 0.2f)
        // then 4 dB a minute, as far as it is quieter.
        near(-12f, balance.play(30_000, music = -20f, video = -20f), 0.7f)
        near(-8f, balance.play(90_000, music = -20f, video = -20f), 0.7f)
    }

    @Test
    fun aQuietBreakInASongIsNotTurnedUp() {
        val balance = held()
        // A break of a few seconds, 20 dB down: the song comes back as loud as it was.
        near(-14f, balance.play(4_000, music = -34f, video = -20f), 0.3f)
        near(-14f, balance.play(2_000, music = -14f, video = -20f), 0.3f)
    }

    /** A song with a long quiet intro, two loud parts and a break between them, under a talk at -19 dB. */
    private fun MusicBalance.song(drop: Float = -11f, each: (String, Float?) -> Unit = { _, _ -> }) {
        each("intro", play(40_000, music = drop - 11f, video = -19f))
        each("first drop", play(70_000, music = drop, video = -19f))
        each("break", play(40_000, music = drop - 7f, video = -19f))
        each("second drop", play(60_000, music = drop, video = -19f))
        each("ending", play(20_000, music = drop - 9f, video = -19f))
    }

    @Test
    fun aSongIsHeldByItsLoudPartsAllTheWayThrough() {
        val balance = MusicBalance(offsets = mapOf("music" to 7f))
        balance.play(2_000, music = -22f)
        val at = HashMap<String, Float?>()
        balance.song { part, gain -> at[part] = gain }
        // 7 dB under the talk's -19, less the drop's own -11: 15 dB down, about 18%.
        near(-15f, at["first drop"], 0.5f)
        // The break and the ending are 7 and 9 dB quieter. They stay quieter: turned up by
        // that much, the music would be at 40 and 50% just before the drop comes back.
        near(-15f, at["break"], 1f)
        near(-15f, at["second drop"], 0.5f)
        near(-15f, at["ending"], 1f)
    }

    @Test
    fun aTrackNothingIsKnownOfIsTakenToGetAsLoudAsMostMusic() {
        // The balance is new to it and it starts on a quiet intro: not turned up for that.
        val balance = MusicBalance()
        near(usual, balance.play(5_000, music = -26f, video = -20f), 0.5f)
        // Its loud part, louder than most: down with it.
        near(usual - 4f, balance.play(5_000, music = -10f, video = -20f), 0.5f)
    }

    @Test
    fun aSongHeardBeforeIsHeldFromItsFirstSecond() {
        val balance = MusicBalance(offsets = mapOf("music" to 7f))
        balance.play(2_000, music = -22f)
        assertNull(balance.trackChanged("music", "a", known = null))
        balance.song()
        // The next track begins: what was learned of this one comes back to be kept.
        val learned = balance.trackChanged("music", "b", known = null)!!
        assertEquals("a", learned.key)
        near(-11f, learned.loudDb, 0.6f)
        assertTrue("230 s of it: that is how loud it gets", learned.whole)
        balance.play(30_000, music = -16f, video = -19f, pkg = "music")
        // The first one again, known now: through its quiet intro it is where its drops
        // will need it, not turned up into them.
        balance.trackChanged("music", "a", known = learned.loudDb)
        near(-15f, balance.play(3_000, music = -22f, video = -19f), 0.8f)
        near(-15f, balance.play(37_000, music = -22f, video = -19f), 0.8f)
        near(-15f, balance.play(20_000, music = -11f, video = -19f), 0.6f)
    }

    @Test
    fun aKnownQuieterSongIsUpWithinSecondsNotMinutes() {
        val balance = held()
        // Known from before to get no louder than -20 dB: up 1.5 dB a second, 6 dB in four.
        balance.trackChanged("music", "quiet one", known = -20f)
        near(-8f, balance.play(6_000, music = -20f, video = -20f), 0.6f)
    }

    @Test
    fun theSameTrackNamedAgainIsNotANewOne() {
        val balance = MusicBalance(offsets = mapOf("music" to 7f))
        balance.trackChanged("music", "a", known = null)
        balance.play(2_000, music = -22f)
        balance.song()
        assertNull("its app only said it again", balance.trackChanged("music", "a", known = null))
        near(-11f, balance.trackSoFar("music")!!.loudDb, 0.6f)
    }

    @Test
    fun aSongSkippedInItsIntroIsNotTakenForAQuietSong() {
        val balance = MusicBalance(offsets = mapOf("music" to 7f))
        // Four minutes long, says its app; skipped after 45 s of its intro.
        balance.trackChanged("music", "a", known = null, lengthMs = 240_000)
        balance.play(45_000, music = -22f, video = -19f)
        val heard = balance.trackChanged("music", "b", known = null)!!
        near(-22f, heard.loudDb, 0.6f)
        assertFalse("it gets at least that loud, no more is known", heard.whole)
        // Heard through: now it is known.
        balance.trackChanged("music", "a", known = null, lengthMs = 240_000)
        balance.song()
        assertTrue(balance.trackChanged("music", "c", known = null)!!.whole)
    }

    @Test
    fun withoutALengthATrackIsKnownAfterAFewMinutesOfIt() {
        val balance = held()
        balance.trackChanged("music", "a", known = null)
        balance.play(100_000, music = -14f, video = -20f)
        assertFalse(balance.trackSoFar("music")!!.whole)
        balance.play(60_000, music = -14f, video = -20f)
        assertTrue(balance.trackSoFar("music")!!.whole)
    }

    @Test
    fun whatWasKnownOfATrackOnlyStandsForItsFirstMinute() {
        // A station that plays under one name all day, remembered from a loud hour.
        val balance = held()
        balance.trackChanged("music", "station", known = -8f)
        near(-20f, balance.play(50_000, music = -18f, video = -20f), 0.5f)
        // What plays now is 10 dB quieter, and stays so: it comes up, slowly.
        val later = balance.play(120_000, music = -18f, video = -20f)!!
        assertTrue("on its way up: $later", later > -16f)
    }

    @Test
    fun anUnknownTrackAfterAKnownQuietOneDoesNotStartTurnedUp() {
        val balance = held()
        balance.trackChanged("music", "quiet one", known = -24f)
        balance.play(20_000, music = -24f, video = -20f)
        // The next is new. Held as if it got as loud as this app's music mostly does (-14),
        // not as if it were as quiet as the last: 10 dB less far up.
        balance.trackChanged("music", "new one", known = null)
        near(-14f, balance.play(3_000, music = -14f, video = -20f), 0.6f)
    }

    @Test
    fun onlyATrackHeardThroughSaysHowLoudThisAppsMusicGets() {
        val balance = held()
        // Three tracks skipped 40 s into their quiet intros (four minutes long, their app says),
        for (name in listOf("a", "b", "c")) {
            balance.trackChanged("music", name, known = null, lengthMs = 240_000)
            balance.play(40_000, music = -26f, video = -20f)
        }
        // a quiet one that is known, and then one that isn't: it starts held as if it got
        // as loud as most music does, not as quiet as three intros.
        balance.trackChanged("music", "quiet one", known = -24f)
        balance.play(20_000, music = -24f, video = -20f)
        balance.trackChanged("music", "new one", known = null)
        near(-14f, balance.play(400, music = -14f, video = -20f), 0.6f)
    }

    @Test
    fun whatIsKnownOfALongTrackStandsForMostOfIt() {
        val balance = held()
        // Five minutes long, its app says, and known to get to -8 dB: through an intro of
        // nearly three minutes it is where its loud part will need it.
        balance.trackChanged("music", "long one", known = -8f, lengthMs = 300_000)
        near(-20f, balance.play(170_000, music = -18f, video = -20f), 0.5f)
    }

    @Test
    fun shortPiecesWithSilencesBetweenAreNotTracks() {
        val balance = held()
        balance.play(60_000, music = -14f, video = -20f)
        // Pieces of 20 s, 6 dB quieter, with a second of silence between them, from an app
        // that doesn't say what it plays: not a new track each, which would never get past
        // its first half minute. The music comes up for them after a while.
        repeat(9) {
            balance.play(1_000, music = null, video = -20f)
            balance.play(20_000, music = -20f, video = -20f)
        }
        assertTrue("on its way up: ${balance.held("music")}", balance.held("music")!! > -12f)
    }

    @Test
    fun anAppThatNoLongerSaysWhatItPlaysIsNotHeldToItsLastTrack() {
        val balance = MusicBalance(offsets = mapOf("music" to 7f))
        balance.trackChanged("music", "a", known = null)
        balance.song()
        // Its media session is gone. What was heard of the track is kept,
        val heard = balance.trackChanged("music", null, known = null)!!
        assertEquals("a", heard.key)
        // nothing later is counted as that track's,
        balance.play(40_000, music = -16f, video = -19f)
        assertNull(balance.trackSoFar("music"))
        // and a silence is the next track again.
        balance.play(1_000, music = null, video = -19f)
        assertTrue(balance.play(90_000, music = -20f, video = -19f)!! > -13f)
    }

    @Test
    fun anAbsurdMemoryIsNotGoneBy() {
        val balance = held()
        balance.trackChanged("music", "a", known = Float.NaN)
        near(-14f, balance.play(5_000, music = -14f, video = -20f), 0.3f)
        balance.trackChanged("music", "b", known = 40f)
        assertTrue(balance.play(5_000, music = -14f, video = -20f)!! >= MusicBalance.MIN_GAIN_DB)
    }

    @Test
    fun aTrackBarelyHeardIsNotRemembered() {
        val balance = held()
        balance.trackChanged("music", "a", known = null)
        balance.play(20_000, music = -14f, video = -20f)
        assertNull(balance.trackSoFar("music"))
        assertNull(balance.trackChanged("music", "b", known = null))
    }

    @Test
    fun aSilenceIsTheNextTrackForAnAppThatDoesntSay() {
        val balance = held()
        balance.play(60_000, music = -14f, video = -20f)
        // Without the silence, the last minute's loud parts keep the estimate where it is:
        near(-14f, balance.play(30_000, music = -20f, video = -20f), 0.2f)
        // after a second of silence the next song is judged by itself, and comes up (slowly).
        balance.play(1_000, music = null, video = -20f)
        assertTrue(balance.play(90_000, music = -20f, video = -20f)!! > -11f)
    }

    @Test
    fun aPauseOfTheMusicIsNotASilenceBetweenTracks() {
        val balance = held()
        balance.play(60_000, music = -14f, video = -20f)
        pass(30_000) // paused: no steps
        near(-14f, balance.play(30_000, music = -20f, video = -20f), 0.2f)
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
        near(-14f - MusicBalance.EARLY_DROP_DB, balance.play(MusicBalance.EARLY_MS - 1_000, music = -14f, video = -30f), 0.3f)
        // and all of it once it has gone on like that.
        near(-24f, balance.play(8_000, music = -14f, video = -30f), 1f)
        near(-24f, balance.play(20_000, music = -14f, video = -30f))
    }

    @Test
    fun soundAfterALongSilenceIsFoundQuicklyToo() {
        val balance = held()
        balance.play(MusicBalance.REACQUIRE_GAP_MS + 1_000, music = -14f)
        near(-14f - MusicBalance.EARLY_DROP_DB, balance.play(MusicBalance.EARLY_MS - 1_000, music = -14f, video = -30f), 0.3f)
        near(-24f, balance.play(8_000, music = -14f, video = -30f), 1f)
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
    fun theQuietBeforeAVideosFirstWordChangesNothing() {
        val balance = held()
        balance.play(60_000, music = -14f)
        pass(600_000)
        // Five seconds of the room before anyone speaks: the music goes where it was last
        // held, and waits there,
        near(-14f, balance.play(5_000, music = -14f, video = -50f), 0.1f)
        // and the first word finds it in its place, not a way down that it has to come back from.
        near(-14f, balance.play(1_000, music = -14f, video = -20f), 0.3f)
        near(-14f, balance.play(5_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun aVideosLoudFirstWordIsNotHowLoudItIs() {
        val balance = held()
        balance.play(10_000, music = -14f)
        balance.primaryStarted()
        // It plays on with a word 5 dB louder than the rest of it, for a second:
        balance.play(1_000, music = -14f, video = -15f)
        // two seconds on, the music is where it was, not a good dB above for the next quarter minute.
        near(-14f, balance.play(2_000, music = -14f, video = -20f), 0.8f)
    }

    @Test
    fun aLouderSongSinceTheVideoPausedIsNotHeldToTheLastOnesPlace() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f))
        // A quiet song, known, under a video: held 8 dB under it, nearly at its own level.
        balance.trackChanged("music", "quiet", known = -24f)
        balance.play(2_000, music = -24f)
        near(-4f, balance.play(20_000, music = -24f, video = -20f), 0.5f)
        // The video stops, the music comes back up, and a loud song begins.
        balance.play(40_000, music = -24f)
        balance.trackChanged("music", "loud", known = -10f)
        assertNull(balance.play(10_000, music = -10f))
        // The video plays on: the music is where the loud song belongs within a moment, not
        // where the quiet one was held (14 dB above that), nor 6 dB under there for seconds.
        balance.primaryStarted()
        near(-18f, balance.play(600, music = -10f, video = -20f), 0.5f)
        near(-18f, balance.play(3_000, music = -10f, video = -20f), 0.5f)
    }

    @Test
    fun aPlayerThatGivesNoSoundFreezesNothing() {
        val balance = held()
        // The video is paused; another player starts and gives no sound (a video on mute).
        // A louder song is taken down all the same.
        balance.primaryStarted()
        near(-22f, balance.play(8_000, music = -6f))
    }

    @Test
    fun aQuieterVideoNobodyAnnouncedIsBelievedSooner() {
        val balance = held()
        // In the same player, with no word of it (after an advertisement, say): a voice
        // 15 dB quieter, up and down as a voice goes.
        repeat(12) {
            balance.play(600, music = -14f, video = -32f)
            balance.play(400, music = -14f, video = -44f)
        }
        // Twelve seconds on the music is most of the way under it; it used to be a third of the way.
        val after = balance.held("music")!!
        assertTrue("most of the way under it: $after", after < -21f)
    }

    @Test
    fun aRoomWithNobodySpeakingIsNotAQuieterVideo() {
        val balance = held()
        // Ten seconds of a noisy room, 12 dB under the voice and standing still: followed
        // as slowly as ever, so that a long pause isn't a quieter video.
        val after = balance.play(10_000, music = -14f, video = -32f)!!
        assertTrue("part of the way: $after", after > -20.5f)
    }

    @Test
    fun aFaintRoomWithNobodySpeakingIsAsGoodAsSilence() {
        val balance = held()
        // The speaker stops; the room, at -50 dB, plays on. The music stays where it is
        // (but for the one step in which the wait ends),
        near(-14f, balance.play(20_000, music = -14f, video = -50f), 0.5f)
        // and is in its place when the speaker goes on.
        near(-14f, balance.play(3_000, music = -14f, video = -20f), 0.5f)
        // A minute of nothing but the room: the music comes back up, as after any silence,
        assertNull(balance.play(60_000, music = -14f, video = -50f))
        // and goes under the next word.
        near(-14f, balance.play(2_000, music = -14f, video = -20f), 1f)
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
        // A video that is very faint and goes up and down as a voice does. Faint counts as
        // -45 dB at the least: 8 under it, the music's -14 off: -39.
        repeat(120) {
            balance.play(600, music = -14f, video = -54f)
            balance.play(400, music = -14f, video = -64f)
        }
        near(-39f, balance.held("music"), 0.6f)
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
        // A song known to be quiet, still on its way up when its meter is new.
        balance.trackChanged("music", "quiet one", known = -24f)
        val before = balance.play(2_000, music = -24f, video = -20f)!!
        assertTrue("on its way: $before", before in -13.9f..-10f)
        val after = balance.play(200, music = null, video = -20f, measured = false)!!
        assertTrue("a small step at most: $before -> $after", after - before <= 0.5f)
        // Measured and silent, nobody hears it move: it is there at once.
        near(-4f, balance.play(200, music = null, video = -20f), 0.3f)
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
    fun aShortSoundDuringTheHoldDoesNotStartItAnew() {
        val balance = held()
        // The video has stopped. Twenty seconds on, another app makes a sound of a second:
        near(-14f, balance.play(20_000, music = -14f), 0.1f)
        balance.play(1_000, music = -14f, video = -20f)
        // the music is held for what was left of the half minute, not for another one.
        balance.play(12_000, music = -14f)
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
        // A much louder one, an hour later: neither the old one's loudness nor where the
        // music was under it says anything about it. The music goes where this one puts it.
        pass(3_600_000)
        near(-4f, balance.play(600, music = -14f, video = -10f), 0.5f)
        near(-4f, balance.play(8_000, music = -14f, video = -10f), 0.5f)
    }

    @Test
    fun aMuchQuieterVideoLongAfterTheLastIsNotHeldToItsLoudness() {
        // A loud video, then the music alone for an hour, then a quiet podcast.
        val balance = MusicBalance(offsets = mapOf("music" to 4.5f))
        balance.play(2_000, music = -14f)
        balance.play(40_000, music = -14f, video = -8f)
        balance.play(60_000, music = -14f)
        pass(3_600_000)
        // Its right place: -30 - 4.5 + 14. Held to the old video's loudness it was at -2.5
        // dB, and then -8.5, for three seconds.
        balance.play(600, music = -14f, video = -30f)
        val early = balance.play(2_000, music = -14f, video = -30f)!!
        assertTrue("at $early", early < -16f)
        near(-20.5f, balance.play(5_000, music = -14f, video = -30f), 0.5f)
    }

    @Test
    fun theSameVideoAfterAShortBreakStartsFromItsLoudness() {
        val balance = held()
        balance.play(60_000, music = -14f)
        pass(600_000)
        // Ten minutes on, the same video again, its first readings low as its meter fills:
        // within the half hour its loudness from before goes, and the music stays in its place.
        balance.play(400, music = -14f, video = -40f)
        var lowest = 0f
        repeat(15) { lowest = minOf(lowest, balance.play(200, music = -14f, video = -20f)!!) }
        assertTrue("dipped to $lowest", lowest > -15f)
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
    fun anAppAsLoudAsTheVideoAtItsOwnLevelIsTakenDownWithoutTheWait() {
        val balance = MusicBalance()
        val own = -2f // 80%: at -16 dB it is 4 dB over a video at -20
        balance.play(2_000, music = -14f, own = own)
        // No relation there that anyone could have meant: it doesn't play over the video
        // for ten seconds while that is found out.
        near(usual, balance.play(4_000, music = -14f, video = -20f, own = own), 0.5f)
        assertEquals(MusicBalance.DEFAULT_OFFSET_DB, balance.offsets().getValue("music"), 0.01f)
        // One that is a little under the video already may be where its user wants it:
        // that takes the ten seconds to say.
        val under = MusicBalance()
        under.play(2_000, music = -14f, own = -8f)
        assertNull(under.play(8_000, music = -14f, video = -20f, own = -8f))
        assertNull(under.offsets()["music"])
    }

    @Test
    fun onceTheOtherAppsPlayerIsGoneTheMusicIsBackSooner() {
        val balance = held()
        balance.play(5_000, music = -14f) // the video has stopped
        // Its player is gone, not paused: nothing is about to play on.
        balance.primaryGone()
        near(-14f, balance.play(4_000, music = -14f), 0.01f)
        // Ten seconds after its last sound the music is on its way back up,
        val up = balance.play(3_000, music = -14f)
        assertTrue("at $up", up == null || up > -13f)
        assertNull(balance.play(10_000, music = -14f))
        // where a paused one keeps it down for the half minute.
        now = 10_000L
        val paused = held()
        near(-14f, paused.play(25_000, music = -14f), 0.01f)
        // A short sound is still held for no longer than it lasted.
        now = 10_000L
        val blip = MusicBalance(offsets = mapOf("music" to 8f))
        blip.play(2_000, music = -14f)
        blip.play(1_000, music = -14f, video = -20f)
        blip.primaryGone()
        assertNull(blip.play(12_000, music = -14f))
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
    fun aLevelSetByHandIsMeasuredOverTenSecondsOfBoth() {
        val balance = held()
        balance.changed = false
        // The video gets 3 dB louder, and the user moves the music right then: the estimate
        // of how loud the video is has barely begun to follow.
        balance.play(400, music = -14f, video = -17f)
        balance.setByHand("music", -6f)
        // How far under that is, is an offset at once, by how far the hand moved it ...
        near(0f, balance.offsets().getValue("music"), 0.3f)
        assertTrue(balance.changed)
        // ... but five seconds are too few to say it for good: it stays where it was put,
        near(-6f, balance.play(5_000, music = -14f, video = -17f), 0.01f)
        near(0f, balance.offsets().getValue("music"), 0.3f)
        // and ten will do: the louder video's -17 less the music's -14 at -6, near enough.
        near(-6f, balance.play(5_200, music = -14f, video = -17f), 0.1f)
        assertTrue(balance.offsets().getValue("music") > 1.2f)
        // From then on it follows the video as ever, and has little left to follow.
        near(-6f, balance.play(60_000, music = -14f, video = -17f), 1.5f)
        near(3f, balance.offsets().getValue("music"), 1.5f)
    }

    @Test
    fun aLevelSetByHandStaysWhenTheTrackTurnsOutQuieter() {
        val balance = held()
        // A quiet track that isn't known: held as if it got as loud as most music does.
        balance.trackChanged("music", "quiet one", known = null)
        near(-14f, balance.play(5_000, music = -24f, video = -20f), 0.3f)
        // The user wants more of it,
        balance.setByHand("music", -6f)
        // and it stays where they put it while the engine finds out how quiet the track is:
        // it used to creep up to its own level within a minute.
        near(-6f, balance.play(60_000, music = -24f, video = -20f), 0.3f)
        near(-6f, balance.play(140_000, music = -24f, video = -20f), 0.3f)
        // What that comes to is saved as it settles, not with every step.
        balance.changed = false
        balance.play(1_000, music = -24f, video = -20f)
        assertFalse(balance.changed)
        // The next track is as far under the video as they put that one: -24 dB at -6 is
        // 10 under the video's -20, so one that gets to -12 dB is held at -18.
        balance.trackChanged("music", "next", known = -12f)
        near(-18f, balance.play(5_000, music = -12f, video = -20f), 1f)
    }

    @Test
    fun aLevelSetByHandCanBeWellAboveAQuietVideo() {
        val balance = MusicBalance()
        balance.trackChanged("music", "loud", known = -10f)
        balance.play(2_000, music = -10f)
        near(-24.5f, balance.play(20_000, music = -10f, video = -30f), 0.3f)
        // 60%, which is 16 dB above the video: it is the user's to say.
        balance.setByHand("music", -4.4f)
        near(-4.4f, balance.play(20_000, music = -10f, video = -30f), 0.1f)
        near(-15.6f, balance.offsets().getValue("music"), 0.3f)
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
    fun aLevelSetByHandIsHowFarUnderAtOnceAsWellAsItCanBeTold() {
        val balance = held()
        balance.changed = false
        pass(10_000) // the music is paused
        balance.setByHand("music", -20f) // 6 dB further down than it was held
        near(14f, balance.offsets().getValue("music"), 0.3f)
        assertTrue(balance.changed)
        // Nothing plays again before everything is let go: what the hand said isn't lost.
        balance.releaseAll()
        near(14f, balance.offsets().getValue("music"), 0.3f)
    }

    @Test
    fun aDragThatEndsInMuteLeavesHowFarUnderAsItWas() {
        val balance = held()
        balance.beginHand("music")
        // Down through 25%, 10% and 3%, each for a step or two, as a drag goes.
        for (gain in listOf(-12f, -20f, -30f)) {
            balance.setByHand("music", gain)
            balance.play(400, music = -14f, video = -20f)
        }
        near(24f, balance.offsets().getValue("music"), 0.5f)
        // And on to nothing, which mutes it: how far under is what it was before the drag.
        balance.changed = false
        balance.undoHand("music")
        assertEquals(8f, balance.offsets().getValue("music"), 0.01f)
        assertTrue(balance.changed)
        balance.play(2_000, music = -14f, video = -20f, own = AppVolumes.MIN_DB)
        // Unmuted with the mute button, it is where it was held, not at 3%.
        near(-14f, balance.play(400, music = -14f, video = -20f), 0.5f)
    }

    @Test
    fun aDragThatComesBackToWhereItBeganChangesNothing() {
        val balance = held()
        val before = balance.held("music")!!
        balance.beginHand("music")
        balance.setByHand("music", -30f)
        balance.play(400, music = -14f, video = -20f)
        balance.undoHand("music")
        assertEquals(8f, balance.offsets().getValue("music"), 0.01f)
        assertEquals("at once, not at the pace it comes up by itself", before, balance.held("music")!!, 0.01f)
        near(-14f, balance.play(2_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun turnedUpForNowItIsBackInItsPlaceWhenTheVideoPlaysOn() {
        val balance = held()
        balance.play(5_000, music = -14f) // the video is paused
        balance.changed = false
        balance.beginHand("music")
        balance.setForNow("music", -6f)
        assertEquals(-6f, balance.held("music")!!, 0.01f)
        near(-6f, balance.play(10_000, music = -14f), 0.01f)
        assertEquals("how far under hasn't changed", 8f, balance.offsets().getValue("music"), 0.01f)
        assertFalse(balance.changed)
        assertEquals("where it starts under the next video hasn't either", -14f, balance.last().getValue("music"), 0.5f)
        // The video plays on: the music is back under it within a second.
        near(-14f, balance.play(1_000, music = -14f, video = -20f))
        near(-14f, balance.play(10_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun turnedUpForNowItIsLetGoWithTheRestWhenTheVideoStaysAway() {
        val balance = held()
        balance.play(5_000, music = -14f)
        balance.setForNow("music", -6f)
        near(-6f, balance.play(20_000, music = -14f), 0.01f)
        // Half a minute after the video's last sound it comes up to its own level, as ever.
        assertNull(balance.play(15_000, music = -14f))
    }

    @Test
    fun aDragUpThatFirstWentDownLeavesHowFarUnderAsItWas() {
        val balance = held()
        balance.play(5_000, music = -14f) // the video is paused
        balance.beginHand("music")
        balance.setByHand("music", -20f) // down first: how far under
        balance.play(400, music = -14f)
        near(14f, balance.offsets().getValue("music"), 0.3f)
        balance.undoHand("music") // then up past where it began: for now
        balance.setForNow("music", -6f)
        assertEquals(8f, balance.offsets().getValue("music"), 0.01f)
        near(-6f, balance.play(2_000, music = -14f), 0.01f)
    }

    @Test
    fun aLevelSetUnderATrackTakenToBeLouderThanItIsStaysWhereItWasPut() {
        // A talk at -19 over a track never heard, whose loud parts are at -22: it is taken to
        // get as loud as most music (-14), and held by that.
        val balance = MusicBalance()
        balance.play(2_000, music = -22f)
        near(-9.5f, balance.play(10_000, music = -22f, video = -19f))
        // Too quiet that way: the user puts it at 60%.
        balance.setByHand("music", -4.4f)
        // The track goes on showing how quiet it is. The level the user chose stays ...
        for (minute in 1..4) near(-4.4f, balance.play(60_000, music = -22f, video = -19f), 0.3f)
        // ... and the offset is what that level means against the track as it is
        // (-19 + 21.5 + 4.4), not the one that would let every later track play 7 dB louder.
        near(6.9f, balance.offsets().getValue("music"), 0.5f)
    }

    @Test
    fun aLevelSetUnderATrackThatHasShownHowLoudItIsMovesWithTheTrack() {
        val balance = held()
        balance.setByHand("music", -10f)
        balance.play(10_000, music = -14f, video = -20f)
        near(4f, balance.offsets().getValue("music"), 0.3f)
        // A long quiet stretch of the same track, until it counts as how loud the track is
        // now: that is the track getting quieter, not a wrong guess. The offset stays.
        balance.play(900_000, music = -24f, video = -20f)
        near(4f, balance.offsets().getValue("music"), 0.3f)
    }

    @Test
    fun theHandWinsOverAnyDistance() {
        // A quiet video (-30) and loud music (-10): 60% is 15.6 dB over the video.
        val balance = MusicBalance()
        balance.play(2_000, music = -10f)
        balance.play(10_000, music = -10f, video = -30f)
        balance.setByHand("music", -4.4f)
        near(-4.4f, balance.play(10_000, music = -10f, video = -30f), 0.1f)
        near(-15.6f, balance.offsets().getValue("music"), 0.3f)
        // Also over the faintest sound there is.
        val faint = MusicBalance()
        faint.play(2_000, music = -10f)
        faint.play(10_000, music = -10f, video = -50f)
        faint.setByHand("music", -4.4f)
        near(-4.4f, faint.play(10_000, music = -10f, video = -50f), 0.1f)
    }

    @Test
    fun aLevelSetInAVideosFirstSecondsStaysWhereItWasPut() {
        val balance = held()
        assertNull(balance.play(40_000, music = -14f))
        // The next video opens quietly, and the user moves the music right then.
        balance.primaryStarted()
        balance.play(1_000, music = -14f, video = -28f)
        balance.setByHand("music", -10f)
        // How loud the video is, is still being found: the music doesn't follow that around.
        var worst = 0f
        repeat(100) { worst = maxOf(worst, abs(-10f - balance.play(200, music = -14f, video = -20f)!!)) }
        assertTrue("moved $worst dB from where it was put", worst < 0.3f)
        // The video's -20 less the music's -14 at -10.
        near(4f, balance.offsets().getValue("music"), 0.5f)
    }

    // ------------------------------------------------------------------ from the second review

    @Test
    fun aPauseInAVideosFirstSecondsDoesNotTakeTheMusicDown() {
        val balance = held()
        balance.play(10_000, music = -14f) // paused
        balance.primaryStarted(resumed = true)
        // It plays on: two seconds of speech, a second of pause, speech again.
        val (low1, _) = balance.range(2_000, music = -14f, video = -20f)
        val (low2, _) = balance.range(1_000, music = -14f, video = -50f)
        val (low3, _) = balance.range(5_000, music = -14f, video = -20f)
        // Followed, that pause left the music 13 dB too quiet for ten seconds.
        assertTrue("dipped to ${minOf(low1, low2, low3)}", minOf(low1, low2, low3) > -15f)
        near(-14f, balance.play(1_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun aQuieterVideoIsStillFoundInItsFirstSeconds() {
        val balance = held()
        balance.play(10_000, music = -14f)
        balance.primaryStarted()
        // 12 dB quieter, and staying so: believed a second and a half on, not taken for a pause,
        // within 1.5 dB of its place in seven seconds, and in it soon after.
        balance.play(1_000, music = -14f, video = -32f)
        near(-26f, balance.play(6_000, music = -14f, video = -32f), 1.5f)
        near(-26f, balance.play(20_000, music = -14f, video = -32f), 0.5f)
    }

    @Test
    fun aVideoThatResumesKeepsItsHoldWhenItIsPausedAgain() {
        val balance = held() // the video has played for 40 s
        balance.play(25_000, music = -14f) // paused for 25 s: still held
        balance.primaryStarted(resumed = true)
        balance.play(2_000, music = -14f, video = -20f) // played on for 2 s
        // Paused again: held for the half minute a pause is given, not for what was left of it.
        near(-14f, balance.play(25_000, music = -14f), 0.01f)
        assertNull(balance.play(15_000, music = -14f))
        // Another sound, from another player, in the same place: only what was left.
        now = 10_000L
        val blip = held()
        blip.play(25_000, music = -14f)
        blip.primaryStarted(resumed = false)
        blip.play(2_000, music = -14f, video = -20f)
        val rising = blip.play(9_000, music = -14f)!!
        assertTrue("on its way up within seconds: $rising", rising > -13f)
        assertNull(blip.play(8_000, music = -14f))
    }

    @Test
    fun aRoomWithNobodySpeakingIsNoNewVideoWhenTheSpeakerIsBack() {
        val balance = held()
        balance.play(10_000, music = -14f, video = -50f) // the room, for ten seconds
        // The speaker is back with a loud word: the same video, not one to be found anew in
        // its first seconds, where the estimate would follow that word up at once.
        val (low, _) = balance.range(600, music = -14f, video = -12f)
        val (low2, _) = balance.range(5_000, music = -14f, video = -20f)
        assertTrue("dipped to ${minOf(low, low2)}", minOf(low, low2) > -15.5f)
    }

    @Test
    fun aLevelSetWhenItWasUpOnlyForNowIsMeasuredFromWhereItBelongs() {
        val balance = held()
        balance.play(5_000, music = -14f) // the video is paused
        balance.setForNow("music", -6f)
        balance.play(2_000, music = -14f)
        // Later, under where it belongs: 2 dB further under, not 10 (measured from -6).
        balance.setByHand("music", -16f)
        near(10f, balance.offsets().getValue("music"), 0.3f)
        assertEquals(-16f, balance.belongs("music")!!, 0.01f)
        // And while it was up for now, where it belonged was where it was held under the video.
        balance.setForNow("music", -6f)
        assertEquals(-16f, balance.belongs("music")!!, 0.01f)
    }

    @Test
    fun aLevelSetWhileItIsHeldAtItsOwnLevelIsMeasuredFromWhereItWasAimed() {
        // A loud video (-6) over quiet music (-14): it belongs 3.5 dB above its own level, and
        // is held at that level, short of where it was aimed.
        val balance = MusicBalance(offsets = mapOf("music" to 4.5f))
        balance.play(2_000, music = -14f)
        near(0f, balance.play(20_000, music = -14f, video = -6f), 0.1f)
        balance.setByHand("music", -6f)
        // 9.5 dB under where it was aimed: offset 14, not 10.5.
        near(14f, balance.offsets().getValue("music"), 0.3f)
    }

    @Test
    fun aLevelSetByHandIsNotToldFromTheFirstSecondsOfAResume() {
        val balance = held()
        balance.setByHand("music", -10f)
        balance.play(9_000, music = -14f, video = -20f)
        balance.play(6_000, music = -14f) // paused
        balance.primaryStarted(resumed = true)
        // It plays on; its first readings are low, as its meter fills.
        balance.play(400, music = -14f, video = -40f)
        balance.play(10_000, music = -14f, video = -20f)
        // The video's -20 less the music's -14 at -10: told from the video as it is.
        near(4f, balance.offsets().getValue("music"), 0.3f)
        near(-10f, balance.play(1_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun aTrackThatEndsSoonAfterTheHandSetItsLevelLeavesAllItShowedInTheOffset() {
        // A talk at -19 over a track never heard, whose loud parts are at -22: it is taken to
        // get as loud as most music (-14) at first.
        val balance = MusicBalance()
        balance.trackChanged("music", "one", known = null)
        balance.play(2_000, music = -22f)
        balance.play(10_000, music = -22f, video = -19f)
        balance.setByHand("music", -4.4f)
        balance.play(78_000, music = -22f, video = -19f)
        // It ends at 90 s, long before the estimate has come all the way down at 4 dB a minute.
        balance.trackChanged("music", "two", known = null)
        // The offset is what the hand's level means against the track as it showed itself:
        // -19 + 21.5 + 4.4.
        near(6.9f, balance.offsets().getValue("music"), 0.5f)
    }

    @Test
    fun turnedDownByHandItIsNotDecidedForInAVideosFirstSeconds() {
        val balance = MusicBalance()
        val own = -20f // 10%
        balance.play(2_000, music = -14f, own = own)
        // A video at -20 opens with a long pause: in its first seconds it seemed quieter than
        // the music even at 10%, which isn't so.
        balance.play(600, music = -14f, video = -20f, own = own)
        balance.play(1_500, music = -14f, video = -45f, own = own)
        balance.play(15_000, music = -14f, video = -20f, own = own)
        // So its relation is kept: at 10% it plays at -34, 14 dB under the video, and that is
        // its offset, not the usual distance.
        near(14f, balance.offsets().getValue("music"), 0.5f)
    }

    @Test
    fun aGestureUndoneAfterTheLevelChoiceChangedIsWhereTheChoicePutsIt() {
        val balance = held()
        balance.beginHand("music")
        balance.setByHand("music", -20f)
        balance.down = 4f // Low, chosen meanwhile
        balance.undoHand("music")
        assertEquals(-18f, balance.held("music")!!, 0.01f)
        assertEquals(8f, balance.offsets().getValue("music"), 0.01f)
    }

    @Test
    fun aPrimeThatCameToNothingDoesNotMakeASoundOnTheWayUpHoldTheMusic() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f))
        balance.play(2_000, music = -14f)
        balance.prime(listOf("music"))
        // Nothing sounds over it: let go after the moment it is given, on its way up.
        balance.play(4_000, music = -14f)
        // A sound of a second meanwhile: held for a moment, not for half a minute.
        balance.play(1_000, music = -14f, video = -20f)
        assertNull(balance.play(12_000, music = -14f))
    }

    // ------------------------------------------------------------------ how loud the music stays

    @Test
    fun aLowerAimHoldsEverySongThatMuchFurtherUnder() {
        val balance = MusicBalance(down = 4f)
        balance.play(2_000, music = -14f)
        near(usual - 4f, balance.play(20_000, music = -14f, video = -20f), 0.3f)
        // The same logic, only aiming lower: a louder song is taken down from there.
        near(usual - 4f - 8f, balance.play(5_000, music = -6f, video = -20f))
        // The offset is the app's own, as ever: nothing of the aim is in it.
        assertEquals(MusicBalance.DEFAULT_OFFSET_DB, balance.offsets().getValue("music"), 0.01f)
    }

    @Test
    fun aChangeOfAimIsThereAtOnce() {
        val balance = held()
        val before = balance.held("music")!!
        balance.changed = false
        balance.down = 10f
        // Before the next step even: nothing has to be heard for it.
        assertEquals(before - 10f, balance.held("music")!!, 0.01f)
        near(before - 10f, balance.play(400, music = -14f, video = -20f), 0.3f)
        // Back up is the user's doing too: at once, not at the pace the music comes up by itself.
        balance.down = 0f
        near(before, balance.play(200, music = -14f, video = -20f), 0.3f)
        assertEquals("the app's own offset is no part of it", 8f, balance.offsets().getValue("music"), 0.01f)
        assertFalse(balance.changed)
    }

    @Test
    fun aChangeOfAimLeavesTheMusicOnItsWayBackUpAlone() {
        val balance = held()
        balance.play(31_000, music = -14f) // the video is over: on its way back up
        val rising = balance.held("music")!!
        balance.down = 10f // Lowest, chosen now
        assertEquals("not taken down with nothing over it", rising, balance.held("music")!!, 0.01f)
        // It goes on up; under the next video it is held at Lowest's place.
        assertNull(balance.play(10_000, music = -14f))
        near(-24f, balance.play(3_000, music = -14f, video = -20f), 0.5f)
    }

    @Test
    fun aLevelSetByHandKeepsItsDistanceFromTheOthersWhenTheAimChanges() {
        val balance = MusicBalance(offsets = mapOf("music" to 8f), down = 4f)
        balance.play(2_000, music = -14f)
        near(-18f, balance.play(40_000, music = -14f, video = -20f), 0.3f)
        // The user wants this app at -10 under Low: 8 dB higher than it would be held.
        balance.setByHand("music", -10f)
        near(-10f, balance.play(12_000, music = -14f, video = -20f), 0.1f)
        // So its own offset is 0 (where 8 was): with Low's 4 dB that makes the 4 it is at.
        near(0f, balance.offsets().getValue("music"), 0.3f)
        // Back at Normal it is 4 dB higher again, still 8 dB over where any other app would be.
        balance.down = 0f
        near(-6f, balance.play(400, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun aRestartedHelperStartsWithTheAimItHad() {
        // Held at -18 under Low when the helper stopped: that is where it starts, not 4 dB
        // further down for the aim being "set" again.
        val balance = MusicBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -18f), held = setOf("music"), down = 4f)
        assertEquals(-18f, balance.held("music")!!, 0.01f)
        balance.down = 4f
        assertEquals(-18f, balance.held("music")!!, 0.01f)
        near(-18f, balance.play(10_000, music = -14f, video = -20f), 0.3f)
    }

    @Test
    fun withALowerAimItIsStillNeverAboveItsOwnLevel() {
        // The slider's loud end: 3 dB closer to the video than Normal.
        val balance = MusicBalance(down = -3f)
        balance.play(2_000, music = -30f)
        val gain = balance.play(20_000, music = -30f, video = -20f)
        assertTrue("at $gain", gain == null || gain <= 0f)
        // And an aim that is no number, or beyond any slider, is one within its limits.
        balance.down = Float.NaN
        assertEquals(0f, balance.down, 0f)
        balance.down = 500f
        assertEquals(MusicBalance.MAX_DOWN_DB, balance.down, 0f)
    }

    @Test
    fun anAppTurnedDownByHandBeforehandKeepsItsRelationUnderALowerAimToo() {
        val balance = MusicBalance(down = 10f)
        val own = -10.5f // 30%: 6.5 dB under the video, by the user's own hand
        balance.play(2_000, music = -14f, own = own)
        assertNull(balance.play(8_000, music = -14f, video = -18f, own = own))
        near(own, balance.play(8_000, music = -14f, video = -18f, own = own), 0.01f)
        // Kept where it is: its offset is what that comes to from Lowest.
        near(-3.5f, balance.offsets().getValue("music"), 0.3f)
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
        assertTrue(lines[0], lines[0].startsWith("music: loudness -14.0 dB, this track's loud parts -13.5 dB over "))
        assertTrue(lines[0], lines[0].endsWith(", held 8.0 dB under the rest, at -14.0 dB"))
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
