package io.github.channelramble.multiappaudio.core

import android.media.session.PlaybackState.STATE_NONE
import android.media.session.PlaybackState.STATE_PAUSED
import android.media.session.PlaybackState.STATE_PLAYING
import android.media.session.PlaybackState.STATE_STOPPED
import io.github.channelramble.multiappaudio.core.AutoSwitchGuard.Companion.RESUME_DELAY_MS
import io.github.channelramble.multiappaudio.core.AutoSwitchGuard.Companion.SETTLE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

class AutoSwitchGuardTest {

    private class FakeSessions : AutoSwitchGuard.Sessions {
        val states = HashMap<String, Int>()
        val actions = ArrayList<String>()

        override fun stateOf(pkg: String) = states[pkg] ?: STATE_NONE

        override fun pause(pkg: String, why: String): Boolean {
            actions += "pause $pkg"
            return true
        }

        override fun play(pkg: String, why: String): Boolean {
            actions += "play $pkg"
            return true
        }
    }

    private class Event(val at: Long, val pkg: String, val old: Int, val new: Int)

    /** A guard switched on with Android Auto connected, on a clock and timer of its own. */
    private class Rig {
        val sessions = FakeSessions()

        /** elapsedRealtime. */
        var now = 1_000_000L
        private val tasks = ArrayList<Pair<Long, () -> Unit>>()
        val guard = AutoSwitchGuard(sessions, { delay, task -> tasks += (now + delay) to task }, EventLog(), clock = { now })
            .apply {
                enabled = true
                active = true
                protectedPackages = setOf(YT)
            }

        val actions: List<String> get() = sessions.actions

        /** Lets [ms] pass, running whatever the guard asked to run meanwhile. */
        fun after(ms: Long) {
            val end = now + ms
            while (true) {
                val next = tasks.filter { it.first <= end }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                now = maxOf(now, next.first)
                next.second()
            }
            now = end
        }

        /** A state change, reported the way SessionWatcher does: the session's state is already the new one. */
        fun change(pkg: String, old: Int, new: Int) {
            sessions.states[pkg] = new
            guard.onStateChanged(pkg, old, new)
            after(0)
        }

        /** Plays [events] in time order, then lets the guard finish anything it was waiting for. */
        fun replay(events: List<Event>) {
            for (e in events.sortedBy { it.at }) {
                after(e.at - now)
                change(e.pkg, e.old, e.new)
            }
            after(30_000)
        }
    }

    private val rig = Rig()

    /** The razr fold's own session log from the drive of 2026-11-28 (helper log, 22:20-22:37). */
    private val drive = listOf(
        Event(t("22:20:20.932"), YT, STATE_STOPPED, STATE_PLAYING),
        Event(t("22:20:24.007"), YTM, STATE_STOPPED, STATE_PAUSED),
        Event(t("22:20:25.238"), YTM, STATE_PAUSED, STATE_PLAYING),
        Event(t("22:28:14.062"), YTM, STATE_PLAYING, STATE_STOPPED),
        Event(t("22:28:14.079"), YTM, STATE_STOPPED, STATE_PLAYING),
        Event(t("22:35:03.083"), YTM, STATE_PLAYING, STATE_STOPPED),
        Event(t("22:35:03.098"), YTM, STATE_STOPPED, STATE_PLAYING),
        Event(t("22:36:42.471"), YT, STATE_PLAYING, STATE_PAUSED),
        Event(t("22:37:16.151"), YT, STATE_PAUSED, STATE_PLAYING),
        // YouTube moves to the next video: stopped for 1.3 s.
        Event(t("22:37:22.826"), YT, STATE_PLAYING, STATE_STOPPED),
        Event(t("22:37:23.002"), YT, STATE_STOPPED, STATE_NONE),
        Event(t("22:37:24.136"), YT, STATE_NONE, STATE_PLAYING),
    )

    /** YouTube Music changing track, as logged at 22:37:28.727: stopped for 16 ms. */
    private fun trackChange(at: Long) = listOf(
        Event(at, YTM, STATE_PLAYING, STATE_STOPPED),
        Event(at + 16, YTM, STATE_STOPPED, STATE_PLAYING),
    )

