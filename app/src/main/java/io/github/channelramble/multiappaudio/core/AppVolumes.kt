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
 * Only an app's own audio gets the effect, the kinds the App volume controls list ([AppAudio]). A
 * session that also carries a call, a ringtone, an alarm, a notification or an accessibility sound
 * is left alone, and loses its effect if it had one: an app's level must never silence its ringtone.
 *
 * Four things keep the level right from the first sample instead of a moment after it:
 *
 * * **A level can go on a session before anything plays on it.** A scan can only find a session
 *   once it has a player, and an app that has just started creates its player and starts it
 *   within 2 ms (YouTube Music on a Pixel 10 Pro Fold), so its first 0.1 to 0.2 s came out at full
 *   volume: loud, then dropping. But Android numbers sessions in order, and an app takes its
 *   number as it builds its player, most often before its media session appears, which is close
 *   to a second before its first sound. [expect] puts the level on the numbers handed out
 *   since the last look, and Android moves an effect that waits on a session to the session's
 *   first player before it makes a sound. A guess is confirmed, or dropped, by the next scans.
 *
 * * **Idle sessions get the effect too.** A player that exists but hasn't started yet is already
 *   listed, so a scan that sees it attaches before playback begins.
 * * **Effects stay on a session after its player goes away, for as long as its app runs.**
 *   Players come and go (a new track, a seek, playing again after a long pause) while the app
 *   keeps its session id. Android parks an effect whose session has no player and puts it back on
 *   the next player created with that id, before any sound comes out (AudioFlinger#createTrack).
 *   Without the effect, that player starts at full volume until a scan finds it, a moment later:
 *   the start is heard loud, then drops. Session ids aren't handed to another app while an
 *   effect holds them, so a kept effect can't land on the wrong app. A session id dies with its
 *   app's process, though, and a kept effect has a cost: Android 16 and older give no app a
 *   compressed-offload output while an effect that can't be offloaded is enabled on any session
 *   (EffectDescriptorCollection::isNonOffloadableEffectEnabled). So a kept effect goes once its
 *   app's process is gone ([processesSeen]), and otherwise only after [KEEP_RUNNING_MS], or
 *   [KEEP_MS] where the phone can't tell whether the app still runs.
 * * **Effects are checked, not trusted.** The engine can be rebuilt under us (a route change moves
 *   the session to another output; the audio server restarts), which resets or kills the effect.
 *   Each sync repairs what it finds: a reset gain is set again, a dead effect is replaced. Between
 *   syncs, [verifyAll] runs the same checks without a player list.
 *
 * The effects belong to this process, but if it dies without releasing them (Force stop, a crash,
 * an update) Android keeps each one pinned to the other app's session, still at its last gain, until
 * that app closes its audio: EffectHandle's destructor disconnects without unpinning. Attaching to
 * the session again takes such an effect over, and [adoptLeftovers] puts the ones of apps that are
 * no longer adjusted back to 100%. Right after a restart that can fail for a moment, so failed
 * sessions are retried with backoff, and apps that keep failing are reported by [blockReasons].
 */
class AppVolumes(
    private val packagesForUid: (Int) -> List<String>,
    private val log: EventLog,
    private val factory: GainEffectFactory = DynamicsGain.FACTORY,
    /** Called (on the thread the effect was created on) when an effect's control changes hands. */
    private val onControlChange: () -> Unit = {},
) {
    /** Why an adjusted app's level isn't reaching its audio (see [blockReasons]). */
    enum class Block {
        /** Android keeps refusing the effect on its audio (low-latency or direct audio, usually). */
        REFUSED,

        /** Another app's effect of the same kind controls its audio: an equalizer app's, usually. */
        TAKEN_OVER,

        /** It plays only through a player that lists no session of its own (SoundPool, up to Android 16). */
        NO_SESSION,
    }

    private class Attached(val pkg: String, var pid: Int, val effect: GainEffect, var gainDb: Float, var seenAt: Long) {
        /** Whether the last sync saw a player on this session. */
        var live = true
        var checkedAt = 0L
        var controlLost = false
        val since = seenAt

        /**
         * Whether the process that owns the session ([pid]) was in the last list of running
         * audio processes ([processesSeen]): null until a list has been read, false when the
         * lists can't speak for it (it had a player and still wasn't in one).
         */
        var running: Boolean? = null
    }

    private class Failure(val pkg: String, val firstAt: Long) {
        var attempts = 0
        var retryAt = 0L
    }

    private val attached = HashMap<Int, Attached>() // session id -> effect
    private val failures = HashMap<Int, Failure>()

    /**
     * package -> when sessions of it that refused the effect (and went away before it ever took)
     * were first refused; cleared when the app's next effect takes. Some apps play each sound on a new,
     * short-lived session, which refuses once and is gone before a retry, so no single session
     * would ever count as refused.
     */
    private val refusedGone = HashMap<String, MutableList<Long>>()

    /** Sessions whose control was already taken back from another app once. */
    private val retaken = HashSet<Int>()

    /** Adjusted apps that, at the last sync, played only through players without a session. */
    private var noSession: Set<String> = emptySet()

    /** An effect no app holds ([adoptLeftovers]) that is still to be taken over or removed. */
    private class Leftover {
        var attempts = 0
        var retryAt = 0L

        /** Whether the last sync saw a player on its session with nothing else taking it over. */
        var waiting = false
    }

    /** session id -> its leftover effect. */
    private val leftovers = HashMap<Int, Leftover>()

    /** A level put on a session ahead of its first sound (see [expect]). */
    private class Expected(val pkg: String, val effect: GainEffect, var gainDb: Float, var until: Long)

    /** session id -> the level waiting there for an app's first sound. */
    private val expected = HashMap<Int, Expected>()

    /** package -> the sessions last guessed to be its next, tried again at its next cue. */
    private val guesses = HashMap<String, List<Int>>()

    private val quiet = QuietLog(log)

    /** package -> gain in dB; packages at 0 dB are simply left alone, unless they are [balanced]. */
    var targets: Map<String, Float> = emptyMap()

    /**
     * The background apps of Music balance (see [MusicBalance]). Each keeps its effect at 100%
     * too: a hold ([applyHolds]) needs something to act on, the moment another app starts.
     */
    var balanced: Set<String> = emptySet()
        set(value) {
            field = value
            holds.keys.retainAll(value)
        }

    /** package -> the gain Music balance holds it at right now, in dB; none for an app at its own level. */
    private val holds = HashMap<String, Float>()

    /**
     * The gain [pkg] plays at: its own level, or where Music balance holds it, which is never
     * above that level.
     */
    fun gainFor(pkg: String): Float {
        val level = targets[pkg] ?: 0f
        // A muted app stays muted whatever the balance holds it at.
        if (level <= MIN_DB) return level
        val hold = holds[pkg]?.takeUnless { it.isNaN() } ?: return level
        return minOf(hold.coerceAtLeast(QUIETEST_HELD_DB), level)
    }

    /**
     * Where Music balance holds each background app ([newHolds]; an app that isn't in it plays
     * at its own level), as it changes several times a second: puts each one's new gain on its
     * sessions without a player list, and without the checks [sync] makes (they come round with
     * the next one). A change too small to hear isn't sent at all.
     */
    fun applyHolds(newHolds: Map<String, Float>) {
        holds.clear()
        for ((pkg, hold) in newHolds) if (pkg in balanced) holds[pkg] = hold
        for ((_, a) in attached) {
            if (a.pkg !in balanced) continue
            val gain = gainFor(a.pkg)
            if (abs(gain - a.gainDb) < HOLD_STEP_DB || a.controlLost) continue
            // A dead effect throws; the next sync or check says so and puts a new one on.
            runCatching {
                a.effect.nudge(gain)
                a.gainDb = gain
            }
        }
        // A level waiting on a session for the app's next sound moves along, or that sound
        // would start wherever the app was held when the level was put there.
        for (e in expected.values) {
            if (e.pkg !in balanced) continue
            val gain = gainFor(e.pkg)
            if (abs(gain - e.gainDb) < HOLD_STEP_DB) continue
            runCatching {
                e.effect.nudge(gain)
                e.gainDb = gain
            }
        }
    }

    /**
     * The gain this app's effect holds [session] at, or null when it has none there. With one,
     * the effect holds the session's volume too (see [LevelMeter]).
     */
    fun gainOn(session: Int): Float? = attached[session]?.gainDb ?: expected[session]?.gainDb

    /**
     * Brings the effects in line with [targets] for the players in [players].
     * [now] is elapsedRealtime. [verify] checks every effect against the engine right away instead
     * of waiting for its next periodic check; use it after anything that may have reset them.
     */
    fun sync(players: List<AudioDump.Player>, now: Long, verify: Boolean = false) {
        val owners = HashMap<Int, List<String>>() // uid -> packages, looked up once per sync
        val packagesOf = { uid: Int -> owners.getOrPut(uid) { packagesForUid(uid) } }

        val live = HashMap<Int, String>() // session id -> package, for adjusted apps only
        val pids = HashMap<Int, Int>() // session id -> the process its player belongs to
        val notApps = HashSet<Int>() // sessions that also carry audio that isn't an app's own
        val uids = HashMap<Int, Int>() // every session with a player -> its uid
        val sharedOnly = HashSet<String>() // adjusted apps with a started player that has no session
        for (p in players) {
            if (p.state == "released") continue
            if (p.sessionId > 0) uids[p.sessionId] = p.uid
            if (!AppAudio.isAppUid(p.uid) || !AppAudio.isAppUsage(p.usage)) {
                if (p.sessionId > 0) notApps += p.sessionId
                continue
            }
            val pkg = packagesOf(p.uid).firstOrNull { isAdjusted(it) } ?: continue
            when {
                p.sessionId > 0 -> {
                    live[p.sessionId] = pkg
                    pids[p.sessionId] = p.pid
                }
                // SoundPool up to Android 16: its tracks' own sessions aren't listed anywhere.
                p.state == "started" -> sharedOnly += pkg
            }
        }
        live.keys.removeAll(notApps)
        noSession = sharedOnly - live.values.toSet()

        clearLeftovers(uids, live, packagesOf, now)
        settleExpected(uids, live, pids, now)

        for ((session, a) in attached.entries.toList()) {
            val gain = gainFor(a.pkg)
            val isLive = session in live
            when {
                !isAdjusted(a.pkg) -> release(session, "back to 100%", now)
                session in notApps -> release(session, "it also plays a call, ringtone, alarm or system sound", now)
                !isLive && now - a.seenAt >= (if (a.running == true) KEEP_RUNNING_MS else KEEP_MS) ->
                    release(session, "unused for a long while", now)
                else -> {
                    if (isLive) {
                        a.seenAt = now
                        val pid = pids[session] ?: a.pid
                        if (pid != a.pid) {
                            a.pid = pid
                            a.running = null
                        }
                    }
                    a.live = isLive
                    maintain(session, a, gain, now, verify)
                }
            }
        }

        for ((session, f) in failures) {
            if (session !in live) refusedGone.getOrPut(f.pkg) { ArrayList() } += f.firstAt
        }
        failures.keys.retainAll(live.keys)
        retaken.retainAll(attached.keys + live.keys)
        for ((session, pkg) in live) {
            if (session in attached) continue
            if (now >= (failures[session]?.retryAt ?: 0L)) attach(session, pkg, pids[session] ?: 0, gainFor(pkg), now)
        }

        dropExtraKept(now)
        refusedGone.values.forEach { times -> times.removeAll { now - it >= REFUSAL_WINDOW_MS } }
        refusedGone.values.removeAll { it.isEmpty() }
        quiet.flush(now)
    }

    /**
     * Between scans: checks each effect on a session that had a player at the last [sync], as a
     * sync does once [CHECK_MS] has passed since its last check, without a new player list. A
     * scan may be far off during steady playback, and a reset engine plays its app at 100% until
     * the next check. What only a player list can tell (a level back at 100%, a call on the
     * session, an effect unused for a while) is left to [sync]. [now] is elapsedRealtime. Returns
     * true when an effect was lost, so a scan should put a new one on.
     */
    fun verifyAll(now: Long): Boolean {
        var lost = false
        for ((session, a) in attached.entries.toList()) {
            if (!isAdjusted(a.pkg) || !a.live) continue
            maintain(session, a, gainFor(a.pkg), now, verify = false)
            if (session !in attached) lost = true
        }
        return lost
    }

    /**
     * [pkg], an adjusted app, is getting ready to play (its media session appeared, started
     * loading or changed track): puts its level on the sessions it may be about to use, so the
     * level is there before the first sound. [fresh]: session ids handed out since the last call
     * (see [SessionIds]); [known]: sessions that have a player already, which the scans deal with.
     * The guesses made for [pkg] last time are tried again, since an app can take its session
     * number long before it plays.
     *
     * A guess can be wrong. Most wrong ones are numbers nothing ever plays on, and the level
     * waits there unheard until it's dropped after [EXPECT_MS]. If another app's sound does come
     * up on one, the scan its start causes takes the level off again (the same fraction of a
     * second, at most, that the right app would otherwise have played too loud), and that number
     * isn't guessed again. [now] is elapsedRealtime.
     */
    fun expect(pkg: String, fresh: List<Int>, known: Set<Int>, now: Long) {
        if (!isAdjusted(pkg)) return
        val gain = gainFor(pkg)
        val ids = (guesses[pkg].orEmpty() + fresh).distinct()
            .filter { it > 0 && it !in known && it !in refuted }.takeLast(MAX_GUESSES)
        if (ids.isEmpty()) {
            guesses.remove(pkg)
            return
        }
        guesses[pkg] = ids
        for (id in ids) {
            if (id in attached) continue
            val waiting = expected[id]
            if (waiting != null) {
                if (waiting.pkg == pkg) waiting.until = now + EXPECT_MS
                continue
            }
            if (expected.size >= MAX_EXPECTED) break
            try {
                val effect = factory.create(id, gain) {}
                try {
                    effect.apply(gain)
                    effect.enabled = true
                } catch (t: Throwable) {
                    effect.release()
                    throw t
                }
                expected[id] = Expected(pkg, effect, gain, now + EXPECT_MS)
            } catch (t: Throwable) {
                // Android won't take an effect on that number: the scans find the session instead.
            }
        }
    }

    /** Session numbers that turned out to be another app's, so they aren't guessed again. */
    private val refuted = LinkedHashSet<Int>()

    /**
     * Sorts out the levels [expect] put on sessions ahead of time, now that a scan shows who
     * plays where. One on a session of an adjusted app becomes that app's effect like any other
     * (at that app's level, if the guess was for another app). One on a session with any other
     * player comes off at once, and one nobody has played on comes off after [EXPECT_MS].
     */
    private fun settleExpected(uids: Map<Int, Int>, live: Map<Int, String>, pids: Map<Int, Int>, now: Long) {
        for ((session, e) in expected.entries.toList()) {
            val pkg = live[session]
            when {
                pkg != null -> {
                    expected.remove(session)
                    val gain = gainFor(pkg)
                    try {
                        if (gain != e.gainDb) e.effect.apply(gain)
                        attached[session] = Attached(pkg, pids[session] ?: 0, e.effect, gain, now).also { it.checkedAt = now }
                        attachments++
                        failures.remove(session)
                        refusedGone.remove(pkg)
                        quiet.add(pkg, "attached", now, "$pkg: its level was on session $session before its first sound (${"%+.1f".format(gain)} dB)")
                    } catch (t: Throwable) {
                        // Dead already; the attach further down puts a new one on.
                        attached.remove(session)
                        runCatching { e.effect.release() }
                    }
                }
                session in uids -> {
                    expected.remove(session)
                    e.effect.release()
                    refuted += session
                    while (refuted.size > MAX_REFUTED) refuted.remove(refuted.first())
                    log.add("volume", "session $session turned out not to be ${e.pkg}'s: took its level off again")
                }
                now >= e.until || !isAdjusted(e.pkg) -> {
                    expected.remove(session)
                    e.effect.release()
                }
            }
        }
        // An app whose session is known needs no guesses: the ones left for it were wrong.
        for (pkg in live.values.toSet()) {
            if (guesses.remove(pkg) == null) continue
            for ((session, e) in expected.entries.toList()) {
                if (e.pkg != pkg) continue
                expected.remove(session)
                e.effect.release()
            }
        }
    }

    /**
     * Whether it's time to look at which audio processes are running, for [processesSeen]: soon
     * after a new effect went on, so its app is known to be in the list at all, and every
     * [PROCESS_CHECK_MS] while an effect is kept for a session without a player. Counts as
     * asked once it says yes. A list that never comes (the dump can't be read) is asked for less
     * and less often. [now] is elapsedRealtime.
     */
    fun processCheckDue(now: Long): Boolean {
        val open = attached.values.filter { it.pid > 0 && it.running != false }
        val wanted = when {
            open.any { it.running == null && now - it.since >= FIRST_PROCESS_CHECK_MS } -> FIRST_PROCESS_CHECK_MS
            open.any { !it.live } -> PROCESS_CHECK_MS
            else -> return false
        }
        val every = if (unansweredChecks >= UNANSWERED_CHECKS) PROCESS_CHECK_SLOW_MS else wanted
        if (now - processesAskedAt < every) return false
        processesAskedAt = now
        unansweredChecks++
        return true
    }

    /**
     * The processes that use audio right now ([pids], from AudioFlinger's list of its clients; a
     * process is in it from its first sound until it dies). A kept effect whose app was in an
     * earlier list and is gone from this one is released: its session id died with the process,
     * so nothing will ever play through it again. An app that was never seen in a list, or that
     * had a player without being in one, is left to the time limit. [now] is elapsedRealtime.
     */
    fun processesSeen(pids: Set<Int>, now: Long) {
        unansweredChecks = 0
        for ((session, a) in attached.entries.toList()) {
            if (a.pid <= 0) continue
            when {
                a.pid in pids -> a.running = true
                a.running == true && !a.live -> release(session, "its app has closed", now)
                // Not listed though it has a player, or never seen listed: the list can't tell.
                a.running == null -> a.running = false
            }
        }
        quiet.flush(now)
    }

    private var processesAskedAt = Long.MIN_VALUE / 2
    private var unansweredChecks = 0

    /**
     * Sessions carrying a gain effect that no app holds anymore, as [LeftoverEffects] finds them
     * when the helper starts: most likely its own, left at the old level when the process was
     * stopped without cleaning up. Once such a session shows a player, an adjusted app's effect is
     * taken over at its level like any other, and any other is put back to 100% and removed.
     */
    fun adoptLeftovers(sessions: Collection<Int>) {
        val fresh = sessions.filter { it > 0 && it !in attached && it !in leftovers }.sorted()
        if (fresh.isEmpty()) return
        fresh.forEach { leftovers[it] = Leftover() }
        log.add("volume", "found effects a stopped helper left behind, on session(s) ${fresh.joinToString()}")
    }

    /** Adjusted apps whose level isn't reaching their audio right now, and why. */
    fun blockReasons(): Map<String, Block> {
        val reasons = HashMap<String, Block>()
        for (pkg in noSession) reasons[pkg] = Block.NO_SESSION
        for (a in attached.values) if (a.controlLost && a.live) reasons[a.pkg] = Block.TAKEN_OVER
        for (f in failures.values) if (f.attempts >= 2) reasons[f.pkg] = Block.REFUSED
        // Two refused sessions within a minute, one of them gone already, with nothing taking since.
        for ((pkg, gone) in refusedGone) {
            if (gone.size + failures.values.count { it.pkg == pkg } >= 2) reasons[pkg] = Block.REFUSED
        }
        return reasons.filterKeys { isAdjusted(it) }
    }

    /** Apps whose audio can't be adjusted right now; [blockReasons] says why. */
    fun blockedPackages(): Set<String> = blockReasons().keys

    /**
     * When the next failed session, or leftover effect that couldn't be removed yet, is due for a
     * retry (elapsedRealtime), if any. Only ones whose session still had a player at the last sync
     * count, so this is never a time already past that a scan couldn't act on.
     */
    fun nextRetryAt(): Long? =
        (failures.values.map { it.retryAt } + leftovers.values.filter { it.waiting }.map { it.retryAt }).minOrNull()

    /** True while any app is set to something other than 100%, or is a background app of Music balance. */
    fun hasTargets(): Boolean = targets.values.any { it != 0f } || balanced.isNotEmpty()

    /** Whether [pkg] has a level of its own to keep: one other than 100%, or Music balance's. */
    fun isAdjusted(pkg: String): Boolean = (targets[pkg] ?: 0f) != 0f || pkg in balanced

    /** Whether [pkg] has its level on a session that had a player at the last [sync]. */
    fun hasLiveSession(pkg: String): Boolean = attached.values.any { it.pkg == pkg && it.live }

    /**
     * How many times an effect has been put on a session so far, to tell whether a [sync] found a
     * new one. [attachedCount] can't: once [MAX_EFFECTS] are kept, a new one pushes the oldest out.
     */
    var attachments = 0L
        private set

    /** Sessions with an effect on them: playing, parked, or waiting for a first sound. */
    fun attachedCount(): Int = attached.size + expected.size

    fun releaseAll() {
        expected.values.forEach { it.effect.release() }
        expected.clear()
        guesses.clear()
        if (attached.isEmpty()) return
        val perApp = attached.values.groupingBy { it.pkg }.eachCount()
        attached.values.forEach { it.effect.release() }
        attached.clear()
        log.add("volume", "released ${perApp.entries.joinToString { "${it.key} (${it.value})" }} (helper stopping)")
    }

    fun summary(): List<String> = attached.entries.sortedBy { it.key }.map { (session, a) ->
        val state = when {
            a.controlLost -> ", another app has control"
            !a.live -> ", kept for its next player"
            else -> ""
        }
        "${a.pkg} session $session: ${"%+.1f".format(a.gainDb)} dB$state"
    } + expected.entries.sortedBy { it.key }.map { (session, e) ->
        "${e.pkg} session $session: ${"%+.1f".format(e.gainDb)} dB, waiting for its first sound"
    }

    private fun attach(session: Int, pkg: String, pid: Int, gain: Float, now: Long) {
        try {
            val effect = factory.create(session, gain) { granted ->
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
            attached[session] = Attached(pkg, pid, effect, gain, now).also { it.checkedAt = now }
            attachments++
            failures.remove(session)
            refusedGone.remove(pkg)
            quiet.add(pkg, "attached", now, "$pkg: attached to session $session at ${"%+.1f".format(gain)} dB")
        } catch (t: Throwable) {
            val f = failures.getOrPut(session) { Failure(pkg, now) }
            f.attempts++
            f.retryAt = now + (RETRY_MS shl (f.attempts - 1).coerceAtMost(RETRY_MAX_SHIFT))
            if (f.attempts == 1) {
                quiet.add(pkg, "refused the effect", now, "$pkg: can't attach to session $session (${t.javaClass.simpleName}: ${t.message})", burst = 1)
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
                if (a.live && retaken.add(session)) {
                    // Another app's effect of the same kind (an equalizer) shares the session's
                    // engine, and the newest of equal priority controls it, so attaching anew takes
                    // it back. Only once per session: two apps must not keep taking it from each other.
                    attached.remove(session)
                    a.effect.release()
                    log.add("volume", "${a.pkg}: another app's effect controls session $session, taking it back once")
                    attach(session, a.pkg, a.pid, gain, now)
                    return
                }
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

    /**
     * Leftover effects ([adoptLeftovers]) are dealt with once their session shows a player. An
     * adjusted app's is left to the attach that follows, which takes it over at the app's level;
     * it stays listed until that attach has worked, so an app set back to 100% before then still
     * gets its leftover removed. Any other is taken over at 100% and released, which removes it
     * for good. Right after a restart that can fail for a moment, so failed attempts are spaced
     * out like failed attaches rather than used up by a quick run of scans.
     */
    private fun clearLeftovers(uids: Map<Int, Int>, live: Map<Int, String>, packagesOf: (Int) -> List<String>, now: Long) {
        for ((session, left) in leftovers.entries.toList()) {
            left.waiting = false
            // Ours now: taken over at the app's level.
            if (session in attached) {
                leftovers.remove(session)
                continue
            }
            // Nothing plays through it until its session has a player; an adjusted app's is about
            // to be taken over by the attach below.
            if (session !in uids || session in live) continue
            left.waiting = true
            if (now < left.retryAt) continue
            val uid = uids.getValue(session)
            val owner = packagesOf(uid).firstOrNull() ?: "uid $uid"
            try {
                factory.create(session, 0f) {}.release()
                leftovers.remove(session)
                log.add("volume", "$owner: put session $session back to 100% (a stopped helper had left its effect on it)")
            } catch (t: Throwable) {
                left.attempts++
                left.retryAt = now + (RETRY_MS shl (left.attempts - 1).coerceAtMost(RETRY_MAX_SHIFT))
                val givingUp = left.attempts >= LEFTOVER_TRIES
                if (givingUp) leftovers.remove(session)
                log.add(
                    "volume",
                    "$owner: can't clear the effect left on session $session (${t.javaClass.simpleName}: ${t.message})" +
                        if (givingUp) ", giving up" else "",
                )
            }
        }
    }

    /**
     * Never holds an unbounded number of kept effects. Each app keeps [MAX_KEPT_PER_APP] at most, so
     * an app that plays each sound on a new session can only push out its own, and all of them
     * together stay within [MAX_EFFECTS]. The ones unused the longest go first.
     */
    private fun dropExtraKept(now: Long) {
        val kept = attached.entries.filter { !it.value.live }.sortedBy { it.value.seenAt }
        for (own in kept.groupBy({ it.value.pkg }, { it.key }).values) {
            own.take((own.size - MAX_KEPT_PER_APP).coerceAtLeast(0)).forEach { release(it, "too many kept", now) }
        }
        val left = attached.entries.filter { !it.value.live }.sortedBy { it.value.seenAt }.map { it.key }
        left.take((attached.size - MAX_EFFECTS).coerceAtLeast(0)).forEach { release(it, "too many kept", now) }
    }

    private fun release(session: Int, why: String, now: Long) {
        val a = attached.remove(session) ?: return
        a.effect.release()
        quiet.add(a.pkg, "released", now, "${a.pkg}: released session $session ($why)")
    }

    companion object {
        private const val RETRY_MS = 2_000L
        private const val RETRY_MAX_SHIFT = 5 // backoff tops out at a minute

        /**
         * How long an effect is kept on a session that has no player when the phone can't tell
         * whether its app still runs: as long as an app plausibly keeps a player around between
         * uses. Three minutes, as one test build had it, brought the loud starts back: playing
         * again after a longer pause began at full volume.
         */
        const val KEEP_MS = 6 * 60 * 60_000L

        /** The same for an app that is known to be running; only a reused process id needs a limit at all. */
        const val KEEP_RUNNING_MS = 24 * 60 * 60_000L

        /** How long a level waits on a guessed session for a first sound (see [expect]); each cue starts it again. */
        const val EXPECT_MS = 10 * 60_000L

        /** Most sessions guessed for one app at a time, most levels waiting in all, and wrong guesses remembered. */
        const val MAX_GUESSES = 6
        const val MAX_EXPECTED = 12
        const val MAX_REFUTED = 64

        /** How long after an effect went on its app's process is first looked for (see [processCheckDue]). */
        const val FIRST_PROCESS_CHECK_MS = 5_000L

        /** How often the running processes are looked at while an effect is kept without a player. */
        const val PROCESS_CHECK_MS = 5 * 60_000L

        /** The same once [UNANSWERED_CHECKS] looks in a row got no list. */
        const val PROCESS_CHECK_SLOW_MS = 60 * 60_000L
        const val UNANSWERED_CHECKS = 3

        /** Most kept effects per app; see [dropExtraKept]. */
        const val MAX_KEPT_PER_APP = 4

        /** Most sessions to hold effects on at once, playing and parked together. */
        const val MAX_EFFECTS = 32

        /** How long refused sessions count towards reporting their app (see [blockReasons]). */
        const val REFUSAL_WINDOW_MS = 60_000L

        /** Attempts at clearing a leftover effect, spaced like attach retries, before giving up on it. */
        const val LEFTOVER_TRIES = 5

        /** How often an untouched effect is compared with what the engine reports. */
        const val CHECK_MS = 10_000L
        private const val GAIN_TOLERANCE_DB = 0.5f

        /** The smallest change of a held app's gain worth a call into the audio server. */
        const val HOLD_STEP_DB = 0.2f

        /** How far down Music balance may take an app that isn't muted: 1%, the least a level can be. */
        const val QUIETEST_HELD_DB = -40f

        const val MIN_DB = -60f
        const val MAX_DB = 6f
        const val MAX_PERCENT = 200

        /** Slider percent (0..200) to gain; 100% is unchanged, 0% is silent. */
        fun percentToDb(percent: Int): Float =
            if (percent <= 0) MIN_DB else (20 * log10(percent / 100.0)).toFloat().coerceIn(MIN_DB, MAX_DB)

        // Rounded, not truncated: percentToDb(70) comes back as 69.99...
        fun dbToPercent(db: Float): Int =
            when {
                // No number is no adjustment: 100%, the level nothing was done to.
                db.isNaN() -> 100
                db <= MIN_DB -> 0
                else -> (100 * 10.0.pow(db / 20.0)).roundToInt().coerceIn(0, MAX_PERCENT)
            }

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

/**
 * Keeps one busy app from flooding the event log, which holds 600 lines and which problem reports
 * depend on: a game that plays each sound on a new session would add an attach and a release line
 * for every sound. Per app and kind, the first few lines a minute are written as they come; the
 * rest are counted, and one line sums them up once the minute is over. Refusals get one line a
 * minute: the first says why, and the rest would only repeat it.
 */
private class QuietLog(private val log: EventLog) {
    private data class Key(val pkg: String, val what: String)

    private class Minute(val start: Long) {
        var written = 0
        var skipped = 0
    }

    private val minutes = HashMap<Key, Minute>()

    /** Writes [line] unless [pkg] already had [burst] lines of [what] ("attached", ...) this minute. */
    fun add(pkg: String, what: String, now: Long, line: String, burst: Int = BURST) {
        val key = Key(pkg, what)
        val minute = minutes[key]?.takeIf { now - it.start < WINDOW_MS }
            ?: Minute(now).also { fresh -> minutes.put(key, fresh)?.let { summarize(key, it) } }
        if (minute.written < burst) {
            minute.written++
            log.add("volume", line)
        } else {
            minute.skipped++
        }
    }

    /** Sums up the minutes that are over. */
    fun flush(now: Long) {
        for ((key, minute) in minutes.filterValues { now - it.start >= WINDOW_MS }) {
            summarize(key, minute)
            minutes.remove(key)
        }
    }

    private fun summarize(key: Key, minute: Minute) {
        if (minute.skipped > 0) log.add("volume", "${key.pkg}: and ${minute.skipped} more sessions ${key.what} within that minute")
    }

    companion object {
        const val BURST = 4
        const val WINDOW_MS = 60_000L
    }
}
