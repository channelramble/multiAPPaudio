package io.github.channelramble.multiappaudio.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * How the Music balance simulation judges a run: against what is true of the sounds
 * ([SimTruth]: the gain a listener who knew every song and every video would have chosen), in
 * numbers ([Score]) that say what the owner cares about. Too loud is the worst (the music
 * stepping on what is said), then music that moves when nothing changed, then music lost.
 */

/** Something that changed at [frame], after which the balance needs a moment: [kind] says what. */
internal class Transition(val frame: Int, val kind: Kind) {
    enum class Kind(val says: String) {
        VIDEO_STARTS("video starts"), VIDEO_CHANGES("video changes"), TRACK("next track"), MUSIC_STARTS("music starts"), EVENT_ENDS("event ends"),
    }
}

/**
 * What is true in a scenario for one background app, 20 ms by 20 ms: the gain it should be
 * played at while both it and the primary audio sound ([ideal], NaN where they don't): its
 * track's loud parts [offsetDb] under the video's loudness, never above its own level.
 */
internal class SimTruth(
    val scenario: Scenario, val app: MusicApp, val offsetDb: Float = scenario.offsets[app.pkg] ?: MusicBalance.DEFAULT_OFFSET_DB,
) {
    private val n = scenario.frames
    val ideal = FloatArray(n) { Float.NaN }

    /**
     * How far the music as it sounded at each moment, played at its own level, was above the
     * place its loud parts belong (the video's loudness less the offset): with the gain added,
     * how far above its place it was heard. NaN where the two don't both sound.
     */
    val heardAtOwn = FloatArray(n) { Float.NaN }

    /** Something passing sounds in the primary audio (applause, another app's short sound), or did within the meter's half second. */
    val event = BooleanArray(n)

    /** Both sound, nothing is passing, and nothing has changed for [STEADY_AFTER_MS]: the gain has no reason to move. */
    val steady = BooleanArray(n)
    val transitions = ArrayList<Transition>()

    /** Where each video's sound ends for a while: the frame of its last sound. */
    val lastSounds = ArrayList<Int>()

    init {
        val primary = FloatArray(n) { Float.NaN }
        val track = FloatArray(n) { Float.NaN }
        for (video in scenario.videos) {
            for (segment in video.segments) {
                val at = (segment.fromMs / FRAME_MS).toInt()
                val clip = segment.clip
                val first = clip.power.indexOfFirst { it > 0f }
                val last = clip.power.indexOfLast { it > 0f }
                if (first < 0) continue
                var roomFor = 0
                for (i in first..last) {
                    val f = at + i
                    if (f >= n) break
                    // Nothing but its room for longer than the music is held without it: as good as stopped, and nothing to be under.
                    roomFor = if (clip.content[i] || clip.event[i]) 0 else roomFor + 1
                    if (!video.passing && roomFor <= ROOM_ONLY_MS / FRAME_MS) primary[f] = clip.loudDb
                    if (clip.event[i] || video.passing) for (k in f..minOf(n - 1, f + METER_FRAMES)) event[k] = true
                }
            }
            if (video.passing) continue
            var before: VideoPlayer.Segment? = null
            for (segment in video.segments) {
                val starts = video.runs.any { it.startMs <= segment.fromMs && (before == null || before!!.toMs <= it.startMs) }
                val first = (segment.fromMs / FRAME_MS).toInt() + segment.clip.power.indexOfFirst { it > 0f }.coerceAtLeast(0)
                when {
                    starts -> transitions += Transition(first, Transition.Kind.VIDEO_STARTS)
                    before != null && abs(before!!.clip.loudDb - segment.clip.loudDb) > 0.01f -> transitions += Transition(first, Transition.Kind.VIDEO_CHANGES)
                }
                before = segment
            }
            for (run in video.runs) {
                val from = (run.startMs / FRAME_MS).toInt()
                val to = (run.stopMs / FRAME_MS).toInt().coerceAtMost(n)
                var last = -1
                for (f in from until to) if (video.power[f] > 0f) last = f
                if (last >= 0) lastSounds += last
            }
        }
        for (f in 1 until n) if (event[f - 1] && !event[f]) transitions += Transition(f, Transition.Kind.EVENT_ENDS)
        for ((i, play) in app.plays.withIndex()) {
            val at = (play.fromMs / FRAME_MS).toInt()
            for (k in 0 until (play.ms / FRAME_MS).toInt()) {
                val f = at + k
                if (f >= n) break
                if (app.power[f] > 0f && app.playing(f * FRAME_MS)) track[f] = play.song.loudDb
            }
            if (i > 0 && play.told) transitions += Transition(at, Transition.Kind.TRACK)
        }
        for (run in app.runs) transitions += Transition((run.startMs / FRAME_MS).toInt(), Transition.Kind.MUSIC_STARTS)
        transitions.sortBy { it.frame }
        var next = 0
        var since = Int.MIN_VALUE / 2
        // A level the user sets while it is held says how far under the video they want it: from then on that is the offset.
        val hands = app.hands.sortedBy { it.first }
        var hand = 0
        var offset = offsetDb
        var lastPrimary = Float.NaN
        for (f in 0 until n) {
            while (next < transitions.size && transitions[next].frame <= f) since = transitions[next++].frame
            if (!primary[f].isNaN()) lastPrimary = primary[f]
            while (hand < hands.size && hands[hand].first <= f * FRAME_MS) {
                if (!lastPrimary.isNaN() && !track[f].isNaN()) offset = lastPrimary - track[f] - hands[hand].second
                hand++
            }
            if (primary[f].isNaN() || track[f].isNaN()) continue
            ideal[f] = minOf(app.ownDb, primary[f] - offset - track[f])
            heardAtOwn[f] = (app.meter.read((f + 1) * FRAME_MS) ?: -120f) - (primary[f] - offset)
            steady[f] = !event[f] && f - since >= STEADY_AFTER_MS / FRAME_MS
        }
    }

    companion object {
        const val STEADY_AFTER_MS = 20_000L

        /** A video that plays nothing but its room for longer than this isn't something to be under any more (MusicBalance.HOLD_MS). */
        const val ROOM_ONLY_MS = 30_000L
    }
}

