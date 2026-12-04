package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedAppsTest {

    private val closed = ClosedApps()
    private val uids = mapOf("music" to 10387, "video" to 10221, "radio" to 10300, "browser" to 10150)
    private val none = emptySet<String>()

    /** Android's own processes, which are always there, and [apps]' (uid to pid). */
    private fun clients(vararg apps: Pair<Int, Int>, server: Int? = 2439, system: List<Int> = listOf(3808, 4930, 5062, 5100)) =
        AudioDump.Clients(
            pids = (system + listOfNotNull(server) + apps.map { it.second }).toSet(),
            byUid = mapOf(1000 to system.toSet()) + (server?.let { mapOf(1041 to setOf(it)) } ?: emptyMap()) +
                apps.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() },
            server = server,
        )

    /** A look with no media sessions to go by unless [sessions] says which apps have one. */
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
        assertEquals(setOf("music"), ClosedApps().look(setOf("music"), uids::get, clients(10221 to 400), none, setOf("video")))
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

    // ------------------------------------------------------------------ closed and opened again

    @Test
    fun anAppClosedAndOpenedAgainBetweenTwoLooksHasClosed() {
        assertEquals(none, look(setOf("music"), clients(10387 to 31079)))
        assertFalse(closed.isNewProcess("music", 31079))
        // Playing again, from another process: worth a look right away.
        assertTrue(closed.isNewProcess("music", 32100))
        assertEquals(setOf("music"), look(setOf("music"), clients(10387 to 32100), playing = setOf("music")))
    }

    @Test
    fun aSecondProcessBesideTheFirstIsTheSameRun() {
        assertEquals(none, look(setOf("music"), clients(10387 to 31079)))
        assertTrue(closed.isNewProcess("music", 31502))
        assertEquals(none, look(setOf("music"), clients(10387 to 31079, 10387 to 31502)))
        assertFalse(closed.isNewProcess("music", 31502))
        // The first one goes, the second stays: still the same run.
        assertEquals(none, look(setOf("music"), clients(10387 to 31502)))
    }

    @Test
    fun anAppNotLookedAtYetHasNoNewProcesses() {
        assertFalse(closed.isNewProcess("music", 31079))
    }

    @Test
    fun anAppThatReplacesItsAudioProcessKeepsItsLevelWhileItsMediaSessionStays() {
        // A browser: each video's sound may come from a new helper process, and the old one goes.
        val on = setOf("browser")
        assertEquals(none, look(on, clients(10150 to 500), playing = on, sessions = on))
        assertEquals(none, look(on, clients(10150 to 777), playing = on, sessions = on))
        // The helper process gone between videos, the tab still there.
        assertEquals(none, look(on, clients(), sessions = on))
        assertEquals(none, look(on, clients(10150 to 888), playing = on, sessions = on))
    }

    @Test
    fun withItsMediaSessionGoneInBetweenNewProcessesMeanItClosed() {
        val on = setOf("music")
        assertEquals(none, look(on, clients(10387 to 31079), sessions = on))
        closed.sessionEnded("music")
        // The first look after comes too early: the old process is still dying.
        assertEquals(none, look(on, clients(10387 to 31079), sessions = none))
        // Opened again and playing, with a media session, a few seconds later.
        assertEquals(on, look(on, clients(10387 to 32100), playing = on, sessions = on))
    }

    @Test
    fun aMediaSessionOnlyVouchesForAnAppThatHadItAllAlong() {
        // No player, no media session, killed without a sign; opened again with a session
        // before the next look. Nothing says it's the same run.
        val on = setOf("music")
        assertEquals(none, look(on, clients(10387 to 31079), sessions = none))
        assertEquals(on, look(on, clients(10387 to 32100), playing = on, sessions = on))
    }

    @Test
    fun aMediaSessionThatComesBackInTheSameProcessIsNotAClosing() {
        val on = setOf("music")
        assertEquals(none, look(on, clients(10387 to 31079), sessions = on))
        closed.sessionEnded("music")
        assertEquals(none, look(on, clients(10387 to 31079), sessions = on))
        // Much later it replaces a process of its own, its session still there.
        assertEquals(none, look(on, clients(10387 to 31080), sessions = on))
    }

    // ------------------------------------------------------------------ media sessions

    @Test
    fun anAppWithAMediaSessionRunsEvenIfItNeverPlayed() {
        // Open, turned down in the panel, silent so far: nothing in the list, but it runs.
        closed.levelSet("music")
        assertEquals(none, look(setOf("music"), clients(), sessions = setOf("music")))
        // Swiped away without a sound: the session went with it.
        assertEquals(setOf("music"), look(setOf("music"), clients(), sessions = none))
    }

    @Test
    fun aPausedAppWithAMediaSessionKeepsItsLevelThoughItsAudioProcessIsGone() {
        assertEquals(none, look(setOf("browser"), clients(10150 to 500), sessions = setOf("browser")))
        assertEquals(none, look(setOf("browser"), clients(), sessions = setOf("browser")))
        assertEquals(setOf("browser"), look(setOf("browser"), clients(), sessions = none))
    }

    // ------------------------------------------------------------------ a level set just now

    @Test
    fun aLevelSetJustNowIsNotUndoneByWhatClosedBefore() {
        assertEquals(none, look(setOf("music"), clients(10387 to 31079)))
        // Closed, opened again (not noticed yet), and the user sets a new level in the new run.
        closed.levelSet("music")
        assertFalse(closed.isNewProcess("music", 32100))
        assertEquals(none, look(setOf("music"), clients(10387 to 32100), playing = setOf("music")))
        // From here on it's that run that counts.
        assertEquals(setOf("music"), look(setOf("music"), clients()))
    }

    @Test
    fun aLevelSetWithNothingToGoByWaitsUntilTheAppIsSeen() {
        // No notification access: no media sessions. The app isn't in the list yet.
        closed.levelSet("music")
        assertEquals(none, look(setOf("music"), clients(), sessions = null))
        assertEquals(none, look(setOf("music"), clients(10387 to 31079), sessions = null))
        assertEquals(setOf("music"), look(setOf("music"), clients(), sessions = null))
    }

    @Test
    fun anAppBackAt100StartsFromNothing() {
        assertEquals(none, look(setOf("music"), clients(10387 to 31079)))
        // Reset by hand: no level, nothing to watch.
        closed.keep(none)
        assertFalse("its old process is forgotten", closed.isNewProcess("music", 32100))
        // Much later it runs again, in another process, and gets a level: not a closing.
        closed.keep(setOf("music"))
        closed.levelSet("music")
        assertEquals(none, look(setOf("music"), clients(10387 to 32100), playing = setOf("music")))
    }

    // ------------------------------------------------------------------ what the list can't tell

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
    fun afterARestartAMediaSessionThatGoesLaterProvesNothingEither() {
        val on = setOf("music")
        assertEquals(none, look(on, clients(10387 to 31079), sessions = on))
        // The audio server restarts while the app is paused; it has its session still.
        assertEquals(none, look(on, clients(server = 9001), sessions = on))
        // It drops the session and stays open: missing from the list means nothing yet.
        assertEquals(none, look(on, clients(server = 9001), sessions = none))
        // It plays again (seen in the list), then really closes.
        assertEquals(none, look(on, clients(10387 to 31079, server = 9001), playing = on, sessions = none))
        assertEquals(on, look(on, clients(server = 9001), sessions = none))
    }

    @Test
    fun manyAppsClosingAtOnceIsNoRestartWhileTheAudioServerIsTheSame() {
        // After a night asleep most of the list has changed, the audio server hasn't.
        assertEquals(none, look(setOf("music"), clients(10387 to 31079, system = listOf(1, 2, 3, 4, 5, 6))))
        assertEquals(setOf("music"), look(setOf("music"), clients(system = listOf(1, 7, 8))))
    }

    @Test
    fun whereTheListDoesNotNameTheAudioServerMostOfItGoneAtOnceIsARestart() {
        assertEquals(none, look(setOf("music"), clients(10387 to 31079, server = null, system = listOf(1, 2, 3, 4, 5))))
        assertEquals(none, look(setOf("music"), clients(server = null, system = listOf(1, 9))))
        // Back in the list, in the same process as before: it never closed.
        assertEquals(none, look(setOf("music"), clients(10387 to 31079, server = null, system = listOf(1, 9))))
        // One process leaving is an app closing.
        assertEquals(setOf("music"), look(setOf("music"), clients(server = null, system = listOf(1, 9))))
    }

    @Test
    fun withoutUidsOrWithoutTheAppNothingIsDecided() {
        assertEquals(none, look(setOf("music"), AudioDump.Clients(setOf(1, 2), byUid = null)))
        assertEquals(none, look(setOf("not.installed"), clients()))
    }
}
