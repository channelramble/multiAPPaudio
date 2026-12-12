package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Music balance put through an evening of talks, films and songs, and scored against what a
 * listener who knew every one of them would have done (see SimScenarios, SimDriver, SimScore).
 * The tables go to app/build/sim/, since a test's output is hard to find otherwise:
 *
 * * `report.txt`: the engine as it is, scenario by scenario, and a summary.
 * * `before.txt`: the same for the engine as it was when the simulation was written.
 * * `compare.txt`: the two side by side, for the scenarios of the report and added up over
 *   other talks and songs of the same kinds.
 * * `steps-<scenario>-<app>.txt` and `steps-before-...`: every step of each, to look into.
 * * `sounds.txt`, `settles.txt`, `room.txt`: what the simulated sounds are like, and where the
 *   engine's estimates come to rest on them (what the scoring is set by).
 * * `margins.txt`: what the default offset comes to, in a loudness-like measure, for
 *   different pairs of speech and music.
 * * `trials.txt`: other numbers for the engine tried against it, when there is a
 *   `build/sim/trials.spec` that says which (see [trials]).
 *
 * Run it with: ./gradlew testDebugUnitTest --tests '*MusicBalanceSim*'
 */
class MusicBalanceSimTest {

    private val out = File("build/sim").apply { mkdirs() }

    /** How many sets of talks and songs [beforeAndAfter] adds up over. */
    private val SEEDS = 6L

    /** The scenarios in which a level is set by hand, and how far the engine and its copy may be apart elsewhere (see [theCopyIsTheEngine]). */
    private val HAND = setOf("hand1", "hand2", "hand3")
    private val COPY_DB = 0.01f

    private val scenarios by lazy { SimScenarios.all() }

    /** The scenarios made of other talks and songs of the same kinds (see SimScenarios.all). */
    private val shifted = HashMap<Long, List<Scenario>>()

    private fun scenarios(shift: Long): List<Scenario> = if (shift == 0L) scenarios else shifted.getOrPut(shift) { SimScenarios.all(shift) }

    private fun run(scenario: Scenario, options: SimOptions = SimOptions(), engine: (Scenario) -> BalanceEngine = ::real): Recording =
        SimDriver(scenario, engine(scenario), options).run()

    /** The engine as the app has it. */
    private fun real(scenario: Scenario): BalanceEngine = RealEngine(MusicBalance(offsets = scenario.offsets))

    /** The engine with other numbers (see [Tuning]); with none changed, the engine as it was when the simulation was written. */
    private fun tuned(tuning: Tuning = Tuning()): (Scenario) -> BalanceEngine = { TunableBalance(tuning, offsets = it.offsets) }

    // ------------------------------------------------------------------ the engine as it is, and as it was

    /** Every scenario under [engine]: its tables as [name].txt and every step, and how often the music was put above its own level. */
    private fun report(name: String, steps: String, title: String, engine: (Scenario) -> BalanceEngine): Int {
        val text = StringBuilder("$title, scenario by scenario.\n\n")
        val summary = StringBuilder(SimReport.HEADER).append('\n')
        var aboveOwn = 0
        for (scenario in scenarios) {
            val recording = run(scenario, SimOptions(trace = true), engine)
            val scores = SimReport.scores(recording)
            text.append(SimReport.table(recording, scores)).append('\n')
            for (score in scores.filter { it.span == null }) {
                score.name = "(${scenario.id}) " + score.name.removeSuffix("all of it").trim()
                summary.append(SimReport.row(score)).append('\n')
            }
            for (app in scenario.apps) File(out, "$steps${scenario.id}-${app.pkg}.txt").writeText(SimReport.steps(recording, app.pkg))
            aboveOwn += recording.aboveOwn
        }
        text.append("Summary: all of each scenario.\n").append(summary)
        File(out, "$name.txt").writeText(text.toString())
        return aboveOwn
    }

    @Test
    fun theEngineAsItIs() {
        assertEquals("steps at which the music was put above its own level", 0, report("report", "steps-", "Music balance as it is", ::real))
    }

    @Test
    fun theEngineAsItWas() {
        assertEquals("steps at which the music was put above its own level", 0, report("before", "steps-before-", "Music balance as it was (0.7.0-rc6)", tuned()))
    }

