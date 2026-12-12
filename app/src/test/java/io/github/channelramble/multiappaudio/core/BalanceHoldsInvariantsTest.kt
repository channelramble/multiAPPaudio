package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Test
import java.util.Random
import kotlin.math.log10
import kotlin.math.pow

/**
 * The last line of defence between Music balance and what is heard: whatever an engine says it
 * holds, AppVolumes never plays an app above its own level, and a muted app stays muted. Random
 * own levels, background apps and holds go through an AppVolumes whose effects only remember
 * what they were told (see [VolumesProbe] for what is checked after every change).
 */
class BalanceHoldsInvariantsTest {

    @Test
    fun whateverIsHeldAnAppNeverPlaysAboveItsOwnLevel() {
        for (seed in 0L until 300) {
            val r = Random(seed)
            val probe = VolumesProbe()
            val own = HashMap<String, Float>()
            var background: Set<String> = APPS.toSet()
            var holds: Map<String, Float> = emptyMap()
            repeat(300) { n ->
                when (r.nextInt(6)) {
                    0 -> own[APPS[r.nextInt(APPS.size)]] = OWN[r.nextInt(OWN.size)]
                    1 -> own[APPS[r.nextInt(APPS.size)]] = AppVolumes.percentToDb(r.nextInt(AppVolumes.MAX_PERCENT + 1))
                    2 -> background = APPS.filterTo(HashSet()) { r.nextInt(4) != 0 }
                    else -> holds = (APPS + "stranger").filter { r.nextInt(3) != 0 }.associateWith {
                        if (r.nextInt(6) == 0) HELD[r.nextInt(HELD.size)] else -50f + r.nextFloat() * 60f
                    }
                }
                probe.check(own, background, holds)?.let {
                    fail("seed $seed, change $n: $it (own levels $own, background apps $background, held $holds)")
                }
            }
        }
    }

    /**
     * REPRODUCES: a hold of NaN goes through AppVolumes.gainFor as NaN (minOf(NaN, level) is
     * NaN), and is sent to the effect as its gain at every step (no difference from NaN is "too
     * small to hear"). The engine only gives NaN for hostile input (see
     * MusicBalanceInvariantsFoundTest), so this is the second fence, not a way to it.
     */
    @Ignore("defect: AppVolumes.gainFor passes a hold of NaN on as the gain to play at")
    @Test
    fun aHoldThatIsNoNumberIsNotPlayed() {
        val volumes = AppVolumes({ emptyList() }, EventLog())
        volumes.targets = mapOf("music" to -3f)
        volumes.balanced = setOf("music")
        volumes.applyHolds(mapOf("music" to Float.NaN))
        assertEquals(-3f, volumes.gainFor("music"))
    }

    /**
     * REPRODUCES: AppVolumes.dbToPercent(NaN) throws (Double.roundToInt does). The service
     * calls it on every hold, for the screens, right after it has put the holds on: with a
     * hold of NaN every step would end there.
     */
    @Ignore("defect: AppVolumes.dbToPercent(NaN) throws")
    @Test
    fun aGainThatIsNoNumberHasAPercentAllTheSame() {
        assertEquals(100, AppVolumes.dbToPercent(Float.NaN))
    }

    /** Two sounds at once are never quieter than the louder one, and no more than 3 dB louder. */
    @Test
    fun twoSoundsAddUpToAtLeastTheLouderAndAtMostThreeDbMore() {
        val r = Random(11)
        assertNull(MusicBalance.sum(null, null))
        repeat(100_000) {
            val a = -120f + r.nextFloat() * 130f
            val b = -120f + r.nextFloat() * 130f
            val sum = MusicBalance.sum(a, b)!!
            assertTrue("$a + $b = $sum", sum.isFinite() && sum >= maxOf(a, b) - 1e-3f && sum <= maxOf(a, b) + THREE_DB + 1e-3f)
            assertEquals(sum, MusicBalance.sum(b, a)!!, 1e-4f)
            assertEquals(a, MusicBalance.sum(a, null)!!, 0f)
            assertEquals(a, MusicBalance.sum(null, a)!!, 0f)
            assertEquals("no sound at all adds nothing", a, MusicBalance.sum(a, Float.NEGATIVE_INFINITY)!!, 1e-4f)
        }
    }

    private companion object {
        val APPS = listOf("music", "radio", "talk")

        /** Own levels: muted, 1%, 100%, boosted, and between muted and 1%, which no control sets. */
        val OWN = floatArrayOf(AppVolumes.MIN_DB, AppVolumes.MIN_DB, MusicBalance.MIN_GAIN_DB, 0f, 0f, AppVolumes.MAX_DB, -50f, -80f, -0f)

        /** Holds no engine should give, and the edges of the ones it does. */
        val HELD = floatArrayOf(
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, -Float.MAX_VALUE, 900f, -900f, MusicBalance.MIN_GAIN_DB,
            MusicBalance.MAX_GAIN_DB, AppVolumes.MIN_DB, 0f, -0f,
        )
        val THREE_DB = (10 * log10(2.0)).toFloat().also { check(10.0.pow(it / 10.0) > 1.99) }
    }
}
