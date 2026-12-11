package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVolumesTest {

    /**
     * Stands in for the engine: remembers what it was told, and can be reset, taken over or killed.
     * Dead, it behaves like the real one: setters throw, the gain can't be read, and hasControl()
     * quietly says false.
     */
    private class FakeEffect(val session: Int, val createdAt: Float, val onControlChange: (Boolean) -> Unit) : GainEffect {
        /** Like DynamicsGain, the level is in the engine from the start. */
        var engineGain: Float? = DynamicsGain.engineDb(createdAt)
        var control = true
        var dead = false
        var released = false
        var refuseEnable = false

        private fun check() {
            if (dead) throw IllegalStateException("effect is dead")
        }

        override fun apply(gainDb: Float) {
            check()
            engineGain = DynamicsGain.engineDb(gainDb)
        }

        override fun readGain(): Float? = if (dead) null else engineGain

        override fun hasControl(): Boolean = control && !dead

        override var enabled = false
            get() = field && !dead
            set(value) {
                check()
                if (refuseEnable && value) throw IllegalStateException("setEnabled(true) returned -38")
                field = value
            }

        override fun release() {
            released = true
        }
    }

    private val created = ArrayList<FakeEffect>()
    private var createCalls = 0
    private var refuse = false
    private var refuseEnable = false
    private val factory = GainEffectFactory { session, gainDb, onControlChange ->
        createCalls++
        if (refuse) throw RuntimeException("Cannot initialize effect engine")
        FakeEffect(session, gainDb, onControlChange).also {
            it.refuseEnable = refuseEnable
            created += it
        }
    }
    private val packages = mapOf(
        YOUTUBE_UID to listOf(YOUTUBE), SPOTIFY_UID to listOf(SPOTIFY),
        SYSTEM_UID to listOf(ANDROID), OTHER_USER_SYSTEM_UID to listOf(ANDROID),
    )
    private val log = EventLog()
    private val volumes = AppVolumes({ uid -> packages[uid].orEmpty() }, log, factory)

    private fun player(uid: Int, session: Int, state: String = "started", usage: String = "USAGE_MEDIA", pid: Int = 1) =
        AudioDump.Player(piid = session, uid = uid, pid = pid, state = state, usage = usage, sessionId = session, muted = "")

    private fun effectOn(session: Int) = created.last { it.session == session }

    private fun logLines() = log.dump().lines().filter { it.isNotBlank() }

    @Test
    fun attachesOnlyToAdjustedApps() {
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to 0f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101), player(SPOTIFY_UID, 201)), now = 0)
        assertEquals(listOf(101), created.map { it.session })
        assertEquals(-8f, effectOn(101).engineGain)
        assertTrue(effectOn(101).enabled)
    }

    // ------------------------------------------------------------------ Music balance

    @Test
    fun aBalancedAppKeepsItsEffectAt100() {
        volumes.targets = mapOf(SPOTIFY to 0f)
        volumes.balanced = setOf(SPOTIFY)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        assertEquals(0f, effectOn(201).engineGain)
        assertTrue(volumes.isAdjusted(SPOTIFY))
        assertTrue(volumes.hasTargets())
        assertEquals(0f, volumes.gainOn(201))
        assertNull(volumes.gainOn(999))
        // No longer balanced, and at 100%: nothing left to hold.
        volumes.balanced = emptySet()
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 1_000)
        assertTrue(effectOn(201).released)
        assertNull(volumes.gainOn(201))
    }

    @Test
    fun aHeldAppPlaysWhereItIsHeld() {
        volumes.targets = mapOf(SPOTIFY to 0f, YOUTUBE to -8f)
        volumes.balanced = setOf(SPOTIFY)
        volumes.sync(listOf(player(SPOTIFY_UID, 201), player(YOUTUBE_UID, 101)), now = 0)
        volumes.applyHolds(mapOf(SPOTIFY to -13f, YOUTUBE to -3f))
        assertEquals(-13f, volumes.gainFor(SPOTIFY))
        assertEquals(-13f, effectOn(201).engineGain)
        assertEquals("an app that isn't a background app is never held", -8f, effectOn(101).engineGain)
        // The next sync keeps it there, and puts a new session of the app straight at it.
        volumes.sync(listOf(player(SPOTIFY_UID, 201), player(SPOTIFY_UID, 202), player(YOUTUBE_UID, 101)), now = 1_000)
        assertEquals(-13f, effectOn(201).engineGain)
        assertEquals(-13f, effectOn(202).createdAt)
        // Let go: back at its own level.
        volumes.applyHolds(emptyMap())
        assertEquals(0f, effectOn(201).engineGain)
        assertEquals(0f, effectOn(202).engineGain)
    }

    @Test
    fun turningTheBalanceOffLetsGo() {
        volumes.targets = mapOf(SPOTIFY to -4f)
        volumes.balanced = setOf(SPOTIFY)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        volumes.applyHolds(mapOf(SPOTIFY to -13f))
        volumes.balanced = emptySet()
        assertEquals(-4f, volumes.gainFor(SPOTIFY))
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 1_000)
        assertEquals(-4f, effectOn(201).engineGain)
    }

    @Test
    fun aChangeTooSmallToHearIsNotSent() {
        volumes.targets = mapOf(SPOTIFY to 0f)
        volumes.balanced = setOf(SPOTIFY)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        volumes.applyHolds(mapOf(SPOTIFY to -13f))
        volumes.applyHolds(mapOf(SPOTIFY to -13.1f))
        assertEquals(-13f, effectOn(201).engineGain)
        volumes.applyHolds(mapOf(SPOTIFY to -13.3f))
        assertEquals(-13.3f, effectOn(201).engineGain!!, 0.001f)
    }

    @Test
    fun anAppIsNeverHeldAboveItsOwnLevel() {
        volumes.targets = mapOf(SPOTIFY to -3f)
        volumes.balanced = setOf(SPOTIFY)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        // Up: its own level is the most it is played at.
        volumes.applyHolds(mapOf(SPOTIFY to 4f))
        assertEquals(-3f, effectOn(201).engineGain)
        // Down: quiet, never silent.
        volumes.applyHolds(mapOf(SPOTIFY to -100f))
        assertEquals(AppVolumes.QUIETEST_HELD_DB, effectOn(201).engineGain)
        // Its own level lowered under where it is held: the level wins.
        volumes.applyHolds(mapOf(SPOTIFY to -10f))
        volumes.targets = mapOf(SPOTIFY to -20f)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 1_000)
        assertEquals(-20f, effectOn(201).engineGain)
    }

    @Test
    fun aMutedHeldAppStaysMuted() {
        volumes.targets = mapOf(SPOTIFY to AppVolumes.MIN_DB)
        volumes.balanced = setOf(SPOTIFY)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        volumes.applyHolds(mapOf(SPOTIFY to -12f))
        assertEquals(DynamicsGain.SILENT_DB, effectOn(201).engineGain)
    }

    @Test
    fun aLevelWaitingForTheNextSoundMovesWithTheHold() {
        volumes.targets = mapOf(SPOTIFY to 0f)
        volumes.balanced = setOf(SPOTIFY)
        volumes.applyHolds(mapOf(SPOTIFY to -12f))
        // Put on a session ahead of the app's next track, at the gain of that moment.
        volumes.expect(SPOTIFY, fresh = listOf(329), known = emptySet(), now = 0)
        assertEquals(-12f, effectOn(329).engineGain)
        // Minutes pass, the hold moves on: so does the level that waits there.
        volumes.applyHolds(mapOf(SPOTIFY to -18f))
        assertEquals(-18f, effectOn(329).engineGain)
        volumes.sync(listOf(player(SPOTIFY_UID, 329)), now = 60_000)
        assertEquals(-18f, effectOn(329).engineGain)
        assertEquals("the same effect, not a new one", 1, created.size)
    }

    @Test
    fun anAppHeldBeforeItPlaysStartsThere() {
        // Something else plays already: the music's first sound is under it from the start.
        volumes.targets = emptyMap()
        volumes.balanced = setOf(SPOTIFY)
        volumes.applyHolds(mapOf(SPOTIFY to -11f))
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        assertEquals(-11f, effectOn(201).createdAt)
    }

    @Test
    fun aDeadEffectDoesNotStopTheOthersFromMoving() {
        volumes.targets = mapOf(SPOTIFY to 0f)
        volumes.balanced = setOf(SPOTIFY)
        volumes.sync(listOf(player(SPOTIFY_UID, 201), player(SPOTIFY_UID, 202)), now = 0)
        effectOn(201).dead = true
        volumes.applyHolds(mapOf(SPOTIFY to -14f))
        assertEquals(-14f, effectOn(202).engineGain)
        // The sync that follows replaces the dead one, at the gain in effect.
        volumes.sync(listOf(player(SPOTIFY_UID, 201), player(SPOTIFY_UID, 202)), now = 1_000)
        assertEquals(-14f, effectOn(201).engineGain)
    }

    @Test
    fun createsTheEffectAtTheLevelAlready() {
        // Taking over an engine a stopped helper left running must not play a moment at 100%.
        volumes.targets = mapOf(YOUTUBE to AppVolumes.MIN_DB)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        assertEquals(AppVolumes.MIN_DB, effectOn(101).createdAt)
    }

    @Test
    fun attachesBeforeThePlayerStarts() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, state = "idle")), now = 0)
        assertEquals(-8f, effectOn(101).engineGain)
    }

    @Test
    fun ignoresReleasedPlayersAndGlobalSessions() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, state = "released"), player(YOUTUBE_UID, 0)), now = 0)
        assertTrue(created.isEmpty())
    }

    @Test
    fun leavesAnAdjustedAppsRingtonesAlarmsAndCallsAlone() {
        volumes.targets = mapOf(YOUTUBE to AppVolumes.MIN_DB)
        volumes.sync(
            listOf(
                player(YOUTUBE_UID, 101),
                player(YOUTUBE_UID, 102, usage = "USAGE_NOTIFICATION_RINGTONE"),
                player(YOUTUBE_UID, 103, usage = "USAGE_ALARM"),
                player(YOUTUBE_UID, 104, usage = "USAGE_VOICE_COMMUNICATION"),
                player(YOUTUBE_UID, 105, usage = "USAGE_NOTIFICATION"),
                player(YOUTUBE_UID, 106, usage = "USAGE_ASSISTANCE_ACCESSIBILITY"),
                // AudioFlinger's numbers, as AudioDump gives them without a name: 6 is a ringtone.
                player(YOUTUBE_UID, 107, usage = "USAGE_6"),
                player(YOUTUBE_UID, 108, usage = "USAGE_17"), // call assistant
            ),
            now = 0,
        )
        assertEquals(listOf(101), created.map { it.session })
    }

    @Test
    fun aSessionThatTurnsOutToCarryACallLosesItsEffect() {
        volumes.targets = mapOf(YOUTUBE to -20f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        val withCall = listOf(player(YOUTUBE_UID, 101), player(YOUTUBE_UID, 101, usage = "USAGE_VOICE_COMMUNICATION"))
        volumes.sync(withCall, now = 1_000)
        assertTrue(effectOn(101).released)
        volumes.sync(withCall, now = 2_000)
        assertEquals("not put back while the call is on it", 1, created.size)
        assertEquals(0, volumes.attachedCount())
    }

    @Test
    fun aUsageTheDumpCouldNotReadStillGetsTheLevel() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(
            listOf(player(YOUTUBE_UID, 101, usage = "USAGE_-1"), player(YOUTUBE_UID, 102, usage = "?")),
            now = 0,
        )
        assertEquals(setOf(101, 102), created.map { it.session }.toSet())
    }

    @Test
    fun neverTouchesSystemUidsInAnyUser() {
        // Another user's system uid resolves to the same system packages as user 0's.
        volumes.targets = mapOf(ANDROID to -8f)
        volumes.sync(listOf(player(SYSTEM_UID, 301), player(OTHER_USER_SYSTEM_UID, 302)), now = 0)
        assertTrue(created.isEmpty())
    }

    @Test
    fun keepsTheEffectWhileTheSessionHasNoPlayer() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        // The track ends; the app's next track will reuse session 101.
        volumes.sync(emptyList(), now = 5_000)
        assertFalse(effectOn(101).released)
        // It comes back: the same effect is still in place, nothing new is attached.
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 9_000)
        assertEquals(1, created.size)
        assertFalse(effectOn(101).released)
    }

    @Test
    fun aKeptEffectFollowsLevelChanges() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        volumes.sync(emptyList(), now = 1_000)
        volumes.targets = mapOf(YOUTUBE to -20f)
        volumes.sync(emptyList(), now = 2_000)
        assertEquals(-20f, effectOn(101).engineGain)
    }

    @Test
    fun dropsAKeptEffectAfterItsSessionStaysUnused() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        volumes.sync(emptyList(), now = AppVolumes.KEEP_MS - 1)
        assertFalse(effectOn(101).released)
        volumes.sync(emptyList(), now = AppVolumes.KEEP_MS)
        assertTrue(effectOn(101).released)
        assertEquals(0, volumes.attachedCount())
    }

    @Test
    fun aLevelWaitsOnAGuessedSessionForTheFirstSound() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        assertEquals(-8f, effectOn(329).engineGain)
        assertTrue(effectOn(329).enabled)
        assertEquals(1, volumes.attachedCount())
        // The app starts playing on it a second later: the same effect is simply its effect now.
        val before = volumes.attachments
        volumes.sync(listOf(player(YOUTUBE_UID, 329, pid = 700)), now = 1_000)
        assertEquals("no second effect", 1, created.size)
        assertFalse(effectOn(329).released)
        assertEquals(before + 1, volumes.attachments)
        assertTrue(volumes.hasLiveSession(YOUTUBE))
        assertTrue(logLines().last(), logLines().any { it.contains("before its first sound") })
        // And it is kept and checked like any other from here on.
        volumes.targets = mapOf(YOUTUBE to -20f)
        volumes.sync(listOf(player(YOUTUBE_UID, 329, pid = 700)), now = 2_000)
        assertEquals(-20f, effectOn(329).engineGain)
    }

    @Test
    fun aGuessThatIsAnotherAppsComesOffAtOnceAndIsNotMadeAgain() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        volumes.sync(listOf(player(SPOTIFY_UID, 329)), now = 500)
        assertTrue(effectOn(329).released)
        assertEquals(0, volumes.attachedCount())
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 1_000)
        assertEquals("not guessed again", 1, created.size)
    }

    @Test
    fun aGuessOnARingtoneOrAlarmSessionComesOffToo() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        volumes.sync(listOf(player(YOUTUBE_UID, 329, usage = "USAGE_NOTIFICATION_RINGTONE")), now = 500)
        assertTrue(effectOn(329).released)
    }

    @Test
    fun aGuessForOneAdjustedAppThatIsAnothersGetsThatAppsLevel() {
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to -20f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        volumes.sync(listOf(player(SPOTIFY_UID, 329)), now = 500)
        assertFalse(effectOn(329).released)
        assertEquals(-20f, effectOn(329).engineGain)
        assertTrue(volumes.hasLiveSession(SPOTIFY))
    }

    @Test
    fun aGuessNobodyPlaysOnIsDroppedAfterAWhileAndTriedAgainAtTheNextCue() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        volumes.sync(emptyList(), now = AppVolumes.EXPECT_MS - 1)
        assertFalse(effectOn(329).released)
        volumes.sync(emptyList(), now = AppVolumes.EXPECT_MS)
        assertTrue(effectOn(329).released)
        // The app took its session number when it was opened; it's played long after.
        volumes.expect(YOUTUBE, fresh = emptyList(), known = emptySet(), now = AppVolumes.EXPECT_MS + 60_000)
        assertEquals(2, created.size)
        assertFalse(effectOn(329).released)
    }

    @Test
    fun eachCueKeepsTheWaitingLevelLonger() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        volumes.expect(YOUTUBE, fresh = emptyList(), known = emptySet(), now = AppVolumes.EXPECT_MS - 1_000)
        volumes.sync(emptyList(), now = AppVolumes.EXPECT_MS + 1_000)
        assertEquals(1, created.size)
        assertFalse(effectOn(329).released)
    }

    @Test
    fun sessionsThatHaveAPlayerAreNotGuessed() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(321, 329), known = setOf(321), now = 0)
        assertEquals(listOf(329), created.map { it.session })
    }

    @Test
    fun onceTheAppsSessionIsKnownItsOtherGuessesGo() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(321, 329), known = emptySet(), now = 0)
        volumes.sync(listOf(player(YOUTUBE_UID, 329)), now = 500)
        assertTrue(effectOn(321).released)
        assertFalse(effectOn(329).released)
        assertEquals(1, volumes.attachedCount())
    }

    @Test
    fun noGuessesForAnAppAt100PercentAndNoneLeftWhenItGoesBackToIt() {
        volumes.targets = emptyMap()
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        assertEquals(0, created.size)
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        volumes.targets = emptyMap()
        volumes.sync(emptyList(), now = 500)
        assertTrue(effectOn(329).released)
    }

    @Test
    fun aSessionAndroidRefusesIsLeftToTheScans() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuse = true
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        assertEquals(0, volumes.attachedCount())
        refuse = false
        volumes.sync(listOf(player(YOUTUBE_UID, 329)), now = 500)
        assertEquals(-8f, effectOn(329).engineGain)
    }

    @Test
    fun stoppingReleasesWaitingLevelsToo() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.expect(YOUTUBE, fresh = listOf(329), known = emptySet(), now = 0)
        volumes.releaseAll()
        assertTrue(effectOn(329).released)
        assertEquals(0, volumes.attachedCount())
    }

    @Test
    fun playingAgainHoursAfterAPauseStillHasItsLevelFromTheStart() {
        // The app let go of its player after a pause; three minutes later, as one test build
        // dropped the effect, its next track started loud. The effect has to still be there.
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        volumes.sync(emptyList(), now = 60_000)
        volumes.sync(emptyList(), now = 5 * 60 * 60_000L)
        assertFalse(effectOn(101).released)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 5 * 60 * 60_000L + 1_000)
        assertEquals("the same effect, never a new one", 1, created.size)
    }

    @Test
    fun aKeptEffectGoesOnceItsAppHasClosed() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        volumes.processesSeen(setOf(1, 700, 900), now = 40_000)
        volumes.sync(emptyList(), now = 60_000)
        volumes.processesSeen(setOf(1, 700, 900), now = 400_000)
        assertFalse("still running: kept", effectOn(101).released)
        volumes.processesSeen(setOf(1, 900), now = 800_000)
        assertTrue("its session id died with its process", effectOn(101).released)
        assertEquals(0, volumes.attachedCount())
        assertTrue(logLines().last(), logLines().last().contains("its app has closed"))
    }

    @Test
    fun aRunningAppsEffectIsKeptPastTheUsualLimit() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        volumes.processesSeen(setOf(700), now = 40_000)
        volumes.sync(emptyList(), now = AppVolumes.KEEP_MS + 60_000)
        assertFalse(effectOn(101).released)
        volumes.sync(emptyList(), now = AppVolumes.KEEP_RUNNING_MS)
        assertTrue(effectOn(101).released)
    }

    @Test
    fun anAppNeverSeenRunningIsLeftToTheTimeLimit() {
        // Its process was gone before any list was read: the list can't say it ever was in one.
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        volumes.sync(emptyList(), now = 10_000)
        volumes.processesSeen(setOf(1, 900), now = 40_000)
        assertFalse(effectOn(101).released)
        volumes.processesSeen(setOf(1, 900), now = 400_000)
        assertFalse(effectOn(101).released)
        volumes.sync(emptyList(), now = 10_000 + AppVolumes.KEEP_MS)
        assertTrue(effectOn(101).released)
    }

    @Test
    fun aPlayingAppMissingFromTheListIsNeverTakenForClosed() {
        // A list that leaves out a process that is playing can't speak for it later either.
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        volumes.processesSeen(setOf(1, 900), now = 40_000)
        volumes.sync(emptyList(), now = 60_000)
        volumes.processesSeen(setOf(1, 900), now = 400_000)
        assertFalse(effectOn(101).released)
        assertFalse("and it isn't asked about again", volumes.processCheckDue(now = 4_000_000))
    }

    @Test
    fun aPlayingAppIsNeverReleasedByTheList() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        volumes.processesSeen(setOf(700), now = 40_000)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 60_000)
        volumes.processesSeen(setOf(1), now = 70_000)
        assertFalse(effectOn(101).released)
    }

    @Test
    fun looksForRunningAppsSoonAfterAnEffectGoesOnThenWhileOneIsKept() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        assertFalse("nothing attached", volumes.processCheckDue(now = 0))
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        assertFalse("not in the first moments", volumes.processCheckDue(now = 1_000))
        assertTrue(volumes.processCheckDue(now = AppVolumes.FIRST_PROCESS_CHECK_MS))
        assertFalse("asked once", volumes.processCheckDue(now = AppVolumes.FIRST_PROCESS_CHECK_MS + 1_000))
        volumes.processesSeen(setOf(700), now = AppVolumes.FIRST_PROCESS_CHECK_MS + 2_000)
        // Playing and known to run: nothing to ask.
        assertFalse(volumes.processCheckDue(now = 3_600_000))
        // Kept without a player: every few minutes.
        volumes.sync(emptyList(), now = 3_600_000)
        assertTrue(volumes.processCheckDue(now = 3_600_000))
        volumes.processesSeen(setOf(700), now = 3_600_100)
        assertFalse(volumes.processCheckDue(now = 3_600_000 + AppVolumes.PROCESS_CHECK_MS - 1))
        assertTrue(volumes.processCheckDue(now = 3_600_000 + AppVolumes.PROCESS_CHECK_MS))
    }

    @Test
    fun aListThatNeverComesIsAskedForLessOften() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101, pid = 700)), now = 0)
        var now = 0L
        var asked = 0
        repeat(120) { // an hour of scans every 30 s, and no list ever read
            now += 30_000
            if (volumes.processCheckDue(now)) asked++
        }
        assertEquals(AppVolumes.UNANSWERED_CHECKS, asked)
        assertTrue(volumes.processCheckDue(now + AppVolumes.PROCESS_CHECK_SLOW_MS))
    }

    @Test
    fun aSessionBackAfterItsEffectWasDroppedGetsANewOne() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        volumes.sync(emptyList(), now = AppVolumes.KEEP_MS)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = AppVolumes.KEEP_MS + 60_000)
        assertEquals(2, created.size)
        assertEquals(-8f, effectOn(101).engineGain)
        assertTrue(effectOn(101).enabled)
    }

    @Test
    fun settingAnAppBackTo100PercentReleasesItsEffects() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        volumes.targets = mapOf(YOUTUBE to 0f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 1_000)
        assertTrue(effectOn(101).released)
        assertEquals(0, volumes.attachedCount())
    }

    @Test
    fun zeroPercentIsSentAsSilence() {
        volumes.targets = mapOf(YOUTUBE to AppVolumes.MIN_DB)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        assertEquals(DynamicsGain.SILENT_DB, effectOn(101).engineGain)
    }

    @Test
    fun setsTheLevelAgainWhenTheEngineWasReset() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        val effect = effectOn(101)
        effect.engineGain = 0f // e.g. the session moved to another output and the engine was rebuilt
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 1_000, verify = true)
        assertEquals(-8f, effect.engineGain)
    }

    @Test
    fun checksOnItsOwnEveryFewSeconds() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        val effect = effectOn(101)
        effect.engineGain = 0f
        effect.enabled = false
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = AppVolumes.CHECK_MS - 1)
        assertEquals("not checked yet", 0f, effect.engineGain)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = AppVolumes.CHECK_MS)
        assertEquals(-8f, effect.engineGain)
        assertTrue(effect.enabled)
    }

    @Test
    fun betweenScansAResetEngineIsSetAgainWithoutAPlayerList() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        val effect = effectOn(101)
        effect.engineGain = 0f // rebuilt under a playing app, with no event to say so
        effect.enabled = false
        assertFalse(volumes.verifyAll(now = AppVolumes.CHECK_MS - 1))
        assertEquals("not due yet", 0f, effect.engineGain)
        assertFalse("nothing lost", volumes.verifyAll(now = AppVolumes.CHECK_MS))
        assertEquals(-8f, effect.engineGain)
        assertTrue(effect.enabled)
        assertEquals(1, created.size)
    }

    @Test
    fun betweenScansALostEffectAsksForAScan() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        val players = listOf(player(YOUTUBE_UID, 101))
        volumes.sync(players, now = 0)
        effectOn(101).dead = true // the audio server restarted
        assertTrue(volumes.verifyAll(now = 1_000))
        assertEquals(0, volumes.attachedCount())
        // The scan that asks for puts a new one on.
        volumes.sync(players, now = 1_100)
        assertEquals(-8f, effectOn(101).engineGain)
        assertEquals(2, created.size)
    }

    @Test
    fun betweenScansOnlyEffectsInUseAtTheirLevelAreChecked() {
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to -3f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101), player(SPOTIFY_UID, 201)), now = 0)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 1_000) // YouTube's is kept for its next player
        effectOn(101).engineGain = 0f
        effectOn(201).engineGain = 0f
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to 0f) // Spotify back to 100%, not synced yet
        assertFalse(volumes.verifyAll(now = AppVolumes.CHECK_MS * 2))
        assertEquals("a kept effect waits for its player", 0f, effectOn(101).engineGain)
        assertEquals("not set again at the old level", 0f, effectOn(201).engineGain)
        assertFalse("its release is the next sync's", effectOn(201).released)
        assertEquals(2, volumes.attachedCount())
    }

    @Test
    fun betweenScansControlIsTakenBackOnceToo() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        val players = listOf(player(YOUTUBE_UID, 101))
        volumes.sync(players, now = 0)
        effectOn(101).control = false // an equalizer app of equal priority attached after us
        assertFalse(volumes.verifyAll(now = 1_000))
        assertEquals(2, created.size)
        assertEquals(-8f, effectOn(101).engineGain)
        effectOn(101).control = false // and again: reported, not fought over
        assertFalse(volumes.verifyAll(now = 2_000))
        volumes.sync(players, now = 3_000)
        assertEquals(2, created.size)
        assertEquals(mapOf(YOUTUBE to AppVolumes.Block.TAKEN_OVER), volumes.blockReasons())
    }

    @Test
    fun replacesADeadEffectInTheSameSync() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        effectOn(101).dead = true // the audio server restarted
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 1_000)
        assertEquals(2, created.size)
        assertTrue(created[0].released)
        assertEquals(-8f, created[1].engineGain)
        assertEquals(1, volumes.attachedCount())
    }

    @Test
    fun aDeadKeptEffectIsJustDropped() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        volumes.sync(emptyList(), now = 1_000)
        effectOn(101).dead = true
        volumes.sync(emptyList(), now = 2_000)
        assertEquals(1, created.size)
        assertEquals(0, volumes.attachedCount())
    }

    @Test
    fun oneDeadEffectDoesNotStopTheOthers() {
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to -3f)
        val both = listOf(player(YOUTUBE_UID, 101), player(SPOTIFY_UID, 201))
        volumes.sync(both, now = 0)
        effectOn(101).dead = true
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to -12f)
        volumes.sync(both, now = 1_000)
        assertEquals(-12f, effectOn(201).engineGain)
        assertEquals(-8f, effectOn(101).engineGain)
    }

    @Test
    fun takesControlBackOnceWhenAnotherAppTakesIt() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        val players = listOf(player(YOUTUBE_UID, 101))
        volumes.sync(players, now = 0)
        val first = effectOn(101)
        first.control = false // an equalizer app of equal priority attached after us
        volumes.sync(players, now = 1_000)
        // Attached anew, so ours is the newest again and has the engine.
        assertTrue(first.released)
        assertEquals(2, created.size)
        assertEquals(-8f, effectOn(101).engineGain)
        assertTrue(effectOn(101).enabled)
        assertTrue(volumes.blockedPackages().isEmpty())
    }

    @Test
    fun reportsAnAppAnotherEffectKeepsTakingOverAndRecovers() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        val players = listOf(player(YOUTUBE_UID, 101))
        volumes.sync(players, now = 0)
        effectOn(101).control = false
        volumes.sync(players, now = 1_000) // taken back once
        val second = effectOn(101)
        second.control = false // and taken again: no tug-of-war
        volumes.targets = mapOf(YOUTUBE to -20f)
        volumes.sync(players, now = 2_000)
        assertEquals(2, created.size)
        assertEquals(mapOf(YOUTUBE to AppVolumes.Block.TAKEN_OVER), volumes.blockReasons())
        assertEquals("can't be set without control", -8f, second.engineGain)
        second.control = true // the other app let go
        volumes.sync(players, now = 3_000)
        assertTrue(volumes.blockedPackages().isEmpty())
        assertEquals(-20f, second.engineGain)
    }

    @Test
    fun retriesARefusedSessionWithBackoffAndReportsIt() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuse = true
        val players = listOf(player(YOUTUBE_UID, 101))
        volumes.sync(players, now = 0)
        assertTrue("one refusal isn't reported yet", volumes.blockedPackages().isEmpty())
        assertEquals(2_000L, volumes.nextRetryAt())
        volumes.sync(players, now = 1_000) // too early: not tried again
        assertTrue(volumes.blockedPackages().isEmpty())
        volumes.sync(players, now = 2_000)
        assertEquals(mapOf(YOUTUBE to AppVolumes.Block.REFUSED), volumes.blockReasons())
        refuse = false
        volumes.sync(players, now = 6_000)
        assertTrue(volumes.blockedPackages().isEmpty())
        assertNull(volumes.nextRetryAt())
        assertEquals(-8f, effectOn(101).engineGain)
    }

    @Test
    fun reportsAnAppWhoseShortSessionsEachRefuseOnce() {
        // A new low-latency track for every sound: each refuses once and is gone before a retry.
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuse = true
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        volumes.sync(emptyList(), now = 500)
        assertTrue("one refused session isn't reported", volumes.blockedPackages().isEmpty())
        volumes.sync(listOf(player(YOUTUBE_UID, 102)), now = 20_000)
        assertEquals(mapOf(YOUTUBE to AppVolumes.Block.REFUSED), volumes.blockReasons())
        // Once a minute has passed without more, it's no longer reported.
        volumes.sync(emptyList(), now = 20_500)
        volumes.sync(emptyList(), now = 80_000)
        assertTrue(volumes.blockedPackages().isEmpty())
    }

    @Test
    fun anAppsShortRefusedSessionsAreForgivenWhenOneTakes() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuse = true
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        volumes.sync(emptyList(), now = 500)
        refuse = false
        volumes.sync(listOf(player(YOUTUBE_UID, 102)), now = 1_000)
        refuse = true
        volumes.sync(listOf(player(YOUTUBE_UID, 102), player(YOUTUBE_UID, 103)), now = 2_000)
        assertTrue(volumes.blockedPackages().isEmpty())
    }

    @Test
    fun sessionsRefusedTogetherRightAfterARestartAreNotReportedYet() {
        // Right after the helper restarts, attaching can fail for a moment on every session at once.
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuse = true
        val players = listOf(player(YOUTUBE_UID, 101), player(YOUTUBE_UID, 102))
        volumes.sync(players, now = 0)
        assertTrue(volumes.blockedPackages().isEmpty())
        refuse = false
        volumes.sync(players, now = 2_000)
        assertEquals(2, volumes.attachedCount())
        assertTrue(volumes.blockedPackages().isEmpty())
    }

    @Test
    fun reportsAnAppThatPlaysOnlyThroughSoundPool() {
        // Up to Android 16 a SoundPool is listed with session 0: nothing to put an effect on.
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 0, usage = "USAGE_GAME")), now = 0)
        assertEquals(mapOf(YOUTUBE to AppVolumes.Block.NO_SESSION), volumes.blockReasons())
        // With a session of its own as well, that one is adjusted and the app isn't reported.
        volumes.sync(listOf(player(YOUTUBE_UID, 0, usage = "USAGE_GAME"), player(YOUTUBE_UID, 101)), now = 1_000)
        assertTrue(volumes.blockedPackages().isEmpty())
        assertEquals(-8f, effectOn(101).engineGain)
    }

    @Test
    fun anIdleSoundPoolIsNotReported() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 0, state = "idle")), now = 0)
        assertTrue(volumes.blockedPackages().isEmpty())
    }

    @Test
    fun appsAt100PercentAreNeverReported() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuse = true
        val players = listOf(player(YOUTUBE_UID, 101), player(SPOTIFY_UID, 0))
        volumes.sync(players, now = 0)
        volumes.sync(players, now = 2_000)
        volumes.targets = emptyMap()
        assertTrue(volumes.blockedPackages().isEmpty())
    }

    @Test
    fun anEffectThatWontEnableCountsAsRefused() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuseEnable = true
        val players = listOf(player(YOUTUBE_UID, 101))
        volumes.sync(players, now = 0)
        // Nothing is recorded as attached, and the half-made effect isn't left behind.
        assertEquals(0, volumes.attachedCount())
        assertTrue(created.single().released)
        volumes.sync(players, now = 2_000)
        assertEquals(setOf(YOUTUBE), volumes.blockedPackages())
        refuseEnable = false
        volumes.sync(players, now = 6_000)
        assertEquals(1, volumes.attachedCount())
        assertTrue(effectOn(101).enabled)
    }

    @Test
    fun anEffectThatWontReEnableIsReplacedNotTrusted() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        val players = listOf(player(YOUTUBE_UID, 101))
        volumes.sync(players, now = 0)
        val first = effectOn(101)
        first.enabled = false // the system switched it off
        first.refuseEnable = true
        volumes.sync(players, now = 1_000, verify = true)
        assertTrue(first.released)
        assertEquals(2, created.size)
        assertTrue(effectOn(101).enabled)
    }

    @Test
    fun eachAppKeepsOnlyAFewEffects() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        val sessions = 10
        for (i in 0 until sessions) {
            volumes.sync(listOf(player(YOUTUBE_UID, 1_000 + i)), now = i * 1_000L)
        }
        // The one playing, plus the most recent kept ones.
        assertEquals(AppVolumes.MAX_KEPT_PER_APP + 1, volumes.attachedCount())
        assertTrue(effectOn(1_000).released)
        assertFalse(effectOn(1_000 + sessions - 2).released)
        assertFalse(effectOn(1_000 + sessions - 1).released)
    }

    @Test
    fun oneAppsShortSoundsDoNotPushOutAnotherAppsKeptEffect() {
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to -6f)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        // Spotify is between tracks while a game plays sound after sound, each on a new session.
        for (i in 1..(AppVolumes.MAX_EFFECTS + 5)) {
            volumes.sync(listOf(player(YOUTUBE_UID, 1_000 + i)), now = i * 500L)
        }
        assertFalse(effectOn(201).released)
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 30_000)
        assertEquals("the next track still has its effect", 1, created.count { it.session == 201 })
    }

    @Test
    fun neverKeepsMoreThanTheCapAcrossApps() {
        val apps = (0 until 12).map { "app$it" }
        val withMany = AppVolumes({ uid -> listOf(apps[uid - 20_000]) }, EventLog(), factory)
        withMany.targets = apps.associateWith { -8f }
        var now = 0L
        for ((index, _) in apps.withIndex()) {
            for (s in 0 until AppVolumes.MAX_KEPT_PER_APP) {
                withMany.sync(listOf(player(20_000 + index, 10_000 + index * 10 + s)), now = now)
                now += 100
            }
        }
        withMany.sync(emptyList(), now = now)
        assertEquals(AppVolumes.MAX_EFFECTS, withMany.attachedCount())
        // The ones unused the longest went first.
        assertTrue(effectOn(10_000).released)
        assertFalse(effectOn(10_000 + 11 * 10 + AppVolumes.MAX_KEPT_PER_APP - 1).released)
    }

    @Test
    fun eachNewSessionCountsEvenAtTheCap() {
        // The scan scheduler asks whether a scan found a new session of an adjusted app. Comparing
        // attachedCount() can't tell once the cap is reached: a new effect pushes the oldest out.
        volumes.targets = mapOf(YOUTUBE to -8f)
        for (i in 0 until AppVolumes.MAX_EFFECTS + 5) {
            val countBefore = volumes.attachedCount()
            val before = volumes.attachments
            volumes.sync(listOf(player(YOUTUBE_UID, 1_000 + i)), now = i * 1_000L)
            assertEquals("session ${1_000 + i} is new", before + 1, volumes.attachments)
            if (i >= AppVolumes.MAX_EFFECTS) assertEquals("the count alone stays put", countBefore, volumes.attachedCount())
        }
        // The same session seen again is nothing new, and neither is an app at 100%.
        val before = volumes.attachments
        volumes.sync(listOf(player(YOUTUBE_UID, 1_000 + AppVolumes.MAX_EFFECTS + 4), player(SPOTIFY_UID, 2_000)), now = 100_000)
        assertEquals(before, volumes.attachments)
    }

    @Test
    fun coversAnAppsCopiesInOtherProfiles() {
        val workProfileUid = 10 * 100_000 + YOUTUBE_UID
        val withProfiles = AppVolumes({ uid -> packages[uid % 100_000].orEmpty() }, EventLog(), factory)
        withProfiles.targets = mapOf(YOUTUBE to -8f)
        withProfiles.sync(listOf(player(workProfileUid, 301)), now = 0)
        assertEquals(-8f, effectOn(301).engineGain)
    }

    @Test
    fun looksUpEachUidOncePerSync() {
        var lookups = 0
        val counting = AppVolumes({ uid -> lookups++; packages[uid].orEmpty() }, EventLog(), factory)
        counting.targets = mapOf(YOUTUBE to -8f)
        counting.sync((101..110).map { player(YOUTUBE_UID, it) }, now = 0)
        assertEquals(1, lookups)
    }

    @Test
    fun aLeftoverEffectOfAnAppAt100PercentIsRemoved() {
        // Storage was cleared after a crash: Spotify's old effect still runs, and it has no level now.
        volumes.adoptLeftovers(listOf(201))
        volumes.sync(emptyList(), now = 0)
        assertTrue("nothing done before the session shows up", created.isEmpty())
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 1_000)
        val cleanup = effectOn(201)
        assertEquals("taken over at 100%", 0f, cleanup.createdAt)
        assertTrue(cleanup.released)
        assertEquals(0, volumes.attachedCount())
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 2_000)
        assertEquals("only once", 1, created.size)
    }

    @Test
    fun aLeftoverEffectOfAnAdjustedAppIsTakenOverAtItsLevel() {
        volumes.targets = mapOf(SPOTIFY to -12f)
        volumes.adoptLeftovers(listOf(201))
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        assertEquals(1, created.size)
        assertEquals(-12f, effectOn(201).createdAt)
        assertFalse(effectOn(201).released)
        assertEquals(1, volumes.attachedCount())
    }

    @Test
    fun aLeftoverEffectOnACallIsRemovedEvenForAnAdjustedApp() {
        // An older version put the level on a call session; this one only takes it off.
        volumes.targets = mapOf(SPOTIFY to -12f)
        volumes.adoptLeftovers(listOf(201))
        volumes.sync(listOf(player(SPOTIFY_UID, 201, usage = "USAGE_VOICE_COMMUNICATION")), now = 0)
        assertTrue(effectOn(201).released)
        assertEquals(0, volumes.attachedCount())
    }

    @Test
    fun aLeftoverThatCantBeClearedYetIsTriedAgain() {
        volumes.adoptLeftovers(listOf(201))
        refuse = true
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        refuse = false
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 2_000)
        assertTrue(effectOn(201).released)
    }

    @Test
    fun aQuickRunOfScansDoesNotUseUpALeftoversTries() {
        // Right after a restart taking an effect over fails for a moment (seen on the razr: one
        // failure, then success 2 s later), while playback events bring several scans a second.
        volumes.adoptLeftovers(listOf(201))
        refuse = true
        val players = listOf(player(SPOTIFY_UID, 201))
        for (t in listOf(0L, 120L, 400L, 900L, 1_200L, 1_600L, 1_900L)) volumes.sync(players, now = t)
        assertEquals("tried once, then waits like a failed attach", 1, createCalls)
        assertEquals(2_000L, volumes.nextRetryAt())
        refuse = false
        volumes.sync(players, now = 2_000)
        assertTrue(effectOn(201).released)
        assertNull(volumes.nextRetryAt())
    }

    @Test
    fun aLeftoverThatKeepsFailingIsGivenUpAfterSpacedTries() {
        volumes.adoptLeftovers(listOf(201))
        refuse = true
        val players = listOf(player(SPOTIFY_UID, 201))
        var now = 0L
        val gaps = ArrayList<Long>()
        repeat(AppVolumes.LEFTOVER_TRIES) {
            volumes.sync(players, now = now)
            val next = volumes.nextRetryAt() ?: return@repeat
            gaps += next - now
            now = next
        }
        assertEquals("each try waits twice as long as the last", listOf(2_000L, 4_000L, 8_000L, 16_000L), gaps)
        assertEquals(AppVolumes.LEFTOVER_TRIES, createCalls)
        assertNull(volumes.nextRetryAt())
        volumes.sync(players, now = now + 600_000)
        assertEquals("given up", AppVolumes.LEFTOVER_TRIES, createCalls)
    }

    @Test
    fun aLeftoverRetryIsOnlyAskedForWhileItsSessionHasAPlayer() {
        volumes.adoptLeftovers(listOf(201))
        refuse = true
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        assertEquals(2_000L, volumes.nextRetryAt())
        // Its player went away: a scan couldn't do anything now, so none is asked for.
        volumes.sync(emptyList(), now = 1_000)
        assertNull(volumes.nextRetryAt())
        refuse = false
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 5_000)
        assertTrue(effectOn(201).released)
    }

    @Test
    fun aLeftoverOfAnAppSetBackTo100PercentBeforeItsTakeoverWorkedIsStillRemoved() {
        // Spotify was left silent by a stopped helper. The restarted helper's first takeover fails
        // for a moment, and the user resets Spotify to 100% before the retry.
        volumes.targets = mapOf(SPOTIFY to AppVolumes.MIN_DB)
        volumes.adoptLeftovers(listOf(201))
        refuse = true
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 0)
        assertEquals(0, volumes.attachedCount())
        volumes.targets = emptyMap()
        refuse = false
        volumes.sync(listOf(player(SPOTIFY_UID, 201)), now = 500)
        val cleanup = effectOn(201)
        assertEquals("taken over at 100%", 0f, cleanup.createdAt)
        assertTrue(cleanup.released)
        assertEquals(0, volumes.attachedCount())
    }

    @Test
    fun aLeftoverTakenOverAtItsLevelIsNotClearedLater() {
        volumes.targets = mapOf(SPOTIFY to -12f)
        volumes.adoptLeftovers(listOf(201))
        val players = listOf(player(SPOTIFY_UID, 201))
        volumes.sync(players, now = 0)
        volumes.sync(players, now = 1_000)
        // Back to 100% now: releasing our own effect removes it; nothing else is created.
        volumes.targets = emptyMap()
        volumes.sync(players, now = 2_000)
        volumes.sync(players, now = 3_000)
        assertEquals(1, created.size)
        assertTrue(effectOn(201).released)
    }

    @Test
    fun aBusyAppGetsAFewLogLinesAMinuteAndASum() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        for (i in 0 until 20) volumes.sync(listOf(player(YOUTUBE_UID, 1_000 + i)), now = i * 1_000L)
        val attaches = logLines().count { "attached to session" in it }
        assertEquals(4, attaches)
        volumes.sync(emptyList(), now = 61_000)
        assertTrue(logLines().any { "$YOUTUBE: and 16 more sessions attached within that minute" in it })
    }

    @Test
    fun refusalsGetOneLogLineAMinute() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        refuse = true
        for (i in 0 until 5) volumes.sync(listOf(player(YOUTUBE_UID, 1_000 + i)), now = i * 1_000L)
        assertEquals(1, logLines().count { "can't attach" in it })
        volumes.sync(emptyList(), now = 60_000)
        assertTrue(logLines().any { "$YOUTUBE: and 4 more sessions refused the effect within that minute" in it })
    }

    @Test
    fun percentAndDecibelsRoundTrip() {
        for (percent in listOf(0, 1, 10, 40, 70, 99, 100, 150, 200)) {
            assertEquals(percent, AppVolumes.dbToPercent(AppVolumes.percentToDb(percent)))
        }
        assertEquals(0f, AppVolumes.percentToDb(100))
    }

    @Test
    fun stepsLandOnMultiplesOfTheStep() {
        assertEquals(70, AppVolumes.stepPercent(67, up = true, max = 100, step = 10))
        assertEquals(60, AppVolumes.stepPercent(67, up = false, max = 100, step = 10))
        assertEquals(100, AppVolumes.stepPercent(100, up = true, max = 100, step = 10))
        assertEquals(0, AppVolumes.stepPercent(0, up = false, max = 100, step = 10))
        assertEquals(41, AppVolumes.stepPercent(40, up = true, max = 100, step = 1))
        assertEquals(200, AppVolumes.stepPercent(190, up = true, max = 200, step = 25))
    }

    private companion object {
        const val YOUTUBE = "com.google.android.youtube"
        const val SPOTIFY = "com.spotify.music"
        const val ANDROID = "android"
        const val YOUTUBE_UID = 10_234
        const val SPOTIFY_UID = 10_301
        const val SYSTEM_UID = 1_000
        const val OTHER_USER_SYSTEM_UID = 10 * 100_000 + 1_000
    }
}