    /**
     * The engine in the simulation's copy is the app's own, step for step, once the copy is
     * given the numbers the app's has now: what is tried on the one holds for the other, and
     * the "before" of [beforeAndAfter] differs from the app's engine by [Tuning.now] alone.
     *
     * But for the levels set by hand ([HAND]): what a hand's level means was worked out in
     * the app's engine after the copy was made (it is an offset at once, by how far the hand
     * moved it, and the estimate catches up with a video that has just got louder), and the
     * copy has the rules they were tried with first. Everywhere else the two may differ by
     * a rounding ([COPY_DB]) and no more.
     */
    @Test
    fun theCopyIsTheEngine() {
        var worst = 0f
        for (scenario in scenarios) {
            if (scenario.id in HAND) continue
            val real = run(scenario)
            val copy = run(scenario, engine = tuned(Tuning.now()))
            assertEquals("(${scenario.id}) steps", real.steps.size, copy.steps.size)
            for ((a, b) in real.steps.zip(copy.steps)) {
                assertEquals("(${scenario.id}) a step's time", a.at, b.at)
                assertEquals("(${scenario.id}) at ${SimReport.time(a.at)}", a.gains.keys, b.gains.keys)
                for ((pkg, gain) in a.gains) {
                    val other = b.gains[pkg]
                    val apart = if (gain == null || other == null) (if (gain == other) 0f else Float.MAX_VALUE) else kotlin.math.abs(gain - other)
                    worst = maxOf(worst, apart)
                    if (apart > COPY_DB) fail("(${scenario.id}) at ${SimReport.time(a.at)}: $pkg is at $gain in the engine and at $other in the copy")
                }
            }
            assertEquals("(${scenario.id}) what was remembered", real.remembered, copy.remembered)
        }
    }

    /**
     * The engine as it was and as it is, side by side: for the scenarios of the report, and
     * added up over [SEEDS] sets of other talks and songs of the same kinds, where one set
     * alone can flatter a change or wrong it. It must not have got louder than it was: the
     * music is never above its own level, and, taken over all the sets, it is no longer too
     * loud than before, as it is heard and by the ideal.
     */
    @Test
    fun beforeAndAfter() {
        val text = StringBuilder()
        val before = scored(Trial("as it was"))
        val after = scored(Trial("as it is", engine = ::real))
        text.append(compare(listOf(before, after)))
        text.append("\nAdded up over $SEEDS sets of talks and songs (the first is the one above):\n")
        text.append("%-12s |  >+3dB s    dB s  heard s    dB s  <-6dB s | mean err | worse in (set: scenario)\n".format(""))
        val sums = listOf(DoubleArray(6), DoubleArray(6))
        val worse = ArrayList<String>()
        for (shift in 0L until SEEDS) {
            val was = if (shift == 0L) before else scored(Trial("as it was", shift = shift))
            val now = if (shift == 0L) after else scored(Trial("as it is", shift = shift, engine = ::real))
            for ((i, trial) in listOf(was, now).withIndex()) totals(trial).forEachIndexed { k, v -> sums[i][k] += v }
            worse += worseThan(now, was).map { "$shift: $it" }
        }
        for ((i, name) in listOf("as it was", "as it is").withIndex()) {
            val t = sums[i]
            text.append("%-12s | %8.1f %7.1f %8.1f %7.1f %8.1f | %8.2f | %s\n".format(name, t[0], t[1], t[2], t[3], t[4], t[5] / SEEDS, if (i == 0) "" else worse.joinToString("; ").ifEmpty { "-" }))
        }
        File(out, "compare.txt").writeText(text.toString())
        assertTrue("more than 3 dB above the ideal for longer than it was: ${sums[1][0]} s, from ${sums[0][0]} s", sums[1][0] <= sums[0][0])
        assertTrue("heard more than 3 dB above its place for longer than it was: ${sums[1][2]} s, from ${sums[0][2]} s", sums[1][2] <= sums[0][2])
    }

    // ------------------------------------------------------------------ other numbers, tried

