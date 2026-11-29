package io.github.channelramble.multiappaudio.core

import android.media.AudioManager
import android.media.session.PlaybackState.STATE_BUFFERING
import android.media.session.PlaybackState.STATE_NONE
import android.media.session.PlaybackState.STATE_PAUSED
import android.media.session.PlaybackState.STATE_PLAYING
import android.media.session.PlaybackState.STATE_STOPPED
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.CONNECT_GRACE_MS
import io.github.channelramble.multiappaudio.core.FocusProxy.Companion.SETTLE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionWatcherTest {

    private class FakeSession(override val key: Any, override val packageName: String, var now: Int) : SessionWatcher.Session {
        override val state: Int get() = now
        var events: SessionWatcher.Events? = null
        var plays = 0
        var pauses = 0

        override fun watch(events: SessionWatcher.Events) {
            this.events = events
        }

        override fun unwatch() {
            events = null
        }

        override fun play() {
            plays++
        }

        override fun pause() {
            pauses++
        }

        /** The app's session changes state, as MediaController reports it. */
        fun goes(state: Int) {
            now = state
            events?.onState(state)
        }
    }

    private class FakeSource : SessionWatcher.Source {
        var found: List<SessionWatcher.Session> = emptyList()
        var allowed = true
        var onChange: ((List<SessionWatcher.Session>) -> Unit)? = null

        override fun start(onChange: (List<SessionWatcher.Session>) -> Unit): List<SessionWatcher.Session> {
            if (!allowed) throw SecurityException("no notification access")
            this.onChange = onChange
            return found
        }

        override fun stop() {
            onChange = null
        }

        /** MediaSessionManager delivers a new list of active sessions. */
        fun publish(vararg sessions: SessionWatcher.Session) = onChange?.invoke(sessions.toList())
    }

    private val source = FakeSource()
    private val changes = ArrayList<String>()
    private val cues = ArrayList<String>()
    private var lists = 0

    /** Extra wiring for a test, run after each report (the service runs the car helper there). */
    private var onReport: () -> Unit = {}

    private val watcher = SessionWatcher(
        source, EventLog(),
        object : SessionWatcher.Listener {
            override fun onStateChanged(pkg: String, old: Int, new: Int) {
                changes += "$pkg ${SessionWatcher.stateName(old)}->${SessionWatcher.stateName(new)}"
                onReport()
            }

            override fun onActivity(pkg: String) {
                cues += pkg
            }

            override fun onSessionsChanged() {
                lists++
                onReport()
            }
        },
        clock = { 0L },
    )

    private fun session(pkg: String, state: Int, key: String = pkg) = FakeSession(key, pkg, state)

    @Test
    fun aSessionFoundPlayingIsReportedAsAStart() {
        // The list comes late, behind whatever the service thread was doing: by then the video
        // plays, and no change of state will ever say so.
        watcher.start()
        source.publish(session(YT, STATE_PLAYING))
        assertEquals(listOf("$YT NONE->PLAYING"), changes)
        assertEquals(listOf(YT), cues)
        assertEquals(setOf(YT), watcher.playingPackages())
    }

    @Test
    fun theSessionsFoundAtStartAreReportedToo() {
        source.found = listOf(session(YT, STATE_PLAYING), session(YTM, STATE_PAUSED), session(SPOTIFY, STATE_NONE))
        assertTrue(watcher.start())
        assertEquals(listOf("$YT NONE->PLAYING", "$YTM NONE->PAUSED"), changes)
        assertEquals(1, lists)
    }

    @Test
    fun aSessionFoundBufferingIsReportedOnceItPlays() {
        watcher.start()
        val yt = session(YT, STATE_BUFFERING)
        source.publish(yt)
        assertTrue(changes.isEmpty())
        yt.goes(STATE_PLAYING)
        assertEquals(listOf("$YT BUFFERING->PLAYING"), changes)
    }

    @Test
    fun aSessionReplacedWhilePlayingIsNoChange() {
        watcher.start()
        val old = session(YT, STATE_PLAYING, key = "yt-1")
        source.publish(old)
        changes.clear()
        // The old one goes and a new one plays on, in one list: the app never stopped.
        source.publish(session(YT, STATE_PLAYING, key = "yt-2"))
        assertTrue(changes.isEmpty())
        assertEquals(setOf(YT), watcher.playingPackages())
        assertNull("the old session isn't watched any more", old.events)
    }

    @Test
    fun aSessionGoneWhilePlayingStops() {
        watcher.start()
        source.publish(session(YT, STATE_PLAYING))
        source.publish()
        assertEquals(listOf("$YT NONE->PLAYING", "$YT PLAYING->NONE"), changes)
        assertTrue(watcher.playingPackages().isEmpty())
    }

    @Test
    fun anAppPlaysWhileAnyOfItsSessionsPlays() {
        watcher.start()
        val tab1 = session(CHROME, STATE_PLAYING, key = "tab-1")
        val tab2 = session(CHROME, STATE_PAUSED, key = "tab-2")
        source.publish(tab1, tab2)
        assertEquals(listOf("$CHROME NONE->PLAYING"), changes)
        tab2.goes(STATE_PLAYING)
        tab1.goes(STATE_PAUSED)
        assertEquals("one of its sessions plays on", 1, changes.size)
        tab2.goes(STATE_PAUSED)
        assertEquals(listOf("$CHROME NONE->PLAYING", "$CHROME PLAYING->PAUSED"), changes)
        assertEquals(STATE_PAUSED, watcher.stateOf(CHROME))
    }

    @Test
    fun aBlipIsNotAnInterruptionButIsACue() {
        watcher.start()
        val yt = session(YT, STATE_PLAYING)
        source.publish(yt)
        changes.clear()
        cues.clear()
        yt.goes(STATE_BUFFERING)
        yt.goes(STATE_PLAYING)
        assertTrue(changes.isEmpty())
        assertEquals(listOf(YT, YT), cues)
    }

    @Test
    fun onlyANewTrackIsACue() {
        watcher.start()
        val radio = session(SPOTIFY, STATE_PLAYING)
        source.publish(radio)
        cues.clear()
        radio.events!!.onMetadata("id|Song A|180000")
        radio.events!!.onMetadata("id|Song A|180000") // a live stream sending the same again
        radio.events!!.onMetadata("id|Song B|200000")
        assertEquals(listOf(SPOTIFY, SPOTIFY), cues)
    }

    @Test
    fun aSessionThatIsGoneSaysNothingMore() {
        watcher.start()
        val yt = session(YT, STATE_PLAYING)
        source.publish(yt)
        val late = yt.events!!
        source.publish()
        changes.clear()
        cues.clear()
        late.onState(STATE_PAUSED)
        late.onMetadata("x")
        assertTrue(changes.isEmpty())
        assertTrue(cues.isEmpty())
    }

    @Test
    fun stoppingDropsEverythingAndIgnoresALateList() {
        watcher.start()
        val yt = session(YT, STATE_PLAYING)
        source.publish(yt)
        val deliver = source.onChange!!
        watcher.stop()
        assertFalse(watcher.isRunning)
        assertNull(yt.events)
        assertTrue(watcher.playingPackages().isEmpty())
        changes.clear()
        deliver(listOf(session(YTM, STATE_PLAYING)))
        assertTrue(changes.isEmpty())
        assertTrue(watcher.playingPackages().isEmpty())
    }

    @Test
    fun withoutNotificationAccessItDoesNotStart() {
        source.allowed = false
        assertFalse(watcher.start())
        assertFalse(watcher.isRunning)
    }

    @Test
    fun playsAndPausesTheSessionThatLastPlayed() {
        watcher.start()
        val yt = session(YT, STATE_PLAYING)
        source.publish(yt)
        assertTrue(watcher.pause(YT, "test"))
        assertTrue(watcher.play(YT, "test"))
        assertEquals(1, yt.pauses)
        assertEquals(1, yt.plays)
        assertFalse(watcher.play(YTM, "test"))
    }

    // ------------------------------------------------------------------ wired into the car helper

    private class FakeGate : FocusProxy.Gate {
        var requests = 0
        var abandons = 0

        override fun request(): Int {
            requests++
            return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        override fun abandon() {
            abandons++
        }
    }

    private val gate = FakeGate()
    private val proxy = FocusProxy(gate, EventLog())
    private var now = 1_000_000L

    /** What AudioControlService.updateProxy feeds the helper, from the sessions alone (no scans). */
    private fun updateProxy(): Long? {
        val playing = watcher.playingPackages()
        return proxy.update(FocusProxy.Inputs(car = true, passThroughPlaying = YT in playing, othersHaveCar = (playing - YT).isNotEmpty()), now)
    }

    /** Android Auto connected a while ago, nothing playing, the watcher running and wired up. */
    private fun inTheCar() {
        onReport = { updateProxy() }
        watcher.start()
        updateProxy()
        now += CONNECT_GRACE_MS + 1_000
    }

    @Test
    fun aPassThroughAppFoundPlayingInTheCarGetsTheCarHelper() {
        inTheCar()
        source.publish(session(YT, STATE_PLAYING))
        assertEquals("the car is asked for YouTube", 1, gate.requests)
        assertTrue(proxy.holding)
    }

    @Test
    fun anotherAppFoundPlayingHasTheCarUntilItPauses() {
        inTheCar()
        val yt = session(YT, STATE_PLAYING)
        source.publish(yt)
        assertEquals(1, gate.requests)
        now += 60_000
        // YouTube Music starts: its session is found already playing, and its own focus request
        // takes the car from the helper.
        val ytm = session(YTM, STATE_PLAYING)
        source.publish(yt, ytm)
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, now)
        updateProxy()
        assertEquals("YouTube Music has the car", 1, gate.requests)
        now += 60_000
        ytm.goes(STATE_PAUSED)
        // Without the report of it playing, its pause was no reason, and YouTube stayed unheard.
        now += SETTLE_MS
        updateProxy()
        assertEquals("the car is asked for YouTube again", 2, gate.requests)
    }

    @Test
    fun aReplacedSessionDoesNotSendTheCarAway() {
        inTheCar()
        source.publish(session(YT, STATE_PLAYING, key = "yt-1"))
        now += 60_000
        source.publish(session(YT, STATE_PLAYING, key = "yt-2"))
        now += 60_000
        updateProxy()
        assertEquals(1, gate.requests)
        assertEquals(0, gate.abandons)
        assertTrue(proxy.holding)
    }

    private companion object {
        const val YT = "com.google.android.youtube"
        const val YTM = "com.google.android.apps.youtube.music"
        const val SPOTIFY = "com.spotify.music"
        const val CHROME = "com.android.chrome"
    }
}
