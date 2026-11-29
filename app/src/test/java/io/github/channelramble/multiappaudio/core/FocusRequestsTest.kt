package io.github.channelramble.multiappaudio.core

import android.media.AudioManager.AUDIOFOCUS_GAIN
import android.media.AudioManager.AUDIOFOCUS_LOSS
import android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED
import android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.CONNECT_GRACE_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.HOLD_AFTER_STOP_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.START_GAP_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusRequestsTest {

    /** AudioManager: hands out numbered requests and keeps each one's listener. */
    private class FakeAudio : FocusRequests.Audio {
        val listeners = ArrayList<(Int) -> Unit>()
        val abandoned = ArrayList<Int>()
        var result = AUDIOFOCUS_REQUEST_GRANTED

        override fun request(listener: (Int) -> Unit): Pair<Any, Int> {
            listeners += listener
            return listeners.size to result
        }

        override fun abandon(request: Any) {
            abandoned += request as Int
        }
    }

    private val audio = FakeAudio()
    private val heard = ArrayList<Int>()
    private val requests = FocusRequests(audio) { heard += it }

    @Test
    fun aNewRequestGivesTheOldOneBackFirst() {
        requests.request()
        requests.request()
        assertEquals(listOf(1), audio.abandoned)
        requests.abandon()
        assertEquals(listOf(1, 2), audio.abandoned)
        requests.abandon()
        assertEquals("nothing left to give back", listOf(1, 2), audio.abandoned)
    }

    @Test
    fun onlyTheCurrentRequestIsHeardFrom() {
        requests.request()
        requests.request()
        audio.listeners[0](AUDIOFOCUS_LOSS)
        assertTrue("a late loss for the first request", heard.isEmpty())
        audio.listeners[1](AUDIOFOCUS_LOSS)
        assertEquals(listOf(AUDIOFOCUS_LOSS), heard)
    }

    @Test
    fun aRequestGivenBackIsNotHeardFrom() {
        requests.request()
        requests.abandon()
        audio.listeners[0](AUDIOFOCUS_GAIN)
        assertTrue(heard.isEmpty())
    }

    @Test
    fun passesOnWhatAndroidAnswered() {
        audio.result = AUDIOFOCUS_REQUEST_FAILED
        assertEquals(AUDIOFOCUS_REQUEST_FAILED, requests.request())
        audio.result = AUDIOFOCUS_REQUEST_GRANTED
        assertEquals(AUDIOFOCUS_REQUEST_GRANTED, requests.request())
    }

    @Test
    fun aLateLossForAGivenBackRequestDoesNotStrandTheNewOne() {
        // The car helper gives focus back after YouTube stops; YouTube plays again and it asks
        // anew. A loss for the first request, queued before it was given back, then arrives.
        lateinit var helper: FocusProxy
        val gate = FocusRequests(audio) { change -> helper.onFocusChange(change, now) }
        helper = FocusProxy(gate, EventLog())
        fun update(playing: Boolean) = helper.update(FocusProxy.Inputs(car = true, passThroughPlaying = playing, othersHaveCar = false), now)

        update(playing = true)
        now += CONNECT_GRACE_MS + 1_000
        update(playing = false)
        now += HOLD_AFTER_STOP_MS
        update(playing = false)
        assertEquals("gave the first request back", listOf(1), audio.abandoned)
        now += START_GAP_MS
        update(playing = true)
        assertEquals(2, audio.listeners.size)
        audio.listeners[0](AUDIOFOCUS_LOSS)
        assertTrue("still holding the second request", helper.holding)
        update(playing = false)
        now += HOLD_AFTER_STOP_MS
        update(playing = false)
        assertEquals("and it can give that one back too", listOf(1, 2), audio.abandoned)
        assertFalse(helper.holding)
    }

    private var now = 1_000_000L
}