    /** An engine to try: the helper's timings and the engine's numbers, each as changed from what they are. */
    private class Trial(
        val name: String, val options: SimOptions = SimOptions(), val tuning: Tuning = Tuning(), val dump: Boolean = false, val shift: Long = 0,
        /** The engine itself, where it isn't the copy with [tuning]. */
        val engine: ((Scenario) -> BalanceEngine)? = null,
    ) {
        /** Each scenario's score by its id, each stretch's by "id/name"; with two apps "id:app". */
        val scores = LinkedHashMap<String, Score>()
        var steps = 0

        /** The trial this one is to be no worse than: the first of them all, unless the file names another (`opt.base=1`) before it. */
        var reference: Trial? = null
    }

    /** Every scenario under [trial]. */
    private fun scored(trial: Trial): Trial {
        for (scenario in scenarios(trial.shift)) {
            val options = trial.options.let { o ->
                if (!trial.dump) o else SimOptions(o.stepMs, o.hurryMs, o.scanMs, o.primaryFirstMs, o.backgroundFirstMs, o.trackLagMs, o.meterFrames, trace = true)
            }
            val recording = run(scenario, options, trial.engine ?: tuned(trial.tuning))
            assertEquals("${trial.name} (${scenario.id}): steps at which the music was put above its own level", 0, recording.aboveOwn)
            trial.steps += recording.steps.size
            for (score in SimReport.scores(recording)) {
                val app = if (scenario.apps.size > 1) ":" + score.pkg else ""
                trial.scores[scenario.id + app + (score.span?.let { "/$it" } ?: "")] = score
            }
            if (trial.dump) {
                val dir = File(out, "steps-${trial.name}").apply { mkdirs() }
                for (app in scenario.apps) File(dir, "${scenario.id}-${app.pkg}.txt").writeText(SimReport.steps(recording, app.pkg))
            }
        }
        return trial
    }

    /** A number to watch across trials: [of] taken from the score of [key]. */
    private class Watch(val label: String, val key: String, val of: (Score) -> Float?)

