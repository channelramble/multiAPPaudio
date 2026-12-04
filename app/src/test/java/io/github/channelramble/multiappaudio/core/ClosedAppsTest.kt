package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedAppsTest {

    private val closed = ClosedApps()
    private val uids = mapOf("music" to 10387, "video" to 10221, "radio" to 10300)
    private val none = emptySet<String>()

    /** Android's own processes, which are always there, and [apps]' (uid to pid). */
    private fun clients(vararg apps: Pair<Int, Int>, server: Int = 2439, system: List<Int> = listOf(3808, 4930, 5062, 5100)) =
        AudioDump.Clients(
            pids = (system + server + apps.map { it.second }).toSet(),
            uids = (listOf(1000, 1041) + apps.map { it.first }).toSet(),
            server = server,
        )

    private fun look(adjusted: Set<String>, clients: AudioDump.Clients, playing: Set<String> = none, sessions: Set<String>? = null) =
        closed.look(adjusted, uids::get, clients, playing, sessions)

    @Test
    fun anAppGoneFromTheListHasClosed() {
        assertEquals(none, look(setOf("music"), clients(10387 to 31079), playing = setOf("music")))
        // Paused: no player, still running.
        assertEquals(none, look(setOf("music"), clients(10387 to 31079)))
        assertEquals(setOf("music"), look(setOf("music"), clients()))
    }

    @Test
    fun onlyTheAppThatClosed() {
        val both = setOf("music", "video")
        assertEquals(none, look(both, clients(10387 to 31079, 10221 to 400)))
        assertEquals(setOf("video"), look(both, clients(10387 to 31079)))
    }

    @Test
    fun aLevelLeftFromBeforeTheHelperStartedGoesWhenItsAppIsNotRunning() {
        // The user's case: Apple Music closed long ago, still at 24%, and nothing lists it.
        assertEquals(setOf("music"), look(setOf("music"), clients(10221 to 400)))
    }

    @Test
    fun anotherProcessOfTheSameAppKeepsItRunning() {
        assertEquals(none, look(setOf("music"), clients(10387 to 31079, 10387 to 31502)))
        assertEquals(none, look(setOf("music"), clients(10387 to 31502)))
        assertEquals(setOf("music"), look(setOf("music"), clients()))
    }

    @Test
    fun theSameAppInAWorkProfileCountsAsRunning() {
        assertEquals(none, look(setOf("music"), clients(1010387 to 700)))
    }

    @Test
    fun aLevelSetOnAnAppNotYetSeenRunningWaitsUntilItIs() {
        look(setOf("video"), clients(10221 to 400))
        // Its row was in the panel (a paused media session) though it hasn't played in this process.
        assertTrue("asks for a look soon", closed.levelSet("music"))
        assertEquals(none, look(setOf("music", "video"), clients(10221 to 400)))
        // Seen running, then gone: now it has closed.
        assertEquals(none, look(setOf("music", "video"), clients(10221 to 400, 10387 to 31079)))
        assertEquals(setOf("music"), look(setOf("music", "video"), clients(10221 to 400)))
    }

    @Test
    fun anAppTurnedDownBeforeItEverPlayedHasClosedWhenItsMediaSessionIsGone() {
        look(setOf("video"), clients(10221 to 400))
        closed.levelSet("music")
        // Open and silent: it runs, and its media session shows it.
        assertEquals(none, look(setOf("music"), clients(10221 to 400), sessions = setOf("music")))
        // Swiped away without a sound: the session went with it.
        assertEquals(setOf("music"), look(setOf("music"), clients(10221 to 400), sessions = setOf("video")))
    }

    @Test
    fun withoutMediaSessionsToGoByItKeepsItsLevel() {
        look(setOf("video"), clients(10221 to 400))
        closed.levelSet("music")
        assertEquals(none, look(setOf("music"), clients(10221 to 400), sessions = null))
    }

    @Test
    fun aLevelSetOnARunningAppNeedsNoSecondLook() {
        look(setOf("music"), clients(10387 to 31079))
        assertFalse(closed.levelSet("music"))
        assertEquals(setOf("music"), look(setOf("music"), clients()))
    }

    @Test
    fun anAppThatPlaysWithoutBeingListedKeepsItsLevel() {
        // Its sound comes out of Android's media player service: the list never has it.
        assertEquals(none, look(setOf("radio"), clients(), playing = setOf("radio")))
        assertEquals(none, look(setOf("radio"), clients()))
        // Listed after all one day: from then on the list speaks for it.
        assertEquals(none, look(setOf("radio"), clients(10300 to 900)))
        assertEquals(setOf("radio"), look(setOf("radio"), clients()))
    }

    @Test
    fun aRestartedAudioServerProvesNothing() {
        val both = setOf("music", "video")
        assertEquals(none, look(both, clients(10387 to 31079, 10221 to 400)))
        // The list starts empty again; the apps join it as they next use audio.
        assertEquals(none, look(both, clients(server = 9001)))
        assertEquals(none, look(both, clients(10387 to 31079, server = 9001)))
        // Music was seen again and then left: closed. Video hasn't been seen since, and no
        // media session of its own proves nothing about an app that may be paused.
        assertEquals(setOf("music"), look(both, clients(server = 9001)))
        assertEquals(none, look(setOf("video"), clients(server = 9001), sessions = none))
    }

    @Test
    fun mostOfTheListGoneAtOnceIsARestartToo() {
        // A list that doesn't name the audio server's process.
        fun list(pids: Set<Int>, uids: Set<Int>) = AudioDump.Clients(pids, uids, server = null)
        assertEquals(none, look(setOf("music"), list(setOf(1, 2, 3, 4, 5, 31079), setOf(1000, 10387))))
        assertEquals(none, look(setOf("music"), list(setOf(1, 9), setOf(1000))))
        // One process leaving is an app closing.
        assertEquals(none, look(setOf("music"), list(setOf(1, 9, 31080), setOf(1000, 10387))))
        assertEquals(setOf("music"), look(setOf("music"), list(setOf(1, 9), setOf(1000))))
    }

    @Test
    fun withoutUidsOrWithoutTheAppNothingIsDecided() {
        assertEquals(none, look(setOf("music"), AudioDump.Clients(setOf(1, 2), uids = null)))
        assertEquals(none, look(setOf("not.installed"), clients()))
    }

    @Test
    fun anAppBackAt100IsForgotten() {
        look(setOf("video"), clients(10221 to 400))
        closed.levelSet("music")
        // Reset by hand, then turned down again while running: nothing left over from before.
        look(setOf("video"), clients(10221 to 400, 10387 to 31079))
        look(setOf("music", "video"), clients(10221 to 400, 10387 to 31079))
        assertEquals(setOf("music"), look(setOf("music", "video"), clients(10221 to 400)))
    }
}
