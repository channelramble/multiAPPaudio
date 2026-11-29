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
    private class FakeEffect(val session: Int, val onControlChange: (Boolean) -> Unit) : GainEffect {
        var engineGain: Float? = null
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
    private var refuse = false
    private var refuseEnable = false
    private val factory = GainEffectFactory { session, onControlChange ->
        if (refuse) throw RuntimeException("Cannot initialize effect engine")
        FakeEffect(session, onControlChange).also {
            it.refuseEnable = refuseEnable
            created += it
        }
    }
    private val packages = mapOf(YOUTUBE_UID to listOf(YOUTUBE), SPOTIFY_UID to listOf(SPOTIFY))
    private val volumes = AppVolumes({ uid -> packages[uid].orEmpty() }, EventLog(), factory)

    private fun player(uid: Int, session: Int, state: String = "started") =
        AudioDump.Player(piid = session, uid = uid, pid = 1, state = state, usage = "USAGE_MEDIA", sessionId = session, muted = "")

    private fun effectOn(session: Int) = created.last { it.session == session }

    @Test
    fun attachesOnlyToAdjustedApps() {
        volumes.targets = mapOf(YOUTUBE to -8f, SPOTIFY to 0f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101), player(SPOTIFY_UID, 201)), now = 0)
        assertEquals(listOf(101), created.map { it.session })
        assertEquals(-8f, effectOn(101).engineGain)
        assertTrue(effectOn(101).enabled)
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
    fun reportsAnAppAnotherEffectTookOverAndRecovers() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 0)
        val effect = effectOn(101)
        effect.control = false
        volumes.targets = mapOf(YOUTUBE to -20f)
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 1_000)
        assertEquals(setOf(YOUTUBE), volumes.blockedPackages())
        assertEquals("can't be set without control", -8f, effect.engineGain)
        effect.control = true
        volumes.sync(listOf(player(YOUTUBE_UID, 101)), now = 2_000)
        assertTrue(volumes.blockedPackages().isEmpty())
        assertEquals(-20f, effect.engineGain)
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
        assertEquals(setOf(YOUTUBE), volumes.blockedPackages())
        refuse = false
        volumes.sync(players, now = 6_000)
        assertTrue(volumes.blockedPackages().isEmpty())
        assertNull(volumes.nextRetryAt())
        assertEquals(-8f, effectOn(101).engineGain)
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
    fun neverKeepsMoreThanTheCap() {
        volumes.targets = mapOf(YOUTUBE to -8f)
        val extra = 5
        for (i in 0 until AppVolumes.MAX_EFFECTS + extra) {
            volumes.sync(listOf(player(YOUTUBE_UID, 1_000 + i)), now = i * 1_000L)
        }
        assertEquals(AppVolumes.MAX_EFFECTS, volumes.attachedCount())
        // The ones idle the longest went first; the newest are still there.
        assertTrue(effectOn(1_000).released)
        assertFalse(effectOn(1_000 + AppVolumes.MAX_EFFECTS + extra - 1).released)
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
        const val YOUTUBE_UID = 10_234
        const val SPOTIFY_UID = 10_301
    }
}