    private val watched = listOf(
        Watch("a:dip", "a/its first 10 s") { it.worstUnderDb },
        Watch("a:bias", "a/from its first minute on") { it.bias },
        Watch("b2:bias", "b/second hearing (known)") { it.bias },
        Watch("c2:bias", "c/second time round (known)") { it.bias },
        Watch("a:sd30", "a") { it.sd30 },
        Watch("a:pp30", "a") { it.pp30 },
        Watch("a:pump", "a") { it.pumpPerMin },
        Watch("e5:up", "e/first 10 s after 5 s") { it.worstAboveDb },
        Watch("e20:up", "e/first 10 s after 20 s") { it.worstAboveDb },
        Watch("e45:dip", "e/first 10 s after 45 s") { it.worstUnderDb },
        Watch("d:after", "d/15 s after the 10 s") { it.worstAboveDb },
        Watch("d:bias", "d/15 s after the 10 s") { it.bias },
        Watch("h2:bias", "h2/the minute after it") { it.bias },
        Watch("f1q:>3%", "f1/the next, 10 dB quieter") { it.aboveShare * 100 },
        Watch("f2q:>3%", "f2/the next, 10 dB quieter") { it.aboveShare * 100 },
        Watch("f2l:lost", "f2/one 8 dB louder") { it.lostShare * 100 },
        Watch("g1:dip", "g/first ever: first 8 s") { it.worstUnderDb },
        Watch("g2:dip", "g/the next: first 8 s") { it.worstUnderDb },
        Watch("q1:>3%", "q1/the quiet video after it") { it.aboveShare * 100 },
        Watch("q2:>3%", "q2/the quiet video after it") { it.aboveShare * 100 },
        Watch("n:lost%", "n") { it.lostShare * 100 },
        Watch("n8:lost%", "n/8 s of room tone, then a talk") { it.lostShare * 100 },
        Watch("r:>3%", "r/its first 20 s") { it.aboveShare * 100 },
        Watch("r:dBs", "r/its first 20 s") { it.aboveDbS },
        Watch("j:lost%", "j") { it.lostShare * 100 },
        Watch("j:pp30", "j") { it.pp30 },
        Watch("o:lost%", "o/long pauses") { it.lostShare * 100 },
        Watch("o:bias", "o/long pauses") { it.bias },
        Watch("o3:pp30", "o/studio, a speaker's pauses") { it.pp30 },
        Watch("o3:up", "o/studio, a speaker's pauses") { it.worstAboveDb },
        Watch("s1:dip", "s/pause after 1 s: first 10 s") { it.worstUnderDb },
        Watch("s2:dip", "s/pause after 2 s: first 10 s") { it.worstUnderDb },
        Watch("s2:bias", "s/pause after 2 s: 10 to 30 s") { it.bias },
        Watch("t1:bias", "t/the first ever: 25 s after the jingle") { it.bias },
        Watch("t2:bias", "t/the next: 25 s after the jingle") { it.bias },
        Watch("t3:>3%", "t/one a minute later: 25 s after") { it.aboveShare * 100 },
        Watch("u20:low", "u/the 20 s of room") { it.worstUnderDb },
        Watch("u20:lost", "u/the 20 s after them") { it.lostShare * 100 },
        Watch("u45:lost", "u/the 20 s after them (2)") { it.lostShare * 100 },
        Watch("v:up", "v/played on: first 10 s") { it.worstAboveDb },
        Watch("v:dBs", "v/played on: first 10 s") { it.aboveDbS },
        Watch("w1:>3%", "w/first hearing: its intro") { it.aboveShare * 100 },
        Watch("w1:hrd", "w/first hearing: its loud part") { it.worstHeardDb },
        Watch("w2:>3%", "w/known: its intro") { it.aboveShare * 100 },
        Watch("w2:hrd", "w/known: its loud part") { it.worstHeardDb },
        Watch("x:hrd", "x/the loud song: first 5 s") { it.worstHeardDb },
        Watch("x:dBs", "x/the loud song: first 5 s") { it.heardDbS },
        Watch("y:lost%", "y/the quiet pieces") { it.lostShare * 100 },
        Watch("z:back", "z") { it.returnS },
        Watch("aa:up", "aa/played on: first 5 s") { it.worstAboveDb },
        Watch("aa:dBs", "aa/played on: first 5 s") { it.aboveDbS },
        Watch("hd1:bias", "hand1/the song after the hand") { it.bias },
        Watch("hd1:next", "hand1/the next song") { it.bias },
        Watch("hd2:bias", "hand2/after the hand") { it.bias },
        Watch("hd3:bias", "hand3/the minute after the hand") { it.bias },
        Watch("ab:lost%", "ab") { it.lostShare * 100 },
        Watch("ab:bias", "ab") { it.bias },
        Watch("ac:>3%", "ac/the faint video") { it.aboveShare * 100 },
        Watch("ac:late", "ac/from its second minute") { it.worstAboveDb },
        Watch("c1:lost%", "c/first time round (unknown)") { it.lostShare * 100 },
        Watch("c2:err", "c/second time round (known)") { it.meanErr },
        Watch("k2:lost%", "k2") { it.lostShare * 100 },
        Watch("m:>3%", "m") { it.aboveShare * 100 },
    )

    /**
     * What [trial] adds up to over all scenarios: the seconds the music was more than 3 dB
     * above the ideal and how much (dB s), the same as it was heard, the seconds it was more
     * than 6 dB under, and the error on average, weighted by time.
     */
    private fun totals(trial: Trial): DoubleArray {
        val whole = trial.scores.filterKeys { '/' !in it }.values
        return doubleArrayOf(
            whole.sumOf { (it.aboveShare * it.bothS).toDouble() }, whole.sumOf { it.aboveDbS.toDouble() },
            whole.sumOf { (it.heardShare * it.bothS).toDouble() }, whole.sumOf { it.heardDbS.toDouble() },
            whole.sumOf { (it.lostShare * it.bothS).toDouble() },
            whole.sumOf { (it.meanErr * it.bothS).toDouble() } / whole.sumOf { it.bothS.toDouble() },
        )
    }