/** What [SimTruth] and a [Recording] say of one app over a stretch of a scenario. Levels in dB, times in seconds. */
internal class Score(recording: Recording, truth: SimTruth, var name: String, fromMs: Long, toMs: Long, val span: String? = null) {

    val pkg: String = truth.app.pkg

    /** One moment the balance had to answer: how long until the music was out of the way, and until it was in its place for good. */
    class Onset(val kind: Transition.Kind, val atMs: Long, val duckS: Float?, val settleS: Float?)

    /** For how long both sounded. */
    val bothS: Float

    /** How far the gain was from the ideal: on average, at worst but for a twentieth of the time, and which way on average. */
    val meanErr: Float
    val p95Err: Float
    val bias: Float

    /** "Steps on the content": the share of the time the music was more than [ABOVE_DB] above the ideal, the worst of it, how long that lasted and when. */
    val aboveShare: Float
    val worstAboveDb: Float
    val worstAboveS: Float
    val worstAboveAtMs: Long

    /** The same share with the moments left out in which something passing was louder than the talk anyway. */
    val aboveQuietShare: Float

    /** How much too loud for how long: every dB beyond [ABOVE_DB] above the ideal times the seconds it lasted (dB s); and the same as it was heard. */
    val aboveDbS: Float
    val heardDbS: Float

    /**
     * The same as it was heard: the share of the time the music's sound of the moment was more
     * than [ABOVE_DB] above the place its loud parts belong, and the worst of it. A gain that
     * is too high through a quiet intro steps on nothing; this counts what did.
     */
    val heardShare: Float
    val worstHeardDb: Float

    /** "Lost": the share of the time it was more than [LOST_DB] under the ideal, the worst of it, and the longest such stretch. */
    val lostShare: Float
    val worstUnderDb: Float
    val longestLostS: Float

    val onsets = ArrayList<Onset>()

    /** How the gain wandered where it had no reason to move: within half a minute (deviation on average, most from lowest to highest), and all its movement a minute. */
    val steadyS: Float
    val sd30: Float?
    val pp30: Float?
    val pumpPerMin: Float?

    /** How long after each video's last sound the music was back at its own level. */
    val returns = ArrayList<Float?>()

