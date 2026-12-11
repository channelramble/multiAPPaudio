package io.github.channelramble.multiappaudio

import io.github.channelramble.multiappaudio.core.AppVolumes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigTest {

    private val prefs = FakePrefs()
    private val config = Config(prefs)

    /** What a fresh Config reads back, as after the panel closed or the receiver ran in another call. */
    private fun reopened() = Config(prefs)

    private fun boosted(percent: Int) {
        config.allowBoost = true
        config.setLevel(YOUTUBE, percent)
        config.allowBoost = false
    }

    @Test
    fun plusAt100WithBoostOffKeepsASavedBoost() {
        boosted(150)
        assertEquals(100, config.level(YOUTUBE))
        assertEquals(0f, config.volumes[YOUTUBE]) // what the helper applies meanwhile
        for (step in Config.VOLUME_STEPS) {
            config.volumeStep = step
            assertFalse(config.stepLevel(YOUTUBE, up = true))
        }
        assertFalse(config.setLevel(YOUTUBE, 100)) // the panel's tap on the percentage
        assertFalse(config.setLevel(YOUTUBE, 101)) // + held
        config.allowBoost = true
        assertEquals(150, reopened().level(YOUTUBE))
    }

    @Test
    fun minusAtZeroSavesNothing() {
        config.setLevel(YOUTUBE, 1)
        assertTrue(config.stepLevel(YOUTUBE, up = false))
        assertEquals(0, config.level(YOUTUBE))
        assertFalse(config.stepLevel(YOUTUBE, up = false))
        assertEquals(AppVolumes.MIN_DB, config.volumes[YOUTUBE])
    }

    @Test
    fun stepsGoFromTheLevelShown() {
        boosted(150)
        config.volumeStep = 10
        assertTrue(config.stepLevel(YOUTUBE, up = false))
        assertEquals(90, config.level(YOUTUBE))
        config.allowBoost = true
        assertEquals(90, config.level(YOUTUBE)) // a boost turned down on purpose stays down
    }

    @Test
    fun withBoostOnStepsGoAbove100() {
        config.allowBoost = true
        config.volumeStep = 25
        assertTrue(config.stepLevel(YOUTUBE, up = true))
        assertEquals(125, config.level(YOUTUBE))
        config.setLevel(YOUTUBE, 200)
        assertFalse(config.stepLevel(YOUTUBE, up = true))
        assertEquals(200, config.level(YOUTUBE))
    }

    @Test
    fun unmuteGoesBackToTheLevelBeforeEvenAfterThePanelClosed() {
        config.setLevel(YOUTUBE, 30)
        config.toggleMute(YOUTUBE)
        assertEquals(0, config.level(YOUTUBE))
        reopened().toggleMute(YOUTUBE)
        assertEquals(30, reopened().level(YOUTUBE))
    }

    @Test
    fun muteAndUnmuteKeepASavedBoost() {
        boosted(150)
        config.toggleMute(YOUTUBE)
        assertEquals(0, config.level(YOUTUBE))
        config.toggleMute(YOUTUBE)
        assertEquals(100, config.level(YOUTUBE))
        config.allowBoost = true
        assertEquals(150, config.level(YOUTUBE))
    }

    @Test
    fun anotherChangeForgetsTheLevelBeforeMute() {
        config.setLevel(YOUTUBE, 30)
        config.toggleMute(YOUTUBE)
        config.stepLevel(YOUTUBE, up = true) // the notification's +, from 0%
        config.stepLevel(YOUTUBE, up = false) // and back to 0%
        config.toggleMute(YOUTUBE)
        assertEquals(100, config.level(YOUTUBE))
    }

    @Test
    fun unmuteAfterResetAllDoesNotBringBackAnOldLevel() {
        config.setLevel(YOUTUBE, 30)
        config.toggleMute(YOUTUBE)
        config.resetVolumes()
        assertEquals(100, config.level(YOUTUBE))
        config.toggleMute(YOUTUBE)
        config.toggleMute(YOUTUBE)
        assertEquals(100, config.level(YOUTUBE))
    }

    @Test
    fun eachAppKeepsItsOwnLevelBeforeMute() {
        config.setLevel(YOUTUBE, 30)
        config.setLevel(SPOTIFY, 70)
        config.toggleMute(YOUTUBE)
        config.toggleMute(SPOTIFY)
        config.toggleMute(YOUTUBE)
        assertEquals(30, config.level(YOUTUBE))
        assertEquals(0, config.level(SPOTIFY))
        config.toggleMute(SPOTIFY)
        assertEquals(70, config.level(SPOTIFY))
    }

    @Test
    fun settingALevelReportsWhetherItChanged() {
        assertFalse(config.setLevel(YOUTUBE, 100)) // already 100%: nothing saved
        assertTrue(config.volumes.isEmpty())
        assertTrue(config.setLevel(YOUTUBE, 40))
        assertFalse(config.setLevel(YOUTUBE, 40))
        assertEquals(AppVolumes.percentToDb(40), config.volumes[YOUTUBE])
    }

    private companion object {
        const val YOUTUBE = "com.google.android.youtube"
        const val SPOTIFY = "com.spotify.music"
    }

    @Test
    fun thePanelOpensFromTheTopUnlessTheUserChoseTheBottom() {
        // A fresh install, and anyone who never chose: the top, next to the shade it's opened from.
        assertTrue(config.panelAtTop)
        config.panelAtTop = false
        assertFalse(reopened().panelAtTop)
        config.panelAtTop = true
        assertTrue(reopened().panelAtTop)
    }

    @Test
    fun musicBalanceHoldsTheChosenAppsWhileItIsOn() {
        assertFalse("off until turned on", config.musicBalance)
        assertEquals(emptySet<String>(), config.balancing)
        // The panel's button on an app turns the whole on with it.
        config.setBalanced("music", true)
        assertTrue(reopened().musicBalance)
        assertEquals(setOf("music"), reopened().balancing)
        assertTrue("work for the helper, also at 100%", config.hasLevels)
        config.musicBalance = false
        assertEquals(emptySet<String>(), config.balancing)
        assertEquals("the choice is kept for when it's back on", setOf("music"), reopened().balancedPackages)
        // Its level was never touched: off, at 100%, there is nothing left for the helper.
        assertFalse(config.hasLevels)
        config.musicBalance = true
        config.setBalanced("music", false)
        assertEquals(emptySet<String>(), reopened().balancing)
    }

    @Test
    fun becomingABackgroundAppLeavesItsLevelAlone() {
        // At 100% it stays at 100%: alone it plays as it always did.
        config.setBalanced("music", true)
        assertEquals(100, reopened().level("music"))
        config.setLevel("radio", 55)
        config.setBalanced("radio", true)
        assertEquals(55, config.level("radio"))
        config.setLevel("music", 20)
        config.setBalanced("music", false)
        assertEquals(20, config.level("music"))
    }

    @Test
    fun howFarUnderEachAppIsHeldIsKeptThroughOffAndOn() {
        config.setBalanced("music", true)
        config.setBalanced("radio", true)
        config.balanceOffsets = mapOf("music" to 6.5f, "radio" to 12f)
        assertEquals(mapOf("music" to 6.5f, "radio" to 12f), reopened().balanceOffsets)
        // It is the user's setting: neither the app's button nor the switch forgets it.
        config.setBalanced("music", false)
        config.setBalanced("music", true)
        config.musicBalance = false
        config.musicBalance = true
        assertEquals(mapOf("music" to 6.5f, "radio" to 12f), reopened().balanceOffsets)
    }

    @Test
    fun aRowsButtonTurnsTheBalanceOnForThatAppAlone() {
        config.setBalanced("music", true)
        config.setBalanced("radio", true)
        config.musicBalance = false
        // The main screen's switch brings both back...
        config.musicBalance = true
        assertEquals(setOf("music", "radio"), config.balancing)
        // ...a tap on another app's button, while it is off, only that app.
        config.musicBalance = false
        config.setBalanced("podcasts", true)
        assertEquals(setOf("podcasts"), reopened().balancing)
    }

    @Test
    fun whatWasHeldAMomentAgoIsStillHeldForARestartedHelper() {
        config.balanceLast = mapOf("music" to -11.5f, "radio" to -20f)
        config.saveBalanceHeld(setOf("music"), at = 1_000_000)
        assertEquals(mapOf("music" to -11.5f, "radio" to -20f), reopened().balanceLast)
        assertEquals(setOf("music"), reopened().balanceHeld(now = 1_030_000, maxAgeMs = 60_000))
        assertEquals("long ago: let go", emptySet<String>(), config.balanceHeld(now = 1_061_000, maxAgeMs = 60_000))
        assertEquals("a clock set back proves nothing", emptySet<String>(), config.balanceHeld(now = 999_000, maxAgeMs = 60_000))
        config.saveBalanceHeld(emptySet(), at = 1_100_000)
        assertEquals(emptySet<String>(), reopened().balanceHeld(now = 1_100_500, maxAgeMs = 60_000))
        assertEquals("nothing written yet", emptySet<String>(), Config(FakePrefs()).balanceHeld(now = 5, maxAgeMs = 60_000))
    }

    @Test
    fun whatWasLearnedOfTracksIsKeptInOrder() {
        assertEquals(emptyMap<String, Float>(), config.balanceTracks)
        val tracks = linkedMapOf("1f" to -11.5f, "a0" to -16f, "77" to -9.5f)
        config.balanceTracks = tracks
        assertEquals(tracks, reopened().balanceTracks)
        assertEquals("oldest first", listOf("1f", "a0", "77"), reopened().balanceTracks.keys.toList())
    }

    @Test
    fun unmutingGoesBackToTheLevelFromBeforeAndNeverTo100ByItself() {
        config.setLevel("music", 40)
        config.unmute("music", 25)
        assertEquals("not muted: nothing to do", 40, config.level("music"))
        config.mute("music")
        assertEquals(0, config.level("music"))
        config.mute("music")
        assertEquals("muted already: still muted, and the level to come back to is kept", 0, config.level("music"))
        config.unmute("music", 25)
        assertEquals(40, reopened().level("music"))
        // Turned down to nothing with the slider: there is no level from before. The control
        // that brings it back asks for 25%: that, and not the 100% the mute button would give.
        config.setLevel("music", 0)
        config.unmute("music", 25)
        assertEquals(25, config.level("music"))
    }

    @Test
    fun thePanelsRequestOnlyStandsForAMinute() {
        config.requestBalance("music", now = 1_000_000)
        assertEquals("music", reopened().takeBalanceRequest(now = 1_030_000))
        assertEquals("taken once", null, config.takeBalanceRequest(now = 1_031_000))
        config.requestBalance("music", now = 1_000_000)
        assertEquals(null, config.takeBalanceRequest(now = 1_000_000 + Config.BALANCE_REQUEST_MS + 1))
        assertEquals("and it is gone, not waiting", null, config.takeBalanceRequest(now = 1_000_500))
        // A clock set back in between proves nothing either.
        config.requestBalance("music", now = 1_000_000)
        assertEquals(null, config.takeBalanceRequest(now = 999_000))
    }

    @Test
    fun aBackgroundAppsOwnLevelIsResetWhenItClosesLikeAnyOther() {
        config.setLevel("music", 30)
        config.setLevel("video", 80)
        config.resetOnClose = true
        config.setBalanced("music", true)
        assertEquals(setOf("music", "video"), config.resettable)
    }

    @Test
    fun levelsStayWithTheirAppsUnlessTheUserHasThemReset() {
        config.setLevel("a", 24)
        config.setLevel("b", 50)
        assertFalse("off until turned on", config.resetOnClose)
        assertEquals(emptySet<String>(), config.resettable)
        config.resetOnClose = true
        assertEquals(setOf("a", "b"), reopened().resettable)
        config.keepOnClose = setOf("b", "never.adjusted")
        assertEquals(setOf("a"), reopened().resettable)
        // An app at 100% has nothing to reset.
        config.setLevel("a", 100)
        assertEquals(emptySet<String>(), config.resettable)
        config.resetOnClose = false
        assertEquals(setOf("b", "never.adjusted"), reopened().keepOnClose)
    }
}
