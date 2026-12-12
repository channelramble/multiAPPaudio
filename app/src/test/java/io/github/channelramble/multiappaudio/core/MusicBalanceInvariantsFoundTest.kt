package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * What the invariant tests of Music balance found (PatchedBalanceInvariantsTest), each cut down to
 * a few lines.
 *
 * A test marked `@Ignore("defect: ...")` states what should happen and fails as the code stands:
 * take the mark off to see it, and leave it off once the defect is fixed. The others pass: they
 * show where a rule was stated too strongly at first, and what the code does there by design.
 */
class PatchedBalanceInvariantsFoundTest {

    private var now = 10_000L
    private val step = 200L

    /** Plays [music] under [video] for [ms] in steps of 200 ms; returns where the music is held at the end. */
    private fun PatchedBalance.play(ms: Long, music: Float?, video: Float? = null, own: Float = 0f, measured: Boolean = true): Float? {
        var gain: Float? = null
        repeat((ms / step).toInt()) {
            now += step
            gain = step(now, mapOf("music" to PatchedBalance.Sound(music, own, measured)), video)["music"]
        }
        return gain
    }

    /** The same, and returns the highest the music was held in that time (its own level where it wasn't held). */
    private fun PatchedBalance.highest(ms: Long, music: Float?, video: Float?, own: Float = 0f): Float {
        var highest = Float.NEGATIVE_INFINITY
        repeat((ms / step).toInt()) { highest = max(highest, play(step, music, video, own) ?: own) }
        return highest
    }

    private fun pass(ms: Long) {
        now += ms
    }

    private fun near(expected: Float, actual: Float?, within: Float = 0.5f) {
        assertNotNull("expected about $expected, got its own level", actual)
        assertTrue("expected about $expected, got $actual", abs(expected - actual!!) <= within)
    }

    /** Music at -14 dB held under a video at -20 dB for a while, 8 dB under it: at -14 dB. */
    private fun held(): PatchedBalance = PatchedBalance(offsets = mapOf("music" to 8f)).also {
        it.play(2_000, music = -14f)
        it.play(40_000, music = -14f, video = -20f)
    }

    // ------------------------------------------------------------------ a level set by hand

    /**
     * REPRODUCES: a level set by hand doesn't stay where it was put when the other app has only
     * just got louder. How far under the primary the hand's level is, is taken 1.5 s on
     * (SETTLE_MS) from a loudness that follows a louder primary over tens of seconds
     * (PRIMARY_RISE_MS); the music then goes up by all the estimate still had to go. Here 9.4 dB
     * above where it was put, within half a minute. Set 2 s after the change it is 8 dB, after
     * 6 s 5.4 dB, after 15 s 2.2 dB.
     */
    // @Ignore("defect: a level set by hand creeps up while the primary's loudness is still being found")
    @Test
    fun setByHandJustAfterTheVideoGotLouderItStaysWhereItWasPut() {
        val balance = held()
        balance.play(400, music = -14f, video = -10f) // the next video, or an advertisement: 10 dB louder
        balance.setByHand("music", -12f) // 25%
        assertEquals("where the user put it", -12f, balance.highest(60_000, music = -14f, video = -10f), 1f)
    }

    /**
     * REPRODUCES: the same from the music's side. A track that was never heard is taken to get
     * as loud as most music (USUAL_LOUD_DB) until it has proved quieter, at 4 dB a minute. A
     * level set by hand while it plays is measured against that guess, and creeps up as the
     * guess comes down: from the 25% the user chose to 100% (its own level) in three minutes.
     */
    // @Ignore("defect: a level set by hand during a quiet track that was never heard creeps up to the app's own level")
    @Test
    fun setByHandDuringAQuietTrackItStaysWhereItWasPut() {
        val balance = PatchedBalance()
        balance.play(2_000, music = -14f)
        balance.play(40_000, music = -14f, video = -20f)
        balance.trackChanged("music", "a quiet one", known = null)
        balance.play(5_000, music = -30f, video = -20f)
        balance.setByHand("music", -12f) // 25%
        assertEquals("where the user put it", -12f, balance.highest(300_000, music = -30f, video = -20f), 1f)
    }