    /** The scenarios in which [trial] has the music above the ideal for longer than [reference] has (by a tenth of a percent of the time), or further. */
    private fun worseThan(trial: Trial, reference: Trial): List<String> = trial.scores.keys.filter { '/' !in it }.mapNotNull { key ->
        val now = trial.scores.getValue(key)
        val was = reference.scores.getValue(key)
        val parts = ArrayList<String>()
        if (now.aboveShare > was.aboveShare + 0.001f) parts += ">+3dB %.1f%% from %.1f%%".format(now.aboveShare * 100, was.aboveShare * 100)
        if (now.heardShare > was.heardShare + 0.001f) parts += "heard %.1f%% from %.1f%%".format(now.heardShare * 100, was.heardShare * 100)
        if (now.worstAboveDb > was.worstAboveDb + 0.3f) parts += "worst %+.1f from %+.1f".format(now.worstAboveDb, was.worstAboveDb)
        if (parts.isEmpty()) null else "$key (${parts.joinToString()})"
    }

    /** The trials side by side: what each adds up to, where each steps on the content more than the first, the numbers watched, and each scenario's. */
    private fun compare(trials: List<Trial>): String = buildString {
        val base = trials.first()
        val whole = base.scores.keys.filter { '/' !in it }
        fun f(v: Float?, digits: Int = 1) = if (v == null) "-" else "%.${digits}f".format(v)
        val width = maxOf(28, trials.maxOf { it.name.length } + 1)
        append("Added up over all scenarios (seconds; the error weighted by time), and where the music is more above the ideal than with the one it is held against:\n")
        append("%-${width}s |  >+3dB s    dB s  heard s    dB s  <-6dB s | mean err |   steps | worse in\n".format(""))
        for (trial in trials) {
            val t = totals(trial)
            append("%-${width}s | %8.1f %7.1f %8.1f %7.1f %8.1f | %8.2f | %7d | %s\n".format(
                trial.name, t[0], t[1], t[2], t[3], t[4], t[5], trial.steps, worseThan(trial, trial.reference ?: base).joinToString("; ").ifEmpty { "-" },
            ))
        }
        append("\nWatched (dB, or % of the time):\n").append("%-${width}s".format(""))
        for (w in watched) append(" %8s".format(w.label))
        append('\n')
        for (trial in trials) {
            append("%-${width}s".format(trial.name))
            for (w in watched) append(" %8s".format(f(trial.scores[w.key]?.let(w.of), 2)))
            append('\n')
        }
        fun matrix(title: String, cell: (Score) -> String) {
            append("\n$title\n").append("%-${width}s".format(""))
            for (key in whole) append(" %7s".format(key))
            append('\n')
            for (trial in trials) {
                append("%-${width}s".format(trial.name))
                for (key in whole) append(" %7s".format(cell(trial.scores.getValue(key))))
                append('\n')
            }
        }
        matrix("More than 3 dB above the ideal, % of the time both sound:") { f(it.aboveShare * 100) }
        matrix("The same as it was heard (the music's sound of the moment more than 3 dB above its place), %:") { f(it.heardShare * 100) }
        matrix("How much too loud for how long (every dB beyond 3 above the ideal, times its seconds), dB s:") { f(it.aboveDbS) }
        matrix("The same as it was heard, dB s:") { f(it.heardDbS) }
        matrix("The worst above the ideal, dB:") { f(it.worstAboveDb) }
        matrix("More than 6 dB under the ideal, % of the time:") { f(it.lostShare * 100) }
        matrix("Error on average, dB:") { f(it.meanErr, 2) }
        matrix("Which way on average (bias), dB:") { f(it.bias, 2) }
        matrix("The gain's widest swing within 30 s where nothing changed, dB:") { f(it.pp30) }
        matrix("All its movement there, dB a minute:") { f(it.pumpPerMin) }
        matrix("Out of the way after a video's first sound, s (the slowest):") { f(it.duckS, 2) }
        matrix("In its place after it, s (the slowest):") { s -> if (s.onsets.isNotEmpty() && s.settleS == null) "never" else f(s.settleS) }
    }