    init {
        val n = recording.scenario.frames
        val gain = recording.gain.getValue(truth.app.pkg)
        val from = (fromMs / FRAME_MS).toInt().coerceIn(0, n)
        val to = (toMs / FRAME_MS).toInt().coerceIn(from, n)
        val errs = ArrayList<Float>()
        var sum = 0.0
        var signed = 0.0
        var above = 0
        var aboveQuiet = 0
        var quiet = 0
        var lost = 0
        var worstAbove = Float.NEGATIVE_INFINITY
        var worstAboveAt = from
        var worstUnder = Float.POSITIVE_INFINITY
        var lostRun = 0
        var longestLost = 0
        var heard = 0
        var worstHeard = Float.NEGATIVE_INFINITY
        var aboveArea = 0.0
        var heardArea = 0.0
        for (f in from until to) {
            val ideal = truth.ideal[f]
            if (ideal.isNaN()) {
                lostRun = 0
                continue
            }
            val err = gain[f] - ideal
            errs += abs(err)
            sum += abs(err)
            signed += err
            if (!truth.event[f]) quiet++
            if (err > ABOVE_DB) {
                above++
                aboveArea += err - ABOVE_DB
                if (!truth.event[f]) aboveQuiet++
            }
            if (err > worstAbove) {
                worstAbove = err
                worstAboveAt = f
            }
            if (err < worstUnder) worstUnder = err
            val over = truth.heardAtOwn[f] + gain[f]
            if (over > ABOVE_DB) {
                heard++
                heardArea += over - ABOVE_DB
            }
            if (over > worstHeard) worstHeard = over
            if (err < -LOST_DB) {
                lost++
                lostRun++
                longestLost = maxOf(longestLost, lostRun)
            } else {
                lostRun = 0
            }
        }
        val both = errs.size
        bothS = both * FRAME_MS / 1000f
        meanErr = if (both == 0) 0f else (sum / both).toFloat()
        bias = if (both == 0) 0f else (signed / both).toFloat()
        p95Err = if (both == 0) 0f else SimOracle.percentile(errs, 95)
        aboveShare = if (both == 0) 0f else above.toFloat() / both
        aboveQuietShare = if (quiet == 0) 0f else aboveQuiet.toFloat() / quiet
        lostShare = if (both == 0) 0f else lost.toFloat() / both
        heardShare = if (both == 0) 0f else heard.toFloat() / both
        aboveDbS = (aboveArea * FRAME_MS / 1000).toFloat()
        heardDbS = (heardArea * FRAME_MS / 1000).toFloat()
        worstHeardDb = if (both == 0) 0f else worstHeard
        worstAboveDb = if (both == 0) 0f else worstAbove
        worstUnderDb = if (both == 0) 0f else worstUnder
        worstAboveAtMs = worstAboveAt * FRAME_MS
        longestLostS = longestLost * FRAME_MS / 1000f
        // How long the worst of it lasted: the stretch around it in which the music stayed too loud.
        var a = worstAboveAt
        var b = worstAboveAt
        fun over(f: Int) = f in from until to && !truth.ideal[f].isNaN() && gain[f] - truth.ideal[f] > ABOVE_DB
        if (over(worstAboveAt)) {
            while (over(a - 1)) a--
            while (over(b + 1)) b++
            worstAboveS = (b - a + 1) * FRAME_MS / 1000f
        } else {
            worstAboveS = 0f
        }

        for (t in truth.transitions) {
            if (t.frame !in from until to) continue
            if (t.kind == Transition.Kind.TRACK || t.kind == Transition.Kind.EVENT_ENDS) continue
            // Only where there was something to answer: both sound within the next second.
            val first = (t.frame until minOf(n, t.frame + 50)).firstOrNull { !truth.ideal[it].isNaN() } ?: continue
            onsets += Onset(t.kind, t.frame * FRAME_MS, duck(gain, truth, first, n)?.plus((first - t.frame) * FRAME_MS / 1000f), settle(gain, truth, first, n)?.plus((first - t.frame) * FRAME_MS / 1000f))
        }

        var steady = 0
        var moved = 0.0
        val sds = ArrayList<Float>()
        var widest = 0f
        var runStart = -1
        for (f in from..to) {
            val is_ = f < to && truth.steady[f]
            if (is_) {
                steady++
                if (runStart < 0) runStart = f else moved += abs(gain[f] - gain[f - 1])
            } else if (runStart >= 0) {
                var w = runStart
                while (w + WINDOW <= f) {
                    var s = 0.0
                    var s2 = 0.0
                    var lo = Float.POSITIVE_INFINITY
                    var hi = Float.NEGATIVE_INFINITY
                    for (k in w until w + WINDOW) {
                        s += gain[k]
                        s2 += gain[k].toDouble() * gain[k]
                        lo = minOf(lo, gain[k])
                        hi = maxOf(hi, gain[k])
                    }
                    val mean = s / WINDOW
                    sds += sqrt((s2 / WINDOW - mean * mean).coerceAtLeast(0.0)).toFloat()
                    widest = maxOf(widest, hi - lo)
                    w += HOP
                }
                runStart = -1
            }
        }
        steadyS = steady * FRAME_MS / 1000f
        sd30 = if (sds.isEmpty()) null else sds.average().toFloat()
        pp30 = if (sds.isEmpty()) null else widest
        pumpPerMin = if (steady < WINDOW) null else (moved / (steady * FRAME_MS / 60_000.0)).toFloat()

        val own = truth.app.ownDb
        for (last in truth.lastSounds) {
            if (last !in from until to) continue
            val until = last + (RETURN_WITHIN_MS / FRAME_MS).toInt()
            // Only where the music was held, played on alone for long enough, and nothing else came.
            if (until >= n || gain[last] > own - 0.05f) continue
            if ((last + 1..until).any { !truth.ideal[it].isNaN() || truth.app.power[it] <= 0f && !truth.app.playing(it * FRAME_MS) }) continue
            val back = (last + 1..until).firstOrNull { gain[it] >= own - 0.005f }
            returns += back?.let { (it - last) * FRAME_MS / 1000f }
        }
    }

