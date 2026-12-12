package io.github.channelramble.multiappaudio.core

import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

/**
 * Music balance under random sequences of calls: what must hold after every one of them (see
 * [Rule] and [BalanceRun]). Every sequence comes from a seed, and a failure prints the seed and
 * the shortest sequence found that breaks the same rule.
 */
class MusicBalanceInvariantsTest {

    @Test
    fun randomSequencesBreakNoRule() {
        var calls = 0L
        for (seed in 0L until SEQUENCES) {
            val r = Random(seed)
            val gen = BalanceGen(r)
            val start = gen.start()
            val ops = gen.ops(200 + r.nextInt(1_200))
            calls += ops.size
            explainBroken(seed, start, ops, strict = true, volumes = seed % 4 == 0L)?.let { fail(it) }
        }
        println("randomSequencesBreakNoRule: $SEQUENCES sequences, $calls calls")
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

    private companion object {
        const val SEQUENCES = 3_000L
        const val HOSTILE_SEQUENCES = 1_500L
    }
}
