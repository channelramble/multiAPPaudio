package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.BalanceRule as Rule
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * What the invariant tests of Music balance are built from (MusicBalanceInvariantsTest and its
 * neighbours): calls into the engine as data ([Op]), so that a sequence can be made from a seed,
 * replayed, cut down and printed; a runner that makes each call and checks what must hold after
 * every one ([BalanceRun]); a generator of sequences ([BalanceGen]); and AppVolumes with effects
 * that only remember what they were told ([VolumesProbe]).
 *
 * Nothing here is a test by itself. All of it is deterministic: the same seed gives the same
 * sequence, and the same sequence the same result.
 */

/** One call into MusicBalance, or something that happens around it. Times are relative, so a sequence stays valid when calls are cut out of it. */
internal sealed interface Op {

    /** One background app in a step: see MusicBalance.Sound. */
    data class Play(val pkg: String, val level: Float?, val own: Float = 0f, val measured: Boolean = true)

    /** [after] ms after the last call, a step with [apps] playing and [primary] read from everything else. */
    data class Step(val after: Long, val primary: Float?, val apps: List<Play>) : Op

    /** Time passes without a step. */
    data class Wait(val ms: Long) : Op

    data class Prime(val pkgs: List<String>) : Op

    data object PrimaryStarted : Op

    /** A player that was heard a moment ago plays on after a pause. */
    data object PrimaryResumed : Op

    data object PrimaryGone : Op

    data object ForgetPrimary : Op

    data class SetByHand(val pkg: String, val gain: Float) : Op

    data class SetForNow(val pkg: String, val gain: Float) : Op

    data class BeginHand(val pkg: String) : Op

    data class UndoHand(val pkg: String) : Op

    data object ReleasePrimed : Op

    /** How loud the music stays is changed (MusicBalance.down). */
    data class SetDown(val db: Float) : Op

    data class ResetOffset(val pkg: String) : Op

    data class Release(val pkg: String) : Op

    data object ReleaseAll : Op

    data class TrackChanged(val pkg: String, val key: String?, val known: Float?, val lengthMs: Long?) : Op

    data class TrackSoFar(val pkg: String) : Op

    /** The helper restarts: a new engine from what the old one would have saved (offsets, last, holds). */
    data object Restart : Op

    /** The service has saved the offsets: `changed` is set back to false. */
    data object Saved : Op

    /** A call that only reads ([what]: which), [fromNow] ms from now where it takes a time. */
    data class Ask(val what: Int, val pkg: String, val fromNow: Long, val ms: Long) : Op

    /** Hostile only: the clock is somewhere else from now on. */
    data class ClockSet(val now: Long) : Op

    /**
     * From here on the readings of [pkgs] are [db] louder wherever they sound, in the second of
     * two runs of the same sequence (see [pairBroken]); nothing in the first.
     */
    data class Louder(val pkgs: Set<String>, val db: Float) : Op
}

/** What an engine is built from, and when its first call comes. */
internal data class Start(
    val at: Long = 10_000L,
    val offsets: Map<String, Float> = emptyMap(),
    val last: Map<String, Float> = emptyMap(),
    val held: Set<String> = emptySet(),
)

/** A rule that didn't hold: [rule] names it (see [BalanceRule]), [detail] says how. [at]: the index of the call it broke after. */
internal class Broken(val rule: String, val detail: String, val at: Int = -1) : AssertionError("$rule: $detail")

/**
 * The rules [BalanceRun] checks. 1 to 9 carry the numbers of the list this work was given;
 * the rest came of reading what the code and its comments promise.
 */
internal object BalanceRule {
    const val THROWS = "1a nothing throws"
    const val FINITE = "1b nothing returned or stored is NaN or infinite"
    const val ABOVE_OWN = "2a a hold never goes above the app's own level"
    const val RANGE = "2b a hold stays within MIN_GAIN_DB..MAX_GAIN_DB"
    const val VOLUMES = "2c through AppVolumes: never above its own level, muted stays muted"
    const val FREED = "3b let go by hand, it isn't held again before the primary is heard"
    const val LOUDER = "4a louder readings never give a higher hold"
    const val OFFSETS = "5a offsets stay within MIN_OFFSET_DB..MAX_OFFSET_DB"
    const val LAST = "5b last stays within MIN_GAIN_DB..MAX_GAIN_DB"
    const val HOLDING = "5c holding implies held, under something heard within HOLD_MS"
    const val HOLDS = "5d holds() is exactly the apps that are held, and busy says whether there are any"
    const val SLEW = "6b a step moves a hold no further than its rates allow for the time it stands for (after a gap: none, but for the way back up)"
    const val TRACK = "7 what trackChanged and trackSoFar return"
    const val RESTART = "9 a restart holds the same apps, each where it was last held under something and no higher than it was"
    const val RETURNED = "10 a step returns exactly where each app in it is held"
    const val BEGINS = "11 a hold only begins under primary audio heard within HOLD_MS, for an app whose loudness is known and that has an offset"
    const val KEPT = "12 a held app isn't let go within MIN_HOLD_MS of the primary's last sound"
    const val FRAME = "13 a call changes nothing but what it says it changes"
    const val CHANGED = "14 an offset that changed is flagged to be saved"
    const val UNDER_LAST = "15 an app is never held below where it was last held under something"
    const val HURRY = "16 hurry means a sounding app is held"
    const val TEXT = "17 the summary has a line for each app and one for the primary, in order"
}

/**
 * Makes calls on a MusicBalance and throws [Broken] at the first rule one of them breaks.
 *
 * [strict]: the input is sane (finite levels within a few hundred dB, own levels a control can
 * set, a clock that never goes back), so every rule applies. Without it only the rules that hold
 * whatever comes in are checked: nothing throws, and the views of what is held agree. It can
 * be set later: a run of hostile calls then goes on as a sane one, of which every rule holds
 * if the hostile ones left nothing behind.
 * [volumes]: what is held is also put on through an AppVolumes after every step.
 */
