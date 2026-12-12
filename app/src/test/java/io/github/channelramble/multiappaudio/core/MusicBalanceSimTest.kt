package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Music balance put through an evening of talks, films and songs, and scored against what a
 * listener who knew every one of them would have done (see SimScenarios, SimDriver, SimScore).
 * The tables go to app/build/sim/, since a test's output is hard to find otherwise.
 *
 * Run it with: ./gradlew testDebugUnitTest --tests '*MusicBalanceSim*'
 */
class MusicBalanceSimTest {

    private val out = File("build/sim").apply { mkdirs() }

    private fun run(scenario: Scenario, options: SimOptions = SimOptions(), engine: (Scenario) -> BalanceEngine = ::real): Recording =
        SimDriver(scenario, engine(scenario), options).run()

    private fun real(scenario: Scenario): BalanceEngine = RealEngine(MusicBalance(offsets = scenario.offsets))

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
        assertEquals("the talk's loud parts are where they were put", -18f, talk.loudDb, 0.05f)
    }

    @Test
    fun baseline() {
        val text = StringBuilder("Music balance as it is, scenario by scenario.\n\n")
        val summary = StringBuilder(SimReport.HEADER).append('\n')
        var aboveOwn = 0
        for (scenario in SimScenarios.all()) {
            val recording = run(scenario)
            val scores = SimReport.scores(recording)
            text.append(SimReport.table(recording, scores)).append('\n')
            for (score in scores.filter { it.name.endsWith("all of it") }) {
                score.name = "(${scenario.id}) " + score.name.removeSuffix("all of it").trim()
                summary.append(SimReport.row(score)).append('\n')
            }
            aboveOwn += recording.aboveOwn
        }
        text.append("Summary: all of each scenario.\n").append(summary)
        File(out, "report.txt").writeText(text.toString())
        assertEquals("steps at which the music was put above its own level", 0, aboveOwn)
    }

    /** Where the engine's own estimates come to rest, against what is true: what the oracle has to be set by. */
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
                val speaking = ArrayList<Float>()
                val all = ArrayList<Float>()
                for (i in 0 until clip.frames) {
                    all += clip.reading(i)
                    if (clip.content[i]) speaking += clip.reading(i)
                }
                val estimates = recording.steps.filter { it.at >= segment.fromMs + 30_000 && it.at < segment.toMs }.mapNotNull { it.primaryEstimate }
                if (estimates.isEmpty()) continue
                val mean = estimates.average().toFloat()
                fun rank(values: List<Float>) = 100f * values.count { it < mean } / values.size
                text.append(
                    "  primary %s to %s: oracle %.1f dB; the engine's estimate from 30 s on: mean %.2f, %.1f to %.1f; that is percentile %.0f of the readings while speaking, %.0f of all readings\n".format(
                        SimReport.time(segment.fromMs), SimReport.time(segment.toMs), clip.loudDb, mean, estimates.min(), estimates.max(), rank(speaking), rank(all),
                    ),
                )
                text.append("    readings while speaking: p30 %.1f p40 %.1f p50 %.1f p60 %.1f p70 %.1f p80 %.1f p90 %.1f; power mean of all %.1f, of speaking %.1f\n".format(
                    SimOracle.percentile(speaking, 30), SimOracle.percentile(speaking, 40), SimOracle.percentile(speaking, 50), SimOracle.percentile(speaking, 60),
                    SimOracle.percentile(speaking, 70), SimOracle.percentile(speaking, 80), SimOracle.percentile(speaking, 90),
                    dbOf(clip.power.sumOf { it.toDouble() } / clip.frames),
                    dbOf((0 until clip.frames).filter { clip.content[it] }.sumOf { clip.power[it].toDouble() } / clip.content.count { it }),
                ))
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
}
