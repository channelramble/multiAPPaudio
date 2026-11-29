package io.github.channelramble.multiappaudio.core

import android.media.session.PlaybackState

/**
 * Pauses pass-through apps where every other app is paused for them, and plays them again after.
 * A pass-through app never takes or loses audio focus, so it misses the focus losses that pause
 * the others:
 *
 * * A call, or ringing. Pass-through apps playing when it starts are paused, and played again
 *   [RESUME_DELAY_MS] after it ends if they're still paused. With Android's multi-app audio mode
 *   on, Android never hands focus back to the apps a call paused (an AOSP bug), so everything that
 *   was playing is played again then.
 * * Android Auto disconnecting. It takes focus as the phone leaves the car ("Request android audio
 *   focus on exit" in its log, at every disconnect on the razr fold 2026), which pauses every
 *   other app. YouTube, pass-through, played on into whatever came next: 22 s after unplugging
 *   it was still playing, into the car's Bluetooth. It is paused too.
 *
 * Rules, each from a failure it prevents:
 *
 * * A call that starts while the last one's resume is still waiting cancels it, and those apps are
 *   played after the new call instead. The resume used to fire during the new call and play a
 *   pass-through app over it, with nothing to pause it again.
 * * Nothing is played again once Android Auto has disconnected since the call began: the driver
 *   has left the car, and the app would start playing out of the phone.
 * * Nothing is played during a call, and nothing after the helper stops.
 *
 * Pure bookkeeping: the sessions and the timer go through [Gate], so this can be tested.
 */
class PassThroughPauses(private val gate: Gate, private val log: EventLog) {

    interface Gate {
        /** Apps whose media session is playing (empty without media control). */
        fun playingPackages(): Set<String>

        fun stateOf(pkg: String): Int

        fun pause(pkg: String, why: String): Boolean

        fun play(pkg: String, why: String): Boolean

        fun schedule(task: Runnable, delayMs: Long)

        fun cancel(task: Runnable)
    }

    /** What the user chose, read fresh for each event. */
    data class Settings(
        val passThrough: Set<String>,
        val pauseOnCall: Boolean,
        val resumeAfterCall: Boolean,
        val pauseOnCarExit: Boolean,
    )

    private var inCall = false
    private var carAtCallStart = false
    private val playingAtCallStart = HashSet<String>()
    private val pausedByUs = HashSet<String>()

    /** What the waiting [resume] will play. */
    private var toResume: Set<String> = emptySet()
    private val resume = Runnable { log.guard("resume after call") { resumeNow() } }

    /** Ringing or a call began; [car]: Android Auto is connected. */
    fun callStarted(s: Settings, car: Boolean) {
        inCall = true
        if (toResume.isNotEmpty()) {
            gate.cancel(resume)
            pausedByUs += toResume
            toResume = emptySet()
        }
        carAtCallStart = car
        playingAtCallStart.clear()
        playingAtCallStart += gate.playingPackages()
        if (!s.pauseOnCall) return
        for (pkg in s.passThrough.intersect(playingAtCallStart)) {
            if (gate.pause(pkg, "call started")) pausedByUs += pkg
        }
    }

    /** The call ended; [car]: Android Auto is connected now; [multiFocus]: the multi-app audio setting is on. */
    fun callEnded(s: Settings, car: Boolean, multiFocus: Boolean) {
        inCall = false
        val pkgs = HashSet(pausedByUs)
        if (s.resumeAfterCall && multiFocus) pkgs += playingAtCallStart
        pausedByUs.clear()
        playingAtCallStart.clear()
        if (pkgs.isEmpty()) return
        if (carAtCallStart && !car) {
            log.add("call", "Android Auto disconnected during the call: not playing ${pkgs.sorted().joinToString()} again")
            return
        }
        toResume = pkgs
        gate.cancel(resume)
        gate.schedule(resume, RESUME_DELAY_MS)
    }

    /** Android Auto disconnected. */
    fun carDisconnected(s: Settings) {
        if (toResume.isNotEmpty()) {
            gate.cancel(resume)
            log.add("call", "Android Auto disconnected: not playing ${toResume.sorted().joinToString()} again")
            toResume = emptySet()
        }
        if (!s.pauseOnCarExit) return
        for (pkg in s.passThrough.intersect(gate.playingPackages())) {
            gate.pause(pkg, "Android Auto disconnected")
        }
    }

    /** Drops everything, e.g. when the helper stops. */
    fun release() {
        gate.cancel(resume)
        toResume = emptySet()
        pausedByUs.clear()
        playingAtCallStart.clear()
        inCall = false
    }

    private fun resumeNow() {
        val pkgs = toResume
        toResume = emptySet()
        if (inCall) return // a new call cancels this; never play into one
        for (pkg in pkgs.sorted()) {
            if (gate.stateOf(pkg) == PlaybackState.STATE_PAUSED) gate.play(pkg, "call ended")
        }
    }

    companion object {
        /** How long after a call ends to play the paused apps again, once the call's audio has let go. */
        const val RESUME_DELAY_MS = 1_500L
    }
}