internal class BalanceRun(
    start: Start, var strict: Boolean = true, volumes: Boolean = false,
    /** How often each thing worth reaching was reached, by name: says how deep the sequences get. */
    private val seen: MutableMap<String, Int>? = null,
    /** Whether this is the second of two runs of one sequence, the one [Op.Louder] makes louder. */
    private val twin: Boolean = false,
) {

    var engine = MusicBalance(start.offsets, start.last, start.held)
        private set
    var now = start.at
        private set

    /**
     * The apps the engine has an entry for: the ones it lists in its summary. A new engine
     * has one for each app it was given an offset or a last gain for and kept it.
     */
    private val known = HashSet<String>(engine.offsets().keys + engine.last().keys)
    private var lastStepAt = NEVER

    /** The own level each app had in its last step. */
    private val own = HashMap<String, Float>()

    /** Let go with release() and not heard under anything, primed or set by hand since. */
    private val freed = HashSet<String>()

    /** Reset while held (resetOffset) and not stepped since: their next move is made at once. */
    private val jumps = HashSet<String>()

    /**
     * The apps whose loudness the engine has something to go by: they have sounded since it was
     * built, or one of their tracks came with how loud it got the last time. (Stated as "has
     * sounded" at first: that was too strong. A known track is held from its first second, which
     * as a rule comes before its first reading.)
     */
    private val sounded = HashSet<String>()

    private val trackKey = HashMap<String, String?>()
    private val trackLength = HashMap<String, Float?>()

    /** For how long each app has sounded in steps since its track began: no more seconds than that were counted. */
    private val trackHeardMs = HashMap<String, Long>()

    private var holds: Map<String, Float> = emptyMap()
    private var offsets: Map<String, Float> = emptyMap()
    private var last: Map<String, Float> = emptyMap()
    private var wasHolds: Map<String, Float> = emptyMap()
    private var wasOffsets: Map<String, Float> = emptyMap()
    private var wasLast: Map<String, Float> = emptyMap()
    private var calls = 0
    private val probe = if (volumes) VolumesProbe() else null
    private var louder: Op.Louder? = null

    init {
        settle(first = true)
        if (strict) for ((pkg, gain) in holds) {
            need(pkg in start.held && same(gain, last[pkg]), Rule.RESTART) { "$pkg starts held at $gain, last ${last[pkg]}, held ${start.held}" }
        }
    }

    private inline fun need(ok: Boolean, rule: String, detail: () -> String) {
        if (!ok) throw Broken(rule, detail())
    }

    private fun saw(what: String) {
        if (seen != null) seen[what] = (seen[what] ?: 0) + 1
    }

    /** Makes one call and checks the rules. Throws [Broken]. */
    fun apply(op: Op) {
        try {
            run(op)
        } catch (b: Broken) {
            throw b
        } catch (t: Throwable) {
            throw Broken(Rule.THROWS, "${op.show()} threw $t")
        }
    }

    private fun run(op: Op) {
        when (op) {
            is Op.Step -> step(op)
            is Op.Wait -> now += op.ms
            is Op.ClockSet -> now = op.now
            is Op.Louder -> if (twin) louder = op
            is Op.Prime -> {
                engine.prime(op.pkgs)
                freed -= op.pkgs.toSet()
                settle()
                if (strict) {
                    // Also one that was on its way back up: it goes back down to where it was last held.
                    val moved = op.pkgs.filter {
                        it in known && wasOffsets[it] != null && wasLast[it].let { last -> last != null && wasHolds[it].let { h -> h == null || h > last } }
                    }
                    if (moved.isNotEmpty()) saw("an app primed where it was last held")
                    for (pkg in moved) {
                        need(same(holds[pkg], wasLast[pkg]), Rule.FRAME) { "primed, $pkg is at ${holds[pkg]}, last held at ${wasLast[pkg]}" }
                    }
                    unchanged("prime", holdsBut = moved)
                }
            }
            Op.PrimaryStarted -> {
                engine.primaryStarted()
                settle()
                if (strict) unchanged("primaryStarted")
            }
            Op.PrimaryResumed -> {
                engine.primaryStarted(resumed = true)
                settle()
                if (strict) unchanged("primaryStarted(resumed)")
            }
            Op.PrimaryGone -> {
                engine.primaryGone()
                settle()
                if (strict) unchanged("primaryGone")
            }
            Op.ForgetPrimary -> {
                engine.forgetPrimary(now)
                settle()
                if (strict) {
                    unchanged("forgetPrimary")
                    need(!engine.heardWithin(now, Long.MAX_VALUE), Rule.FRAME) { "the primary was forgotten and still counts as heard" }
                    for (pkg in known) {
                        need(!engine.holding(pkg, now), Rule.FRAME) { "the primary was forgotten and $pkg still counts as held under it" }
                    }
                }
            }
            is Op.SetByHand -> {
                engine.setByHand(op.pkg, op.gain)
                // A gain that is no number may be turned away before the app is so much as noted.
                if (!op.gain.isNaN() || engine.held(op.pkg) != null) known += op.pkg
                freed -= op.pkg
                settle()
                saw(if (wasHolds[op.pkg] != null) "a held app set by hand" else "an app at its own level set by hand")
                if (strict) {
                    val gain = op.gain.coerceIn(MusicBalance.MIN_GAIN_DB, MusicBalance.MAX_GAIN_DB)
                    need(same(holds[op.pkg], gain), Rule.FRAME) { "set by hand to ${op.gain}, ${op.pkg} is at ${holds[op.pkg]}" }
                    need(same(last[op.pkg], gain), Rule.FRAME) { "set by hand to ${op.gain}, ${op.pkg} was last held at ${last[op.pkg]}" }
                    // How far under that is, is an offset at once, as well as it can be told.
                    unchanged("setByHand", holdsBut = listOf(op.pkg), offsetsBut = listOf(op.pkg), lastBut = listOf(op.pkg))
                    if (!same(offsets[op.pkg], wasOffsets[op.pkg])) saw("an offset taken from a level set by hand")
                }
            }
            is Op.SetForNow -> {
                engine.setForNow(op.pkg, op.gain)
                if (!op.gain.isNaN() || engine.held(op.pkg) != null) known += op.pkg
                freed -= op.pkg
                settle()
                saw("an app set somewhere for now")
                if (strict) {
                    val gain = op.gain.coerceIn(MusicBalance.MIN_GAIN_DB, MusicBalance.MAX_GAIN_DB)
                    need(same(holds[op.pkg], gain), Rule.FRAME) { "set for now to ${op.gain}, ${op.pkg} is at ${holds[op.pkg]}" }
                    // Where it was last held under something stays, unless that was above it.
                    val was = wasLast[op.pkg]
                    need(same(last[op.pkg], if (was == null || was > gain) gain else was), Rule.FRAME) {
                        "set for now to ${op.gain}, ${op.pkg} was last held at ${last[op.pkg]} (before: $was)"
                    }
                    unchanged("setForNow", holdsBut = listOf(op.pkg), lastBut = listOf(op.pkg))
                }
            }
            is Op.BeginHand -> {
                engine.beginHand(op.pkg)
                known += op.pkg
                settle()
                if (strict) unchanged("beginHand")
            }
            is Op.UndoHand -> {
                engine.undoHand(op.pkg)
                settle()
                if (strict) {
                    need((holds[op.pkg] == null) == (wasHolds[op.pkg] == null), Rule.FRAME) {
                        "undoHand took ${op.pkg} from ${wasHolds[op.pkg]} to ${holds[op.pkg]}"
                    }
                    unchanged("undoHand", holdsBut = listOf(op.pkg), offsetsBut = listOf(op.pkg), lastBut = listOf(op.pkg))
                }
            }
            is Op.SetDown -> {
                val was = engine.down
                engine.down = op.db
                settle()
                saw("how loud the music stays changed")
                need(engine.down in MusicBalance.MIN_DOWN_DB..MusicBalance.MAX_DOWN_DB, Rule.FRAME) { "the aim is ${engine.down}" }
                if (strict) {
                    val by = engine.down - was
                    // Held apps go that much further down (or up) at once, as far as a hold
                    // goes; nothing begins or ends for it, and no offset is touched.
                    for (pkg in known) {
                        val before = wasHolds[pkg]
                        val after = holds[pkg]
                        need((before == null) == (after == null), Rule.FRAME) { "a change of aim took $pkg from $before to $after" }
                        if (before != null && after != null && by != 0f) {
                            val moved = (before - by).coerceIn(MusicBalance.MIN_GAIN_DB, MusicBalance.MAX_GAIN_DB)
                            need(same(after, before) || abs(after - moved) < EPS, Rule.FRAME) { "a change of aim by $by took $pkg from $before to $after" }
                        }
                    }
                    unchanged("a change of aim", holdsBut = known, lastBut = known)
                    if (by != 0f) jumps += holds.keys
                }
            }
            Op.ReleasePrimed -> {
                engine.releasePrimed()
                settle()
                if (strict) {
                    for (pkg in known) {
                        need(holds[pkg] == null || same(holds[pkg], wasHolds[pkg]), Rule.FRAME) {
                            "releasePrimed moved $pkg from ${wasHolds[pkg]} to ${holds[pkg]}"
                        }
                    }
                    unchanged("releasePrimed", holdsBut = known)
                }
            }
            is Op.ResetOffset -> {
                engine.resetOffset(op.pkg)
                known += op.pkg
                settle()
                if (holds[op.pkg] != null) jumps += op.pkg
                if (holds[op.pkg] != null) saw("a held app's offset reset")
                if (strict) {
                    need(offsets[op.pkg] == MusicBalance.DEFAULT_OFFSET_DB, Rule.FRAME) { "reset, the offset of ${op.pkg} is ${offsets[op.pkg]}" }
                    unchanged("resetOffset", offsetsBut = listOf(op.pkg))
                }
            }
            is Op.Release -> {
                engine.release(op.pkg)
                if (op.pkg in known) freed += op.pkg
                jumps -= op.pkg
                settle()
                if (strict) {
                    need(holds[op.pkg] == null, Rule.FRAME) { "released, ${op.pkg} is at ${holds[op.pkg]}" }
                    unchanged("release", holdsBut = listOf(op.pkg))
                }
            }
            Op.ReleaseAll -> {
                engine.releaseAll()
                jumps.clear()
                settle()
                need(holds.isEmpty() && !engine.busy, Rule.FRAME) { "all released, still held: $holds, busy ${engine.busy}" }
                if (strict) {
                    unchanged("releaseAll", holdsBut = wasHolds.keys)
                    need(!engine.heardWithin(now, Long.MAX_VALUE), Rule.FRAME) { "all released, the primary still counts as heard" }
                }
            }
            is Op.TrackChanged -> trackChanged(op)
            is Op.TrackSoFar -> {
                val soFar = engine.trackSoFar(op.pkg)
                settle()
                if (strict) {
                    unchanged("trackSoFar")
                    if (soFar != null) learned(op.pkg, soFar, "trackSoFar")
                }
            }
            Op.Restart -> restart()
            Op.Saved -> engine.changed = false
            is Op.Ask -> {
                val at = now + op.fromNow
                when (op.what) {
                    0 -> engine.held(op.pkg)
                    1 -> engine.holds()
                    2 -> engine.holding(op.pkg, at)
                    3 -> engine.heardWithin(at, op.ms)
                    4 -> engine.summary(at)
                    5 -> engine.offsets()
                    6 -> engine.last()
                    else -> engine.busy
                }
                settle()
                if (strict) unchanged("a question")
            }
        }
    }

    private fun step(asGiven: Op.Step) {
        val more = louder
        val op = if (more == null) asGiven else asGiven.copy(
            apps = asGiven.apps.map {
                if (it.pkg in more.pkgs && it.level != null && it.level > MusicBalance.GATE_DB) it.copy(level = it.level + more.db) else it
            },
        )
        now += op.after
        val running = lastStepAt != NEVER && now - lastStepAt in 0..MusicBalance.MAX_STEP_MS
        val dt = if (running) now - lastStepAt else 0L
        // A step after a gap stands for no time, but for the way back up: there it stands
        // for as long as a step can, so that steps that only ever come one at a time (a phone
        // half asleep) still let an app go that nothing is over any more.
        val away = if (running || lastStepAt == NEVER) dt else (now - lastStepAt).coerceIn(0, MusicBalance.MAX_STEP_MS)
        lastStepAt = now
        val background = LinkedHashMap<String, MusicBalance.Sound>()
        for (p in op.apps) {
            background[p.pkg] = MusicBalance.Sound(p.level, p.own, p.measured)
            known += p.pkg
            own[p.pkg] = p.own
        }
        val gains = engine.step(now, background, op.primary)
        if (op.primary != null && op.primary > MusicBalance.PRIMARY_GATE_DB) freed.clear()
        for (p in op.apps) {
            if (p.level != null && p.level > MusicBalance.GATE_DB) {
                sounded += p.pkg
                trackHeardMs[p.pkg] = (trackHeardMs[p.pkg] ?: 0L) + dt
            }
        }
        settle()
        need(gains.keys == background.keys, Rule.RETURNED) { "a step with ${background.keys} returned ${gains.keys}" }
        for (p in op.apps) {
            val gain = gains[p.pkg]
            need(same(gain, holds[p.pkg]), Rule.RETURNED) { "the step returned $gain for ${p.pkg}, which is held at ${holds[p.pkg]}" }
        }
        saw("steps")
        if (holds.isNotEmpty()) saw("steps with something held")
        if (engine.hurry) saw("steps that ask for the next one soon")
        // Out of the step, or let go: no move at once is owed any more.
        val jumped = jumps.filterTo(HashSet()) { it in background }
        jumps.removeAll { it in background || holds[it] == null }
        if (!strict) return
        val seconds = dt / 1000f
        for (p in op.apps) {
            val gain = gains[p.pkg]
            val was = wasHolds[p.pkg]
            val sounding = p.level != null && p.level > MusicBalance.GATE_DB
            val what = "${p.pkg} (own ${p.own}, level ${p.level}, was at $was, $dt ms on)"
            if (seen != null) {
                if (was == null && gain != null) saw("a hold begun in a step")
                if (was != null && gain == null) saw("a hold ended in a step")
                if (was != null && gain != null && gain < was - 3f) saw("a hold taken down by more than 3 dB in a step")
                if (gain != null && p.own <= AppVolumes.MIN_DB) saw("a muted app held")
                if (gain != null && !p.measured) saw("an unmeasured app held")
                if (was != null && was > p.own && p.own > AppVolumes.MIN_DB) saw("a step that finds an app held above its own level")
                if (p.pkg in jumped) saw("a move made at once after a reset")
                val offset = offsets[p.pkg]
                if (offset != null && offset != wasOffsets[p.pkg]) {
                    saw(
                        when {
                            offset == MusicBalance.DEFAULT_OFFSET_DB -> "an offset set to the default"
                            p.own < 0f && wasOffsets[p.pkg] == null -> "an offset taken from how the app was turned down by hand"
                            else -> "an offset taken from a level set by hand"
                        },
                    )
                }
            }
            if (p.own > AppVolumes.MIN_DB && gain != null) {
                // 2a. Held above its own level on the way in (set there by hand, or its own
                // level was lowered since): it comes down, as fast as anything does.
                if (was == null || was <= p.own) {
                    need(gain <= p.own, Rule.ABOVE_OWN) { "$what is held at $gain" }
                } else {
                    need(gain <= max(p.own, was - MusicBalance.DOWN_DB_PER_S * seconds) + EPS, Rule.ABOVE_OWN) { "$what is held at $gain" }
                }
            }
            if (p.own > AppVolumes.MIN_DB) {
                // 6b. What is heard: no louder than its own level, whatever the hold says.
                val from = min(was ?: p.own, p.own)
                val to = min(gain ?: p.own, p.own)
                if (!(p.pkg in jumped || (!sounding && p.measured))) {
                    val up = max(max(MusicBalance.UP_DB_PER_S, MusicBalance.RELEASE_DB_PER_S) * seconds, MusicBalance.RELEASE_DB_PER_S * away / 1000f) + EPS
                    need(to - from <= up, Rule.SLEW) { "$what went up to $gain: ${to - from} dB, more than $up" }
                    val down = MusicBalance.DOWN_DB_PER_S * seconds + EPS
                    need(from - to <= down, Rule.SLEW) { "$what went down to $gain: ${from - to} dB, more than $down" }
                }
            } else if (gain != null) {
                // Muted, it is where it would be held against full level, or where it was.
                need(gain <= max(0f, was ?: 0f), Rule.ABOVE_OWN) { "$what, muted, is held at $gain" }
            }
            if (was == null && gain != null) {
                need(engine.heardWithin(now, MusicBalance.HOLD_MS), Rule.BEGINS) { "$what is held at $gain with nothing heard" }
                need(p.pkg in sounded, Rule.BEGINS) { "$what is held at $gain, and nothing is known of how loud it is" }
                need(offsets[p.pkg] != null, Rule.BEGINS) { "$what is held at $gain and has no offset" }
            }
            if (was != null && gain == null) {
                need(!engine.heardWithin(now, MusicBalance.MIN_HOLD_MS), Rule.KEPT) { "$what was let go" }
            }
        }
        for (pkg in known) {
            if (pkg in background) continue
            need(same(holds[pkg], wasHolds[pkg]) || (holds[pkg] == null && !engine.heardWithin(now, MusicBalance.MIN_HOLD_MS)), Rule.FRAME) {
                "a step without $pkg moved it from ${wasHolds[pkg]} to ${holds[pkg]}"
            }
        }
        unchanged("a step", holdsBut = known, offsetsBut = background.keys, lastBut = background.keys)
        need(!engine.hurry || op.apps.any { it.level != null && it.level > MusicBalance.GATE_DB && gains[it.pkg] != null }, Rule.HURRY) {
            "hurry with $gains for ${op.apps}"
        }
        probe?.check(own, known, holds)?.let { throw Broken(Rule.VOLUMES, it) }
    }

    private fun trackChanged(op: Op.TrackChanged) {
        val same = op.key != null && op.key == trackKey[op.pkg] && op.pkg in known
        val soFar = engine.trackSoFar(op.pkg)
        val text = if (strict && same) engine.summary(now) else null
        val ended = engine.trackChanged(op.pkg, op.key, op.known, op.lengthMs)
        known += op.pkg
        val length = op.lengthMs?.takeIf { it > 0 }?.let { it / 1000f }
        if (same) {
            if (length != null) trackLength[op.pkg] = length
        } else {
            if (strict) {
                need((ended == null) == (soFar == null), Rule.TRACK) { "trackSoFar said ${soFar?.show()}, trackChanged returned ${ended?.show()}" }
                if (ended != null && soFar != null) {
                    need(ended.key == soFar.key && ended.loudDb == soFar.loudDb && ended.whole == soFar.whole, Rule.TRACK) {
                        "trackSoFar said ${soFar.show()}, trackChanged returned ${ended.show()}"
                    }
                    learned(op.pkg, ended, "trackChanged")
                    saw(if (ended.whole) "a track learned whole" else "a track learned in part")
                }
            }
            trackKey[op.pkg] = op.key
            trackLength[op.pkg] = length
            trackHeardMs[op.pkg] = 0L
            if (op.known != null && op.known.isFinite()) sounded += op.pkg
        }
        settle()
        if (!strict) return
        // A track that ends takes with it what its offset still owed to a level set by hand
        // (see MusicBalance.keepHandLevel): that is part of the offset from then on.
        unchanged("trackChanged", offsetsBut = if (same) emptyList() else listOf(op.pkg))
        if (same) {
            need(ended == null, Rule.TRACK) { "the same track named again returned ${ended?.show()}" }
            need(engine.summary(now) == text, Rule.TRACK) { "the same track named again changed\n$text\nto\n${engine.summary(now)}" }
            val after = engine.trackSoFar(op.pkg)
            need(after?.key == soFar?.key && after?.loudDb == soFar?.loudDb, Rule.TRACK) {
                "the same track named again: ${soFar?.show()} became ${after?.show()}"
            }
        } else {
            need(engine.trackSoFar(op.pkg) == null, Rule.TRACK) {
                "a track that has only just begun is already known: ${engine.trackSoFar(op.pkg)?.show()}"
            }
        }
    }

    /** What is said to have been heard of [pkg]'s track. */
    private fun learned(pkg: String, heard: MusicBalance.Learned, from: String) {
        val what = "$from for $pkg gave ${heard.show()}"
        need(heard.loudDb.isFinite(), Rule.TRACK) { what }
        need(heard.loudDb in MusicBalance.HEARD_MIN_DB..LOUDEST_LEARNED_DB, Rule.TRACK) { what }
        need(heard.key == trackKey[pkg], Rule.TRACK) { "$what, its track is ${trackKey[pkg]}" }
        val seconds = (trackHeardMs[pkg] ?: 0L) / 1000
        need(seconds >= MusicBalance.MIN_TRACK_S, Rule.TRACK) { "$what after $seconds s of it at the most" }
        if (heard.whole) {
            val enough = trackLength[pkg]?.times(MusicBalance.WHOLE_SHARE) ?: MusicBalance.WHOLE_S
            need(seconds >= enough, Rule.TRACK) { "$what, whole, after $seconds s at the most of ${trackLength[pkg]} s" }
        }
    }

    private fun restart() {
        val savedOffsets = engine.offsets()
        val savedLast = engine.last()
        val savedHolds = engine.holds()
        val fresh = MusicBalance(savedOffsets, savedLast, savedHolds.keys, engine.down)
        if (strict) {
            need(fresh.holds().keys == savedHolds.keys, Rule.RESTART) { "held ${savedHolds.keys} before, ${fresh.holds().keys} after" }
            for ((pkg, gain) in savedHolds) {
                // An app on its way back up is put back where it was last held under something:
                // only that is saved. Never above where it was (see the tests for what is heard).
                val to = fresh.held(pkg)
                need(same(to, savedLast[pkg]) && to != null && to <= gain, Rule.RESTART) {
                    "$pkg was at $gain (last ${savedLast[pkg]}) before, at $to after"
                }
                saw(if (to != null && to < gain) "a restart that finds an app on its way back up" else "a restart that finds an app held")
            }
            need(fresh.last() == savedLast, Rule.RESTART) { "last was $savedLast before, ${fresh.last()} after" }
            need(fresh.offsets() == savedOffsets, Rule.RESTART) { "offsets were $savedOffsets before, ${fresh.offsets()} after" }
            need(!fresh.changed, Rule.RESTART) { "a new engine with $savedOffsets says changed = ${fresh.changed}" }
        }
        engine = fresh
        known.clear()
        known += fresh.offsets().keys
        known += fresh.last().keys
        lastStepAt = NEVER
        freed.clear()
        jumps.clear()
        sounded.clear()
        trackKey.clear()
        trackLength.clear()
        trackHeardMs.clear()
        settle(first = true)
    }

    /** Reads what is held and saved, and checks what holds after any call. [first]: of a new engine. */
    private fun settle(first: Boolean = false) {
        wasHolds = holds
        wasOffsets = offsets
        wasLast = last
        holds = engine.holds()
        offsets = engine.offsets()
        last = engine.last()
        need(known.containsAll(holds.keys), Rule.HOLDS) { "held: ${holds.keys}, of the apps $known" }
        need(engine.busy == holds.isNotEmpty(), Rule.HOLDS) { "busy is ${engine.busy} with $holds held" }
        for (pkg in known) {
            val held = engine.held(pkg)
            need(same(held, holds[pkg]), Rule.HOLDS) { "held($pkg) is $held, holds() has ${holds[pkg]}" }
            val holding = engine.holding(pkg, now)
            need(!holding || held != null, Rule.HOLDING) { "holding($pkg) with nothing held" }
            if (!strict) continue
            need(!holding || engine.heardWithin(now, MusicBalance.HOLD_MS), Rule.HOLDING) { "holding($pkg) with nothing heard within HOLD_MS" }
            need(pkg !in freed || (held == null && !holding), Rule.FREED) { "$pkg was let go by hand and is held at $held (holding: $holding)" }
        }
        if (!strict) return
        for ((pkg, gain) in holds) {
            need(gain.isFinite(), Rule.FINITE) { "$pkg is held at $gain" }
            need(gain in MusicBalance.MIN_GAIN_DB..MusicBalance.MAX_GAIN_DB, Rule.RANGE) { "$pkg is held at $gain" }
            val under = last[pkg]
            need(under != null && gain >= under, Rule.UNDER_LAST) { "$pkg is held at $gain, last held under something at $under" }
        }
        for ((pkg, offset) in offsets) {
            need(offset.isFinite(), Rule.FINITE) { "the offset of $pkg is $offset" }
            need(offset in MusicBalance.MIN_OFFSET_DB..MusicBalance.MAX_OFFSET_DB, Rule.OFFSETS) { "the offset of $pkg is $offset" }
        }
        for ((pkg, gain) in last) {
            need(gain.isFinite(), Rule.FINITE) { "$pkg was last held at $gain" }
            need(gain in MusicBalance.MIN_GAIN_DB..MusicBalance.MAX_GAIN_DB, Rule.LAST) { "$pkg was last held at $gain" }
        }
        need(first || offsets == wasOffsets || engine.changed, Rule.CHANGED) { "offsets went from $wasOffsets to $offsets and changed is false" }
        if (calls++ % TEXT_EVERY == 0) texts()
    }

    /** The summary, and what was heard of each track: looked at now and then, they cost the most. */
    private fun texts() {
        val lines = engine.summary(now)
        val apps = known.sorted()
        need(lines.size == apps.size + 1 && lines.last().startsWith("primary audio: "), Rule.TEXT) { "$lines for $apps" }
        for ((i, pkg) in apps.withIndex()) need(lines[i].startsWith("$pkg: "), Rule.TEXT) { "line $i for $pkg is ${lines[i]}" }
        for (line in lines) need("NaN" !in line && "Infinity" !in line, Rule.FINITE) { line }
        for (pkg in apps) engine.trackSoFar(pkg)?.let { learned(pkg, it, "trackSoFar") }
    }

    /** Nothing held, saved as an offset or as last held has changed since the call began, but for the apps named. */
    private fun unchanged(
        what: String, holdsBut: Collection<String> = emptyList(), offsetsBut: Collection<String> = emptyList(),
        lastBut: Collection<String> = emptyList(),
    ) {
        for (pkg in known) {
            if (pkg !in holdsBut) {
                need(same(holds[pkg], wasHolds[pkg]), Rule.FRAME) { "$what moved $pkg from ${wasHolds[pkg]} to ${holds[pkg]}" }
            }
            if (pkg !in offsetsBut) {
                need(same(offsets[pkg], wasOffsets[pkg]), Rule.FRAME) {
                    "$what changed the offset of $pkg from ${wasOffsets[pkg]} to ${offsets[pkg]}"
                }
            }
            if (pkg !in lastBut) {
                need(same(last[pkg], wasLast[pkg]), Rule.FRAME) {
                    "$what changed where $pkg was last held from ${wasLast[pkg]} to ${last[pkg]}"
                }
            }
        }
    }

    companion object {
        const val NEVER = Long.MIN_VALUE

        /** Room for float rounding, in dB. */
        const val EPS = 1e-3f

        /** How many calls apart the texts are looked at. */
        private const val TEXT_EVERY = 16

        /** What the first test builds saved as every app's offset: a value like any other to the engine now (Config puts it right, once). */
        const val OLD_DEFAULT_OFFSET_DB = 6f

        /** The loudest a track's loud parts are said to be: full scale. */
        const val LOUDEST_LEARNED_DB = 0f

        /** Whether two gains are the same: both none, both NaN, or equal. */
        fun same(a: Float?, b: Float?): Boolean = if (a == null || b == null) a == null && b == null else a == b || (a.isNaN() && b.isNaN())
    }
}