    val duckS: Float? get() = onsets.mapNotNull { it.duckS }.maxOrNull()
    val settleS: Float? get() = if (onsets.any { it.settleS == null }) null else onsets.mapNotNull { it.settleS }.maxOrNull()
    val returnS: Float? get() = returns.filterNotNull().maxOrNull()

    private fun duck(gain: FloatArray, truth: SimTruth, first: Int, n: Int): Float? {
        for (f in first until minOf(n, first + 3_000)) {
            if (truth.ideal[f].isNaN()) continue
            if (gain[f] - truth.ideal[f] <= NEAR_DB) return (f - first) * FRAME_MS / 1000f
        }
        return null
    }

    private fun settle(gain: FloatArray, truth: SimTruth, first: Int, n: Int): Float? {
        var run = 0
        var start = first
        for (f in first until minOf(n, first + 6_000)) {
            if (truth.ideal[f].isNaN()) continue
            if (abs(gain[f] - truth.ideal[f]) <= NEAR_DB) {
                if (run == 0) start = f
                if (++run >= SETTLED_FRAMES) return (start - first) * FRAME_MS / 1000f
            } else {
                run = 0
            }
        }
        return null
    }

    companion object {
        const val ABOVE_DB = 3f
        const val LOST_DB = 6f
        const val NEAR_DB = 2f

        /** In its place for good: within [NEAR_DB] for two seconds on end. */
        const val SETTLED_FRAMES = 100
        const val WINDOW = 1_500
        const val HOP = 250
        const val RETURN_WITHIN_MS = 70_000L
    }
}

/** The simulation's tables and excerpts, as text. */
internal object SimReport {

    fun time(ms: Long): String = "%d:%04.1f".format(ms / 60_000, (ms % 60_000) / 1000f)

    private fun f(v: Float?, digits: Int = 1): String = if (v == null) "-" else "%.${digits}f".format(v)

    private fun pct(share: Float): String = "%.1f%%".format(share * 100)

    const val HEADER =
        "                              both s | err mean   p95   bias | >+3dB time   worst      for      at | heard >+3  worst | <-6dB time   worst  longest | duck s settle s | sd30  pp30 pump/min | back s"

    fun row(score: Score): String = "%-28s %8.0f | %8.2f %5.1f %6.2f | %10s %+7.1f %7.1fs %7s | %9s %+6.1f | %10s %+7.1f %7.1fs | %6s %8s | %4s %5s %8s | %6s".format(
        score.name.take(28), score.bothS, score.meanErr, score.p95Err, score.bias,
        pct(score.aboveShare), score.worstAboveDb, score.worstAboveS, time(score.worstAboveAtMs),
        pct(score.heardShare), score.worstHeardDb,
        pct(score.lostShare), score.worstUnderDb, score.longestLostS,
        f(score.duckS, 2), if (score.onsets.isNotEmpty() && score.settleS == null) "never" else f(score.settleS, 1),
        f(score.sd30, 2), f(score.pp30), f(score.pumpPerMin),
        f(score.returnS),
    )

