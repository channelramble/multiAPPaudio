package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.HandLevel.Does
import io.github.channelramble.multiappaudio.core.HandLevel.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What a level set by hand means (HandLevel), for every combination of levels around its
 * edges and for random ones, any Int among them: the rules its comments give, and no others.
 */
class HandLevelInvariantsTest {

    /** Everything [HandLevel.decide] promises for one call. [held]: where the app was held when the gesture began, null when it wasn't. */
    private fun check(percent: Int, own: Int, before: Int, held: Int?, sounding: Boolean) {
        val result = HandLevel.decide(percent, own, before, held, sounding)
        val what = "decide($percent, own $own, before $before, held $held, sounding $sounding) = $result"
        if (held == null) {
            // An app at its own level is simply given the level: OWN exactly when it isn't held.
            assertEquals(what, Result(Does.OWN, percent.takeIf { it != own }), result)
            assertEquals(what, Result(Does.OWN, null), HandLevel.decide(percent, result.own ?: own, before, null, sounding))
            return
        }
        assertNotEquals(what, Does.OWN, result.does)
        if (percent <= 0) {
            // Muted the way the button does it: its own level is kept to come back to.
            assertEquals(what, Result(Does.MUTE, null), result)
            return
        }
        assertNotEquals(what, Does.MUTE, result.does)
        val expected = when {
            // Back where it began: nothing has changed.
            percent == held -> Does.BACK
            // While the other sound plays, where it is put is how far under it stays.
            sounding -> Does.HOLD
            // Let go only when nothing plays over it and it is pulled (nearly) all the way up.
            percent >= HandLevel.nearly(before) -> Does.LET_GO
            // Turned up against silence it is there for now; turned down, that is how far under.
            percent > held -> Does.FOR_NOW
            else -> Does.HOLD
        }
        assertEquals(what, expected, result.does)
        // Its own level is never lowered, and only raised as far as the hand asks.
        assertEquals(what, max(before, percent).takeIf { it != own }, result.own)
        result.own?.let { assertTrue(what, it >= before && it >= percent && (it == before || it == percent)) }
        // With that saved, the same call has nothing more to save and means the same.
        assertEquals(what, Result(result.does, null), HandLevel.decide(percent, result.own ?: own, before, held, sounding))
    }

    @Test
    fun everyCombinationAroundTheEdgesKeepsTheRules() {
        for (percent in EDGES) for (own in EDGES) for (before in EDGES) for (sounding in BOTH) {
            check(percent, own, before, null, sounding)
            for (held in EDGES) check(percent, own, before, held, sounding)
        }
    }

    @Test
    fun randomCombinationsKeepTheRules() {
        val r = Random(20261212)
        fun level(): Int = if (r.nextInt(5) == 0) r.nextInt() else r.nextInt(AppVolumes.MAX_PERCENT + 1)
        repeat(300_000) { check(level(), level(), level(), if (r.nextInt(4) == 0) null else level(), r.nextBoolean()) }
    }

    /**
     * A drag on a held app, event by event, with what each one says saved: the own level is at
     * every moment the higher of where it was before the drag and where the hand is, so it
     * ends where the hand comes to rest or where it was, never lower and never further up.
     */
    @Test
    fun aDragLeavesTheOwnLevelWhereTheHandComesToRestOrWhereItWas() {
        val r = Random(7)
        repeat(20_000) {
            val before = r.nextInt(AppVolumes.MAX_PERCENT + 1)
            var own = before
            var at = 1 + r.nextInt(AppVolumes.MAX_PERCENT)
            repeat(1 + r.nextInt(30)) {
                at = (at + r.nextInt(41) - 20).coerceIn(1, AppVolumes.MAX_PERCENT)
                val result = HandLevel.decide(at, own, before, heldBefore = r.nextInt(AppVolumes.MAX_PERCENT + 1), sounding = r.nextBoolean())
                own = result.own ?: own
                assertEquals("before $before, hand at $at", max(before, at), own)
            }
        }
    }

    @Test
    fun allTheWayUpIsNineTenthsOfTheOwnLevel() {
        var last = 0
        for (own in 0..AppVolumes.MAX_PERCENT) {
            val nearly = HandLevel.nearly(own)
            assertEquals((own * 0.9f).roundToInt(), nearly)
            assertTrue("$own: $nearly", nearly in last..own)
            last = nearly
        }
        // No level is so odd that it throws.
        for (own in EDGES) HandLevel.nearly(own)
    }

    /** What a held app's controls show (Levels.shown): never above its own level, and muted is muted. */
    @Test
    fun whatIsShownIsNeverAboveTheOwnLevel() {
        for (own in 0..AppVolumes.MAX_PERCENT) {
            assertEquals(own, Levels.shown(own, null))
            for (held in 0..AppVolumes.MAX_PERCENT) {
                val shown = Levels.shown(own, held)
                assertEquals("own $own, held $held", if (own == 0) 0 else min(held, own), shown)
                assertTrue(shown <= own)
            }
        }
    }

    /** A gain goes to percent and back unchanged for every percent a control can set, so what is set by hand is what is shown. */
    @Test
    fun everyPercentComesBackFromItsGain() {
        var last = Float.NEGATIVE_INFINITY
        for (percent in 0..AppVolumes.MAX_PERCENT) {
            val db = AppVolumes.percentToDb(percent)
            assertEquals(percent, AppVolumes.dbToPercent(db))
            assertTrue("$percent: $db", db > last && db in AppVolumes.MIN_DB..AppVolumes.MAX_DB)
            last = db
            // And as Music balance holds it: no lower than 1%, at the percent it was put.
            if (percent >= 1) assertEquals(percent, AppVolumes.dbToPercent(db.coerceIn(MusicBalance.MIN_GAIN_DB, MusicBalance.MAX_GAIN_DB)))
        }
    }

    private companion object {
        val BOTH = booleanArrayOf(false, true)
        val EDGES = intArrayOf(
            Int.MIN_VALUE, -1_000, -1, 0, 1, 2, 9, 10, 11, 27, 28, 29, 30, 44, 45, 46, 50, 89, 90, 91, 99, 100, 101, 110, 111, 150, 179, 180, 181,
            199, 200, 201, 1_000, Int.MAX_VALUE,
        )
    }
}