    @Test
    fun theDriveAsLoggedIsLeftAlone() {
        rig.replay(drive + trackChange(t("22:37:28.727")))
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun anotherAppsTrackChangeNeverCountsAsItStarting() {
        // Around YouTube's video change: 2 s before it, inside its 1.3 s gap, and after it, when the
        // old guard paired the stale stop with it (it read "played for -1.3 s").
        for (at in listOf("22:37:20.800", "22:37:23.500", "22:37:25.000", "22:37:26.727")) {
            val rig = Rig()
            rig.replay(drive + trackChange(t(at)))
            assertTrue("track change at $at", rig.actions.isEmpty())
        }
        // And YouTube having played for minutes before the video change.
        for (afterStop in listOf(500L, 1_400L, 2_500L, 3_990L)) {
            val rig = Rig()
            val stop = t("22:37:22.826")
            rig.replay(drive.filter { it.at < t("22:36:00.000") || it.at >= stop } + trackChange(stop + afterStop))
            assertTrue("track change ${afterStop} ms after the stop", rig.actions.isEmpty())
        }
    }

    @Test
    fun aStopTheProtectedAppHasPlayedOnFromPairsWithNothing() {
        // YouTube Music was paused, and the user starts it 2.5 s after YouTube's video change,
        // while YouTube plays again.
        val pausedYtm = Event(t("22:36:50.000"), YTM, STATE_PLAYING, STATE_PAUSED)
        rig.replay(drive + pausedYtm + Event(t("22:37:25.300"), YTM, STATE_PAUSED, STATE_PLAYING))
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun aVideoChangeIsNotAStop() {
        // The user starts YouTube Music inside YouTube's 1.3 s gap; YouTube plays on before the
        // guard would decide.
        val pausedYtm = Event(t("22:36:50.000"), YTM, STATE_PLAYING, STATE_PAUSED)
        rig.replay(drive + pausedYtm + Event(t("22:37:23.500"), YTM, STATE_PAUSED, STATE_PLAYING))
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun undoesASwapRightAfterAStart() {
        rig.change(YTM, STATE_PLAYING, STATE_PAUSED) // paused minutes ago
        rig.after(300_000)
        rig.change(YT, STATE_PAUSED, STATE_PLAYING) // the user starts YouTube
        rig.after(5_000)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED) // paused 5 s later...
        rig.after(800)
        rig.change(YTM, STATE_PAUSED, STATE_PLAYING) // ...and YouTube Music starts
        rig.after(SETTLE_MS - 800 - 1)
        assertTrue("waits for YouTube to stay stopped", rig.actions.isEmpty())
        rig.after(1)
        assertEquals(listOf("pause $YTM"), rig.actions)
        rig.after(RESUME_DELAY_MS)
        assertEquals(listOf("pause $YTM", "play $YT"), rig.actions)
        assertEquals(1, rig.guard.totalFixes)
    }

    @Test
    fun undoesASwapWhenTheOtherAppStartsFirst() {
        rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
        rig.after(300_000)
        rig.change(YT, STATE_PAUSED, STATE_PLAYING)
        rig.after(5_000)
        rig.change(YTM, STATE_PAUSED, STATE_PLAYING)
        rig.after(300)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED)
        rig.after(SETTLE_MS + RESUME_DELAY_MS)
        assertEquals(listOf("pause $YTM", "play $YT"), rig.actions)
    }

    @Test
    fun aSwitchAfterPlayingAWhileIsLeftAlone() {
        rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
        rig.after(300_000)
        rig.change(YT, STATE_PAUSED, STATE_PLAYING)
        rig.after(20_000)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED)
        rig.after(800)
        rig.change(YTM, STATE_PAUSED, STATE_PLAYING)
        rig.after(30_000)
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun anAppThatStopsByItselfBeforeTheDecisionIsLeftAlone() {
        rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
        rig.after(300_000)
        rig.change(YT, STATE_PAUSED, STATE_PLAYING)
        rig.after(5_000)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED)
        rig.after(800)
        rig.change(YTM, STATE_PAUSED, STATE_PLAYING)
        rig.after(500)
        rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
        rig.after(30_000)
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun aSessionFoundAlreadyPlayingIsNotAnIntruder() {
        // The session watcher starts while both play (it reports what it finds as a change from
        // NONE), and the user pauses YouTube a moment later.
        rig.change(YT, STATE_NONE, STATE_PLAYING)
        rig.change(YTM, STATE_NONE, STATE_PLAYING)
        rig.after(2_000)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED)
        rig.after(30_000)
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun aSessionReplacingOneThatPlaysIsNotAStart() {
        rig.change(YTM, STATE_NONE, STATE_PLAYING)
        rig.after(60_000)
        rig.change(YT, STATE_PAUSED, STATE_PLAYING)
        rig.after(5_000)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED)
        rig.after(500)
        // YouTube Music swaps its session while playing: the new one is found playing, the old
        // one goes away.
        rig.change(YTM, STATE_NONE, STATE_PLAYING)
        rig.change(YTM, STATE_PLAYING, STATE_NONE)
        rig.sessions.states[YTM] = STATE_PLAYING
        rig.after(30_000)
        assertTrue(rig.actions.isEmpty())
    }

