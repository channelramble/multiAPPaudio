package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LevelsTest {

    private fun db(percent: Int) = AppVolumes.percentToDb(percent)

    @Test
    fun aSavedBoostReadsAsOneHundredWhileBoostIsOff() {
        assertEquals(100, Levels.inEffect(db(150), maxPercent = 100))
        assertEquals(150, Levels.inEffect(db(150), maxPercent = 200))
        assertEquals(100, Levels.inEffect(0f, maxPercent = 100))
        assertEquals(0, Levels.inEffect(AppVolumes.MIN_DB, maxPercent = 100))
    }

    @Test
    fun settingTheLevelInEffectSavesNothing() {
        // Boost off, saved at 150%: the panel shows 100%, and asking for 100% must keep the boost.
        assertNull(Levels.set(db(150), 100, maxPercent = 100))
        assertNull(Levels.set(db(30), 30, maxPercent = 100))
        assertEquals(db(99), Levels.set(db(150), 99, maxPercent = 100))
        assertEquals(0f, Levels.set(db(150), 100, maxPercent = 200))
    }

    @Test
    fun setKeepsWithinTheRange() {
        assertEquals(db(100), Levels.set(db(50), 180, maxPercent = 100))
        assertEquals(AppVolumes.MIN_DB, Levels.set(db(50), -5, maxPercent = 100))
        assertNull(Levels.set(db(150), 101, maxPercent = 100)) // + held at 100%, boost off
        assertNull(Levels.set(AppVolumes.MIN_DB, -1, maxPercent = 100)) // - held at 0%
    }

    @Test
    fun plusAtTheCapWithBoostOffKeepsTheSavedBoost() {
        assertNull(Levels.step(db(150), up = true, maxPercent = 100, step = 1))
        assertNull(Levels.step(db(150), up = true, maxPercent = 100, step = 10))
        assertNull(Levels.step(0f, up = true, maxPercent = 100, step = 5))
    }

    @Test
    fun minusAtZeroSavesNothing() {
        assertNull(Levels.step(AppVolumes.MIN_DB, up = false, maxPercent = 100, step = 1))
        assertNull(Levels.step(AppVolumes.MIN_DB, up = false, maxPercent = 200, step = 25))
    }

    @Test
    fun stepsGoFromTheLevelInEffect() {
        // Boost off, saved at 150%: - goes down from the 100% shown, not from 150%.
        assertEquals(db(90), Levels.step(db(150), up = false, maxPercent = 100, step = 10))
        assertEquals(db(160), Levels.step(db(150), up = true, maxPercent = 200, step = 10))
        assertEquals(db(70), Levels.step(db(67), up = true, maxPercent = 100, step = 10))
        assertEquals(db(1), Levels.step(AppVolumes.MIN_DB, up = true, maxPercent = 100, step = 1))
    }

    @Test
    fun aHeldAppShowsWhereItIsHeldButNeverAboveItsOwnLevel() {
        assertEquals(100, Levels.shown(own = 100, held = null))
        assertEquals(28, Levels.shown(own = 100, held = 28))
        assertEquals("its own level is the most it plays at", 30, Levels.shown(own = 30, held = 45))
        assertEquals("muted is muted, wherever it is held", 0, Levels.shown(own = 0, held = 28))
    }

    @Test
    fun muteKeepsTheSavedLevelBoostIncluded() {
        assertEquals(AppVolumes.MIN_DB to db(30), Levels.toggleMute(db(30), null, maxPercent = 100))
        // Boost off: the app is heard at 100%, but what comes back is the saved 150%.
        assertEquals(AppVolumes.MIN_DB to db(150), Levels.toggleMute(db(150), null, maxPercent = 100))
        // An older level to come back to is replaced by the current one.
        assertEquals(AppVolumes.MIN_DB to 0f, Levels.toggleMute(0f, db(30), maxPercent = 100))
    }

    @Test
    fun unmuteGoesBackToTheLevelBeforeOrTo100() {
        assertEquals(db(30) to null, Levels.toggleMute(AppVolumes.MIN_DB, db(30), maxPercent = 100))
        assertEquals(db(150) to null, Levels.toggleMute(AppVolumes.MIN_DB, db(150), maxPercent = 100))
        // Turned down to 0% some other way: nothing to go back to.
        assertEquals(0f to null, Levels.toggleMute(AppVolumes.MIN_DB, null, maxPercent = 100))
        assertEquals(0f to null, Levels.toggleMute(AppVolumes.MIN_DB, AppVolumes.MIN_DB, maxPercent = 100))
    }
}
