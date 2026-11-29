package io.github.channelramble.multiappaudio.core

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private fun update(car: Boolean, passThrough: Boolean, others: Boolean = false) =
        proxy.update(car, passThrough, others)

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
    fun neverAsksWhileAnotherAppIsPlaying() {
        // Asking would take focus from that app and pause it; it already has the car's audio.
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
    fun leavesFocusAloneAfterLosingIt() {
        // The car switched to another source: Android Auto took focus back from the helper.
        update(car = true, passThrough = true)
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(proxy.holding)
        repeat(3) { update(car = true, passThrough = true) }
        assertEquals("no tug of war with the car", 1, gate.requests)
        // Nothing to give back either: Android dropped the request when it was lost.
        update(car = true, passThrough = false)
        assertEquals(0, gate.abandons)
    }

    @Test
    fun steppingAsideForAnotherAppAndComingBackWhenItStops() {
        update(car = true, passThrough = true)
        // The user starts music: it takes focus from the helper and has the car now.
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        update(car = true, passThrough = true, others = true)
        assertEquals(1, gate.requests)
        // The music stops; the pass-through app is on its own again.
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
    fun interruptionsComeBackOnTheirOwn() {
        update(car = true, passThrough = true)
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) // a navigation prompt
        assertFalse(proxy.holding)
        update(car = true, passThrough = true)
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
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
    fun switchedOffItDoesNothing() {
        proxy.enabled = false
        update(car = true, passThrough = true)
        assertEquals(0, gate.requests)
    }
}