/**
 * The first rule [ops] break on an engine built from [start], or null. The error says after
 * which call ([Broken.at]).
 */
internal fun firstBroken(
    start: Start, ops: List<Op>, strict: Boolean = true, volumes: Boolean = false, seen: MutableMap<String, Int>? = null,
): Broken? {
    val run = try {
        BalanceRun(start, strict, volumes, seen)
    } catch (b: Broken) {
        return Broken(b.rule, b.detail, -1)
    } catch (t: Throwable) {
        return Broken(Rule.THROWS, "building it from $start threw $t", -1)
    }
    for ((i, op) in ops.withIndex()) {
        try {
            run.apply(op)
        } catch (b: Broken) {
            return Broken(b.rule, b.detail, i)
        }
    }
    return null
}

/**
 * Runs [ops] twice from [start], the second time with the readings [Op.Louder] names louder
 * from there on, and compares what is heard of each app in every step after that: the one with
 * the louder readings must never be held higher. Returns the first step where it is, or the
 * first rule either run breaks, or null.
 */
internal fun pairBroken(start: Start, ops: List<Op>): Broken? {
    val first: BalanceRun
    val second: BalanceRun
    try {
        first = BalanceRun(start)
        second = BalanceRun(start, twin = true)
    } catch (b: Broken) {
        return Broken(b.rule, b.detail, -1)
    }
    var apart = false
    for ((i, op) in ops.withIndex()) {
        try {
            first.apply(op)
            second.apply(op)
        } catch (b: Broken) {
            return Broken(b.rule, b.detail, i)
        }
        if (op is Op.Louder) apart = true
        if (!apart || op !is Op.Step) continue
        for (p in op.apps) {
            if (p.own <= AppVolumes.MIN_DB) continue
            val quieter = min(first.engine.held(p.pkg) ?: p.own, p.own)
            val louder = min(second.engine.held(p.pkg) ?: p.own, p.own)
            if (louder > quieter + BalanceRun.EPS) {
                return Broken(Rule.LOUDER, "${p.pkg} (own ${p.own}) plays at $quieter, and at $louder with louder readings", i)
            }
        }
    }
    return null
}

