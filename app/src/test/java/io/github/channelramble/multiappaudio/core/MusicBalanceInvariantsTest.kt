package io.github.channelramble.multiappaudio.core

import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Music balance under random sequences of calls: what must hold after every one of them (see
 * [Rule] and [BalanceRun]), and what must hold of whole sequences. Every sequence comes from a
 * seed, and a failure prints the seed and the shortest sequence found that breaks the same rule.
 */
class MusicBalanceInvariantsTest {

    // ------------------------------------------------------------------ after every call

    @Test
    fun randomSequencesBreakNoRule() {
        var calls = 0L
        val seen = TreeMap<String, Int>()
        for (seed in 0L until SEQUENCES) {
            val r = Random(seed)
            val gen = BalanceGen(r)
            val start = gen.start()
            val ops = gen.ops(200 + r.nextInt(1_200))
            calls += ops.size
            explainBroken(seed, start, ops, strict = true, volumes = seed % 4 == 0L, seen = seen)?.let { fail(it) }
        }
        println("randomSequencesBreakNoRule: $SEQUENCES sequences, $calls calls")
        for ((what, times) in seen) println("  $times x $what")
    }

    @Test
    fun hostileInputNeverThrows() {
        for (seed in 0L until HOSTILE_SEQUENCES) {
            val r = Random(seed xor 0x5eed)
            val gen = BalanceGen(r, wild = true)
            val start = gen.start()
            val ops = gen.ops(100 + r.nextInt(500)) + Op.ReleaseAll
            explainBroken(seed, start, ops, strict = false)?.let { fail(it) }
        }
    }

    // ------------------------------------------------------------------ 3. never stuck quiet