    /**
     * Other numbers for the engine, tried: each line of `build/sim/trials.spec` is a trial,
     * `name: field=value field=value ...`, the fields being [Tuning]'s and, with `opt.` before
     * them, [SimOptions]'s (`opt.stepMs=400`; `opt.seeds=3` is for other talks and songs of
     * the same kinds, see SimScenarios.all; `opt.base=1` makes the trial the one that those
     * after it are held against). Lines that start with # are left out; a name
     * that starts with ! has every step of that trial written to `build/sim/steps-<name>/`.
     * The engine as it was when the simulation was written comes first (for the engine as it
     * is now, start a line from [Tuning.now]'s numbers), and `build/sim/trials.txt` has them
     * side by side. Without the file there is nothing to try.
     */
    @Test
    fun trials() {
        val spec = File(out, "trials.spec").takeIf { it.exists() } ?: return
        val trials = arrayListOf(scored(Trial("as it was")))
        for (line in spec.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
            val tuning = Tuning()
            val options = HashMap<String, Long>()
            for (pair in line.substringAfter(':').trim().split(Regex("[ ,]+")).filter { it.isNotEmpty() }) {
                val field = pair.substringBefore('=')
                val value = pair.substringAfter('=')
                if (field.startsWith("opt.")) options[field.removePrefix("opt.")] = value.toLong() else set(tuning, field, value)
            }
            val base = SimOptions()
            val changed = SimOptions(
                stepMs = options["stepMs"] ?: base.stepMs, hurryMs = options["hurryMs"] ?: base.hurryMs, scanMs = options["scanMs"] ?: base.scanMs,
                primaryFirstMs = options["primaryFirstMs"] ?: base.primaryFirstMs,
                backgroundFirstMs = options["backgroundFirstMs"] ?: base.backgroundFirstMs, trackLagMs = options["trackLagMs"] ?: base.trackLagMs,
                meterFrames = options["meterFrames"]?.toInt() ?: base.meterFrames,
            )
            val name = line.substringBefore(':').trim()
            val trial = scored(Trial(name.removePrefix("!"), changed, tuning, dump = name.startsWith("!"), shift = options["seeds"] ?: 0))
            trial.reference = if (options["base"] == 1L) trial else trials.last().reference
            trials += trial
        }
        File(out, "trials.txt").writeText(compare(trials))
    }

    /** [field] of [tuning] from its name: so that a trial can be written down in a line. */
    private fun set(tuning: Tuning, field: String, value: String) {
        val f = Tuning::class.java.getDeclaredField(field).apply { isAccessible = true }
        f.set(
            tuning,
            when (f.type) {
                java.lang.Float.TYPE -> value.toFloat()
                java.lang.Long.TYPE -> value.toLong()
                java.lang.Integer.TYPE -> value.toInt()
                java.lang.Boolean.TYPE -> value.toBoolean()
                java.lang.Float::class.java -> value.takeIf { it != "null" }?.toFloat()
                java.lang.Integer::class.java -> value.takeIf { it != "null" }?.toInt()
                java.lang.Long::class.java -> value.takeIf { it != "null" }?.toLong()
                else -> error("a ${f.type} can't be set from a line: $field")
            },
        )
    }

    // ------------------------------------------------------------------ what the scoring is set by

    @Test
    fun theSoundsAreLikeTheOnesMeasuredOnThePhone() {
        val text = StringBuilder()
        fun readings(clip: Clip, fromS: Int, toS: Int): List<Float> = (fromS until toS).map { clip.reading(it * 50 + 49) }
        fun line(name: String, r: List<Float>) = text.append(
            "%-34s min %6.1f  p10 %6.1f  p50 %6.1f  p70 %6.1f  p90 %6.1f  max %6.1f\n".format(
                name, r.min(), SimOracle.percentile(r, 10), SimOracle.percentile(r, 50), SimOracle.percentile(r, 70), SimOracle.percentile(r, 90), r.max(),
            ),
        )
        text.append("A reading a second, as on the phone (dB):\n")
        val talk = SimSignals.speech(1, 400_000)
        line("talk, all readings", readings(talk, 0, 400))
        line("talk, while the speaker speaks", (0 until 400).filter { talk.content[it * 50 + 49] }.map { talk.reading(it * 50 + 49) })
        line("talk, in pauses", (0 until 400).filter { !talk.content[it * 50 + 49] }.map { talk.reading(it * 50 + 49) })
        text.append("talk: loudness %.1f dB; the speaker speaks %.0f%% of the time\n".format(talk.loudDb, 100f * talk.content.count { it } / talk.frames))
        val song = SimSignals.drumAndBass()
        line("drum and bass: intro", readings(song.clip, 1, 40))
        line("drum and bass: build-up", readings(song.clip, 41, 60))
        line("drum and bass: first drop", readings(song.clip, 61, 130))
        line("drum and bass: break", readings(song.clip, 131, 170))
        line("drum and bass: ending", readings(song.clip, 231, 250))
        text.append("drum and bass: loud parts %.1f dB\n".format(song.loudDb))
        File(out, "sounds.txt").writeText(text.toString())
        assertEquals("the talk is as loud as it was made", SimSignals.TALK_DB, talk.loudDb, 0.05f)
    }

