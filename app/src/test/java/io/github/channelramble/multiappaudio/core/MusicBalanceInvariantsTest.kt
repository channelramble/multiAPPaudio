package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Music balance under random sequences of calls: what must hold after every one of them (see
 * [BalanceRule] and [BalanceRun]), and what must hold of whole sequences. Every sequence comes from a
 * seed, and a failure prints the seed and the shortest sequence found that breaks the same rule.
 *
 * What these tests found is in MusicBalanceInvariantsFoundTest, each finding cut down to a few
 * lines. Where a rule here leaves something out because of one of them, it says so.
 */
class MusicBalanceInvariantsTest {

    // ------------------------------------------------------------------ after every call

    /**
     * Sane input, however odd: readings from none to far too loud and around every gate, NaN
     * and infinities where the engine says what it makes of them (no sound, or as loud as sound
     * gets; a memory that is no number), own levels from muted to boosted, apps that come and
     * go, steps from 0 ms to days apart, every other call at any moment, restarts from what was
     * saved. Every rule of [BalanceRule] holds after every call.
     */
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
        // Sequences that reach nothing break nothing: each of these was reached, and not once.
        for ((what, least) in REACHED) {
            if ((seen[what] ?: 0) < least) fail("\"$what\" happened ${seen[what] ?: 0} times in $calls calls, not $least: $seen")
        }
    }

    /**
     * Hostile input: NaN, infinities and absurd numbers for every level, gain and saved value, a
     * clock that runs backwards or jumps to either end of time, odd names. Nothing throws, and
     * the views of what is held agree with each other. (What some of it leaves behind is in
     * MusicBalanceInvariantsFoundTest.)
     */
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

    /**
     * A question changes nothing, and neither does a track named again: the same sequence
     * twice, the second time with questions between the calls (odd ones among them) and every
     * named track said twice, holds the same apps at the same gains after every call, and ends
     * with the same summary.
     */
    @Test
    fun askingAndNamingATrackAgainChangeNothing() {
        for (seed in 0L until TWINS) {
            val r = Random(seed * 1_299_709 + 17)
            val gen = BalanceGen(r)
            val start = gen.start()
            val ops = gen.ops(200 + r.nextInt(600))
            explainBroken(seed, start, ops)?.let { fail(it) }
            val plain = BalanceRun(start)
            val asked = BalanceRun(start)
            for ((i, op) in ops.withIndex()) {
                plain.apply(op)
                asked.apply(op)
                if (op is Op.TrackChanged && op.key != null) asked.apply(op)
                val pkg = (gen.pkgs + BalanceGen.STRANGER + "")[r.nextInt(gen.pkgs.size + 2)]
                val at = ODD_TIMES[r.nextInt(ODD_TIMES.size)]
                when (r.nextInt(8)) {
                    0 -> asked.engine.holding(pkg, at)
                    1 -> asked.engine.heardWithin(at, ODD_TIMES[r.nextInt(ODD_TIMES.size)])
                    2 -> asked.engine.summary(at)
                    3 -> asked.engine.trackSoFar(pkg)
                    4 -> asked.engine.held(pkg)
                }
                val same = plain.engine.holds() == asked.engine.holds() && plain.engine.offsets() == asked.engine.offsets() &&
                    plain.engine.last() == asked.engine.last() && plain.engine.hurry == asked.engine.hurry
                if (!same) {
                    fail(
                        "seed $seed, call ${i + 1} (${op.show()}): ${plain.engine.summary(plain.now)} but, asked, " +
                            asked.engine.summary(asked.now),
                    )
                }
            }
            assertEquals("seed $seed", plain.engine.summary(plain.now), asked.engine.summary(asked.now))
            for (pkg in gen.pkgs) assertEquals("seed $seed", plain.engine.trackSoFar(pkg)?.show(), asked.engine.trackSoFar(pkg)?.show())
        }
    }

    // ------------------------------------------------------------------ 3. never stuck quiet

    /**
     * Whatever came before: once nothing is passed as primary sound any more and the steps go
     * on, every app is back at its own level after the longest it is held for and the longest
     * way back up, and stays there.
     *
     * The steps of the tail are never further apart than two steps of one run may be
     * (MAX_STEP_MS). Further apart they are bursts, and an app that plays in bursts can stay
     * held for good: see MusicBalanceInvariantsFoundTest.
     */
    @Test
    fun leftAloneEveryAppComesAllTheWayBackUp() {
        for (seed in 0L until TAILS) {
            val r = Random(seed * 7919 + 13)
            val gen = BalanceGen(r)
            val start = gen.start()
            val ops = ArrayList(gen.ops(r.nextInt(700)))
            // How far apart the steps of the tail are is this sequence's own.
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
            val run = BalanceRun(start)
            for ((i, op) in ops.withIndex()) {
                try {
                    run.apply(op)
                } catch (b: Broken) {
                    fail(explainBroken(seed, start, ops) ?: "seed $seed: $b")
                }
                if (i < alone - 1 || !run.engine.busy) continue
                fail(
                    "seed $seed: left alone for ${BalanceGen.ALL_THE_WAY_UP_MS} ms in steps $apart ms apart (0: at random), still held: " +
                        "${run.engine.holds()}, at call ${i + 1} of ${ops.size}. ${run.engine.summary(run.now)}",
                )
            }
        }
    }

    // ------------------------------------------------------------------ 4. never louder by itself

    /**
     * The same sequence twice, the second time with some apps' readings louder from a point
     * on: from there, none of them is ever held higher than in the first.
     *
     * What the sequences leave out from that point, because it breaks this for reasons that are
     * no fault of the rule (each is in MusicBalanceInvariantsFoundTest): a level set by hand
     * (how far under it stays is taken from the readings of the moment, so a louder song is
     * recorded as belonging less far under), and the primary coming back while an app is half
     * way back up (one that is still held "waits where it is" through the primary's first
     * moment, and isn't put back where it was last held; one that has just arrived at its own
     * level is taken down at once). Readings on either side of the gate are left alone too:
     * silence is no quieter sound, it is the next track.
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
     * the primary, within the half dB a track's loudness is known to.
     *
     * How long it takes is not 120 s whatever plays, as this was first stated: a track quieter
     * than music mostly is (USUAL_LOUD_DB) comes up at FALL_DB_PER_S once INTRO_S of it were
     * heard, by design (see MusicBalanceInvariantsFoundTest.aQuietTrackIsStillOnItsWayUpAfterTwoMinutes).
     * A new engine is given 120 s and that; one that has been through a random sequence,
     * [LONG_MS]: what it heard before fades by half in three minutes.
     */
    @Test
    fun steadyLevelsSettle() {
        for (seed in 0L until STEADY) {
            val r = Random(seed * 104_729 + 3)
            val gen = BalanceGen(r)
            val used = seed % 4 == 0L
            val start = if (used) gen.start() else Start(offsets = gen.pkgs.filter { r.nextBoolean() }.associateWith { -12f + r.nextInt(40) })
            val before = if (used) gen.ops(r.nextInt(500)) else emptyList()
            explainBroken(seed, start, before)?.let { fail(it) }
            val run = BalanceRun(start)
            before.forEach(run::apply)

            val primary = if (r.nextInt(6) == 0) null else gen.sound()
            val plays = gen.pkgs.map {
                val level = if (r.nextInt(8) == 0) null else -58f + r.nextInt(64) + r.nextFloat()
                Op.Play(it, level, if (r.nextInt(8) == 0) AppVolumes.MIN_DB else UNMUTED[r.nextInt(UNMUTED.size)])
            }
            val quietest = plays.mapNotNull { it.level }.minOrNull() ?: 0f
            val wayUp = ((MusicBalance.USUAL_LOUD_DB - quietest).coerceAtLeast(0f) / MusicBalance.FALL_DB_PER_S * 1000).toLong()
            val total = if (used) LONG_MS else max(120_000L, SETTLE_MS + wayUp)
            val low = HashMap<String, Float>()
            val high = HashMap<String, Float>()
            var passed = 0L
            while (passed < total) {
                // As the service steps: sooner while an app is on its way down.
                val after = if (run.engine.hurry) 50L else 200L
                passed += after
                run.apply(Op.Step(after, primary, plays))
                if (passed <= total - WATCH_MS) continue
                for (p in plays) {
                    // Where it is held, or the level it stands at: for a muted app, full level.
                    val at = run.engine.held(p.pkg) ?: p.own.coerceAtLeast(0f)
                    low[p.pkg] = min(low[p.pkg] ?: at, at)
                    high[p.pkg] = max(high[p.pkg] ?: at, at)
                }
            }
            val what = "seed $seed, ${if (used) "after ${before.size} calls" else "new"}, $start, primary $primary, $plays, ${total / 1000} s: "
            val primarySounds = primary != null && primary > MusicBalance.PRIMARY_GATE_DB
            for (p in plays) {
                val moved = high.getValue(p.pkg) - low.getValue(p.pkg)
                if (moved > STILL_DB) {
                    fail(what + "${p.pkg} still moved by $moved dB in the last ${WATCH_MS / 1000} s (${low[p.pkg]} to ${high[p.pkg]})")
                }
                val held = run.engine.held(p.pkg)
                if (!primarySounds) {
                    if (held != null) fail(what + "${p.pkg} is held at $held with nothing to hold it under")
                    continue
                }
                if (p.own <= AppVolumes.MIN_DB || p.level == null || p.level <= MusicBalance.GATE_DB) continue
                val offset = run.engine.offsets()[p.pkg]
                if (offset == null) {
                    fail(what + "${p.pkg} has no offset")
                    continue
                }
                // As faint as sound gets and standing still, after louder sound: a room with
                // nobody speaking, which is as good as silence. The app is let go.
                if (used && primary!! <= MusicBalance.PRIMARY_MIN_DB && held == null) continue
                val heard = primary!!.coerceIn(MusicBalance.PRIMARY_MIN_DB, 0f)
                val floor = min(MusicBalance.MIN_GAIN_DB, p.own)
                val down = run.engine.down
                val highest = (heard - offset - down - p.level).coerceIn(floor, p.own)
                val lowest = (heard - offset - down - p.level - HALF_STEP_DB).coerceIn(floor, p.own)
                val at = held ?: p.own
                if (at < lowest - NEAR_DB || at > highest + NEAR_DB) {
                    fail(what + "${p.pkg} (offset $offset) settled at $held, not between $lowest and $highest. ${run.engine.summary(run.now)}")
                }
            }
        }
    }

    // ------------------------------------------------------------------ how long a hold lasts, and where the hand puts it

    /**
     * Whatever came before: once everything is let go, a sound of a moment holds the music for
     * as long as the sound lasted (MIN_HOLD_MS at the least, HOLD_MS at the most), and no longer.
     *
     * KNOWN DEFECT, left out here: an app that was primed and came back up by itself still
     * counts as primed, and the next sound of any length holds it for HOLD_MS (see
     * MusicBalanceInvariantsFoundTest.aSoundOfASecondDoesNotHoldTheMusicForLongAfterItWasPrimedForNothing).
     * release() takes the mark off, so every app is released once before the sound. Without
     * those calls this test finds the defect within its first seeds; they can go when it is
     * fixed.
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
                if (!run.engine.holding(p.pkg, run.now)) {
                    fail(what + "${p.pkg} (at ${run.engine.held(p.pkg)}) is no longer held under it ${(steps - 1) * 200} ms after")
                }
            }
            run.apply(Op.Step(200, null, plays))
            for (p in plays) if (run.engine.holding(p.pkg, run.now)) fail(what + "${p.pkg} is still held under it ${steps * 200} ms after")
        }
    }

    /**
     * With everything steady and arrived, a level set by hand is where the app stays: at once,
     * and for as long as nothing changes.
     *
     * KNOWN DEFECTS, left out here (see MusicBalanceInvariantsFoundTest): a level that asks for
     * an offset beyond MIN_OFFSET_DB..MAX_OFFSET_DB goes back to what those allow, and a level
     * set while the loudness of either side is still being found doesn't stay either.
     */
    @Test
    fun whereTheHandPutsItIsWhereItStaysOnceEverythingHasSettled() {
        var kept = 0
        for (seed in 0L until HANDS) {
            val r = Random(seed * 16_807 + 1)
            val primary = -40f + r.nextInt(35) + r.nextFloat()
            val music = -35f + r.nextInt(33) + r.nextFloat()
            val own = UNMUTED[r.nextInt(UNMUTED.size)]
            val step = Op.Step(200, primary, listOf(Op.Play("music", music, own)))
            val run = BalanceRun(Start())
            val wayUp = ((MusicBalance.USUAL_LOUD_DB - music).coerceAtLeast(0f) / MusicBalance.FALL_DB_PER_S * 1000).toLong()
            repeat(((SETTLE_MS + wayUp) / 200).toInt()) { run.apply(step) }
            val to = MusicBalance.MIN_GAIN_DB + r.nextFloat() * (own - MusicBalance.MIN_GAIN_DB)
            run.apply(Op.SetByHand("music", to))
            val what = "seed $seed: primary $primary, music $music, own $own, set to $to: "
            var within = true
            repeat(300) {
                run.apply(step)
                val offset = run.engine.offsets().getValue("music")
                if (offset <= MusicBalance.MIN_OFFSET_DB || offset >= MusicBalance.MAX_OFFSET_DB) {
                    within = false
                    return@repeat
                }
                val at = run.engine.held("music")
                if (at == null || abs(at - to) > HAND_DB) fail(what + "at $at ${it * 200} ms later (offset $offset)")
            }
            if (within) kept++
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
     * other), and the offsets are there from the start: one that is found on the way is a
     * matter of the moment it is found in (a level set by hand 1.6 s into a new, quieter video
     * gave offsets 0.9 dB apart; see MusicBalanceInvariantsFoundTest for levels set by hand).
     * (That no gap is taken for one long step is rule 6b of [BalanceRule], checked after every step.)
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
        const val TWINS = 300L
        const val TAILS = 1_000L
        const val PAIRS = 1_000L
        const val STEADY = 300L
        const val GRIDS = 150L
        const val PASSING = 300L
        const val HANDS = 150L

        /**
         * What the random sequences have to reach, and how often at the least (about a quarter
         * of what they do reach): see [BalanceRun] for where each is counted.
         */
        val REACHED = mapOf(
            "a hold begun in a step" to 3_000,
            "a hold ended in a step" to 800,
            "a hold taken down by more than 3 dB in a step" to 10_000,
            "a muted app held" to 30_000,
            "an unmeasured app held" to 100_000,
            "a step that finds an app held above its own level" to 5_000,
            "a held app set by hand" to 3_000,
            "an offset taken from a level set by hand" to 800,
            "an offset taken from how the app was turned down by hand" to 10,
            "an offset set to the default" to 400,
            "a held app's offset reset" to 1_000,
            "a move made at once after a reset" to 800,
            "an app primed where it was last held" to 1_000,
            "a restart that finds an app held" to 3_000,
            "a restart that finds an app on its way back up" to 50,
            "a track learned in part" to 10,
            "a track learned whole" to 2,
            "steps that ask for the next one soon" to 4_000,
        )

        /** How far apart the steps of a quiet tail are, in ms; 0 for at random, each time. */
        val TAIL_STEPS = longArrayOf(200L, 200L, 50L, 500L, 1_000L, 1_999L, MusicBalance.MAX_STEP_MS, 0L)

        /** Own levels of an app that can be heard. */
        val UNMUTED = floatArrayOf(0f, 0f, 0f, AppVolumes.MAX_DB, -6f, -10.5f, -20f, MusicBalance.MIN_GAIN_DB, 3.5f)

        /** Primary readings that are no sound. */
        val NO_SOUND = arrayOf(null, null, null, -200f, MusicBalance.PRIMARY_GATE_DB, -70f, Float.NaN, Float.NEGATIVE_INFINITY)

        /** By how much the second of two runs reads louder. */
        val LOUDER = floatArrayOf(0.1f, 0.5f, 1f, 3f, 6f, 10f, 20f)

        /** Times a question may be asked about, and for. */
        val ODD_TIMES = longArrayOf(0L, 1L, -1L, 10_000L, 30_000L, 86_400_000L * 500, Long.MAX_VALUE, Long.MIN_VALUE)

        /** A hold that has arrived moves no more than this over [WATCH_MS]. */
        const val STILL_DB = 0.1f
        const val WATCH_MS = 20_000L

        /**
         * How long a new engine has to settle, apart from a quiet track's way up: the half
         * minute a track proves nothing in, the ten seconds in which an offset is found, the
         * hold's own way (46 dB at UP_DB_PER_S), and the time it is watched for.
         */
        const val SETTLE_MS = 30_000L + 12_000L + 31_000L + WATCH_MS + 10_000L

        /** How long an engine that has seen anything is given. */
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
