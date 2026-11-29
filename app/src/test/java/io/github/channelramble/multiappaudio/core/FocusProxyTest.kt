package io.github.channelramble.multiappaudio.core

import android.media.AudioManager
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.ASK_WINDOW_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.CONNECT_GRACE_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.HOLD_AFTER_STOP_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.MAX_ASKS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.RETRY_DELAY_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.SETTLE_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.START_GAP_MS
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
    ): Long? = proxy.update(
        FocusProxy.Inputs(car, passThrough, others, anyPlaying = anyPlaying, multiFocus = multi, inCall = inCall),
        now,
    )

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
}