    /** Where the engine's own estimates come to rest, against what is true: what the oracle is set by. */
    @Test
    fun whereTheEngineSettles() {
        val text = StringBuilder()
        for (scenario in listOf(SimScenarios.steadySong(), SimScenarios.drumAndBass(), SimScenarios.otherSpeakers())) {
            val recording = run(scenario, SimOptions(trace = true))
            val video = scenario.videos[0]
            val app = scenario.apps[0]
            text.append("(${scenario.id}) ${scenario.title}\n")
            for (segment in video.segments) {
                val clip = segment.clip
                val speaking = (0 until clip.frames).filter { clip.content[it] }.map { clip.reading(it) }
                val all = (0 until clip.frames).map { clip.reading(it) }
                val estimates = recording.steps.filter { it.at >= segment.fromMs + 30_000 && it.at < segment.toMs }.mapNotNull { it.primaryEstimate }
                if (estimates.isEmpty()) continue
                val mean = estimates.average().toFloat()
                fun rank(values: List<Float>) = 100f * values.count { it < mean } / values.size
                text.append(
                    "  primary %s to %s: oracle %.1f dB; the engine's estimate from 30 s on: mean %.2f, %.1f to %.1f; that is percentile %.0f of the readings while speaking, %.0f of all readings\n".format(
                        SimReport.time(segment.fromMs), SimReport.time(segment.toMs), clip.loudDb, mean, estimates.min(), estimates.max(), rank(speaking), rank(all),
                    ),
                )
            }
            for (play in app.plays) {
                val estimates = recording.steps.filter { it.at >= play.fromMs + 30_000 && it.at < play.toMs }.mapNotNull { it.loudEstimate[app.pkg] }
                if (estimates.isEmpty()) continue
                text.append("  track %s at %s: oracle loud parts %.1f dB; the engine's estimate from 30 s on: mean %.2f, %.1f to %.1f\n".format(
                    play.song.name, SimReport.time(play.fromMs), play.song.loudDb, estimates.average(), estimates.min(), estimates.max(),
                ))
            }
        }
        File(out, "settles.txt").writeText(text.toString())
    }

