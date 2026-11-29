package io.github.channelramble.multiappaudio

import android.media.AudioManager
import io.github.channelramble.multiappaudio.MainStatus.Level
import io.github.channelramble.multiappaudio.MainStatus.NOT_WATCHED
import io.github.channelramble.multiappaudio.MainStatus.Notifications
import io.github.channelramble.multiappaudio.core.EventLog
import io.github.channelramble.multiappaudio.core.FocusProxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainStatusTest {

    // ------------------------------------------------------------------ Setup

    @Test
    fun setupIsAllSetOnlyWithNothingLeft() {
        val done = MainStatus.setup(0, Notifications.SHOWN)
        assertEquals(Level.OK, done.level)
        assertEquals("All set", done.text)
    }

    @Test
    fun setupFlagsAHiddenAppVolumeNotification() {
        // The helper runs on, but its volume controls are nowhere to be seen.
        val blocked = MainStatus.setup(0, Notifications.BLOCKED)
        assertEquals(Level.WARN, blocked.level)
        assertEquals("Notifications are off", blocked.text)
        val channelOff = MainStatus.setup(0, Notifications.CHANNEL_OFF)
        assertEquals(Level.WARN, channelOff.level)
        assertEquals("The App volume notification is off", channelOff.text)
    }

    @Test
    fun setupCountsTheCommandsLeft() {
        assertEquals("One command left to run", MainStatus.setup(1, Notifications.BLOCKED).text)
        assertEquals("Two commands to run", MainStatus.setup(2, Notifications.SHOWN).text)
        val three = MainStatus.setup(3, Notifications.BLOCKED)
        assertEquals("Three commands to run", three.text)
        assertEquals(Level.WARN, three.level)
    }

    // ------------------------------------------------------------------ App volume

    private fun volume(canRead: Boolean? = true, blocked: List<String> = emptyList(), levels: List<String> = listOf("YouTube 40%")) =
        MainStatus.volume(silentOutput = false, hasDump = true, canRead = canRead, blocked = blocked, levels = levels)

    @Test
    fun levelsShowAsAppliedOnlyWhileTheHelperCanSeeAndAdjustTheApps() {
        assertEquals(MainStatus.Status(Level.OK, "YouTube 40%"), volume())
        // The notification says it can't see the players; the card mustn't show green levels then.
        assertEquals(MainStatus.Status(Level.WARN, "Can't see which apps are playing"), volume(canRead = false))
        assertEquals(MainStatus.Status(Level.WARN, "Can't adjust YouTube right now"), volume(blocked = listOf("YouTube")))
        // Not running yet: nothing known against the levels.
        assertEquals(Level.OK, volume(canRead = null).level)
        assertEquals(MainStatus.Status(Level.OFF, "All apps at 100%"), volume(levels = emptyList()))
    }

    @Test
    fun aSilentOutputAndMissingSetupComeFirst() {
        assertEquals(Level.WARN, MainStatus.volume(true, hasDump = true, canRead = false, blocked = emptyList(), levels = emptyList()).level)
        assertEquals(
            "Needs setup: app detection",
            MainStatus.volume(false, hasDump = false, canRead = false, blocked = emptyList(), levels = emptyList()).text,
        )
    }

    // ------------------------------------------------------------------ Android Auto deciding focus

    @Test
    fun focusPolicyBlamesAndroid17OnlyWhereItApplies() {
        assertEquals("yes", MainStatus.focusPolicy(true, hasDump = true, source = "audio", sdk = 36, readFailed = false))
        assertEquals("no", MainStatus.focusPolicy(false, hasDump = true, source = null, sdk = 37, readFailed = false))
        assertEquals("unknown (needs app detection)", MainStatus.focusPolicy(null, hasDump = false, source = null, sdk = 36, readFailed = true))
        val android17 = "unknown (Android 17 doesn't let apps see this)"
        assertEquals(android17, MainStatus.focusPolicy(null, hasDump = true, source = "media.audio_flinger", sdk = 36, readFailed = false))
        assertEquals(android17, MainStatus.focusPolicy(null, hasDump = true, source = null, sdk = 37, readFailed = false))
        // Android 16 before the first read, or when it failed: not Android 17's doing.
        assertEquals("not read yet", MainStatus.focusPolicy(null, hasDump = true, source = null, sdk = 36, readFailed = false))
        assertEquals(
            "unknown (Android's audio state can't be read)",
            MainStatus.focusPolicy(null, hasDump = true, source = null, sdk = 36, readFailed = true),
        )
        assertEquals(
            "unknown (this phone's audio state doesn't say)",
            MainStatus.focusPolicy(null, hasDump = true, source = "audio", sdk = 36, readFailed = false),
        )
    }

    // ------------------------------------------------------------------ chosen apps

    private val names: (List<String>) -> String = { it.joinToString(", ") }

    /** [modes]: what each chosen app's app-op reads back as (null: unreadable). */
    private fun status(modes: Map<String, Boolean?>, installed: Set<String> = modes.keys) = MainStatus.chosenStatus(
        MainStatus.chosen(modes.keys, { modes[it] }, { it in installed }),
        none = "None chosen", done = "Pass-through: ", notYet = "Not set yet for ", names = names,
    )

    @Test
    fun appsThatAreSetShowAsDone() {
        val s = status(mapOf("b" to true, "a" to true))
        assertEquals(Level.OK, s.level)
        assertEquals("Pass-through: a, b", s.text)
    }

    @Test
    fun appsStillWaitingForTheirCommandComeFirst() {
        val s = status(mapOf("a" to true, "b" to false, "c" to null), installed = setOf("a", "b"))
        assertEquals(Level.WARN, s.level)
        assertEquals("Not set yet for b", s.text)
    }

    @Test
    fun anAppWhoseSettingCantBeReadIsNeverShownAsDone() {
        val gone = status(mapOf("a" to true, "gone" to null), installed = setOf("a"))
        assertEquals(Level.WARN, gone.level)
        assertEquals("Pass-through: a · not installed: gone", gone.text)

        val onlyGone = status(mapOf("gone" to null), installed = emptySet())
        assertEquals(Level.WARN, onlyGone.level)
        assertEquals("Not installed: gone", onlyGone.text)

        val hidden = status(mapOf("hidden" to null))
        assertEquals(Level.WARN, hidden.level)
        assertEquals("Can't check: hidden", hidden.text)
    }

    @Test
    fun nothingChosen() {
        val s = status(emptyMap())
        assertEquals(Level.OFF, s.level)
        assertEquals("None chosen", s.text)
    }

    @Test
    fun chosenSortsAndSplitsTheApps() {
        val modes = mapOf("a" to true, "b" to false, "c" to null, "d" to null)
        val c = MainStatus.chosen(listOf("d", "c", "b", "a"), { modes[it] }, { it == "d" })
        assertEquals(listOf("a"), c.set)
        assertEquals(listOf("b"), c.pending)
        assertEquals(listOf("c"), c.notInstalled)
        assertEquals(listOf("d"), c.unreadable)
    }

    // ------------------------------------------------------------------ Android Auto, first line

    @Test
    fun aWatchedCarShowsTheConnection() {
        val connected = MainStatus.car("Android Auto connected", proxyOn = true, guardOn = true, hasAccess = true)
        assertEquals(Level.OK, connected.level)
        assertEquals("Android Auto connected", connected.text)
        val carMode = MainStatus.car("car mode", proxyOn = true, guardOn = false, hasAccess = false)
        assertEquals(Level.OK, carMode.level)
        assertEquals("Car mode", carMode.text)
        val notConnected = MainStatus.car("not connected", proxyOn = true, guardOn = false, hasAccess = false)
        assertEquals(Level.OFF, notConnected.level)
        assertEquals("Not connected", notConnected.text)
        assertEquals("Helper not running", MainStatus.car(null, proxyOn = true, guardOn = true, hasAccess = true).text)
    }

    @Test
    fun anUnwatchedCarSaysWhatIsMissing() {
        // The focus helper alone keeps the car watched, so "source-switch undo is off" isn't the reason.
        val bothOff = MainStatus.car(NOT_WATCHED, proxyOn = false, guardOn = false, hasAccess = true)
        assertEquals(Level.OFF, bothOff.level)
        assertTrue(bothOff.text, bothOff.text.contains("both car helpers"))
        val noAccess = MainStatus.car(NOT_WATCHED, proxyOn = false, guardOn = true, hasAccess = false)
        assertEquals(Level.WARN, noAccess.level)
        assertTrue(noAccess.text, noAccess.text.contains("media control"))
    }

    @Test
    fun theHelperActsInAndroidAutoAndCarMode() {
        assertTrue(MainStatus.connected("Android Auto connected"))
        assertTrue(MainStatus.connected("car mode"))
        assertFalse(MainStatus.connected("not connected"))
        assertFalse(MainStatus.connected(NOT_WATCHED))
        assertFalse(MainStatus.connected(null))
    }

    // ------------------------------------------------------------------ second line, in FocusProxy's own words

    private class Gate(var result: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED) : FocusProxy.Gate {
        override fun request() = result

        override fun abandon() {}
    }

    private val gate = Gate()
    private val proxy = FocusProxy(gate, EventLog())
    private var now = 1_000_000L

    /** The car is connected; [passThrough] plays, [others] have the car. */
    private fun update(passThrough: Boolean = true, others: Boolean = false, inCall: Boolean = false) {
        proxy.update(FocusProxy.Inputs(car = true, passThroughPlaying = passThrough, othersHaveCar = others, inCall = inCall), now)
    }

    /** What the card shows for the helper's state right now; never the catch-all line. */
    private fun assertLine(level: Level): MainStatus.Status {
        val state = proxy.describe()
        val line = MainStatus.carHelper(state, proxyOn = true, canSee = true)
        assertNotNull("no line for \"$state\"", line)
        assertFalse("the card doesn't know \"$state\"", line!!.text.startsWith("Car helper: "))
        assertEquals(state, level, line.level)
        return line
    }

    @Test
    fun holdingFocusForThePassThroughApp() {
        update()
        assertLine(Level.OK)
    }

    @Test
    fun keepingTheCarAMomentAfterTheAppStopped() {
        update()
        now += 1_000
        update(passThrough = false)
        assertTrue(assertLine(Level.OK).text.contains("a moment after"))
    }

    @Test
    fun waitingForACallOrPromptToEnd() {
        gate.result = AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        update()
        assertLine(Level.OFF)
    }

    @Test
    fun idleWithNoPassThroughAppPlaying() {
        update(passThrough = false)
        assertLine(Level.OFF)
    }

    @Test
    fun notNeededWhileAnotherAppHasTheCar() {
        update(others = true)
        assertLine(Level.OFF)
    }

    @Test
    fun aboutToAskOnceTheCallIsOver() {
        update(inCall = true)
        assertLine(Level.OFF)
    }

    @Test
    fun askingAgainAfterAndroidAutosOwnStartOfSessionGrab() {
        update()
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, now + 500)
        assertLine(Level.OFF)
    }

    @Test
    fun whenTheCarTookItsAudioBackTheCardSaysHowToGetItBack() {
        update()
        now += FocusProxy.CONNECT_GRACE_MS + 1_000
        update()
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, now)
        assertTrue(assertLine(Level.WARN).text.contains("pause it"))
    }

    @Test
    fun offOrUnableToSeeSaysSo() {
        proxy.enabled = false
        update()
        assertEquals("off", proxy.describe())
        assertEquals(Level.OFF, MainStatus.carHelper(proxy.describe(), proxyOn = false, canSee = true)!!.level)
        // Switched on a moment ago: nothing to say until the helper has looked.
        assertNull(MainStatus.carHelper("off", proxyOn = true, canSee = true))
        assertEquals(Level.WARN, MainStatus.carHelper("idle", proxyOn = true, canSee = false)!!.level)
    }

    @Test
    fun aStateTheCardDoesntKnowIsShownAsItIs() {
        assertEquals("Car helper: something new", MainStatus.carHelper("something new", proxyOn = true, canSee = true)!!.text)
    }
}
