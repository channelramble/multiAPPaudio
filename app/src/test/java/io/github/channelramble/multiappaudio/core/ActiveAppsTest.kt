package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveAppsTest {

    private val packages = mapOf(
        10_234 to listOf("youtube"), 10_301 to listOf("spotify"), 10_050 to listOf(OWN),
        1_000 to listOf("android"), OTHER_USER_SYSTEM_UID to listOf("android"),
    )
    private val apps = ActiveApps({ uid -> packages[uid].orEmpty() }, OWN)

    private fun player(uid: Int, state: String, usage: String = "USAGE_MEDIA", muted: String = "none") =
        AudioDump.Player(piid = 1, uid = uid, pid = 1, state = state, usage = usage, sessionId = 9, muted = muted)

    private fun listed(now: Long) = apps.list(now) { it }.map { it.pkg to it.state }

    private fun mutedApps(now: Long) = apps.list(now) { it }.filter { it.muted }.map { it.pkg }

    @Test
    fun listsWhatIsPlayingInNameOrder() {
        apps.update(listOf(player(10_234, "started"), player(10_301, "started")), now = 0)
        assertEquals(
            listOf("spotify" to ActiveApps.State.PLAYING, "youtube" to ActiveApps.State.PLAYING),
            listed(0),
        )
    }

    @Test
    fun anAppThatStopsLingersBriefly() {
        apps.update(listOf(player(10_234, "started")), now = 0)
        apps.update(listOf(player(10_234, "paused")), now = 1_000)
        assertEquals(listOf("youtube" to ActiveApps.State.PAUSED), listed(1_000))
        assertEquals(6_000L, apps.nextExpiry())
        assertEquals(listOf("youtube" to ActiveApps.State.PAUSED), listed(5_999))
        assertTrue(listed(6_000).isEmpty())
        assertNull(apps.nextExpiry())
    }

    @Test
    fun leavesOutSystemSoundsNotificationsAndItself() {
        apps.update(
            listOf(
                player(1_000, "started"), // system uid
                player(OTHER_USER_SYSTEM_UID, "started"), // another user's system uid
                player(10_301, "started", usage = "USAGE_NOTIFICATION"),
                player(10_301, "started", usage = "USAGE_NOTIFICATION_RINGTONE"),
                player(10_301, "started", usage = "USAGE_ALARM"),
                player(10_301, "started", usage = "USAGE_VOICE_COMMUNICATION"),
                player(10_050, "started"), // this app
            ),
            now = 0,
        )
        assertTrue(listed(0).isEmpty())
    }

    @Test
    fun listsAnAppWhoseUsageTheDumpCouldNotRead() {
        apps.update(listOf(player(10_234, "started", usage = "USAGE_-1"), player(10_301, "started", usage = "?")), now = 0)
        assertEquals(listOf("spotify", "youtube"), listed(0).map { it.first })
    }

    @Test
    fun marksAppsAndroidMutes() {
        apps.update(
            listOf(
                player(10_234, "started", muted = "opPlayAudio"), // the Mute apps command
                player(10_301, "started", muted = "streamVolume portVolume"), // just the media volume at 0
            ),
            now = 0,
        )
        assertEquals(listOf("youtube"), mutedApps(0))
        assertEquals(listOf("spotify" to ActiveApps.State.PLAYING, "youtube" to ActiveApps.State.PLAYING), listed(0))
    }

    @Test
    fun anAppIsMutedOnlyIfNothingItPlaysIsHeard() {
        apps.update(listOf(player(10_234, "started", muted = "appOps"), player(10_234, "paused")), now = 0)
        assertTrue(mutedApps(0).isEmpty())
        apps.update(listOf(player(10_234, "started", muted = "appOps"), player(10_234, "idle")), now = 1_000)
        assertEquals("an idle player hasn't been muted yet", listOf("youtube"), mutedApps(1_000))
    }

    @Test
    fun anAppThatStopsIsNoLongerShownMuted() {
        apps.update(listOf(player(10_234, "started", muted = "opPlayAudio")), now = 0)
        apps.update(emptyList(), now = 1_000)
        assertFalse(apps.list(1_000) { it }.single().muted)
    }

    @Test
    fun asksForEachNameOncePerList() {
        // A name can change between two asks (AppLabels.clear after an update), and a sort that
        // asked again mid-way could get two answers for one app.
        val three = ActiveApps({ uid -> listOf("app$uid") }, OWN)
        three.update(listOf(player(10_003, "started"), player(10_001, "started"), player(10_002, "started")), now = 0)
        val asked = ArrayList<String>()
        val expected = listOf("app10001", "app10002", "app10003")
        assertEquals(expected, three.list(0) { asked += it; it }.map { it.pkg })
        assertEquals(expected, asked.sorted())
    }

    @Test
    fun looksUpEachUidOncePerUpdate() {
        var lookups = 0
        val counting = ActiveApps({ uid -> lookups++; packages[uid].orEmpty() }, OWN)
        counting.update(List(10) { player(10_234, "started") }, now = 0)
        assertEquals(1, lookups)
    }

    private companion object {
        const val OWN = "io.github.channelramble.multiappaudio"
        const val OTHER_USER_SYSTEM_UID = 10 * 100_000 + 1_000
    }

    @Test
    fun anAppHeldInTheListStaysAsPausedUntilItPlaysAgain() {
        val apps = ActiveApps({ uid -> listOf("app$uid") }, "own")
        fun player(state: String) = AudioDump.Player(piid = 1, uid = 10001, pid = 50, state = state, usage = "USAGE_MEDIA", sessionId = 7, muted = "")
        apps.update(listOf(player("started")), now = 0)
        apps.update(listOf(player("paused")), now = 1_000)
        // Long after it would have dropped off: still there for the one who paused it.
        assertEquals(emptyList<ActiveApps.App>(), apps.list(60_000) { it })
        assertEquals(listOf(ActiveApps.App("app10001", ActiveApps.State.PAUSED)), apps.list(60_000, setOf("app10001")) { it })
        // Without a player at all, the same.
        apps.update(emptyList(), now = 61_000)
        assertEquals(listOf(ActiveApps.App("app10001", ActiveApps.State.PAUSED)), apps.list(120_000, setOf("app10001")) { it })
        apps.update(listOf(player("started")), now = 121_000)
        assertEquals(listOf(ActiveApps.App("app10001", ActiveApps.State.PLAYING)), apps.list(121_000, setOf("app10001")) { it })
    }
}
