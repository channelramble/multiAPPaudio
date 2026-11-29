package io.github.channelramble.multiappaudio.core

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** elapsedRealtime; each update moves it on a second. */
    private var now = 100_000L

    private fun update(car: Boolean, passThrough: Boolean, others: Boolean = false) {
        proxy.update(car, passThrough, others, now)
        now += 1_000
    }

    private fun lose(change: Int = AudioManager.AUDIOFOCUS_LOSS): Long? = proxy.onFocusChange(change, now)

    @Test
    fun asksWhenAPassThroughAppPlaysAloneInTheCar() {
        update(car = true, passThrough = true)
        assertEquals(1, gate.requests)
        assertTrue(proxy.holding)
    }

    @Test
    fun doesNothingOutsideTheCarOrWithNothingPlaying() {
        update(car = false, passThrough = true)
        update(car = true, passThrough = false)
        assertEquals(0, gate.requests)
        assertEquals(0, gate.abandons)
    }

    @Test
    fun neverAsksWhileAnotherAppHasTheCar() {
        // Asking would take focus from that app (or cut off a prompt); it has the car already.
        update(car = true, passThrough = true, others = true)
        assertEquals(0, gate.requests)
    }

    @Test
    fun asksOnceNotOnEveryUpdate() {
        repeat(5) { update(car = true, passThrough = true) }
        assertEquals(1, gate.requests)
    }

    @Test
    fun givesFocusBackWhenThePassThroughAppStopsOrTheCarDisconnects() {
        update(car = true, passThrough = true)
        update(car = true, passThrough = false)
        assertEquals(1, gate.abandons)
        assertFalse(proxy.holding)
        update(car = true, passThrough = true)
        assertEquals("playing again is a fresh reason to ask", 2, gate.requests)
        update(car = false, passThrough = true)
        assertEquals(2, gate.abandons)
    }

    @Test
    fun leavesFocusAloneAfterTheCarTakesItBack() {
        update(car = true, passThrough = true)
        now += FocusProxy.CONNECT_GRACE_MS // well into the drive
        // The driver switched the car to the radio: Android Auto took focus back from the helper.
        assertNull(lose())
        assertFalse(proxy.holding)
        repeat(3) { update(car = true, passThrough = true) }
        assertEquals("no tug of war with the car", 1, gate.requests)
        // Nothing to give back either: Android dropped the request when it was lost.
        update(car = true, passThrough = false)
        assertEquals(0, gate.abandons)
    }

    @Test
    fun asksOnceMoreWhenAndroidAutosOwnGrabLandsJustAfterConnecting() {
        update(car = true, passThrough = true)
        assertEquals(1, gate.requests)
        // Android Auto requests focus itself as the session starts, a moment after the helper.
        val retryAt = lose()
        assertEquals(now + FocusProxy.RETRY_DELAY_MS, retryAt)
        now = retryAt!!
        update(car = true, passThrough = true)
        assertEquals(2, gate.requests)
        assertTrue(proxy.holding)
        // Only once per session: a second loss right after is left alone.
        assertNull(lose())
        now += FocusProxy.RETRY_DELAY_MS
        update(car = true, passThrough = true)
        assertEquals(2, gate.requests)
    }

    @Test
    fun theRetryWaitsForAnotherAppToFinish() {
        update(car = true, passThrough = true)
        val retryAt = lose()!!
        now = retryAt
        // The driver started music in the meantime: it has the car, so no asking.
        update(car = true, passThrough = true, others = true)
        assertEquals(1, gate.requests)
        // When it stops, that's a fresh reason anyway.
        update(car = true, passThrough = true, others = false)
        assertEquals(2, gate.requests)
    }

    @Test
    fun aNewSessionAllowsAnotherRetry() {
        update(car = true, passThrough = true)
        now = lose()!!
        update(car = true, passThrough = true)
        update(car = false, passThrough = true)
        update(car = true, passThrough = true)
        val requestsBefore = gate.requests
        assertTrue(lose() != null)
        assertEquals(requestsBefore, gate.requests)
    }

    @Test
    fun steppingAsideForAnotherAppAndComingBackWhenItStops() {
        update(car = true, passThrough = true)
        now += FocusProxy.CONNECT_GRACE_MS
        // The user starts music: it takes focus from the helper and has the car now.
        lose()
        update(car = true, passThrough = true, others = true)
        assertEquals(1, gate.requests)
        // The music stops (or lets go of focus); the pass-through app is on its own again.
        update(car = true, passThrough = true, others = false)
        assertEquals(2, gate.requests)
        assertTrue(proxy.holding)
    }

    @Test
    fun speaksUpWhenConnectingPausedTheOtherApp() {
        // What happened on the razr fold: YouTube and YouTube Music playing over Bluetooth,
        // Android Auto connects and takes focus, YouTube Music pauses a moment later, and
        // YouTube is left playing into a silent car.
        update(car = true, passThrough = true, others = true)
        assertEquals(0, gate.requests)
        update(car = true, passThrough = true, others = false)
        assertEquals(1, gate.requests)
        assertTrue(proxy.holding)
    }

    @Test
    fun waitsForANavigationPromptToFinish() {
        // A prompt speaking counts as another app having the car: taking focus would cut it off.
        update(car = true, passThrough = true, others = true)
        assertEquals(0, gate.requests)
        update(car = true, passThrough = true, others = false)
        assertEquals(1, gate.requests)
    }

    @Test
    fun interruptionsComeBackOnTheirOwn() {
        update(car = true, passThrough = true)
        assertNull(lose(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)) // a navigation prompt
        assertFalse(proxy.holding)
        update(car = true, passThrough = true)
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, now)
        assertTrue(proxy.holding)
        assertEquals(1, gate.requests)
    }

    @Test
    fun aRefusalIsNotCountedAsHolding() {
        gate.result = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        update(car = true, passThrough = true)
        assertFalse(proxy.holding)
        // A later fresh reason tries again.
        update(car = true, passThrough = false)
        gate.result = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        update(car = true, passThrough = true)
        assertTrue(proxy.holding)
    }

    @Test
    fun aDelayedGrantCountsWhenItComes() {
        gate.result = AudioManager.AUDIOFOCUS_REQUEST_DELAYED // a call is on
        update(car = true, passThrough = true)
        assertFalse(proxy.holding)
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, now)
        assertTrue(proxy.holding)
        update(car = false, passThrough = true)
        assertEquals("a delayed request is abandoned like a granted one", 1, gate.abandons)
    }

    @Test
    fun switchedOffItDoesNothing() {
        proxy.enabled = false
        update(car = true, passThrough = true)
        assertEquals(0, gate.requests)
    }
}
