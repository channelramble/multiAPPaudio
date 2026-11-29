package io.github.channelramble.multiappaudio.core

import android.media.AudioManager
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.ASK_WINDOW_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.CONNECT_GRACE_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.HOLD_AFTER_STOP_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.MAX_ASKS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.RETRY_DELAY_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.SETTLE_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.START_GAP_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Holder
import io.github.channelramble.multiappaudio.core.FocusProxy.Holder.ANDROID_AUTO
import io.github.channelramble.multiappaudio.core.FocusProxy.Holder.APP
import io.github.channelramble.multiappaudio.core.FocusProxy.Holder.NOBODY
import io.github.channelramble.multiappaudio.core.FocusProxy.Holder.PROMPT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusProxyTest {

    private class FakeGate : FocusProxy.Gate {
        var requests = 0
        var abandons = 0
        var result = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        override fun request(): Int {
            requests++
            return result
        }

        override fun abandon() {
            abandons++
        }
    }

    private val gate = FakeGate()
    private val proxy = FocusProxy(gate, EventLog())

    /** elapsedRealtime. */
    private var now = 1_000_000L

    /** One update at [now]; returns when the helper wants to run again. */
    private fun update(
        car: Boolean = true,
        passThrough: Boolean = true,
        others: Boolean = false,
        multi: Boolean = false,
        anyPlaying: Boolean = passThrough || others,
        inCall: Boolean = false,
        projecting: Boolean = car,
        holder: Holder? = null,
        focusAt: Long = 0L,
        carTookFocus: Boolean? = null,
    ): Long? = proxy.update(
        FocusProxy.Inputs(
            car, passThrough, others, anyPlaying = anyPlaying, multiFocus = multi, inCall = inCall,
            projecting = projecting, holder = holder, focusAt = focusAt, carTookFocus = carTookFocus,
        ),
        now,
    )

    /**
     * The update a player scan brings, [SCAN_MS] after the last step: what plays, and who holds
     * focus as the dump started then showed it.
     */
    private fun scan(
        holder: Holder,
        passThrough: Boolean = true,
        others: Boolean = false,
        projecting: Boolean = true,
        carTookFocus: Boolean? = null,
        inCall: Boolean = false,
    ): Long? {
        after(SCAN_MS)
        return update(
            passThrough = passThrough, others = others, projecting = projecting, holder = holder,
            focusAt = now - SCAN_MS / 2, carTookFocus = carTookFocus, inCall = inCall,
        )
    }

    private fun after(ms: Long) {
        now += ms
    }

    private fun focus(change: Int): Long? = proxy.onFocusChange(change, now)

    /** Connects the car with a pass-through app playing alone, and lets the connect grace pass. */
    private fun holdingWellAfterConnecting() {
        update()
        assertTrue(proxy.holding)
        after(CONNECT_GRACE_MS + 1_000)
        update()
    }

    @Test
    fun asksWhenAPassThroughAppPlaysAloneInTheCar() {
        update()
        assertEquals(1, gate.requests)
        assertTrue(proxy.holding)
    }

    @Test
    fun doesNothingOutsideTheCarOrWithNothingPlaying() {
        update(car = false)
        after(1_000)
        update(passThrough = false)
        assertEquals(0, gate.requests)
        assertEquals(0, gate.abandons)
    }

    @Test
    fun neverAsksWhileAnotherAppHasTheCar() {
        // Asking would take focus from that app (or cut off a prompt); it has the car already.
        update(others = true)
        after(30_000)
        update(others = true)
        assertEquals(0, gate.requests)
    }

    @Test
    fun aStartWaitsForAPromptToEndAndSettle() {
        update(others = true) // a navigation prompt is speaking
        after(2_000)
        val next = update(others = false)
        assertEquals("waits for the stop to settle", 0, gate.requests)
        assertEquals(now + SETTLE_MS, next)
        after(SETTLE_MS)
        update()
        assertEquals(1, gate.requests)
    }

    @Test
    fun aTrackChangeInAnotherAppNeverPausesIt() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // Spotify took the car
        update(others = true)
        after(60_000)
        // Spotify changes track: a stop and a start 20 ms apart.
        update(others = false)
        after(20)
        update(others = true)
        after(SETTLE_MS * 2)
        update(others = true)
        assertEquals(1, gate.requests)
    }

    @Test
    fun takesTheCarBackWhenTheOtherAppStopsForGood() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS)
        update(others = true)
        after(60_000)
        update(others = false) // Spotify stopped and let go of focus
        assertEquals(1, gate.requests)
        after(SETTLE_MS)
        update()
        assertEquals(2, gate.requests)
        assertTrue(proxy.holding)
    }

    @Test
    fun doesntTakeFocusBackFromTheCarOnItsOwn() {
        // The driver picks the radio: Android Auto takes focus to quiet the phone.
        holdingWellAfterConnecting()
        assertNull(focus(AudioManager.AUDIOFOCUS_LOSS))
        repeat(10) {
            after(5_000)
            update()
        }
        assertEquals(1, gate.requests)
    }

    @Test
    fun aShortPauseIsNotANewStartButALongerOneIs() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // the radio
        after(1_000)
        update(passThrough = false) // the next video loading
        after(START_GAP_MS - 1_000)
        update()
        assertEquals("a track change doesn't take the car back", 1, gate.requests)
        after(1_000)
        update(passThrough = false) // paused
        after(START_GAP_MS + 1_000)
        update() // played again
        assertEquals("pressing play does, like any app's play would", 2, gate.requests)
    }

    @Test
    fun keepsFocusAMomentAfterTheAppStops() {
        update()
        after(1_000)
        val releaseAt = update(passThrough = false)
        assertEquals(now + HOLD_AFTER_STOP_MS, releaseAt)
        assertEquals(0, gate.abandons)
        after(5_000)
        update() // the next video
        assertEquals("no second request", 1, gate.requests)
        after(1_000)
        update(passThrough = false)
        after(HOLD_AFTER_STOP_MS)
        update(passThrough = false)
        assertEquals(1, gate.abandons)
        assertFalse(proxy.holding)
    }

    @Test
    fun givesFocusBackAtOnceWhenTheCarDisconnects() {
        update()
        after(1_000)
        update(car = false)
        assertEquals(1, gate.abandons)
        assertFalse(proxy.holding)
    }

    @Test
    fun givesFocusBackAtOnceWhenSwitchedOff() {
        update()
        proxy.enabled = false
        after(1_000)
        update()
        assertEquals(1, gate.abandons)
        assertEquals("off", proxy.describe())
    }

    @Test
    fun asksOnceMoreIfAndroidAutoGrabsFocusWhileConnecting() {
        update()
        after(400)
        val retryAt = focus(AudioManager.AUDIOFOCUS_LOSS) // Android Auto's own start-of-session request
        assertEquals(now + RETRY_DELAY_MS, retryAt)
        after(RETRY_DELAY_MS)
        update()
        assertEquals(2, gate.requests)
        after(400)
        assertNull("only once per connection", focus(AudioManager.AUDIOFOCUS_LOSS))
        after(RETRY_DELAY_MS)
        update()
        assertEquals(2, gate.requests)
    }

    @Test
    fun aNewConnectionStartsFresh() {
        update()
        after(1_000)
        update(car = false)
        after(1_000)
        update() // reconnected with the app still playing
        assertEquals(2, gate.requests)
    }

    @Test
    fun neverAsksDuringACallAndAsksOnceItEnds() {
        update(inCall = true)
        after(10_000)
        update(inCall = true)
        assertEquals(0, gate.requests)
        after(1_000)
        update(inCall = false)
        assertEquals(1, gate.requests)
    }

    @Test
    fun aTransientLossKeepsTheRequest() {
        update()
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(proxy.holding)
        after(1_000)
        update(others = true)
        after(3_000)
        update()
        assertEquals("Android hands it back by itself", 1, gate.requests)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(proxy.holding)
    }

    @Test
    fun delayedFocusCountsAsAsked() {
        gate.result = AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        update()
        assertFalse(proxy.holding)
        after(1_000)
        update()
        assertEquals(1, gate.requests)
        focus(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(proxy.holding)
    }

    @Test
    fun aRefusalIsNotRetriedOnEveryScan() {
        gate.result = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        update()
        repeat(5) {
            after(1_000)
            update()
        }
        assertEquals(1, gate.requests)
        assertFalse(proxy.holding)
    }

    @Test
    fun multiAppAudioModeAsksWhenAnythingPlays() {
        // Requests pause nobody there, and Android Auto only hears about focus changes.
        update(passThrough = false, others = true, multi = true)
        assertEquals(1, gate.requests)
        after(1_000)
        update(passThrough = false, others = false, multi = true, anyPlaying = false)
        after(HOLD_AFTER_STOP_MS)
        update(passThrough = false, others = false, multi = true, anyPlaying = false)
        assertEquals(1, gate.abandons)
    }

    @Test
    fun neverLoopsWhateverTheInputsDo() {
        update()
        // Something keeps taking focus and giving the helper fresh reasons to ask.
        repeat(12) { // 48 seconds
            after(1_000)
            focus(AudioManager.AUDIOFOCUS_LOSS)
            update(others = true)
            after(SETTLE_MS)
            update()
            after(SETTLE_MS)
            update()
        }
        assertEquals(MAX_ASKS, gate.requests)
        // It isn't stuck: a minute later it may ask again.
        after(ASK_WINDOW_MS)
        val before = gate.requests
        focus(AudioManager.AUDIOFOCUS_LOSS)
        update(others = true)
        after(SETTLE_MS)
        update()
        after(SETTLE_MS)
        update()
        assertEquals(before + 1, gate.requests)
    }

    @Test
    fun releaseGivesFocusBack() {
        update()
        proxy.release()
        assertEquals(1, gate.abandons)
        assertFalse(proxy.holding)
        proxy.release()
        assertEquals("only once", 1, gate.abandons)
    }

    @Test
    fun describesWhatItIsDoing() {
        assertEquals("idle", proxy.describe())
        update(others = true)
        assertEquals("not needed: another app has the car", proxy.describe())
        after(1_000)
        assertNotNull(update(others = false))
        assertTrue(proxy.describe().startsWith("about to ask"))
        after(SETTLE_MS)
        update()
        assertEquals("holding focus so the car plays the pass-through app", proxy.describe())
    }

    /**
     * A notification sound over Android Auto's focus, then a navigation prompt, each ending and
     * settling; each look reads [carTookFocus] from the log.
     */
    private fun soundsComeAndGo(carTookFocus: Boolean? = null) {
        scan(ANDROID_AUTO, others = true, carTookFocus = carTookFocus) // systemui's request on top, for about 3 s
        after(3_000)
        scan(ANDROID_AUTO, carTookFocus = carTookFocus)
        after(SETTLE_MS * 2)
        update()
        scan(ANDROID_AUTO, others = true, carTookFocus = carTookFocus) // Maps speaking
        after(5_000)
        scan(ANDROID_AUTO, carTookFocus = carTookFocus)
        after(SETTLE_MS * 2)
        update()
    }

    @Test
    fun pickingTheRadioWhileAnotherAppHasTheCarIsLeftAlone() {
        // YouTube plays alongside YouTube Music, which has the car (the drive of 11-28, 22:20-22:37).
        update(others = true)
        after(CONNECT_GRACE_MS + 60_000)
        scan(APP, others = true)
        // The driver picks FM: Android Auto takes focus, and YouTube Music pauses after its fade.
        after(2_000)
        scan(ANDROID_AUTO)
        after(SETTLE_MS * 2)
        update()
        soundsComeAndGo()
        assertEquals(0, gate.requests)
        assertEquals("left the car's choice alone", proxy.describe())
    }

    @Test
    fun pickingTheRadioWhileTheHelperHasTheCarIsLeftAlone() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // the driver picks FM: Android Auto takes focus
        scan(ANDROID_AUTO)
        soundsComeAndGo()
        assertEquals(1, gate.requests)
        assertEquals("left the car's choice alone", proxy.describe())
        // Pressing play after a real pause takes the car back, as any app's play would.
        update(passThrough = false)
        after(START_GAP_MS + 1_000)
        update()
        assertEquals(2, gate.requests)
    }

    @Test
    fun aStartWaitingOnAPausedAppIsDroppedWhenTheCarPicksTheRadio() {
        // YouTube Music is paused but keeps focus, so it has the car; then YouTube starts.
        update(passThrough = false, others = true)
        after(CONNECT_GRACE_MS + 60_000)
        scan(APP, passThrough = false, others = true)
        after(1_000)
        update(others = true)
        after(30_000)
        // FM: Android Auto's grab removes YouTube Music's entry, as the next look at the stack shows.
        scan(ANDROID_AUTO)
        after(SETTLE_MS * 2)
        update()
        assertEquals(0, gate.requests)
    }

    @Test
    fun aStartDuringAPromptOverAndroidAutosOwnFocusStillAsks() {
        // Mid-drive, nothing has played for a while: Android Auto holds focus itself.
        update(passThrough = false)
        after(CONNECT_GRACE_MS + 60_000)
        scan(ANDROID_AUTO, passThrough = false)
        // A navigation prompt speaks over it, and YouTube starts meanwhile.
        scan(ANDROID_AUTO, passThrough = false, others = true)
        after(1_000)
        update(others = true)
        after(2_000)
        scan(ANDROID_AUTO) // the prompt ended: Android Auto was there all along
        assertEquals("waits for the stop to settle", 0, gate.requests)
        after(SETTLE_MS)
        update()
        assertEquals(1, gate.requests)
    }

    @Test
    fun takesTheCarBackWhenTheOtherAppLetsGoAndNobodyHoldsFocus() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // Spotify took the car
        scan(APP, others = true)
        after(60_000)
        scan(NOBODY) // Spotify stopped and let go of focus
        after(SETTLE_MS)
        update()
        assertEquals(2, gate.requests)
    }

    @Test
    fun anAppTakingTheCarFromTheRadioHasItLikeAnyOther() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS)
        scan(ANDROID_AUTO) // the radio
        // The driver plays Spotify: its request takes focus from Android Auto, the car comes back.
        scan(APP, others = true)
        after(60_000)
        scan(NOBODY) // Spotify is closed and lets go
        after(SETTLE_MS)
        update()
        assertEquals(2, gate.requests)
    }

    @Test
    fun anAppLettingGoStillHandsTheCarToThePassThroughApp() {
        // YouTube and Spotify play; Spotify has the car, is paused and later lets go of focus.
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // Spotify took the car
        scan(APP, others = true)
        after(60_000)
        // Android Auto released the car and took focus back: its request took focus from nobody.
        scan(ANDROID_AUTO, carTookFocus = false)
        after(SETTLE_MS)
        update()
        assertEquals("YouTube is heard again", 2, gate.requests)
    }

    @Test
    fun pickingTheRadioIsSeenOnceTheFadedOutAppsLossIsLogged() {
        // YouTube plays alongside YouTube Music, which has the car.
        update(others = true)
        after(CONNECT_GRACE_MS + 60_000)
        scan(APP, others = true)
        // FM: Android Auto takes focus; YouTube Music fades out, its loss not logged yet.
        after(500)
        scan(ANDROID_AUTO, others = true, carTookFocus = false)
        after(2_000)
        // The loss is logged as YouTube Music pauses: Android Auto took the car from it.
        scan(ANDROID_AUTO, carTookFocus = true)
        after(SETTLE_MS * 2)
        update()
        soundsComeAndGo()
        assertEquals(0, gate.requests)
        assertEquals("left the car's choice alone", proxy.describe())
    }

    /**
     * The focus stack and event log of a dump as Android 15 prints them: its FocusRequester logs
     * no losses, and its abandons name no package, so the log has Android Auto's requests alone.
     */
    private fun android15Dump(top: String, vararg log: String) = AudioDump.parse(
        "Audio Focus stack entries (last is top of stack):\n" +
            "  source:android.os.BinderProxy -- pack: $top -- client: android.media.AudioManager -- gain: GAIN -- " +
            "flags: DELAY_OK -- loss: none -- notified: false -- limbofalse -- uid: 10221 -- attr: AudioAttributes: " +
            "usage=USAGE_MEDIA content=CONTENT_TYPE_SPEECH flags=0x800 tags= bundle=null -- sdk:37\n\n\n" +
            "No external focus policy\n\n" +
            "Events log: focus commands as seen by MediaFocusControl\n" + log.joinToString("\n") + "\n\nother section\n",
        AudioDump.AUDIO_SERVICE,
    )

    @Test
    fun pickingTheRadioSticksOnAndroid15WhoseLogHasNoLosses() {
        // YouTube plays alone in the car and the driver picks FM: Android Auto's request ("upon
        // loss from HU") takes the helper's focus. Then a notification sound comes and goes.
        val dump = android15Dump(
            ProblemReport.ANDROID_AUTO,
            "11-29 10:00:00:000 requestAudioFocus() from uid/pid 10500/2000 AA=USAGE_MEDIA/CONTENT_TYPE_MOVIE clientId=android.media.AudioManager@1c2d3e4 callingPack=io.github.channelramble.multiappaudio req=1 flags=0x2 sdk=36",
            "11-29 10:05:00:000 requestAudioFocus() from uid/pid 10221/13760 AA=USAGE_MEDIA/CONTENT_TYPE_SPEECH clientId=android.media.AudioManager@e1795ca callingPack=com.google.android.projection.gearhead req=1 flags=0x1 sdk=37",
            "11-29 10:05:30:000 requestAudioFocus() from uid/pid 10449/4930 AA=USAGE_NOTIFICATION/CONTENT_TYPE_SONIFICATION clientId=android.media.AudioManager@d4e6150 callingPack=com.android.systemui req=3 flags=0x0 sdk=35",
            "11-29 10:05:33:000 abandonAudioFocus() from uid/pid 10449/4930 clientId=android.media.AudioManager@d4e6150",
        )
        assertEquals("read as on Android 16, it says an app let go", false, FocusProxy.carTookFocus(dump.focusEvents, sdk = 36))
        assertNull("so before Android 16 it can't tell", FocusProxy.carTookFocus(dump.focusEvents, sdk = 35))
        assertNull(FocusProxy.carTookFocus(dump.focusEvents, sdk = 31))

        // Every later look gives the same answer: a sound's request and abandon don't change it.
        val tookFocus = FocusProxy.carTookFocus(dump.focusEvents, sdk = 35)
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS)
        scan(FocusProxy.holderOf(dump.focusStack), carTookFocus = tookFocus)
        soundsComeAndGo(carTookFocus = tookFocus)
        assertEquals("the stack alone says the car chose the radio", 1, gate.requests)
        assertEquals("left the car's choice alone", proxy.describe())
    }

    @Test
    fun theHelpersOwnPlayAfterACallLeavesTheRadioAlone() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // the driver picks FM
        scan(ANDROID_AUTO, carTookFocus = true)
        // YouTube plays on unheard (nothing pauses a pass-through app) until a call: then the
        // helper pauses it, and plays it again as the call ends (PassThroughPauses).
        after(5 * 60_000L)
        update(others = true, inCall = true)
        after(300)
        scan(ANDROID_AUTO, passThrough = false, others = true, inCall = true)
        after(15_000)
        scan(ANDROID_AUTO, passThrough = false, others = true, inCall = true)
        update(passThrough = false) // the call ended
        after(PassThroughPauses.RESUME_DELAY_MS + 500) // the play shows a moment after it's sent
        update()
        after(SETTLE_MS * 2)
        scan(ANDROID_AUTO)
        assertEquals("the car stays on the radio", 1, gate.requests)
        assertEquals("left the car's choice alone", proxy.describe())
        // Pressing play after a real pause still takes the car back.
        after(60_000)
        update(passThrough = false)
        after(START_GAP_MS + 1_000)
        update()
        assertEquals(2, gate.requests)
    }

    @Test
    fun theDriversOwnPlayRightAfterACallStillTakesTheCarFromTheRadio() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // FM
        scan(ANDROID_AUTO, carTookFocus = true)
        update(passThrough = false) // paused by the driver, before any call
        after(60_000)
        update(passThrough = false, others = true, inCall = true)
        after(15_000)
        update(passThrough = false) // the call ended
        after(2_000)
        update() // the driver presses play
        assertEquals(2, gate.requests)
    }

    @Test
    fun thePlayAfterACallStillTakesTheCarWhenThePassThroughAppHadIt() {
        holdingWellAfterConnecting()
        update(others = true, inCall = true)
        after(300)
        update(passThrough = false, others = true, inCall = true) // paused for the call
        after(HOLD_AFTER_STOP_MS + 1_000)
        update(passThrough = false, others = true, inCall = true)
        assertEquals("given back during the call", 1, gate.abandons)
        update(passThrough = false) // the call ended
        after(PassThroughPauses.RESUME_DELAY_MS + 500)
        update() // played again
        assertEquals("the car plays YouTube again", 2, gate.requests)
        assertTrue(proxy.holding)
    }

    @Test
    fun androidAutosOwnGrabRightAfterConnectingIsNotTheCarsChoice() {
        // YouTube Music had the car as Android Auto connected; Android Auto's grab pauses it.
        update(others = true)
        scan(APP, others = true)
        after(1_000)
        scan(ANDROID_AUTO)
        after(SETTLE_MS)
        update()
        assertEquals(1, gate.requests)
    }

    @Test
    fun aDumpStartedBeforeItsLossDoesntSayWhoTookIt() {
        holdingWellAfterConnecting()
        focus(AudioManager.AUDIOFOCUS_LOSS) // Spotify takes the car
        // A dump started a moment before still shows Android Auto's focus from before the helper asked.
        update(others = true, holder = ANDROID_AUTO, focusAt = now - 10)
        after(60_000)
        update(others = false) // Spotify stopped and let go
        after(SETTLE_MS)
        update()
        assertEquals(2, gate.requests)
    }

    @Test
    fun androidAutoStartingWhileCarModeIsOnIsANewConnection() {
        // Car mode has been on a while; YouTube plays and the helper holds focus.
        update(projecting = false)
        after(CONNECT_GRACE_MS + 60_000)
        update(projecting = false)
        assertEquals(1, gate.requests)
        // Android Auto starts: its own grab lands seconds before it shows as connected.
        assertNull(focus(AudioManager.AUDIOFOCUS_LOSS))
        scan(ANDROID_AUTO, projecting = false)
        after(1_800)
        update(projecting = true)
        assertEquals("asks for the new connection", 2, gate.requests)
        // Its second grab, just after, gets the retry like any connection's.
        after(400)
        assertEquals(now + RETRY_DELAY_MS, focus(AudioManager.AUDIOFOCUS_LOSS))
        after(RETRY_DELAY_MS)
        update(projecting = true)
        assertEquals(3, gate.requests)
    }

    @Test
    fun multiAppAudioCountsOnlyWhereItIsReallyInEffect() {
        // The razr with multi_audio_focus_enabled=1: the dump says on, yet Apple Music holds
        // plain focus in the ordinary stack.
        val text = fixture("razr-audio-apple-music.txt")
        val razr = AudioDump.parse(text, AudioDump.AUDIO_SERVICE)
        assertEquals(true, razr.multiAudioFocusEnabled)
        assertFalse(FocusProxy.multiFocusLive(razr, "motorola"))
        assertFalse("not applied on any phone", FocusProxy.multiFocusLive(razr, "Google"))
        // Where it is applied, media focus sits in the multi-focus list instead.
        val applied = text.lines().filterNot { "-- pack: com.apple.android.music --" in it }.joinToString("\n")
        assertTrue(FocusProxy.multiFocusLive(AudioDump.parse(applied, AudioDump.AUDIO_SERVICE), "Google"))
        assertFalse(FocusProxy.multiFocusLive(AudioDump.parse(applied, AudioDump.AUDIO_SERVICE), "motorola"))
        val policy = applied.replace("No external focus policy", "External focus policy: com.example")
        assertFalse("a policy decides", FocusProxy.multiFocusLive(AudioDump.parse(policy, AudioDump.AUDIO_SERVICE), "Google"))
        assertFalse(FocusProxy.multiFocusLive(null, "Google"))

        // So in the car, YouTube Music playing alone (not pass-through) is left alone.
        val multi = FocusProxy.multiFocusLive(razr, "motorola")
        update(passThrough = false, others = true, multi = multi)
        after(60_000)
        update(passThrough = false, others = true, multi = multi)
        assertEquals(0, gate.requests)
    }

    @Test
    fun readsWhoHoldsFocusFromTheStack() {
        fun entry(pkg: String, gain: String = "GAIN") = AudioDump.FocusEntry(pkg, gain, "none", 10_387, "USAGE_MEDIA")
        val music = entry("com.google.android.apps.youtube.music")
        val prompt = entry("com.google.android.apps.maps", "GAIN_TRANSIENT_MAY_DUCK")
        val androidAuto = entry(ProblemReport.ANDROID_AUTO)
        assertEquals(NOBODY, FocusProxy.holderOf(emptyList()))
        assertEquals(APP, FocusProxy.holderOf(listOf(music)))
        assertEquals("a paused app keeps it under a prompt", APP, FocusProxy.holderOf(listOf(music, prompt)))
        assertEquals(PROMPT, FocusProxy.holderOf(listOf(prompt)))
        assertEquals(ANDROID_AUTO, FocusProxy.holderOf(listOf(androidAuto)))
        assertEquals("under a prompt", ANDROID_AUTO, FocusProxy.holderOf(listOf(androidAuto, prompt)))
        // The razr's own stacks: YouTube playing into a silent car under Android Auto's grab,
        // Apple Music playing, and car mode with nothing playing.
        assertEquals(ANDROID_AUTO, FocusProxy.holderOf(stackOf("razr-audio-youtube.txt")))
        assertEquals(APP, FocusProxy.holderOf(stackOf("razr-audio-apple-music.txt")))
        assertEquals(NOBODY, FocusProxy.holderOf(stackOf("razr-audio-android-auto.txt")))
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/dumps/$name")) { "missing test resource dumps/$name" }.readText()

    private fun stackOf(name: String) = AudioDump.parse(fixture(name), AudioDump.AUDIO_SERVICE).focusStack

    private companion object {
        /** About how long after the last step a scan's dump comes back. */
        const val SCAN_MS = 50L
    }
}
