package io.github.channelramble.multiappaudio.core

import android.media.session.PlaybackState.STATE_PAUSED
import android.media.session.PlaybackState.STATE_PLAYING
import io.github.channelramble.multiappaudio.core.PassThroughPauses.Companion.RESUME_DELAY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PassThroughPausesTest {

    /** The media sessions and the timer, with sessions that pause and play when told to. */
    private class FakeGate : PassThroughPauses.Gate {
        val states = HashMap<String, Int>()
        val actions = ArrayList<String>()
        val timers = LinkedHashMap<Runnable, Long>()
        var now = 0L

        override fun playingPackages() = states.filterValues { it == STATE_PLAYING }.keys.toSet()

        override fun stateOf(pkg: String) = states[pkg] ?: 0

        override fun pause(pkg: String, why: String): Boolean {
            actions += "pause $pkg"
            states[pkg] = STATE_PAUSED
            return true
        }

        override fun play(pkg: String, why: String): Boolean {
            actions += "play $pkg"
            states[pkg] = STATE_PLAYING
            return true
        }

        override fun schedule(task: Runnable, delayMs: Long) {
            timers[task] = now + delayMs
        }

        override fun cancel(task: Runnable) {
            timers.remove(task)
        }

        /** Moves the clock on by [ms], running what comes due. */
        fun after(ms: Long) {
            now += ms
            timers.filterValues { it <= now }.keys.toList().forEach {
                timers.remove(it)
                it.run()
            }
        }
    }

    private val gate = FakeGate()
    private val pauses = PassThroughPauses(gate, EventLog())
    private val settings = PassThroughPauses.Settings(
        passThrough = setOf(YT), pauseOnCall = true, resumeAfterCall = true, pauseOnCarExit = true,
    )

    private fun call(car: Boolean = false, carAfter: Boolean = car, multiFocus: Boolean = false, lasting: Long = 30_000) {
        pauses.callStarted(settings, car)
        gate.after(lasting)
        pauses.callEnded(settings, carAfter, multiFocus)
    }

    @Test
    fun pausesPassThroughAppsForACallAndPlaysThemAfter() {
        gate.states[YT] = STATE_PLAYING
        gate.states[YTM] = STATE_PLAYING
        call()
        assertEquals("YouTube Music loses focus to the call by itself", listOf("pause $YT"), gate.actions)
        gate.after(RESUME_DELAY_MS - 1)
        assertEquals(1, gate.actions.size)
        gate.after(1)
        assertEquals(listOf("pause $YT", "play $YT"), gate.actions)
    }

    @Test
    fun aCallRightAfterACallKeepsThemPausedUntilItEnds() {
        gate.states[YT] = STATE_PLAYING
        call()
        // Calling straight back: the next call starts before the resume is due.
        gate.after(RESUME_DELAY_MS / 2)
        pauses.callStarted(settings, car = false)
        gate.after(RESUME_DELAY_MS * 4)
        assertEquals("nothing plays into the second call", listOf("pause $YT"), gate.actions)
        pauses.callEnded(settings, car = false, multiFocus = false)
        gate.after(RESUME_DELAY_MS)
        assertEquals(listOf("pause $YT", "play $YT"), gate.actions)
    }

    @Test
    fun theModeBouncingThroughNormalChangesNothing() {
        gate.states[YT] = STATE_PLAYING
        pauses.callStarted(settings, car = false) // ringing
        pauses.callEnded(settings, car = false, multiFocus = false)
        pauses.callStarted(settings, car = false) // answered
        gate.after(60_000)
        pauses.callEnded(settings, car = false, multiFocus = false)
        gate.after(RESUME_DELAY_MS)
        assertEquals(listOf("pause $YT", "play $YT"), gate.actions)
    }

    @Test
    fun nothingIsPlayedAgainAfterAndroidAutoLeftDuringTheCall() {
        gate.states[YT] = STATE_PLAYING
        call(car = true, carAfter = false)
        gate.after(RESUME_DELAY_MS * 2)
        assertEquals(listOf("pause $YT"), gate.actions)
    }

    @Test
    fun aResumeStillWaitingWhenAndroidAutoDisconnectsIsDropped() {
        gate.states[YT] = STATE_PLAYING
        call(car = true)
        pauses.carDisconnected(settings)
        gate.after(RESUME_DELAY_MS * 2)
        assertEquals(listOf("pause $YT"), gate.actions)
    }

    @Test
    fun pausesPassThroughAppsWhenAndroidAutoDisconnects() {
        // Android Auto's own focus grab on the way out pauses YouTube Music; YouTube can't hear it.
        gate.states[YT] = STATE_PLAYING
        gate.states[YTM] = STATE_PLAYING
        pauses.carDisconnected(settings)
        assertEquals(listOf("pause $YT"), gate.actions)
    }

    @Test
    fun leavesThemPlayingWhenThatIsSwitchedOff() {
        gate.states[YT] = STATE_PLAYING
        pauses.carDisconnected(settings.copy(pauseOnCarExit = false))
        pauses.callStarted(settings.copy(pauseOnCall = false), car = false)
        assertTrue(gate.actions.isEmpty())
    }

    @Test
    fun withMultiAppAudioOnItPlaysAgainWhatWasPlaying() {
        // Android never hands focus back after a call in that mode, so YouTube Music stays paused.
        gate.states[YTM] = STATE_PLAYING
        pauses.callStarted(settings, car = false)
        gate.states[YTM] = STATE_PAUSED // the call took its focus
        gate.after(30_000)
        pauses.callEnded(settings, car = false, multiFocus = true)
        gate.after(RESUME_DELAY_MS)
        assertEquals(listOf("play $YTM"), gate.actions)
    }

    @Test
    fun onlyWhatIsStillPausedIsPlayedAgain() {
        gate.states[YT] = STATE_PLAYING
        call()
        gate.states[YT] = STATE_PLAYING // the user pressed play already
        gate.after(RESUME_DELAY_MS)
        assertEquals(listOf("pause $YT"), gate.actions)
    }

    @Test
    fun stoppingDropsAWaitingResume() {
        gate.states[YT] = STATE_PLAYING
        call()
        pauses.release()
        gate.after(RESUME_DELAY_MS * 2)
        assertEquals(listOf("pause $YT"), gate.actions)
        assertTrue(gate.timers.isEmpty())
    }

    private companion object {
        const val YT = "com.google.android.youtube"
        const val YTM = "com.google.android.apps.youtube.music"
    }
}