    @Test
    fun aProtectedSessionFoundPlayingStillCountsAsAStart() {
        rig.change(YTM, STATE_NONE, STATE_PAUSED) // found paused
        rig.after(60_000)
        rig.change(YT, STATE_NONE, STATE_PLAYING) // found playing: YouTube's video just started
        rig.after(5_000)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED)
        rig.after(500)
        rig.change(YTM, STATE_PAUSED, STATE_PLAYING)
        rig.after(SETTLE_MS + RESUME_DELAY_MS)
        assertEquals(listOf("pause $YTM", "play $YT"), rig.actions)
    }

    @Test
    fun givesUpAfterTwoFixesSoItCanNeverLoop() {
        rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
        rig.after(60_000)
        val base = rig.now
        fun at(ms: Long) = rig.after(base + ms - rig.now)

        rig.change(YT, STATE_PAUSED, STATE_PLAYING)
        // Swapped again and again; the guard's own pause and play land as session changes.
        val every = SETTLE_MS + RESUME_DELAY_MS + 3_000
        for (swapAt in listOf(5_000L, 5_000 + every, 5_000 + 2 * every)) {
            val done = rig.actions.size
            at(swapAt)
            rig.change(YT, STATE_PLAYING, STATE_PAUSED)
            at(swapAt + 500)
            rig.change(YTM, STATE_PAUSED, STATE_PLAYING)
            at(swapAt + SETTLE_MS + 50)
            if (rig.actions.size > done) rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
            at(swapAt + SETTLE_MS + RESUME_DELAY_MS + 50)
            if (rig.actions.size > done + 1) rig.change(YT, STATE_PAUSED, STATE_PLAYING)
        }
        rig.after(30_000)
        assertEquals(listOf("pause $YTM", "play $YT", "pause $YTM", "play $YT"), rig.actions)
        assertEquals(2, rig.guard.totalFixes)
    }

    @Test
    fun staysOutOfItWhenOffOrWithoutAndroidAuto() {
        for (setUp in listOf<(AutoSwitchGuard) -> Unit>({ it.enabled = false }, { it.active = false })) {
            val rig = Rig()
            setUp(rig.guard)
            rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
            rig.after(300_000)
            rig.change(YT, STATE_PAUSED, STATE_PLAYING)
            rig.after(5_000)
            rig.change(YT, STATE_PLAYING, STATE_PAUSED)
            rig.after(800)
            rig.change(YTM, STATE_PAUSED, STATE_PLAYING)
            rig.after(30_000)
            assertTrue(rig.actions.isEmpty())
        }
    }

    @Test
    fun androidAutoDisconnectingDropsADecisionStillWaiting() {
        rig.change(YTM, STATE_PLAYING, STATE_PAUSED)
        rig.after(300_000)
        rig.change(YT, STATE_PAUSED, STATE_PLAYING)
        rig.after(5_000)
        rig.change(YT, STATE_PLAYING, STATE_PAUSED)
        rig.after(800)
        rig.change(YTM, STATE_PAUSED, STATE_PLAYING)
        rig.after(500)
        rig.guard.active = false
        rig.guard.active = true // and back, before the decision was due
        rig.after(30_000)
        assertTrue(rig.actions.isEmpty())
    }

    private companion object {
        const val YT = "com.google.android.youtube"
        const val YTM = "com.google.android.apps.youtube.music"

        /** "22:37:22.826" as milliseconds since midnight. */
        fun t(time: String): Long {
            val (h, m, s) = time.split(":")
            return (h.toLong() * 3_600 + m.toLong() * 60) * 1_000 + (s.toDouble() * 1_000).roundToLong()
        }
    }
}