    /**
     * Whatever came before: once nothing is passed as primary sound any more and the steps go
     * on, every app is back at its own level after the longest it is held for and the longest
     * way back up, and stays there.
     */
    @Test
    fun leftAloneEveryAppComesAllTheWayBackUp() {
        for (seed in 0L until TAILS) {
            val r = Random(seed * 7919 + 13)
            val gen = BalanceGen(r)
            val start = gen.start()
            val ops = ArrayList(gen.ops(r.nextInt(700)))
            // The steps of the tail: how far apart is this sequence's own, never more than a step may be.
            val apart = TAIL_STEPS[r.nextInt(TAIL_STEPS.size)]
            val plays = gen.pkgs.filter { r.nextInt(4) != 0 }.map { Op.Play(it, -40f + r.nextInt(38), UNMUTED[r.nextInt(UNMUTED.size)]) }
            var passed = 0L
            while (passed <= BalanceGen.ALL_THE_WAY_UP_MS) {
                val after = if (apart > 0) apart else 1L + r.nextInt(MusicBalance.MAX_STEP_MS.toInt())
                passed += after
                ops += Op.Step(after, NO_SOUND[r.nextInt(NO_SOUND.size)], plays)
            }
            val alone = ops.size
            repeat(20) { ops += Op.Step(200, null, plays) }
            explainBroken(seed, start, ops)?.let { fail(it) }
            // The same sequence once more, to look at the engine where the tail ends and after.
            val run = BalanceRun(start)
            for ((i, op) in ops.withIndex()) {
                run.apply(op)
                if (i < alone - 1) continue
                if (run.engine.busy || run.engine.holds().isNotEmpty()) {
                    fail(
                        "seed $seed: left alone for ${BalanceGen.ALL_THE_WAY_UP_MS} ms in steps $apart ms apart (0: at random), still held: " +
                            "${run.engine.holds()}, busy ${run.engine.busy}, at call ${i + 1} of ${ops.size}. ${run.engine.summary(run.now)}",
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ 4. never louder by itself

    /**
     * The same sequence twice, the second time with some apps' readings louder from a point
     * on: from there, none of them is ever held higher than in the first.
     *
     * What the sequences leave out, because it breaks this for reasons that are no fault (each
     * has a test of its own below): a level set by hand after that point (how far under it
     * stays is taken from the readings of the moment), and the primary coming back while an
     * app is half way back up (an app that is still held "waits where it is" for the primary's
     * first moment, and isn't put where it was last held; one that has just arrived at its own
     * level doesn't wait).
     */
    @Test
    fun louderReadingsNeverGiveAHigherHold() {
        for (seed in 0L until PAIRS) {
            val r = Random(seed * 31 + 7)
            val gen = BalanceGen(r)
            val start = gen.start()
            val ops = ArrayList(gen.ops(r.nextInt(400)))
            // Every app the same distance under in both, and no hand-set level still waiting to become one.
            for (pkg in gen.pkgs) ops += Op.ResetOffset(pkg)
            ops += Op.Louder(gen.pkgs.filter { r.nextBoolean() }.ifEmpty { gen.pkgs }.toSet(), LOUDER[r.nextInt(LOUDER.size)])
            ops += gen.session(300 + r.nextInt(900))
            explainPairBroken(seed, start, ops)?.let { fail(it) }
        }
    }

    /**
     * Everything steady: the hold arrives and stays (no more than [STILL_DB] between its
     * highest and lowest over the last [WATCH_MS]), and where it stays is the offset under
     * the primary, within the half dB the track's loudness is known to.
     *
     * How long it takes is not 120 s whatever plays, as this was first stated: a track quieter
     * than music mostly is (USUAL_LOUD_DB) comes up at FALL_DB_PER_S once INTRO_S of it were
     * heard, by design (the class comment's "a minute or two" is 5 min for one 20 dB quieter).
     * A new engine is given that long; one that has been through a random sequence, [LONG_MS].
     */
    @Test
    fun steadyLevelsSettle() {
        for (seed in 0L until STEADY) {
            val r = Random(seed * 104_729 + 3)
            val gen = BalanceGen(r)
            val used = seed % 4 == 0L
            val start = if (used) gen.start() else Start(offsets = gen.pkgs.filter { r.nextBoolean() }.associateWith { -12f + r.nextInt(40) })
            val run = BalanceRun(start)
            val before = if (used) gen.ops(r.nextInt(500)) else emptyList()
            explainBroken(seed, start, before)?.let { fail(it) }
            before.forEach(run::apply)

            val primary = if (r.nextInt(6) == 0) null else gen.sound()
            val plays = gen.pkgs.map {
                Op.Play(it, if (r.nextInt(8) == 0) null else -58f + r.nextInt(64) + r.nextFloat(), if (r.nextInt(8) == 0) AppVolumes.MIN_DB else UNMUTED[r.nextInt(UNMUTED.size)])
            }
            val quietest = plays.mapNotNull { it.level }.minOrNull() ?: 0f
            val needed = SETTLE_MS + ((MusicBalance.USUAL_LOUD_DB - quietest).coerceAtLeast(0f) / MusicBalance.FALL_DB_PER_S * 1000).toLong()
            val total = if (used) LONG_MS else max(120_000L, needed)
            val low = HashMap<String, Float>()
            val high = HashMap<String, Float>()
            var passed = 0L
            while (passed < total) {
                val after = if (run.engine.hurry) 50L else 200L
                passed += after
                run.apply(Op.Step(after, primary, plays))
                if (passed <= total - WATCH_MS) continue
                for (p in plays) {
                    // What is held, or the own level it stands at: for a muted app, full level.
                    val at = run.engine.held(p.pkg) ?: p.own.coerceAtLeast(0f)
                    low[p.pkg] = min(low[p.pkg] ?: at, at)
                    high[p.pkg] = max(high[p.pkg] ?: at, at)
                }
            }
            val what = "seed $seed, ${if (used) "after ${before.size} calls" else "new"}, $start, primary $primary, $plays, ${total / 1000} s: "
            for (p in plays) {
                val moved = high.getValue(p.pkg) - low.getValue(p.pkg)
                if (moved > STILL_DB) fail(what + "${p.pkg} still moved by $moved dB in the last ${WATCH_MS / 1000} s (${low[p.pkg]} to ${high[p.pkg]})")
                val held = run.engine.held(p.pkg)
                val primarySounds = primary != null && primary > MusicBalance.PRIMARY_GATE_DB
                if (!primarySounds) {
                    if (held != null) fail(what + "${p.pkg} is held at $held with nothing to hold it under")
                    continue
                }
                if (p.own <= AppVolumes.MIN_DB || p.level == null || p.level <= MusicBalance.GATE_DB) continue
                val offset = run.engine.offsets()[p.pkg] ?: fail(what + "${p.pkg} has no offset").let { 0f }
                val heard = primary!!.coerceIn(MusicBalance.PRIMARY_MIN_DB, 0f)
                val floor = min(MusicBalance.MIN_GAIN_DB, p.own)
                val highest = (heard - offset - p.level).coerceIn(floor, p.own)
                val lowest = (heard - offset - p.level - HALF_STEP_DB).coerceIn(floor, p.own)
                val at = held ?: p.own
                if (at < lowest - NEAR_DB || at > highest + NEAR_DB) {
                    fail(what + "${p.pkg} (offset $offset) settled at $held, not between $lowest and $highest. ${run.engine.summary(run.now)}")
                }
            }
        }
    }

    // ------------------------------------------------------------------ what a hold lasts, and where the hand puts it

    /**
     * Whatever came before: once everything is let go, a sound of a moment holds the music for
     * as long as the sound lasted (MIN_HOLD_MS at the least, HOLD_MS at the most), and no longer.
     *
     * KNOWN DEFECT, left out here: an app that was primed and came back up by itself still
     * counts as primed, and the next sound of any length holds it for HOLD_MS (see
     * MusicBalanceInvariantsFoundTest.aSoundOfASecondDoesNotHoldTheMusicForLongAfterItWasPrimedForNothing).
     * release() takes the mark off, so every app is released once before the sound; without
     * those calls this test finds the defect within its first seeds.
     */
    @Test
    fun aSoundOfAMomentHoldsForAMomentWhateverCameBefore() {
        for (seed in 0L until PASSING) {
            val r = Random(seed * 48_271 + 5)
            val gen = BalanceGen(r)
            val start = gen.start()
            val ops = ArrayList(gen.ops(r.nextInt(500)))
            val plays = gen.pkgs.map { Op.Play(it, -30f + r.nextInt(25)) }
            var passed = 0L
            while (passed <= BalanceGen.ALL_THE_WAY_UP_MS) {
                ops += Op.Step(200, null, plays)
                passed += 200
            }
            for (pkg in gen.pkgs + BalanceGen.STRANGER) ops += Op.Release(pkg)
            if (r.nextBoolean()) ops += Op.Wait(60_000L * (1 + r.nextInt(60)))
            repeat(10) { ops += Op.Step(200, null, plays) }
            val sound = gen.sound()
            val sounds = 1 + r.nextInt(30)
            repeat(sounds) { ops += Op.Step(200, sound, plays) }
            // Held for as long as it sounded, within limits: let go at the first step that long after its last sound.
            val heldFor = (sounds * 200L).coerceIn(MusicBalance.MIN_HOLD_MS, MusicBalance.HOLD_MS)
            val steps = ((heldFor + 199) / 200).toInt()
            repeat(steps - 1) { ops += Op.Step(200, null, plays) }
            explainBroken(seed, start, ops)?.let { fail(it) }
            val run = BalanceRun(start).also { ops.forEach(it::apply) }
            val what = "seed $seed: a sound of ${sounds * 200} ms at $sound over $plays, "
            for (p in plays) {
                val held = run.engine.held(p.pkg) ?: fail(what + "${p.pkg} isn't held ${(steps - 1) * 200} ms after it").let { 0f }
                if (!run.engine.holding(p.pkg, run.now)) fail(what + "${p.pkg} at $held is no longer held under it ${(steps - 1) * 200} ms after")
            }
            run.apply(Op.Step(200, null, plays))
            for (p in plays) if (run.engine.holding(p.pkg, run.now)) fail(what + "${p.pkg} is still held under it ${steps * 200} ms after")
        }
    }

    /**
     * With everything steady and arrived, a level set by hand is where the app stays: at once,
     * and for as long as nothing changes. Left out: levels that ask for an offset beyond its
     * limits, and levels set while the loudness of either side is still being found (both come
     * back to where the engine has them, see MusicBalanceInvariantsFoundTest).
     */
    @Test
    fun whereTheHandPutsItIsWhereItStaysOnceEverythingHasSettled() {
        var kept = 0
        for (seed in 0L until HANDS) {
            val r = Random(seed * 16_807 + 1)
            val primary = -40f + r.nextInt(35) + r.nextFloat()
            val music = -35f + r.nextInt(33) + r.nextFloat()
            val own = UNMUTED[r.nextInt(UNMUTED.size)]
            val play = Op.Play("music", music, own)
            val run = BalanceRun(Start())
            val settle = SETTLE_MS + ((MusicBalance.USUAL_LOUD_DB - music).coerceAtLeast(0f) / MusicBalance.FALL_DB_PER_S * 1000).toLong()
            repeat((settle / 200).toInt()) { run.apply(Op.Step(200, primary, listOf(play))) }
            val to = MusicBalance.MIN_GAIN_DB + r.nextFloat() * (own - MusicBalance.MIN_GAIN_DB)
            run.apply(Op.SetByHand("music", to))
            val what = "seed $seed: primary $primary, music $music, own $own, set to $to: "
            repeat(300) {
                run.apply(Op.Step(200, primary, listOf(play)))
                val offset = run.engine.offsets().getValue("music")
                if (offset <= MusicBalance.MIN_OFFSET_DB || offset >= MusicBalance.MAX_OFFSET_DB) return@repeat
                val at = run.engine.held("music") ?: fail(what + "let go").let { 0f }
                if (abs(at - to) > HAND_DB) fail(what + "at $at ${it * 200} ms later (offset $offset)")
                if (it == 299) kept++
            }
        }
        if (kept < HANDS / 2) fail("only $kept of $HANDS levels set by hand were within the limits of an offset")
    }

    // ------------------------------------------------------------------ 6. the step size

    /**
     * The same readings, taken every 200 ms and every 50 ms: after a long steady stretch in
     * which every app sounds, both engines hold the same apps at the same gains, with the same
     * offsets.
     *
     * A run of steps begins with the same step in both (the first step of a run stands for no
     * time, so what it reads would otherwise count for 150 ms in one and not at all in the
     * other), and the offsets are there from the start (found on the way, an offset is a
     * matter of the moment it is found in: see the tests of levels set by hand below).
     */
    @Test
    fun whatIsHeldDoesNotDependOnHowOftenItSteps() {
        for (seed in 0L until GRIDS) {
            val r = Random(seed * 65_537 + 11)
            val gen = BalanceGen(r)
            val start = Start(offsets = (gen.pkgs + BalanceGen.STRANGER).associateWith { -12f + r.nextInt(40) })
            val coarse = ArrayList<Op>()
            val fine = ArrayList<Op>()
            fun both(op: Op) {
                coarse += op
                fine += op
            }
            fun cell(step: Op.Step) {
                coarse += step.copy(after = 200)
                repeat(4) { fine += step.copy(after = 50) }
            }
            both(gen.step(200))
            val cells = 100 + r.nextInt(900)
            repeat(cells) {
                when (r.nextInt(60)) {
                    0 -> gen.event().let { if (it !is Op.SetByHand && it !is Op.Restart && it !is Op.Wait) both(it) }
                    // Time passes with no step, longer than two steps of one run are ever apart.
                    1 -> {
                        both(Op.Wait(MusicBalance.MAX_STEP_MS + r.nextInt(60_000)))
                        both(gen.step(200))
                    }
                }
                cell(gen.step())
            }
            val primary = if (r.nextInt(5) == 0) null else gen.sound()
            val steady = Op.Step(200, primary, gen.pkgs.map { Op.Play(it, -40f + r.nextInt(38) + r.nextFloat(), UNMUTED[r.nextInt(UNMUTED.size)]) })
            repeat((STEADY_GRID_MS / 200).toInt()) { cell(steady) }
            explainBroken(seed, start, coarse)?.let { fail(it) }
            explainBroken(seed, start, fine)?.let { fail(it) }
            val slow = BalanceRun(start).also { coarse.forEach(it::apply) }.engine
            val fast = BalanceRun(start).also { fine.forEach(it::apply) }.engine
            val what = "seed $seed, $cells cells then ${steady.show()} for ${STEADY_GRID_MS / 1000} s: "
            for (pkg in gen.pkgs) {
                val gain = slow.held(pkg)
                val other = fast.held(pkg)
                if ((gain == null) != (other == null) || (gain != null && other != null && abs(gain - other) > SAME_DB)) {
                    fail(what + "$pkg is held at $gain every 200 ms, at $other every 50 ms.\n${slow.summary(0)}\n${fast.summary(0)}")
                }
            }
            if (slow.offsets() != fast.offsets()) fail(what + "offsets ${slow.offsets()} every 200 ms, ${fast.offsets()} every 50 ms")
        }
    }

    private companion object {
        const val SEQUENCES = 2_000L
        const val HOSTILE_SEQUENCES = 1_500L
        const val TAILS = 1_000L
        const val PAIRS = 1_000L
        const val STEADY = 300L
        const val GRIDS = 150L
        const val PASSING = 300L
        const val HANDS = 150L

        /** How far apart the steps of a quiet tail are, in ms; 0 for at random, each time. */
        val TAIL_STEPS = longArrayOf(200L, 200L, 50L, 500L, 1_000L, 1_999L, MusicBalance.MAX_STEP_MS, 0L)

        /** Own levels of an app that can be heard. */
        val UNMUTED = floatArrayOf(0f, 0f, 0f, AppVolumes.MAX_DB, -6f, -10.5f, -20f, MusicBalance.MIN_GAIN_DB, 3.5f)

        /** Primary readings that are no sound. */
        val NO_SOUND = arrayOf(null, null, null, -200f, MusicBalance.PRIMARY_GATE_DB, -70f, Float.NaN, Float.NEGATIVE_INFINITY)

        val LOUDER = floatArrayOf(0.1f, 0.5f, 1f, 3f, 6f, 10f, 20f)

        /** A hold that has arrived moves no more than this over [WATCH_MS]. */
        const val STILL_DB = 0.1f
        const val WATCH_MS = 20_000L

        /**
         * How long a new engine has to settle, apart from a quiet track's way up: the half
         * minute a track proves nothing in, the ten seconds in which an offset is found, the
         * hold's own way (46 dB at UP_DB_PER_S), and the time it is watched for.
         */
        const val SETTLE_MS = 30_000L + 12_000L + 31_000L + WATCH_MS + 10_000L

        /** How long an engine that has seen anything is given: what it heard before fades by half in three minutes. */
        const val LONG_MS = 2_400_000L

        /** A track's loudness is counted in steps of 1 dB and known by the middle of one. */
        const val HALF_STEP_DB = 0.5f
        const val NEAR_DB = 0.05f

        const val STEADY_GRID_MS = 150_000L
        const val SAME_DB = 0.05f

        /** A level set by hand stays within this of where it was put. */
        const val HAND_DB = 0.01f
    }
}