/** [pairBroken], explained like [explainBroken]. */
internal fun explainPairBroken(seed: Long, start: Start, ops: List<Op>): String? {
    val broken = pairBroken(start, ops) ?: return null
    val prefix = ops.subList(0, broken.at + 1)
    val short = shrink(prefix) { pairBroken(start, it)?.rule == broken.rule }
    val again = pairBroken(start, short)
    return buildString {
        append("seed $seed, call ${broken.at + 1} of ${ops.size} breaks \"${broken.rule}\": ${broken.detail}\n")
        append("Shortest sequence found that breaks it (${short.size} calls; there: ${again?.detail}):\n")
        append("  $start\n")
        for ((i, op) in short.withIndex()) append("  ${i + 1}. ${op.show()}\n")
    }
}

/**
 * The shortest part of [ops] found that still [fails]: chunks are cut out, large ones first,
 * for as long as it keeps failing, within [budget] tries.
 */
internal fun shrink(ops: List<Op>, budget: Int = 3_000, fails: (List<Op>) -> Boolean): List<Op> {
    var best = ops
    var tries = 0
    var chunk = max(1, best.size / 2)
    while (tries < budget) {
        var cut = false
        var i = 0
        while (i < best.size && tries < budget) {
            val shorter = best.subList(0, i) + best.subList(min(best.size, i + chunk), best.size)
            tries++
            if (fails(shorter)) {
                best = shorter
                cut = true
            } else {
                i += chunk
            }
        }
        if (chunk > 1) chunk = max(1, chunk / 2) else if (!cut) break
    }
    return best
}

