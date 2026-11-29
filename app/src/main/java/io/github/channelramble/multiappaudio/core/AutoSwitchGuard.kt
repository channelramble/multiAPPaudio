package io.github.channelramble.multiappaudio.core

import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock

/**
 * Undoes Android Auto's "you started YouTube, so here is YouTube Music instead" swap.
 *
 * Pattern we act on, only while projecting: a protected (pass-through) app starts playing, and
 * within [windowMs] it is stopped while another app starts playing within [PAIR_MS] of that stop.
 * A person deliberately switching sources rarely does so seconds after starting something, so this
 * pattern is a good signature of an automatic takeover. We pause the intruder and resume the
 * protected app, at most [MAX_FIXES] times per [RESET_MS] so we can never fight in a loop.
 *
 * What doesn't count, each from a case that would otherwise pause the user's music:
 *
 * * A protected app that plays again within [SETTLE_MS] of stopping: it was a video change or an
 *   ad ending (YouTube goes PLAYING, STOPPED, NONE, PLAYING over 1.3 s). The decision waits that
 *   long, then checks that the protected app is still stopped and the other app still playing.
 * * A stop the protected app has since played on from: it no longer pairs with anything.
 * * Another app's track change: YouTube Music goes PLAYING, STOPPED, PLAYING 15 ms apart. An app
 *   only counts as starting if it had stopped for at least [TRACK_CHANGE_MS].
 * * A session first reported already playing (SessionWatcher reports a session it has just found
 *   as a change from NONE), or a new session of an app that was playing already: it didn't start
 *   just now. The protected app's start still counts, so a video started before its session was
 *   seen is still covered.
 *
 * Pure bookkeeping: the sessions, the timer and the clock are passed in so this can be tested.
 */