    /**
     * REPRODUCES: a level set by hand in the first six seconds of the other app's sound
     * (EARLY_MS) drifts up and snaps back. For that long the music isn't taken more than
     * EARLY_DROP_DB under where it was held under the last one; that floor is from before the
     * hand moved it, and wins over the hand: from -30 dB up to -24 dB in four seconds, then
     * back down at once.
     */
    // @Ignore("defect: a level set by hand in a video's first seconds drifts up towards where the app was held before")
    @Test
    fun setByHandInAVideosFirstSecondsItStaysWhereItWasPut() {
        val balance = PatchedBalance(offsets = mapOf("music" to 8f))
        balance.play(2_000, music = -14f)
        balance.play(40_000, music = -14f, video = -10f) // held at -4 dB
        balance.play(60_000, music = -14f)
        pass(600_000)
        balance.play(2_000, music = -14f)
        balance.play(400, music = -14f, video = -10f) // the same video again
        balance.setByHand("music", -30f) // 3%
        assertEquals("where the user put it", -30f, balance.highest(8_000, music = -14f, video = -10f), 0.5f)
    }

    /**
     * REPRODUCES: near the bottom, the hand's level comes back up. An offset is kept under
     * MAX_OFFSET_DB (40), which is less than the hand can ask for: under a video at -20 dB a
     * quiet track (-30 dB) set to 1% or 2% goes back up to 3% (-30.5 dB), and stays there.
     * (At the other end, MIN_OFFSET_DB brings a level set high back down at once: a song at
     * -8 dB under a video at -35 dB can't be put above 18%. That way is the safe one.)
     */
    // @Ignore("defect: a level set by hand below what MAX_OFFSET_DB allows comes back up")
    @Test
    fun setByHandToOnePercentItStaysThere() {
        val balance = PatchedBalance()
        balance.play(2_000, music = -30f)
        balance.play(600_000, music = -30f, video = -20f)
        balance.setByHand("music", PatchedBalance.MIN_GAIN_DB) // 1%
        assertEquals("where the user put it", PatchedBalance.MIN_GAIN_DB, balance.highest(60_000, music = -30f, video = -20f), 0.5f)
    }

    // ------------------------------------------------------------------ held longer than it should be