/**
 * Runs [ops] from [start]; if a rule breaks, says which, for which [seed], and the shortest
 * sequence found that breaks the same rule. Null when every rule holds.
 */
internal fun explainBroken(
    seed: Long, start: Start, ops: List<Op>, strict: Boolean = true, volumes: Boolean = false, seen: MutableMap<String, Int>? = null,
): String? {
    val broken = firstBroken(start, ops, strict, volumes, seen) ?: return null
    val prefix = ops.subList(0, broken.at + 1)
    val short = shrink(prefix) { firstBroken(start, it, strict, volumes)?.rule == broken.rule }
    val again = firstBroken(start, short, strict, volumes)
    return buildString {
        append("seed $seed, call ${broken.at + 1} of ${ops.size} breaks \"${broken.rule}\": ${broken.detail}\n")
        append("Shortest sequence found that breaks it (${short.size} calls; there: ${again?.detail}):\n")
        append("  $start\n")
        for ((i, op) in short.withIndex()) append("  ${i + 1}. ${op.show()}\n")
    }
}

internal fun Float?.show(): String = when {
    this == null -> "null"
    isNaN() -> "NaN"
    this == Float.POSITIVE_INFINITY -> "+Infinity"
    this == Float.NEGATIVE_INFINITY -> "-Infinity"
    else -> "${this}f"
}