class AutoSwitchGuard(
    private val sessions: Sessions,
    /** Runs a task after a delay, on the thread that calls [onStateChanged]. */
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit,
    private val log: EventLog,
    /** elapsedRealtime. */
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    /** For the service: acts through [sessions] and waits on [handler]'s thread. */
    constructor(sessions: SessionWatcher, handler: Handler, log: EventLog) : this(
        object : Sessions {
            override fun stateOf(pkg: String) = sessions.stateOf(pkg)
            override fun pause(pkg: String, why: String) = sessions.pause(pkg, why)
            override fun play(pkg: String, why: String) = sessions.play(pkg, why)
        },
        { delayMs, task -> handler.postDelayed({ task() }, delayMs) },
        log,
    )

    /** The media sessions, as far as the guard needs them (SessionWatcher in the service). */
    interface Sessions {
        /** The package's playback state right now (PLAYING if any of its sessions plays). */
        fun stateOf(pkg: String): Int

        fun pause(pkg: String, why: String): Boolean

        fun play(pkg: String, why: String): Boolean
    }

    var enabled = false
    var active = false
        set(value) {
            if (field != value) reset()
            field = value
        }
    var windowMs = 15_000L
    var protectedPackages: Set<String> = emptySet()

    var totalFixes = 0
        private set

    private val startedAt = HashMap<String, Long>()
    private val interruptedAt = HashMap<String, Long>()
    private val intruderAt = HashMap<String, Long>()
    private val fixes = HashMap<String, Int>()
    private val lastFixAt = HashMap<String, Long>()

    /**
     * What the guard knows about every app, kept whether it is active or not: which ones it has
     * heard of, and when each one that isn't playing stopped ([LONG_AGO]: before it was heard of).
     * An app heard of with no stop on record is playing.
     */
    private val seen = HashSet<String>()
    private val stoppedPlayingAt = HashMap<String, Long>()

    /** Bumped by [reset], so a decision still waiting from before is dropped. */
    private var epoch = 0

    fun onStateChanged(pkg: String, old: Int, new: Int) {
        val now = clock()
        val starts = new == PlaybackState.STATE_PLAYING && startsAfresh(pkg, old, now)
        remember(pkg, old, new, now)
        if (!enabled || !active) return
        if (pkg in protectedPackages) {
            if (new == PlaybackState.STATE_PLAYING) {
                startedAt[pkg] = now
                interruptedAt.remove(pkg) // playing again: that stop pairs with nothing any more
                if (now - (lastFixAt[pkg] ?: 0L) > RESET_MS) fixes.remove(pkg)
            } else if (old == PlaybackState.STATE_PLAYING) {
                interruptedAt[pkg] = now
                val intruder = intruderAt.filter { now - it.value <= PAIR_MS }.maxByOrNull { it.value }?.key
                if (intruder != null) consider(pkg, intruder, now)
            }
        } else if (starts) {
            intruderAt[pkg] = now
            for (p in protectedPackages) {
                val stoppedAt = interruptedAt[p] ?: continue
                if (now - stoppedAt <= PAIR_MS) consider(p, pkg, now)
            }
        }
    }

    /** Whether [pkg] going from [old] to PLAYING is a start rather than a track change or a find. */
    private fun startsAfresh(pkg: String, old: Int, now: Long): Boolean {
        val stopped = stoppedPlayingAt[pkg]
        return when {
            stopped != null -> now - stopped >= TRACK_CHANGE_MS
            // Already playing: another of its sessions, or a new one replacing the old.
            pkg in seen -> false
            // Never heard of: NONE -> PLAYING is a session found playing (or one that really just
            // started; better a swap left alone than the user's music paused). From any other
            // state it really started.
            else -> old != PlaybackState.STATE_NONE
        }
    }

    private fun remember(pkg: String, old: Int, new: Int, now: Long) {
        when {
            new == PlaybackState.STATE_PLAYING -> stoppedPlayingAt.remove(pkg)
            old == PlaybackState.STATE_PLAYING -> stoppedPlayingAt[pkg] = now
            pkg !in seen -> stoppedPlayingAt[pkg] = LONG_AGO // found not playing
        }
        seen += pkg
    }

    /** Decides once [protectedPkg] has stayed stopped for [SETTLE_MS]. */
    private fun consider(protectedPkg: String, intruder: String, now: Long) {
        val stopped = interruptedAt[protectedPkg] ?: return
        val epochNow = epoch
        schedule((stopped + SETTLE_MS - now).coerceAtLeast(0)) {
            if (epoch == epochNow) log.guard("guard") { check(protectedPkg, intruder, stopped) }
        }
    }

    private fun check(protectedPkg: String, intruder: String, stopped: Long) {
        if (!enabled || !active || protectedPkg !in protectedPackages) return
        // Played again since, or this stop was already dealt with.
        if (interruptedAt[protectedPkg] != stopped || intruder !in intruderAt) return
        val started = startedAt[protectedPkg] ?: return
        if (stopped < started) return
        val playedFor = stopped - started
        if (playedFor > windowMs) return // it had been playing a while: treat as a deliberate switch
        if (sessions.stateOf(protectedPkg) == PlaybackState.STATE_PLAYING) return
        if (sessions.stateOf(intruder) != PlaybackState.STATE_PLAYING) return // it stopped by itself
        interruptedAt.remove(protectedPkg)
        val count = fixes[protectedPkg] ?: 0
        if (count >= MAX_FIXES) {
            log.add("guard", "$intruder keeps replacing $protectedPkg; giving up to avoid a loop")
            return
        }
        fixes[protectedPkg] = count + 1
        lastFixAt[protectedPkg] = clock()
        totalFixes++
        intruderAt.remove(intruder)
        log.add(
            "guard",
            "$intruder replaced $protectedPkg ${playedFor / 1000.0}s after it started: undoing (${count + 1}/$MAX_FIXES)"
        )
        sessions.pause(intruder, "guard")
        schedule(RESUME_DELAY_MS) { log.guard("guard resume") { sessions.play(protectedPkg, "guard") } }
    }

    private fun reset() {
        startedAt.clear()
        interruptedAt.clear()
        intruderAt.clear()
        fixes.clear()
        lastFixAt.clear()
        epoch++
    }

    companion object {
        const val PAIR_MS = 4_000L
        const val MAX_FIXES = 2
        const val RESET_MS = 60_000L
        const val RESUME_DELAY_MS = 400L

        /**
         * How long the protected app must stay stopped before its stop counts; the same gap
         * FocusProxy allows a pass-through app before calling its playing again a new start.
         */
        const val SETTLE_MS = 3_000L

        /** Another app that plays again within this of stopping changed track; it didn't start. */
        const val TRACK_CHANGE_MS = 1_500L

        private const val LONG_AGO = Long.MIN_VALUE / 2
    }
}
