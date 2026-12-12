package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Music balance put through an evening of talks, films and songs, and scored against what a
 * listener who knew every one of them would have done (see SimScenarios, SimDriver, SimScore).
 * The tables go to app/build/sim/, since a test's output is hard to find otherwise:
 *
 * * `report.txt`: the engine as it is, scenario by scenario, and a summary.
 * * `steps-<scenario>-<app>.txt`: every step of it, to look into.
 * * `sounds.txt`, `settles.txt`, `room.txt`: what the simulated sounds are like, and where the
 *   engine's estimates come to rest on them (what the scoring is set by).
 * * `trials.txt`: other numbers for the engine tried against it, when there is a
 *   `build/sim/trials.spec` that says which (see [trials]).
 *
 * Run it with: ./gradlew testDebugUnitTest --tests '*MusicBalanceSim*'
 */
class MusicBalanceSimTest {

    private val out = File("build/sim").apply { mkdirs() }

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

    // ------------------------------------------------------------------ the engine as it is

    @Test
    fun baseline() {
        val text = StringBuilder("Music balance as it is, scenario by scenario.\n\n")
        val summary = StringBuilder(SimReport.HEADER).append('\n')
        var aboveOwn = 0
        for (scenario in scenarios) {
            val recording = run(scenario, SimOptions(trace = true))
            val scores = SimReport.scores(recording)
            text.append(SimReport.table(recording, scores)).append('\n')
            for (score in scores.filter { it.name.endsWith("all of it") }) {
                score.name = "(${scenario.id}) " + score.name.removeSuffix("all of it").trim()
                summary.append(SimReport.row(score)).append('\n')
            }
            for (app in scenario.apps) File(out, "steps-${scenario.id}-${app.pkg}.txt").writeText(SimReport.steps(recording, app.pkg))
            aboveOwn += recording.aboveOwn
        }
        text.append("Summary: all of each scenario.\n").append(summary)
        File(out, "report.txt").writeText(text.toString())
        assertEquals("steps at which the music was put above its own level", 0, aboveOwn)
    }

    /** The engine in the simulation's copy is the app's own, step for step: what is tried on the one holds for the other. */
    @Test
    fun theCopyIsTheEngine() {
        for (scenario in scenarios) {
            val real = run(scenario)
            val copy = run(scenario, engine = tuned())
            assertEquals("(${scenario.id}) steps", real.steps.size, copy.steps.size)
            for ((a, b) in real.steps.zip(copy.steps)) {
                assertEquals("(${scenario.id}) a step's time", a.at, b.at)
                assertEquals("(${scenario.id}) at ${SimReport.time(a.at)}", a.gains, b.gains)
            }
            assertEquals("(${scenario.id}) what was remembered", real.remembered, copy.remembered)
        }
    }

    // ------------------------------------------------------------------ other numbers, tried

    /** An engine to try: the helper's timings and the engine's numbers, each as changed from what they are. */
    private class Trial(
        val name: String, val options: SimOptions = SimOptions(), val tuning: Tuning = Tuning(), val dump: Boolean = false, val shift: Long = 0,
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
                if (!trial.dump) o else SimOptions(o.stepMs, o.hurryMs, o.scanMs, o.primaryFirstMs, o.backgroundFirstMs, o.trackLagMs, trace = true)
            }
            val recording = run(scenario, options, tuned(trial.tuning))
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
        Watch("j:lost%", "j") { it.lostShare * 100 },
        Watch("j:pp30", "j") { it.pp30 },
        Watch("o:lost%", "o/long pauses") { it.lostShare * 100 },
        Watch("o:bias", "o/long pauses") { it.bias },
        Watch("o3:pp30", "o/studio, a speaker's pauses") { it.pp30 },
        Watch("o3:up", "o/studio, a speaker's pauses") { it.worstAboveDb },
        Watch("c1:lost%", "c/first time round (unknown)") { it.lostShare * 100 },
        Watch("c2:err", "c/second time round (known)") { it.meanErr },
        Watch("k2:lost%", "k2") { it.lostShare * 100 },
        Watch("m:>3%", "m") { it.aboveShare * 100 },
    )

    /** The trials side by side: what each adds up to, where each steps on the content more than the first, the numbers watched, and each scenario's. */
    private fun compare(trials: List<Trial>): String = buildString {
        val base = trials.first().scores
        val whole = base.keys.filter { '/' !in it }
        fun f(v: Float?, digits: Int = 1) = if (v == null) "-" else "%.${digits}f".format(v)
        val width = maxOf(28, trials.maxOf { it.name.length } + 1)
        append("Added up over all scenarios (seconds; the error weighted by time), and where the music is more above the ideal than with the one it is held against:\n")
        append("%-${width}s |  >+3dB s    dB s  heard s    dB s  <-6dB s | mean err |   steps | worse in\n".format(""))
        for (trial in trials) {
            val scores = trial.scores
            val both = whole.sumOf { scores.getValue(it).bothS.toDouble() }
            val worse = whole.mapNotNull { key ->
                val now = scores.getValue(key)
                val was = (trial.reference?.scores ?: base).getValue(key)
                val parts = ArrayList<String>()
                if (now.aboveShare > was.aboveShare + 0.001f) parts += ">+3dB %.1f%% from %.1f%%".format(now.aboveShare * 100, was.aboveShare * 100)
                if (now.heardShare > was.heardShare + 0.001f) parts += "heard %.1f%% from %.1f%%".format(now.heardShare * 100, was.heardShare * 100)
                if (now.worstAboveDb > was.worstAboveDb + 0.3f) parts += "worst %+.1f from %+.1f".format(now.worstAboveDb, was.worstAboveDb)
                if (parts.isEmpty()) null else "$key (${parts.joinToString()})"
            }
            append("%-${width}s | %8.1f %7.1f %8.1f %7.1f %8.1f | %8.2f | %7d | %s\n".format(
                trial.name,
                whole.sumOf { scores.getValue(it).let { s -> s.aboveShare * s.bothS }.toDouble() },
                whole.sumOf { scores.getValue(it).aboveDbS.toDouble() },
                whole.sumOf { scores.getValue(it).let { s -> s.heardShare * s.bothS }.toDouble() },
                whole.sumOf { scores.getValue(it).heardDbS.toDouble() },
                whole.sumOf { scores.getValue(it).let { s -> s.lostShare * s.bothS }.toDouble() },
                whole.sumOf { scores.getValue(it).let { s -> s.meanErr * s.bothS }.toDouble() } / both,
                trial.steps,
                worse.joinToString("; ").ifEmpty { "-" },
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
     * The engine as it was comes first, and `build/sim/trials.txt` has them side by side.
     * Without the file there is nothing to try.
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