internal fun MusicBalance.Learned.show(): String = "Learned($key, $loudDb dB, whole = $whole)"

internal fun Op.show(): String = when (this) {
    is Op.Step -> "step +$after ms, primary ${primary.show()}" + apps.joinToString("") {
        ", ${it.pkg} ${it.level.show()}" + (if (it.own != 0f) " own ${it.own.show()}" else "") + (if (it.measured) "" else " unmeasured")
    }
    is Op.Wait -> "wait $ms ms"
    is Op.ClockSet -> "the clock is at $now"
    is Op.Louder -> "from here on $pkgs read $db dB louder in the second run"
    is Op.Prime -> "prime($pkgs)"
    Op.PrimaryStarted -> "primaryStarted()"
    Op.PrimaryResumed -> "primaryStarted(resumed = true)"
    Op.PrimaryGone -> "primaryGone()"
    Op.ForgetPrimary -> "forgetPrimary(now)"
    is Op.SetByHand -> "setByHand($pkg, ${gain.show()})"
    is Op.SetForNow -> "setForNow($pkg, ${gain.show()})"
    is Op.BeginHand -> "beginHand($pkg)"
    is Op.UndoHand -> "undoHand($pkg)"
    Op.ReleasePrimed -> "releasePrimed()"
    is Op.SetDown -> "down = ${db.show()}"
    is Op.ResetOffset -> "resetOffset($pkg)"
    is Op.Release -> "release($pkg)"
    Op.ReleaseAll -> "releaseAll()"
    is Op.TrackChanged -> {
        val name = key?.let { if (it.length > 12) "a key of ${it.length} characters" else "\"$it\"" }
        "trackChanged($pkg, $name, known ${known.show()}, length $lengthMs)"
    }
    is Op.TrackSoFar -> "trackSoFar($pkg)"
    Op.Restart -> "restart from offsets(), last(), holds().keys"
    Op.Saved -> "changed = false"
    is Op.Ask -> "question $what about $pkg, at now + $fromNow, within $ms"
}

/**
 * Sequences of calls from a seed. Each sequence has its own temper: how often what plays
 * changes, how often something other than a step happens, how often time jumps; from long
 * steady sessions to noise. [wild]: hostile values among them (NaN, infinities, absurd levels
 * and gains, odd names), until [tame] is called; [clocks]: and a clock that runs backwards or
 * jumps to either end of time.
 */
internal class BalanceGen(private val r: Random, wild: Boolean = false, private val clocks: Boolean = wild) {

    private class Voice(var playing: Boolean, var level: Float?, var own: Float, var measured: Boolean)

    private var wild = wild

    val pkgs: List<String> = APPS.take(1 + r.nextInt(APPS.size))

    private val churn = CHURN[r.nextInt(CHURN.size)]
    private val events = EVENTS[r.nextInt(EVENTS.size)]
    private val gaps = GAPS[r.nextInt(GAPS.size)]
    private val voices = pkgs.associateWith { Voice(r.nextInt(4) != 0, music(), own(), true) }
    private var primary: Float? = if (r.nextBoolean()) primary() else null

    /** From here on every value is sane. What plays is drawn again: a level, once given, stays for a while. */
    fun tame() {
        wild = false
        primary = if (r.nextBoolean()) primary() else null
        for (voice in voices.values) {
            voice.level = music()
            voice.own = own()
        }
    }

    private fun pick(values: FloatArray): Float = values[r.nextInt(values.size)]

    private fun between(low: Float, high: Float): Float = low + r.nextFloat() * (high - low)

    private fun hostile(): Float = pick(HOSTILE)

    /** A background app's reading. */
    fun music(): Float? = if (wild && r.nextInt(10) == 0) hostile() else when (r.nextInt(20)) {
        0, 1 -> null
        2 -> pick(MUSIC_EDGES)
        3 -> pick(EXTREMES)
        4 -> pick(NO_SOUND)
        5, 6, 7 -> between(-70f, 6f)
        else -> between(-35f, -5f)
    }

    /** The reading of everything else. */
    fun primary(): Float? = if (wild && r.nextInt(10) == 0) hostile() else when (r.nextInt(20)) {
        0, 1, 2, 3, 4 -> null
        5 -> pick(PRIMARY_EDGES)
        6 -> pick(EXTREMES)
        7 -> pick(HOSTILE) // every one of these is dealt with: no sound, or as loud as sound gets
        8, 9 -> between(-75f, 3f)
        else -> between(-40f, -8f)
    }

    /** An app's own level, as a control can set it. */
    fun own(): Float = if (wild && r.nextInt(10) == 0) hostile() else when (r.nextInt(10)) {
        0 -> AppVolumes.MIN_DB
        1, 2, 3 -> AppVolumes.percentToDb(1 + r.nextInt(AppVolumes.MAX_PERCENT))
        4 -> pick(OWN_EDGES)
        else -> 0f
    }

    private fun handGain(): Float = if (wild && r.nextInt(4) == 0) hostile() else when (r.nextInt(10)) {
        0, 1, 2 -> pick(HAND_EDGES)
        else -> AppVolumes.percentToDb(1 + r.nextInt(AppVolumes.MAX_PERCENT))
    }

    private fun knownLoud(): Float? = when (r.nextInt(10)) {
        0, 1, 2, 3, 4 -> null
        5, 6 -> pick(HOSTILE) // "an absurd memory is not gone by"
        7 -> pick(EXTREMES)
        else -> between(-30f, -5f)
    }

    private fun length(): Long? = when (r.nextInt(10)) {
        0, 1, 2, 3 -> null
        4, 5 -> LENGTHS[r.nextInt(LENGTHS.size)]
        else -> 20_000L + r.nextInt(400_000)
    }

    /** What names a track. An odd name is still a name: sane sequences have one now and then, hostile ones often. */
    private fun key(): String? = when {
        r.nextInt(if (wild) 6 else 40) == 0 -> ODD_NAMES[r.nextInt(ODD_NAMES.size)]
        r.nextInt(5) == 0 -> null
        else -> KEYS[r.nextInt(KEYS.size)]
    }

    /** The app a call is for: one that plays as a rule, sometimes one no step ever has. */
    private fun app(): String = when {
        r.nextInt(if (wild) 8 else 60) == 0 -> ODD_NAMES[r.nextInt(ODD_NAMES.size)]
        r.nextInt(12) == 0 -> STRANGER
        else -> pkgs[r.nextInt(pkgs.size)]
    }

    private fun some(): List<String> = (pkgs + STRANGER).filter { r.nextBoolean() }