    /** Every stretch of [recording] that is scored, for each background app: the whole first. */
    fun scores(recording: Recording): List<Score> {
        val scenario = recording.scenario
        val out = ArrayList<Score>()
        for (app in scenario.apps) {
            val truth = scenario.truths.getOrPut(app.pkg) { SimTruth(scenario, app) }
            val who = if (scenario.apps.size > 1) "${app.pkg}: " else ""
            out += Score(recording, truth, who + "all of it", 0, scenario.ms)
            for (span in scenario.spans) out += Score(recording, truth, who + span.name, span.fromMs, span.toMs, span.name.trim())
        }
        return out
    }

    /** A scenario's table: one line for all of it, one for each stretch scored on its own, then each moment it had to answer. */
    fun table(recording: Recording, scores: List<Score> = scores(recording)): String = buildString {
        val scenario = recording.scenario
        append("(${scenario.id}) ${scenario.title}   [${time(scenario.ms)} simulated, ${recording.steps.size} steps")
        if (recording.aboveOwn > 0) append(", ABOVE ITS OWN LEVEL at ${recording.aboveOwn} steps by up to ${f(recording.aboveOwnDb, 2)} dB")
        append("]\n").append(HEADER).append('\n')
        for (score in scores) append(row(score)).append('\n')
        val onsets = scores.filter { it.name.endsWith("all of it") }.flatMap { s -> s.onsets.map { s to it } }
        if (onsets.isNotEmpty()) {
            append("    answered: ")
            append(onsets.joinToString("; ") { (_, o) -> "${o.kind.says} at ${time(o.atMs)}: out of the way in ${f(o.duckS, 2)} s, in place in ${if (o.settleS == null) "never" else f(o.settleS, 1) + " s"}" })
            append('\n')
        }
    }

    /** Every step of [recording] for [pkg]: what the helper read, the ideal, the gain it came to, and the engine's own estimates where the run kept them. */
    fun steps(recording: Recording, pkg: String): String = buildString {
        val scenario = recording.scenario
        val truth = scenario.truths.getOrPut(pkg) { SimTruth(scenario, scenario.apps.first { it.pkg == pkg }) }
        append("     time  primary   music   ideal    gain     err | engine: primary  track\n")
        for (step in recording.steps) {
            val frame = (step.at / FRAME_MS).toInt().coerceAtMost(scenario.frames - 1)
            val ideal = truth.ideal[frame]
            val gain = step.gains[pkg] ?: truth.app.ownDb
            append("%9s %8s %7s %7s %7s %7s | %15s %6s%s\n".format(
                "%d:%05.2f".format(step.at / 60_000, (step.at % 60_000) / 1000f), f(step.primary), f(step.heard[pkg]), if (ideal.isNaN()) "-" else f(ideal), f(gain, 2),
                if (ideal.isNaN()) "-" else "%+.1f".format(gain - ideal), f(step.primaryEstimate, 2), f(step.loudEstimate[pkg], 2), if (step.hurry) " hurry" else "",
            ))
        }
    }

    /**
     * What happened between [fromMs] and [toMs] for [pkg], a line every [everyMs]: the readings
     * the helper took at its step then, the ideal, the gain, and the engine's own estimates
     * where the run kept them.
     */
    fun excerpt(recording: Recording, pkg: String, fromMs: Long, toMs: Long, everyMs: Long = 1_000): String = buildString {
        val scenario = recording.scenario
        val app = scenario.apps.first { it.pkg == pkg }
        val truth = SimTruth(scenario, app)
        val gain = recording.gain.getValue(pkg)
        append("     time  primary   music   ideal    gain     err | engine: primary  track\n")
        var at = fromMs
        var s = 0
        while (at <= toMs && at < scenario.ms) {
            while (s + 1 < recording.steps.size && recording.steps[s + 1].at <= at) s++
            val step = recording.steps.getOrNull(s)?.takeIf { abs(it.at - at) <= 250 }
            val frame = (at / FRAME_MS).toInt()
            val ideal = truth.ideal[frame]
            append("%9s %8s %7s %7s %7s %7s | %15s %6s\n".format(
                time(at), f(step?.primary), f(step?.heard?.get(pkg)), if (ideal.isNaN()) "-" else f(ideal), f(gain[frame]),
                if (ideal.isNaN()) "-" else "%+.1f".format(gain[frame] - ideal), f(step?.primaryEstimate), f(step?.loudEstimate?.get(pkg)),
            ))
            at += everyMs
        }
    }
}
