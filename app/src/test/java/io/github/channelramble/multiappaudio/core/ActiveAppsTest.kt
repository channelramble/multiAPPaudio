package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveAppsTest {

    private val packages = mapOf(10_234 to listOf("youtube"), 10_301 to listOf("spotify"), 10_050 to listOf(OWN))
    private val apps = ActiveApps({ uid -> packages[uid].orEmpty() }, OWN)

    private fun player(uid: Int, state: String, usage: String = "USAGE_MEDIA") =
        AudioDump.Player(piid = 1, uid = uid, pid = 1, state = state, usage = usage, sessionId = 9, muted = "")

    private fun listed(now: Long) = apps.list(now) { it }.map { it.pkg to it.state }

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
                player(10_301, "started", usage = "USAGE_NOTIFICATION"),
                player(10_050, "started"), // this app
            ),
            now = 0,
        )
        assertTrue(listed(0).isEmpty())
    }

    private companion object {
        const val OWN = "io.github.channelramble.multiappaudio"
    }
}