    /** How long until the next call: a step's 200 ms or 50 ms as a rule, anything now and then. */
    fun after(): Long = if (r.nextFloat() >= gaps) (if (r.nextInt(5) == 0) 50L else 200L) else when (r.nextInt(if (wild && clocks) 15 else 12)) {
        0 -> 0L
        1 -> 1L + r.nextInt(199)
        2, 3 -> 201L + r.nextInt(1_800) // still one run of steps
        4, 5 -> 2_001L + r.nextInt(1_000) // just no longer
        6, 7 -> 3_000L + r.nextInt(57_000)
        8, 9 -> 60_000L * (1 + r.nextInt(30))
        10 -> 3_600_000L * (1 + r.nextInt(12))
        11 -> 86_400_000L * (1 + r.nextInt(3))
        12 -> -(1L + r.nextInt(5_000))
        13 -> -3_600_000L * (1 + r.nextInt(48))
        else -> CLOCKS[r.nextInt(CLOCKS.size)]
    }

    /** What an engine may be built from: nothing, or what an earlier one saved. */
    fun start(): Start {
        val at = STARTS[r.nextInt(STARTS.size)]
        if (r.nextInt(3) == 0) return Start(at)
        val offsets = HashMap<String, Float>()
        val last = HashMap<String, Float>()
        val held = HashSet<String>()
        for (pkg in pkgs + STRANGER) {
            if (r.nextInt(3) != 0) offsets[pkg] = if (wild && r.nextInt(5) == 0) hostile() else when (r.nextInt(8)) {
                0 -> BalanceRun.OLD_DEFAULT_OFFSET_DB
                1 -> pick(OFFSET_EDGES)
                else -> between(MusicBalance.MIN_OFFSET_DB, 25f)
            }
            if (r.nextInt(3) != 0) last[pkg] = if (wild && r.nextInt(5) == 0) hostile() else when (r.nextInt(8)) {
                0 -> pick(HAND_EDGES)
                else -> between(-30f, 0f)
            }
            if (r.nextInt(3) == 0) held += pkg
        }
        return Start(at, offsets, last, held)
    }

    /** The next step: what plays mostly goes on as it was. */
    fun step(after: Long = after()): Op.Step {
        if (r.nextFloat() < churn) primary = primary()
        val apps = ArrayList<Op.Play>()
        for ((pkg, voice) in voices) {
            if (r.nextFloat() < churn) voice.level = music()
            if (r.nextFloat() < churn / 4) voice.own = own()
            if (r.nextFloat() < churn / 4) voice.playing = !voice.playing
            if (r.nextFloat() < churn / 8) voice.measured = !voice.measured
            if (!voice.playing) continue
            // Without a meter there is no reading, as a rule.
            apps += Op.Play(pkg, if (voice.measured || r.nextInt(8) == 0) voice.level else null, voice.own, voice.measured)
        }
        return Op.Step(after, primary, apps)
    }

    /** Something other than a step. */
    fun event(): Op {
        val pkg = app()
        if (wild && clocks && r.nextInt(12) == 0) return Op.ClockSet(CLOCKS[r.nextInt(CLOCKS.size)])
        return when (r.nextInt(26)) {
            25 -> Op.PrimaryResumed
            24 -> Op.SetDown(if (wild && r.nextInt(3) == 0) hostile() else if (r.nextInt(4) == 0) pick(DOWN_EDGES) else between(-3f, 16f))
            23 -> Op.PrimaryGone
            18 -> Op.SetForNow(pkg, handGain())
            19, 20 -> Op.BeginHand(pkg)
            21 -> Op.UndoHand(pkg)
            22 -> Op.ReleasePrimed
            0, 1 -> Op.Prime(some())
            2 -> Op.PrimaryStarted
            3 -> Op.ForgetPrimary
            4, 5, 6 -> Op.SetByHand(pkg, handGain())
            7 -> Op.ResetOffset(pkg)
            8 -> Op.Release(pkg)
            9 -> if (r.nextInt(4) == 0) Op.ReleaseAll else Op.Release(pkg)
            10, 11, 12 -> Op.TrackChanged(pkg, key(), knownLoud(), length())
            13 -> Op.TrackSoFar(pkg)
            14 -> Op.Restart
            15 -> Op.Saved
            16 -> Op.Wait(after())
            else -> Op.Ask(r.nextInt(8), pkg, ASK_AT[r.nextInt(if (wild && clocks) ASK_AT.size else SANE_ASKS)], ASK_AT[r.nextInt(ASK_AT.size)])
        }
    }

    fun next(): Op = if (r.nextFloat() < events) event() else step()

    /** A step [after] ms on, of the same run of steps. */
    fun soon(): Long = if (r.nextInt(5) == 0) 50L else 200L

    /** A primary reading that is sound. */
    fun sound(): Float = when (r.nextInt(8)) {
        0 -> pick(SOUND_EDGES)
        1 -> between(-64f, 3f)
        else -> between(-40f, -8f)
    }

    /** A call that sets nothing by hand and starts nothing from what was saved. */
    private fun aside(): Op {
        val pkg = app()
        return when (r.nextInt(10)) {
            0 -> Op.PrimaryStarted
            1 -> Op.Release(pkg)
            2 -> if (r.nextInt(4) == 0) Op.ReleaseAll else Op.TrackSoFar(pkg)
            3 -> Op.ResetOffset(pkg)
            4, 5, 6 -> Op.TrackChanged(pkg, key(), knownLoud(), length())
            7 -> Op.Saved
            else -> Op.Ask(r.nextInt(8), pkg, ASK_AT[r.nextInt(SANE_ASKS)], ASK_AT[r.nextInt(ASK_AT.size)])
        }
    }

    /**
     * One run of steps, none further apart than a step ever is, with the primary sounding for
     * a while and silent for a while by turns: silent either too briefly for anything to be
     * let go (under [MusicBalance.MIN_HOLD_MS]) or for so long that everything has come all the
     * way back up ([ALL_THE_WAY_UP_MS]). So the primary never comes back to find an app half
     * way up (see [pairBroken] for why that matters there).
     */
    fun session(count: Int): List<Op> {
        val ops = ArrayList<Op>(count)
        var sounding = r.nextBoolean()
        var left = 0L
        var level = sound()
        while (ops.size < count) {
            if (left <= 0) {
                sounding = !sounding
                left = when {
                    sounding -> 1_000L + r.nextInt(60_000)
                    r.nextBoolean() -> 200L + r.nextInt(1_600)
                    else -> ALL_THE_WAY_UP_MS + r.nextInt(20_000)
                }
                if (sounding) level = sound()
            }
            if (r.nextFloat() < events) {
                ops += aside()
                continue
            }
            if (sounding && r.nextFloat() < churn) level = sound()
            val after = soon()
            ops += step(after).copy(primary = if (sounding) level else null)
            left -= after
        }
        return ops
    }

    /**
     * [count] calls. Now and then they begin with the track each app plays, as the service
     * tells the engine when an app becomes a background app: without a name, no track is
     * ever learned.
     */
    fun ops(count: Int): List<Op> {
        val ops = ArrayList<Op>(count)
        if (r.nextInt(3) == 0) for (pkg in pkgs) ops += Op.TrackChanged(pkg, KEYS[r.nextInt(KEYS.size)], knownLoud(), length())
        while (ops.size < count) ops += next()
        return ops
    }