    /**
     * What "4.5 dB under" comes to for different pairs of speech and music, in a measure that
     * is nearer to loudness than the engine's two (the speech's a slow follower of the meter,
     * the music's the level its loudest tenth reaches): the mean power of each over the 400 ms
     * blocks that are no more than 10 dB under its own mean, as loudness meters gate it, the
     * music's taken as it was played. The engine has no way to make these equal; this says by
     * how much they differ. Every song is known, so that it is held as it will be in use.
     */
    @Test
    fun whatTheOffsetComesTo() {
        fun gated(power: FloatArray, from: Int, to: Int): Float {
            val blocks = ArrayList<Double>()
            var at = from
            while (at + 20 <= to) {
                var sum = 0.0
                for (i in at until at + 20) sum += power[i]
                if (sum > 0) blocks += sum / 20
                at += 5
            }
            val gate = blocks.average() / 10
            return dbOf(blocks.filter { it >= gate }.average())
        }
        val text = StringBuilder("Speech, music, and what the default offset comes to between them once it has settled (dB):\n")
        text.append("%-34s %-22s | speech: engine's  gated | music as played: loud parts  gated | margin by the engine's measure, by the gated\n".format("", ""))
        val talks = listOf(
            "a talk" to SimSignals.speech(1, 200_000),
            "a talk in a noisy room" to SimSignals.speech(1, 200_000, roomUnderDb = 12f),
            "a studio voice, even" to SimSignals.speech(19, 200_000, voice = SimSpeech.NARRATOR, pauses = Pauses.DENSE, roomUnderDb = null, phraseDb = 0.6f),
            "a speaker with long pauses" to SimSignals.speech(18, 200_000, pauses = Pauses.SLOW),
        )
        val songs = listOf(
            "an even song" to SimSignals.even("steady", 21, -14f, 210f),
            "drum and bass" to SimSignals.drumAndBass(),
            "verses and choruses" to SimSignals.verseChorus("three", 103, -12f, bpm = 140f),
        )
        val margins = ArrayList<Float>()
        for ((talkName, talk) in talks) for ((songName, song) in songs) {
            val scenario = Scenario("x", "pair").apply {
                known[song.name] = song.loudDb
                music().start(0).play(song)
                video().start(2_000, 600).play(talk).stop()
                end()
            }
            val recording = run(scenario, SimOptions(trace = true))
            val from = 2_000
            val to = minOf(scenario.frames, (song.ms / FRAME_MS).toInt()) - 50
            val gain = recording.gain.getValue("music")
            val played = FloatArray(scenario.frames) { scenario.apps[0].power[it] * powerOf(gain[it]) }
            val estimate = recording.steps.filter { it.at >= 40_000 }.mapNotNull { it.primaryEstimate }.average().toFloat()
            val heldAt = (from until to).map { gain[it].toDouble() }.average().toFloat()
            val speech = gated(scenario.videos[0].power, from, to)
            val music = gated(played, from, to)
            margins += speech - music
            text.append("%-34s %-22s | %15.1f %6.1f | %27.1f %6.1f | %29.1f %13.1f\n".format(
                talkName, songName, estimate, speech, song.loudDb + heldAt, music, estimate - (song.loudDb + heldAt), speech - music,
            ))
        }
        text.append("The gated margin runs from %.1f to %.1f dB: %.1f dB between the pair with the most music and the pair with the least.\n".format(margins.min(), margins.max(), margins.max() - margins.min()))
        File(out, "margins.txt").writeText(text.toString())
    }

    /** How the room's level under a speaker moves where the engine's estimate of the speaker settles. */
    @Test
    fun theRoomUnderTheSpeaker() {
        val text = StringBuilder()
        for (pauses in listOf("talk" to Pauses.TALK, "dense" to Pauses.DENSE)) for (room in listOf(12f, 14f, 15.5f, 17.5f, 19f, 22f, 28f, null)) for (seed in listOf(1L, 2L)) {
            val scenario = Scenario("x", "room").apply {
                music().start(0).play(SimSignals.even("steady", 21, -14f, 420f))
                video().start(10_000, 600).play(SimSignals.speech(seed, 400_000, roomUnderDb = room, pauses = pauses.second)).stop()
                end()
            }
            val recording = run(scenario, SimOptions(trace = true))
            val clip = scenario.videos[0].segments[0].clip
            val speaking = (0 until clip.frames).filter { clip.content[it] }.map { clip.reading(it) }
            val estimates = recording.steps.filter { it.at >= 40_000 && it.at < 410_000 }.mapNotNull { it.primaryEstimate }
            val mean = estimates.average().toFloat()
            text.append("%-5s room %5s under, seed %d: estimate mean %.2f (%.1f to %.1f), p5..p95 %.1f..%.1f; percentile %.0f of speaking readings; speaking p10 %.1f p50 %.1f p90 %.1f\n".format(
                pauses.first, room?.toString() ?: "none", seed, mean, estimates.min(), estimates.max(), SimOracle.percentile(estimates, 5), SimOracle.percentile(estimates, 95),
                100f * speaking.count { it < mean } / speaking.size, SimOracle.percentile(speaking, 10), SimOracle.percentile(speaking, 50), SimOracle.percentile(speaking, 90),
            ))
        }
        File(out, "room.txt").writeText(text.toString())
    }
}
