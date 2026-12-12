package io.github.channelramble.multiappaudio

import android.media.AudioManager
import io.github.channelramble.multiappaudio.MainStatus.Level
import io.github.channelramble.multiappaudio.MainStatus.NOT_WATCHED
import io.github.channelramble.multiappaudio.MainStatus.Notifications
import io.github.channelramble.multiappaudio.core.AppVolumes.Block
import io.github.channelramble.multiappaudio.core.Blocked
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

    private fun detail(
        blocked: List<Pair<String, Block?>> = emptyList(),
        unreadable: String? = null,
        changed: Boolean = true,
        running: Boolean = true,
        appliedNow: List<String> = emptyList(),
        held: List<String> = emptyList(),
    ) = MainStatus.volumeDetail(true, unreadable, blocked, changed, running, appliedNow, held)

    @Test
    fun aBlockedAppGetsThePanelsAdviceForItsCause() {
        // A game playing only through SoundPool: nothing refuses anything, and no retry can help.
        val soundPool = listOf("Pocket Racing" to Block.NO_SESSION)
        assertEquals(Blocked.advice(soundPool), detail(soundPool))
        assertTrue(detail(soundPool).contains("own volume setting"))
        // The helper takes an equalizer's control back once only, then leaves it alone.
        val equalizer = listOf("YouTube" to Block.TAKEN_OVER)
        assertEquals(Blocked.advice(equalizer), detail(equalizer))
        assertTrue(detail(equalizer).contains("Turn its effect off for YouTube"))
        for (cause in listOf(Block.REFUSED, Block.TAKEN_OVER, Block.NO_SESSION, null)) {
            val apps = listOf("Asphalt" to cause, "Calm" to cause)
            assertEquals(Blocked.advice(apps), detail(apps))
            assertFalse(detail(apps).contains("keeps trying"))
        }
        // Several causes at once: each named with its own apps, as in the panel.
        val mixed = listOf("Spotify" to null, "Calm" to Block.NO_SESSION, "Asphalt" to Block.REFUSED)
        assertEquals(Blocked.advice(mixed), detail(mixed))
    }

    @Test
    fun theDetailLineSaysWhatComesFirst() {
        assertEquals("Run the Setup command for app detection first.", MainStatus.volumeDetail(false, null, emptyList(), true, true, emptyList()))
        assertEquals("Can't read which apps are playing: no player list", detail(listOf("Calm" to Block.NO_SESSION), unreadable = "no player list"))
        assertEquals("No app is turned up or down right now.", detail(changed = false))
        assertEquals("Helper starting…", detail(running = false))
        assertEquals("Waiting for those apps to play.", detail())
        assertEquals("Applied now to Spotify, YouTube.", detail(appliedNow = listOf("Spotify", "YouTube")))
    }

    @Test
    fun theBalanceCardSaysHowLoudItKeepsTheMusicUnlessThatIsNormal() {
        fun status(level: String?) = MainStatus.balance(on = true, canMeasure = true, apps = listOf("YouTube Music"), trouble = null, level = level)
        assertEquals(MainStatus.Status(Level.OK, "On for YouTube Music"), status(null))
        assertEquals(MainStatus.Status(Level.OK, "On for YouTube Music, kept low"), status("kept low"))
        // What needs doing first is said first.
        assertEquals("Off", MainStatus.balance(on = false, canMeasure = true, apps = listOf("YouTube Music"), trouble = null, level = "kept low").text)
        assertEquals("No background app chosen yet", MainStatus.balance(on = true, canMeasure = true, apps = emptyList(), trouble = null, level = "kept low").text)
    }

    @Test
    fun anAppMusicBalanceHoldsIsNotAtItsOwnLevel() {
        // At 100% by the user's hand, and turned down all the same: the card says so.
        val holding = "Music balance is holding YouTube Music under what else plays."
        assertEquals(holding, detail(changed = false, held = listOf("YouTube Music")))
        assertEquals("Applied now to YouTube. $holding", detail(appliedNow = listOf("YouTube"), held = listOf("YouTube Music")))
        // Another app has a level and doesn't play: the held one is still worth saying.
        assertEquals(holding, detail(held = listOf("YouTube Music")))
        assertEquals("YouTube Music 30% (held)", MainStatus.levelText("YouTube Music", own = 100, held = 30))
        assertEquals("its own level", "YouTube Music 80%", MainStatus.levelText("YouTube Music", own = 80, held = null))
        assertEquals("quiet enough as it is: not held down", "YouTube Music 20%", MainStatus.levelText("YouTube Music", own = 20, held = 20))
        assertEquals("muted is muted", "YouTube Music Muted", MainStatus.levelText("YouTube Music", own = 0, held = 30))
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
        val connected = MainStatus.car("Android Auto connected", proxyOn = true, guardOn = true, pauseOnExitOn = true, hasAccess = true)
        assertEquals(Level.OK, connected.level)
        assertEquals("Android Auto connected", connected.text)
        val carMode = MainStatus.car("car mode", proxyOn = true, guardOn = false, pauseOnExitOn = false, hasAccess = false)
        assertEquals(Level.OK, carMode.level)
        assertEquals("Car mode", carMode.text)
        val notConnected = MainStatus.car("not connected", proxyOn = true, guardOn = false, pauseOnExitOn = false, hasAccess = false)
        assertEquals(Level.OFF, notConnected.level)
        assertEquals("Not connected", notConnected.text)
        assertEquals(
            "Helper not running",
            MainStatus.car(null, proxyOn = true, guardOn = true, pauseOnExitOn = true, hasAccess = true).text,
        )
    }

    @Test
    fun anUnwatchedCarSaysWhatIsMissing() {
        // The focus helper alone keeps the car watched, so "source-switch undo is off" isn't the reason.
        val allOff = MainStatus.car(NOT_WATCHED, proxyOn = false, guardOn = false, pauseOnExitOn = false, hasAccess = true)
        assertEquals(Level.OFF, allOff.level)
        assertTrue(allOff.text, allOff.text.contains("the car helpers below are off"))
        val noAccess = MainStatus.car(NOT_WATCHED, proxyOn = false, guardOn = true, pauseOnExitOn = false, hasAccess = false)
        assertEquals(Level.WARN, noAccess.level)
        assertTrue(noAccess.text, noAccess.text.contains("media control"))
    }

    @Test
    fun pausingOnDisconnectIsACarHelperToo() {
        // With only the disconnect pause on, "the car helpers are off" would be wrong.
        val pauseOnly = MainStatus.car(NOT_WATCHED, proxyOn = false, guardOn = false, pauseOnExitOn = true, hasAccess = false)
        assertEquals(Level.WARN, pauseOnly.level)
        assertTrue(pauseOnly.text, pauseOnly.text.contains("pausing apps need media control"))
        assertFalse(pauseOnly.text, pauseOnly.text.contains("are off"))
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

    @Test
    fun aRefusedRequestIsShownInsteadOfTheCarTakingItsAudioBack() {
        // After a refusal FocusProxy reads just as when the car took its audio back.
        gate.result = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        update()
        assertEquals("left the car's choice alone", proxy.describe())
        val why = "Android refused it: the helper was started in the background. Open the app once, then pause and play"
        val line = MainStatus.carHelper(proxy.describe(), proxyOn = true, canSee = true, refused = why)!!
        assertEquals(MainStatus.Status(Level.WARN, "Car helper: $why"), line)
        assertFalse(line.text.contains("took its audio back"))
        // Switched off, there's nothing to refuse.
        assertEquals(Level.OFF, MainStatus.carHelper(proxy.describe(), proxyOn = false, canSee = true, refused = why)!!.level)
    }

    // ------------------------------------------------------------------ Setup: starting by itself

    @Test
    fun theWorstReasonTheHelperMayNotStartComesFirst() {
        val failure = "The helper couldn't start after a restart (11/28/26 10:15 PM, ForegroundServiceStartNotAllowedException)"
        assertNull(MainStatus.startProblem(restricted = false, startFailure = null, missedBoot = false))
        val restricted = MainStatus.startProblem(restricted = true, startFailure = failure, missedBoot = true)!!
        assertEquals(MainStatus.Status(Level.WARN, "Battery use is Restricted"), restricted.status)
        val failed = MainStatus.startProblem(restricted = false, startFailure = failure, missedBoot = true)!!
        assertEquals(Level.WARN, failed.status.level)
        // The saved sentence, with its time and exception, is the first thing it says.
        assertTrue(failed.why, failed.why.startsWith("$failure. "))
        val missed = MainStatus.startProblem(restricted = false, startFailure = null, missedBoot = true)!!
        assertEquals(MainStatus.Status(Level.WARN, "The helper didn't get the restart broadcast"), missed.status)
    }

    @Test
    fun aMissedRestartNeedsAKnownCountThatMovedOn() {
        val up = MainStatus.BOOT_GRACE_MS
        assertTrue(MainStatus.missedBoot(lastBootSeen = 41, bootCount = 42, uptimeMs = up))
        assertFalse(MainStatus.missedBoot(lastBootSeen = 42, bootCount = 42, uptimeMs = up))
        // Never seen one (a fresh install), or no count to compare with.
        assertFalse(MainStatus.missedBoot(lastBootSeen = -1, bootCount = 42, uptimeMs = up))
        assertFalse(MainStatus.missedBoot(lastBootSeen = 41, bootCount = -1, uptimeMs = up))
        // Opened right after the phone started: the broadcast may still be on its way.
        assertFalse(MainStatus.missedBoot(lastBootSeen = 41, bootCount = 42, uptimeMs = up - 1))
    }

    @Test
    fun setupSaysWhenTheHelperMayNotStartOnlyWithNothingElseLeft() {
        val start = MainStatus.Status(Level.WARN, "Battery use is Restricted")
        assertEquals(start, MainStatus.setup(0, Notifications.SHOWN, start))
        assertEquals("One command left to run", MainStatus.setup(1, Notifications.SHOWN, start).text)
        assertEquals("Notifications are off", MainStatus.setup(0, Notifications.BLOCKED, start).text)
    }

    @Test
    fun theAppVolumeChannelOnlyCountsWhileTheAppVolumeNotificationIsOn() {
        // Switched off, the helper's plain notification goes on its own channel.
        assertEquals(Notifications.SHOWN, MainStatus.notifications(Notifications.CHANNEL_OFF, helperRuns = true, volumeNotification = false))
        assertEquals(
            Notifications.CHANNEL_OFF,
            MainStatus.notifications(Notifications.CHANNEL_OFF, helperRuns = true, volumeNotification = true),
        )
        // The plain one is hidden too when notifications are off altogether.
        assertEquals(Notifications.BLOCKED, MainStatus.notifications(Notifications.BLOCKED, helperRuns = true, volumeNotification = false))
        // Nothing to show while the helper has no reason to run.
        assertEquals(Notifications.SHOWN, MainStatus.notifications(Notifications.BLOCKED, helperRuns = false, volumeNotification = true))
    }

    // ------------------------------------------------------------------ Motorola's Multi-volume

    private val min = 60_000L

    @Test
    fun appsMultiVolumeTurnedDownShowTheirLevelAndAge() {
        val line = MainStatus.multiVolume(
            turnedDown = listOf(MainStatus.TurnedDown("YouTube Music", 0.1f, 2 * min), MainStatus.TurnedDown("YouTube", 0f, 10_000L)),
            setsLevels = true,
            earlier = emptyList(),
        )
        assertEquals(MainStatus.Status(Level.WARN, "Motorola's Multi-volume has turned down YouTube Music (10%, 2 min ago), YouTube (0%, just now)"), line)
        assertEquals(
            "Motorola's Multi-volume has turned down Spotify (50%)",
            MainStatus.multiVolume(listOf(MainStatus.TurnedDown("Spotify", 0.5f, null)), setsLevels = false, earlier = emptyList()).text,
        )
    }

    @Test
    fun oldLevelsGetAQuietLineSayingHowToClearThem() {
        val earlier = listOf(MainStatus.TurnedDown("YouTube Music", 0.1f, 5 * 60 * min), MainStatus.TurnedDown("YouTube", 0f, 3 * 60 * min))
        val line = MainStatus.multiVolume(emptyList(), setsLevels = false, earlier = earlier)
        assertEquals(Level.OFF, line.level)
        assertEquals(
            "Last seen turning down YouTube Music and YouTube 3 h ago. If you've turned Multi-volume off, restart the phone to clear this.",
            line.text,
        )
        // Still at work lately: that comes first.
        assertEquals(Level.WARN, MainStatus.multiVolume(emptyList(), setsLevels = true, earlier = earlier).level)
        assertEquals(
            MainStatus.Status(Level.OFF, "Keep Motorola's Multi-volume off"),
            MainStatus.multiVolume(emptyList(), setsLevels = false, earlier = emptyList()),
        )
    }

    @Test
    fun agesReadRoughly() {
        assertEquals("just now", MainStatus.ago(59_999L))
        assertEquals("1 min ago", MainStatus.ago(min))
        assertEquals("59 min ago", MainStatus.ago(60 * min - 1))
        assertEquals("1 h ago", MainStatus.ago(60 * min))
        assertEquals("47 h ago", MainStatus.ago(48 * 60 * min - 1))
        assertEquals("2 days ago", MainStatus.ago(48 * 60 * min))
    }

    @Test
    fun namesJoinLikeASentence() {
        assertEquals("", MainStatus.join(emptyList()))
        assertEquals("A", MainStatus.join(listOf("A")))
        assertEquals("A and B", MainStatus.join(listOf("A", "B")))
        assertEquals("A, B and C", MainStatus.join(listOf("A", "B", "C")))
    }

    @Test
    fun saysWhatMusicBalanceIsDoing() {
        fun status(on: Boolean = true, canMeasure: Boolean = true, apps: List<String> = listOf("YouTube Music"), trouble: String? = null) =
            MainStatus.balance(on, canMeasure, apps, trouble)
        assertEquals(MainStatus.Status(MainStatus.Level.OFF, "Off"), status(on = false))
        assertEquals(MainStatus.Status(MainStatus.Level.WARN, "Needs the permission to measure sound"), status(canMeasure = false))
        assertEquals(MainStatus.Status(MainStatus.Level.WARN, "No background app chosen yet"), status(apps = emptyList()))
        assertEquals(MainStatus.Status(MainStatus.Level.WARN, "Can't measure it."), status(trouble = "Can't measure it."))
        assertEquals(MainStatus.Status(MainStatus.Level.OK, "On for Spotify and YouTube Music"), status(apps = listOf("Spotify", "YouTube Music")))
    }

    @Test
    fun saysWhichAppsGoBackTo100WhenTheyClose() {
        assertEquals("On for every app.", MainStatus.resetOnClose(emptyList()))
        assertEquals("On for every app except Spotify and YouTube.", MainStatus.resetOnClose(listOf("Spotify", "YouTube")))
    }
}