    companion object {
        val APPS = listOf("music", "radio", "talk")

        /** An app no step ever has: calls for it must do no harm. */
        const val STRANGER = "stranger"

        private val CHURN = floatArrayOf(0.003f, 0.01f, 0.03f, 0.1f, 0.4f, 1f)
        private val EVENTS = floatArrayOf(0f, 0.004f, 0.02f, 0.08f, 0.3f)
        private val GAPS = floatArrayOf(0f, 0.002f, 0.01f, 0.05f, 0.3f)

        private val STARTS = longArrayOf(0L, 10_000L, 86_400_000L * 3, 86_400_000L * 400)

        /** Around the gate below which a background app doesn't sound. */
        private val MUSIC_EDGES = floatArrayOf(
            MusicBalance.GATE_DB, Math.nextUp(MusicBalance.GATE_DB), Math.nextDown(MusicBalance.GATE_DB), -59.9f, -60.1f, -59f, -61f, -65f,
        )

        /** Around the gate below which the primary doesn't sound, and the faintest it is taken to be. */
        private val PRIMARY_EDGES = floatArrayOf(
            MusicBalance.PRIMARY_GATE_DB, Math.nextUp(MusicBalance.PRIMARY_GATE_DB), Math.nextDown(MusicBalance.PRIMARY_GATE_DB),
            -64.9f, -65.1f, -60f, MusicBalance.PRIMARY_MIN_DB, -44.9f, -45.1f,
        )
        private val EXTREMES = floatArrayOf(-200f, 0f, 20f, -95f, 3f, -0f)
        private val SOUND_EDGES = floatArrayOf(Math.nextUp(MusicBalance.PRIMARY_GATE_DB), -64.9f, -60f, MusicBalance.PRIMARY_MIN_DB, 0f, 20f)

        /**
         * After this long without the primary, with steps going on, nothing is held any more:
         * the longest it is held for, and the longest way back up at the speed of that.
         */
        const val ALL_THE_WAY_UP_MS = MusicBalance.HOLD_MS + MusicBalance.GRACE_MS +
            ((MusicBalance.MAX_GAIN_DB - MusicBalance.MIN_GAIN_DB) / MusicBalance.RELEASE_DB_PER_S * 1000).toLong() + 2_000L

        /** Readings that are no sound, said oddly. */
        private val NO_SOUND = floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY, -Float.MAX_VALUE)
        private val OWN_EDGES = floatArrayOf(
            MusicBalance.MIN_GAIN_DB, AppVolumes.MAX_DB, AppVolumes.percentToDb(99), AppVolumes.percentToDb(101), -80f, -0f,
        )

        /** Gains a hand can't set but the engine says it keeps within limits. */
        private val HAND_EDGES = floatArrayOf(MusicBalance.MIN_GAIN_DB, MusicBalance.MAX_GAIN_DB, 0f, -0f, AppVolumes.MIN_DB, -80f, 20f, 1e-30f)
        private val DOWN_EDGES = floatArrayOf(MusicBalance.MIN_DOWN_DB, MusicBalance.MAX_DOWN_DB, 0f, -0f, 4f, 10f, 40f, -40f)
        private val OFFSET_EDGES = floatArrayOf(
            MusicBalance.MIN_OFFSET_DB, MusicBalance.MAX_OFFSET_DB, MusicBalance.DEFAULT_OFFSET_DB, 0f, -30f, 90f,
        )
        private val HOSTILE = floatArrayOf(
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, -Float.MAX_VALUE, Float.MIN_VALUE, 1e30f, -1e30f,
            1_000f, -1_000f,
        )
        private val LENGTHS = longArrayOf(0L, -1L, 1L, 999L, 59_999L, Long.MAX_VALUE, Long.MIN_VALUE)
        private val KEYS = listOf("a", "b", "c", "d")
        private val ODD_NAMES = listOf("", " ", "\u0000", "a=b;c", "null", "x".repeat(5_000), "\uD83C\uDFB5", "music\n")
        private val CLOCKS = longArrayOf(Long.MIN_VALUE, Long.MAX_VALUE, Long.MAX_VALUE - 1_000, -1L, 0L)

        /** Times a question may be asked about, from now; the first [SANE_ASKS] are never before now. */
        private val ASK_AT = longArrayOf(0L, 1L, 200L, 2_500L, 30_000L, 3_600_000L, -1L, -30_000L, Long.MAX_VALUE, Long.MIN_VALUE)
        private const val SANE_ASKS = 6
    }
}

/**
 * An AppVolumes whose effects only remember what they were told, with one playing session for
 * each app: what Music balance holds goes through it as it does in the service, and what comes
 * out must never be above an app's own level.
 */
internal class VolumesProbe {

    private class Effect(at: Float) : GainEffect {
        var gain: Float = DynamicsGain.engineDb(at)

        override fun apply(gainDb: Float) {
            gain = DynamicsGain.engineDb(gainDb)
        }

        override fun readGain(): Float = gain

        override fun hasControl(): Boolean = true

        override var enabled = false

        override fun release() {}
    }

    private val effects = HashMap<Int, Effect>()
    private val uids = LinkedHashMap<String, Int>()
    private val volumes = AppVolumes(
        { uid -> uids.entries.filter { it.value == uid }.map { it.key } },
        EventLog(now = { STAMP }),
        { session, gainDb, _ -> Effect(gainDb).also { effects[session] = it } },
    )
    private var clock = 0L
    private var targets: Map<String, Float> = emptyMap()
    private var balanced: Set<String> = emptySet()

    private fun session(uid: Int) = uid - FIRST_UID + FIRST_SESSION

    /**
     * The apps' own levels are [own], the background apps [background], and the engine holds
     * [holds]. Returns what is wrong with the gains that come out, or null.
     */
    fun check(own: Map<String, Float>, background: Set<String>, holds: Map<String, Float>): String? {
        clock += 200
        for (pkg in own.keys) uids.getOrPut(pkg) { FIRST_UID + uids.size }
        // A level that changes comes with a sync in the service too (applyVolumesFromConfig).
        if (own != targets || background != balanced) {
            targets = HashMap(own)
            balanced = HashSet(background)
            volumes.targets = targets
            volumes.balanced = balanced
            val players = uids.values.map {
                AudioDump.Player(piid = it, uid = it, pid = 1, state = "started", usage = "USAGE_MEDIA", sessionId = session(it), muted = "")
            }
            volumes.sync(players, clock)
        }
        volumes.applyHolds(holds.filterKeys { it in balanced })
        for ((pkg, level) in own) {
            val hold = holds[pkg]?.takeIf { pkg in balanced }
            val gain = volumes.gainFor(pkg)
            val what = "$pkg (own $level, held at $hold)"
            if (!(gain <= level)) return "$what plays at $gain"
            val wanted = if (level <= AppVolumes.MIN_DB || hold == null) level else min(max(hold, AppVolumes.QUIETEST_HELD_DB), level)
            if (gain != wanted) return "$what plays at $gain, not at $wanted"
            if (!volumes.isAdjusted(pkg)) continue
            val effect = effects[session(uids.getValue(pkg))] ?: return "$what has no effect on its session"
            if (level <= AppVolumes.MIN_DB && effect.gain != DynamicsGain.SILENT_DB) return "$what, muted, has its effect at ${effect.gain}"
            if (effect.gain > DynamicsGain.engineDb(level)) return "$what has its effect at ${effect.gain}"
            // A change too small to hear isn't sent: the effect is within that of where the app plays.
            if (abs(effect.gain - DynamicsGain.engineDb(gain)) >= AppVolumes.HOLD_STEP_DB) {
                return "$what has its effect at ${effect.gain}, not at $gain"
            }
        }
        return null
    }

    private companion object {
        const val FIRST_UID = 10_000
        const val FIRST_SESSION = 100
        val STAMP: ZonedDateTime = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)
    }
}
