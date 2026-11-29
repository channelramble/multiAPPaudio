package io.github.channelramble.multiappaudio.core

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Per-app volume without root or Shizuku.
 *
 * Android has no per-app volume API, but any app with MODIFY_AUDIO_SETTINGS (a normal permission)
 * may attach an audio effect to another app's audio session, which is how equalizer apps work.
 * We attach a gain effect ([GainEffect]) to every session owned by an app the user adjusted.
 * Session ids and owners come from a system dump (see [AudioDump]).
 *
 * Three things keep the level right from the first sample instead of a moment after it:
 *
 * * **Idle sessions get the effect too.** A player that exists but hasn't started yet is already
 *   listed, so a scan that sees it attaches before playback begins.
 * * **Effects stay on a session after its player goes away.** Players come and go (a new track, a
 *   seek, a format change) while the app keeps its session id. Android parks an effect whose
 *   session has no player and puts it back on the next player created with that id, before any
 *   sound comes out (AudioFlinger#createTrack). Dropping the effect in between, as this class used
 *   to, meant every new track started at full volume until the next scan. Session ids aren't
 *   handed to another app while an effect holds them, so a kept effect can't land on the wrong app.
 * * **Effects are checked, not trusted.** The engine can be rebuilt under us (a route change moves
 *   the session to another output; the audio server restarts), which resets or kills the effect.
 *   Each sync repairs what it finds: a reset gain is set again, a dead effect is replaced.
 *
 * The effects belong to this process, but Android keeps an effect pinned to another app's session
 * (at its last gain) if this process dies, until that app releases its audio. The restarted helper
 * takes the pinned effect over; right after a restart that can fail for a moment, so failed
 * sessions are retried with backoff, and ones that keep failing are reported by [blockedPackages].
 */
class AppVolumes(
    private val packagesForUid: (Int) -> List<String>,
    private val log: EventLog,
    private val factory: GainEffectFactory = DynamicsGain.FACTORY,
    /** Called (on the thread the effect was created on) when an effect's control changes hands. */
    private val onControlChange: () -> Unit = {},
) {
    private class Attached(val pkg: String, val effect: GainEffect, var gainDb: Float, var seenAt: Long) {
        /** Whether the last sync saw a player on this session. */
        var live = true
        var checkedAt = 0L
        var controlLost = false
    }

    private class Failure(val pkg: String) {
        var attempts = 0
        var retryAt = 0L
    }

    private val attached = HashMap<Int, Attached>() // session id -> effect
    private val failures = HashMap<Int, Failure>()

    /** package -> gain in dB; packages at 0 dB are simply left alone. */
    var targets: Map<String, Float> = emptyMap()

    /**
     * Brings the effects in line with [targets] for the players in [players].
     * [now] is elapsedRealtime. [verify] checks every effect against the engine right away instead
     * of waiting for its next periodic check; use it after anything that may have reset them.
     */
    fun sync(players: List<AudioDump.Player>, now: Long, verify: Boolean = false) {
        val live = HashMap<Int, String>() // session id -> package, for adjusted apps only
        for (p in players) {
            if (p.sessionId <= 0 || p.state == "released") continue
            val pkg = packagesForUid(p.uid).firstOrNull { (targets[it] ?: 0f) != 0f } ?: continue
            live[p.sessionId] = pkg
        }

        for ((session, a) in attached.entries.toList()) {
            val gain = targets[a.pkg] ?: 0f
            val isLive = session in live
            when {
                gain == 0f -> release(session, "back to 100%")
                !isLive && now - a.seenAt >= KEEP_MS -> release(session, "unused for a while")
                else -> {
                    if (isLive) a.seenAt = now
                    a.live = isLive
                    maintain(session, a, gain, now, verify)
                }
            }
        }

        failures.keys.retainAll(live.keys)
        for ((session, pkg) in live) {
            if (session in attached) continue
            if (now >= (failures[session]?.retryAt ?: 0L)) attach(session, pkg, targets.getValue(pkg), now)
        }

        // Never hold an unbounded number of parked effects: drop the ones idle the longest.
        val parked = attached.entries.filter { !it.value.live }.sortedBy { it.value.seenAt }
        for (extra in parked.take((attached.size - MAX_EFFECTS).coerceAtLeast(0))) release(extra.key, "too many kept")
    }

    /** Apps whose audio can't be adjusted right now: the effect was refused twice, or another app holds it. */
    fun blockedPackages(): Set<String> {
        val blocked = failures.values.filter { it.attempts >= 2 }.mapTo(HashSet()) { it.pkg }
        attached.values.filter { it.controlLost && it.live }.mapTo(blocked) { it.pkg }
        return blocked
    }

    /** When the next failed session is due for a retry (elapsedRealtime), if any. */
    fun nextRetryAt(): Long? = failures.values.minOfOrNull { it.retryAt }

    /** True while any app is set to something other than 100%. */
    fun hasTargets(): Boolean = targets.values.any { it != 0f }

    fun isAdjusted(pkg: String): Boolean = (targets[pkg] ?: 0f) != 0f

    /**
     * How many times an effect has been put on a session so far, to tell whether a [sync] found a
     * new one. [attachedCount] can't: once [MAX_EFFECTS] are kept, a new one pushes the oldest out.
     */
    var attachments = 0L
        private set

    /** Sessions with an effect on them, playing or parked. */
    fun attachedCount(): Int = attached.size

    fun releaseAll() = attached.keys.toList().forEach { release(it, "helper stopping") }

    fun summary(): List<String> = attached.entries.sortedBy { it.key }.map { (session, a) ->
        val state = when {
            a.controlLost -> ", another app has control"
            !a.live -> ", kept for its next player"
            else -> ""
        }
        "${a.pkg} session $session: ${"%+.1f".format(a.gainDb)} dB$state"
    }

    private fun attach(session: Int, pkg: String, gain: Float, now: Long) {
        try {
            val effect = factory.create(session) { granted ->
                log.add("volume", "$pkg: ${if (granted) "got back" else "another app took"} control of session $session")
                onControlChange()
            }
            try {
                effect.apply(gain)
                effect.enabled = true
            } catch (t: Throwable) {
                effect.release()
                throw t
            }
            attached[session] = Attached(pkg, effect, gain, now).also { it.checkedAt = now }
            attachments++
            failures.remove(session)
            log.add("volume", "$pkg: attached to session $session at ${"%+.1f".format(gain)} dB")
        } catch (t: Throwable) {
            val f = failures.getOrPut(session) { Failure(pkg) }
            f.attempts++
            f.retryAt = now + (RETRY_MS shl (f.attempts - 1).coerceAtMost(RETRY_MAX_SHIFT))
            if (f.attempts == 1) {
                log.add("volume", "$pkg: can't attach to session $session (${t.javaClass.simpleName}: ${t.message})")
            } else if (f.attempts % 10 == 0) {
                log.add("volume", "$pkg: session $session still refuses the effect after ${f.attempts} tries")
            }
        }
    }

    /** Keeps one attached effect at [gain], repairing it if the engine no longer agrees. */
    private fun maintain(session: Int, a: Attached, gain: Float, now: Long, verify: Boolean) {
        try {
            if (!a.effect.hasControl()) {
                // Either another app took the engine over, or the effect is dead; only a live
                // one can still be read.
                if (a.effect.readGain() == null) throw IllegalStateException("the effect no longer answers")
                a.controlLost = true
                return
            }
            var apply = a.gainDb != gain
            if (a.controlLost) {
                a.controlLost = false
                apply = true
            }
            if (!apply && (verify || now - a.checkedAt >= CHECK_MS)) {
                a.checkedAt = now
                val actual = a.effect.readGain()
                val on = a.effect.enabled
                if (!on || actual == null || abs(actual - DynamicsGain.engineDb(gain)) > GAIN_TOLERANCE_DB) {
                    log.add("volume", "${a.pkg}: session $session was reset (enabled=$on, gain=$actual), setting it again")
                    apply = true
                }
            }
            if (apply) {
                a.effect.apply(gain)
                if (!a.effect.enabled) a.effect.enabled = true
                a.gainDb = gain
                a.checkedAt = now
            }
        } catch (t: Throwable) {
            // The effect is dead (the audio server restarted, or its engine was torn down). Drop
            // it; if the session still has a player, sync() attaches a fresh one right after.
            attached.remove(session)
            runCatching { a.effect.release() }
            log.add("volume", "${a.pkg}: lost the effect on session $session (${t.javaClass.simpleName}: ${t.message})")
        }
    }

    private fun release(session: Int, why: String) {
        val a = attached.remove(session) ?: return
        a.effect.release()
        log.add("volume", "${a.pkg}: released session $session ($why)")
    }

    companion object {
        private const val RETRY_MS = 2_000L
        private const val RETRY_MAX_SHIFT = 5 // backoff tops out at a minute

        /** How long an effect is kept on a session that has no player. */
        const val KEEP_MS = 6 * 60 * 60_000L

        /** Most sessions to hold effects on at once, playing and parked together. */
        const val MAX_EFFECTS = 32

        /** How often an untouched effect is compared with what the engine reports. */
        const val CHECK_MS = 10_000L
        private const val GAIN_TOLERANCE_DB = 0.5f

        const val MIN_DB = -60f
        const val MAX_DB = 6f
        const val MAX_PERCENT = 200

        /** Slider percent (0..200) to gain; 100% is unchanged, 0% is silent. */
        fun percentToDb(percent: Int): Float =
            if (percent <= 0) MIN_DB else (20 * log10(percent / 100.0)).toFloat().coerceIn(MIN_DB, MAX_DB)

        // Rounded, not truncated: percentToDb(70) comes back as 69.99...
        fun dbToPercent(db: Float): Int =
            if (db <= MIN_DB) 0 else (100 * 10.0.pow(db / 20.0)).roundToInt().coerceIn(0, MAX_PERCENT)

        /**
         * The next - / + level from [current]: the neighbouring multiple of [step] (so 67% goes to
         * 70% or 60% in steps of 10), within 0..[max].
         */
        fun stepPercent(current: Int, up: Boolean, max: Int, step: Int): Int {
            val now = current.coerceIn(0, max)
            return if (up) ((now / step + 1) * step).coerceAtMost(max)
            else ((now + step - 1) / step - 1).times(step).coerceAtLeast(0)
        }
    }
}