    /**
     * REPRODUCES: a sound of a second holds the music for half a minute, where an app was once
     * primed and came back up by itself. prime() marks it ("primed"), so that the first sound of
     * a video that had been playing all along isn't taken for a passing one. The mark is only
     * taken off when the app is heard under something, or let go at once; not when it comes all
     * the way back up through the two-dB-a-second ramp. It then waits, for hours, for the next
     * sound of any length. (PatchedBalanceTest.aShortSoundDoesNotKeepTheMusicDownForLong, with a
     * prime before it.)
     */
    // @Ignore("defect: after prime() and a way back up, the next short sound holds the music for HOLD_MS")
    @Test
    fun aSoundOfASecondDoesNotHoldTheMusicForLongAfterItWasPrimedForNothing() {
        val balance = PatchedBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f))
        balance.prime(listOf("music")) // another app's player has started; nothing comes out of it
        balance.play(60_000, music = -14f) // held for a moment, then all the way back up
        assertNull(balance.held("music"))
        pass(600_000)
        balance.play(2_000, music = -14f)
        assertNotNull(balance.play(1_000, music = -14f, video = -20f)) // a sound of a second
        balance.play(PatchedBalance.MIN_HOLD_MS, music = -14f)
        assertNull("back within seconds, not half a minute", balance.play(8_000, music = -14f))
    }

    /**
     * REPRODUCES: an app that plays in short bursts is never let go. The moment something held
     * is given when steps begin (GRACE_MS) is given again at the first step of every burst for
     * as long as the last one hasn't run out, so with bursts less than GRACE_MS apart it never
     * does. (PatchedBalanceTest.anAppThatPlaysInBurstsIsLetGoAllTheSame has 10 s between them.)
     */
    // @Ignore("defect: with bursts of steps 2 to 3 s apart the moment of grace is given again every time, and the app is never let go")
    @Test
    fun anAppThatPlaysInBurstsAFewSecondsApartIsLetGoAllTheSame() {
        val balance = PatchedBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f), held = setOf("music"))
        repeat(700) { // half an hour
            balance.play(400, music = -14f)
            pass(2_200)
        }
        assertNull(balance.held("music"))
    }

    /**
     * REPRODUCES: the same for bursts of a single step, however far apart. The way back up only
     * counts the time between two steps of one run (MAX_STEP_MS), and the first step of a run
     * stands for none.
     */
    // @Ignore("defect: an app that plays for one step at a time is never let go")
    @Test
    fun anAppThatPlaysForAMomentAtATimeIsLetGoAllTheSame() {
        val balance = PatchedBalance(offsets = mapOf("music" to 8f), last = mapOf("music" to -14f), held = setOf("music"))
        repeat(180) { // half an hour
            balance.play(200, music = -14f)
            pass(9_800)
        }
        assertNull(balance.held("music"))
    }

    /**
     * REPRODUCES: for an app that doesn't name its tracks, one loud moment holds it down for
     * good if a silence comes at least every half minute (spoken word with pauses, a station
     * with gaps). Each silence of TRACK_GAP_MS is taken for a new track, a track proves nothing
     * for its first INTRO_S seconds, and the estimate only comes down after those. So it never
     * comes down: 12 dB too quiet an hour later, where an app that names its tracks, or one
     * with no silences, is back after three to four minutes.
     */
    // @Ignore("defect: with a silence every half minute or less, an unnamed app's loudness never comes down again")
    @Test
    fun withSilencesInItAnAppThatDoesNotNameItsTracksComesBackUpToo() {
        val balance = held()
        balance.play(3_000, music = 0f, video = -20f) // a jingle, a shout
        repeat(170) { // an hour
            balance.play(20_000, music = -14f, video = -20f)
            balance.play(1_000, music = null, video = -20f)
        }
        near(-14f, balance.held("music"), 1f)
    }

    /** The same hour with its tracks named, or with no silence in it: back where it belongs. */
    @Test
    fun namedOrWithoutSilencesItDoesComeBackUp() {
        val named = held()
        named.trackChanged("music", "a book", known = null)
        named.play(3_000, music = 0f, video = -20f)
        repeat(170) {
            named.play(20_000, music = -14f, video = -20f)
            named.play(1_000, music = null, video = -20f)
        }
        near(-14f, named.held("music"), 1f)
        now = 10_000L
        val unbroken = held()
        unbroken.play(3_000, music = 0f, video = -20f)
        near(-14f, unbroken.play(3_600_000, music = -14f, video = -20f), 1f)
    }

    // ------------------------------------------------------------------ too loud for a moment

    /**
     * REPRODUCES: an app that was paused on its way back up starts too loud under the next
     * video. prime() only puts an app where it was last held when it isn't held at all; one
     * that stopped half way up stays there (the helper lets everything go 30 s after the last
     * sound of anything, so this is the video that starts within those), and then "waits where
     * it is" through the video's first half second: 6.4 dB too loud for 0.6 s here.
     */
    // @Ignore("defect: prime() leaves an app that was paused on its way back up where it is")
    @Test
    fun pausedOnItsWayBackUpItStartsWhereItWasLastHeldUnderTheNextVideo() {
        val balance = held()
        balance.play(30_000, music = -14f) // the video has stopped
        balance.play(3_000, music = -14f) // the music is on its way back up, and is paused there
        pass(20_000)
        balance.primaryStarted() // a video starts
        balance.prime(listOf("music"))
        near(-14f, balance.held("music"), 0.1f)
        near(-14f, balance.play(200, music = -14f, video = -20f), 0.5f)
    }

    // ------------------------------------------------------------------ small things

    /**
     * REPRODUCES: a track at full scale is said to get half a dB louder than sound can be.
     * Readings from 0 dB up are counted in a step of their own, and a step is known by its
     * middle. TrackMemory brings it back to 0, so nothing comes of it.
     */
    // @Ignore("defect: trackSoFar and trackChanged can return a loudness of +0.5 dB")
    @Test
    fun whatIsLearnedOfATrackIsNoLouderThanFullScale() {
        val balance = PatchedBalance()
        balance.trackChanged("music", "a loud one", known = null)
        balance.play(40_000, music = 0f)
        assertTrue("${balance.trackSoFar("music")!!.loudDb}", balance.trackSoFar("music")!!.loudDb <= 0f)
    }

    /**
     * REPRODUCES: a distance of exactly 6 dB that came of a level set by hand is taken for the
     * first test builds' starting offset at the next start of the helper, and replaced. It
     * takes round numbers like these to hit it; no real sound will.
     */
    // @Ignore("defect: an offset of exactly 6 dB doesn't survive a restart")
    @Test
    fun anOffsetOfExactlySixIsKeptAcrossARestart() {
        val balance = PatchedBalance()
        balance.play(2_000, music = -14f)
        balance.play(60_000, music = -14f, video = -8f)
        balance.setByHand("music", 0f)
        balance.play(2_000, music = -14f, video = -8f)
        assertEquals(mapOf("music" to 6f), balance.offsets())
        assertEquals(balance.offsets(), PatchedBalance(balance.offsets(), balance.last(), balance.holds().keys).offsets())
    }

    // ------------------------------------------------------------------ hostile input

    /**
     * REPRODUCES: hostile values are kept, and sane input meets them later. Random sequences
     * with NaN, infinities and absurd numbers among the levels, gains and saved values (the
     * clock left alone), then releaseAll(), then sane input only: in about a quarter of the
     * sequences something that is no number is still stored or returned afterwards: where an
     * app was last held (which is saved), its offset (saved too), its loudness, or where it
     * is held. Nothing else was found to break; the tests below show one way in each. With the
     * values turned away where they come in (the constructor, a step's readings and own
     * levels, setByHand) every sequence is clean.
     */
    // @Ignore("defect: NaN and infinities among readings, own levels, gains set by hand and saved values are kept, and come back out")
    @Test
    fun afterHostileValuesSaneInputBreaksNoRule() {
        for (seed in 0L until 600) {
            val r = java.util.Random(seed)
            val gen = BalanceGen(r, wild = true, clocks = false)
            val start = gen.start()
            val hostile = gen.ops(50 + r.nextInt(200)).filter { it !is Op.Restart }
            gen.wild = false
            val sane = List(300) { Op.Step(200, null, gen.pkgs.map { Op.Play(it, -20f) }) } + gen.ops(600).filter { it !is Op.Restart }
            try {
                val run = BalanceRun(start, strict = false)
                hostile.forEach(run::apply)
                run.apply(Op.ReleaseAll)
                run.strict = true
                sane.forEach(run::apply)
            } catch (b: Broken) {
                throw AssertionError("seed $seed, after ${hostile.size} hostile calls: ${b.rule}: ${b.detail}")
            }
        }
    }

    /**
     * REPRODUCES: one reading of +Infinity from a background app and its loudness is infinite
     * for good: it is held at 1% under anything from then on. (Its level isn't kept within
     * limits as the primary's is; the service can't pass one today: a meter's reading is a
     * whole number of millibels and a track's volume is kept under 40 dB.)
     */
    // @Ignore("defect: an infinite reading from a background app is never got over")
    @Test
    fun oneInfiniteReadingIsGotOver() {
        val balance = held()
        balance.play(200, music = Float.POSITIVE_INFINITY, video = -20f)
        near(-14f, balance.play(3_600_000, music = -14f, video = -20f), 1f)
    }

    /**
     * REPRODUCES: the same reading as the first of a run of steps makes the loudness NaN, and
     * what the step returns climbs without end: +900 dB after ten minutes. AppVolumes stops it
     * at the app's own level, so what is heard is the music not being turned down at all.
     */
    // @Ignore("defect: an infinite reading in the first step of a run makes the hold climb without end")
    @Test
    fun oneInfiniteReadingAtTheStartOfARunIsGotOver() {
        val balance = held()
        pass(10_000)
        balance.play(200, music = Float.POSITIVE_INFINITY, video = -20f)
        val later = balance.play(600_000, music = -14f, video = -20f)
        assertTrue("$later", later != null && later <= 0f)
        near(-14f, later, 1f)
    }

    /** REPRODUCES: an own level of NaN in one step, and the app is held at NaN for good: never let go, busy for ever. */
    // @Ignore("defect: an own level of NaN leaves the app held at NaN, and the engine busy, for good")
    @Test
    fun anOwnLevelThatIsNoNumberIsGotOver() {
        val balance = held()
        balance.play(60_000, music = -14f)
        balance.play(200, music = -14f, video = -20f, own = Float.NaN)
        near(-14f, balance.play(10_000, music = -14f, video = -20f), 1f)
        assertNull(balance.play(120_000, music = -14f))
        assertFalse(balance.busy)
    }

    /** REPRODUCES: setByHand(NaN) is kept as it is (coerceIn lets NaN through): held at NaN, saved as offset and as last. */
    // @Ignore("defect: setByHand(NaN) holds the app at NaN and saves NaN as its offset")
    @Test
    fun aLevelSetByHandThatIsNoNumberIsNotTaken() {
        val balance = held()
        balance.setByHand("music", Float.NaN)
        val under = balance.play(10_000, music = -14f, video = -20f)
        assertTrue("held at $under", under != null && under.isFinite())
        assertTrue("${balance.offsets()}", balance.offsets().values.all { it.isFinite() })
        assertTrue("${balance.last()}", balance.last().values.all { it.isFinite() })
    }

    /** REPRODUCES: a saved offset or gain of NaN is taken as it is, where TrackMemory leaves such an entry out. */
    // @Ignore("defect: NaN among the saved offsets or gains is taken as it is")
    @Test
    fun whatWasSavedAsNoNumberIsLeftOut() {
        val balance = PatchedBalance(offsets = mapOf("music" to Float.NaN), last = mapOf("music" to Float.NaN), held = setOf("music"))
        assertTrue("${balance.offsets()}", balance.offsets().values.all { it.isFinite() })
        assertTrue("${balance.holds()}", balance.holds().values.all { it.isFinite() })
        balance.play(2_000, music = -14f)
        val under = balance.play(60_000, music = -14f, video = -20f)
        assertTrue("held at $under", under != null && under.isFinite())
    }

    /**
     * REPRODUCES: after a clock that went back, what was held stays held until the clock has
     * caught up: an hour here. step() takes "heard less than holdMs ago" for true when that is
     * a negative time, where holding() and heardWithin() don't. (elapsedRealtime doesn't go
     * back; a step with a time far ahead does the same, for good.)
     */
    // @Ignore("defect: with the clock set back, an app stays held until it has caught up")
    @Test
    fun afterTheClockWentBackAnAppIsStillLetGo() {
        val balance = held()
        pass(-3_600_000)
        assertNull(balance.play(120_000, music = -14f))
    }

    // ------------------------------------------------------------------ rules that were stated too strongly

    /**
     * NOT A DEFECT: what a step returns can be above the app's own level, where the own level
     * was lowered since the last step (or the app was set there by hand, or unmuted). It comes
     * down from there at DOWN_DB_PER_S and never goes up towards it; AppVolumes plays the app
     * at its own level meanwhile. The rule checked is that one, not "never above".
     */
    @Test
    fun aHoldCanBeAboveAnOwnLevelThatWasLoweredAndComesDown() {
        val balance = held()
        val first = balance.play(200, music = -14f, video = -20f, own = -30f)!!
        assertTrue("on its way down from -14: $first", first > -30f && first <= -14f - 5.9f)
        near(-30f, balance.play(1_000, music = -14f, video = -20f, own = -30f), 0.01f)
        val volumes = AppVolumes({ emptyList() }, EventLog())
        volumes.targets = mapOf("music" to -30f)
        volumes.balanced = setOf("music")
        volumes.applyHolds(mapOf("music" to first))
        assertEquals(-30f, volumes.gainFor("music"))
    }

    /**
     * NOT A DEFECT: with everything steady, a hold has not arrived after 120 s whatever plays.
     * A track quieter than music mostly is comes up at 4 dB a minute once half a minute of it
     * was heard: one at -34 dB is still moving after two minutes, and there after six.
     */
    @Test
    fun aQuietTrackIsStillOnItsWayUpAfterTwoMinutes() {
        val balance = PatchedBalance(offsets = mapOf("music" to 20f))
        balance.play(100_000, music = -34f, video = -20f)
        val at = balance.held("music")!!
        val later = balance.play(20_000, music = -34f, video = -20f)!!
        assertTrue("from $at to $later in 20 s", later - at > 1f)
        balance.play(240_000, music = -34f, video = -20f)
        val there = balance.held("music")!!
        near(there, balance.play(20_000, music = -34f, video = -20f), 0.01f)
        near(-20f - 20f + 33.5f, there, 0.05f)
    }

    /**
     * NOT A DEFECT: a new engine built from what another saved doesn't hold every app at the
     * same gain. One that was on its way back up is put back where it was last held under
     * something (only that is saved), stays there for GRACE_MS and starts up again: from
     * -5.6 dB back to -14 dB here, ten seconds to its own level where it had three to go.
     * Never the other way: an app is never held below where it was last held under something,
     * so a restart can't make one louder. The rule checked is that one.
     */
    @Test
    fun restartedOnItsWayBackUpAnAppIsBackWhereItWasLastHeld() {
        val balance = held()
        balance.play(30_000, music = -14f)
        near(-5.6f, balance.play(4_000, music = -14f), 0.1f)
        val again = PatchedBalance(balance.offsets(), balance.last(), balance.holds().keys)
        near(-14f, again.held("music"), 0.1f)
        near(-14f, again.play(PatchedBalance.GRACE_MS - 200, music = -14f), 0.1f)
        assertNull(again.play(8_000, music = -14f))
    }

    /**
     * NOT A DEFECT, but not what the service says ("one that can't be measured isn't taken
     * down"): an app that has never given a reading is held all the same once one of its
     * tracks comes with how loud it got the last time. That is what holds a known track from
     * its first second, before its meter reads anything.
     */
    @Test
    fun anAppWithoutAReadingIsHeldOnWhatIsKnownOfItsTrack() {
        val unknown = PatchedBalance()
        assertNull(unknown.play(20_000, music = null, video = -20f, measured = false))
        val known = PatchedBalance()
        known.trackChanged("music", "a", known = -14f)
        near(-20f - PatchedBalance.DEFAULT_OFFSET_DB + 14f, known.play(20_000, music = null, video = -20f, measured = false), 0.01f)
    }

    /**
     * NOT A DEFECT: louder readings can give a higher hold where the user sets the level by
     * hand meanwhile. The hand's level is where it stays, so the louder song is recorded as
     * belonging less far under; with the next track (known to be as loud in both cases) the
     * one that was louder is held higher by as much. The paired sequences leave setByHand out.
     */
    @Test
    fun setByHandALouderSongIsRecordedAsBelongingLessFarUnder() {
        val offsets = listOf(-14f, -8f).map { music ->
            now = 10_000L
            val balance = held()
            balance.play(20_000, music = music, video = -20f)
            balance.setByHand("music", -12f)
            balance.play(5_000, music = music, video = -20f)
            balance.offsets().getValue("music")
        }
        assertEquals(6f, offsets[0] - offsets[1], 0.1f)
    }
}
