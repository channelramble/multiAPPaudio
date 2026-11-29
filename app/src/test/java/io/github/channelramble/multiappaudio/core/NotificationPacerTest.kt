package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.NotificationPacer.Companion.CONFIRM_MS
import io.github.channelramble.multiappaudio.core.NotificationPacer.Companion.DEBOUNCE_MS
import io.github.channelramble.multiappaudio.core.NotificationPacer.Companion.MIN_GAP_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPacerTest {

    private val pacer = NotificationPacer()
    private var now = 1_000_000L

    /** What the service does, on a fake clock: the update timer, the confirming timer, the posts. */
    private var state = "start"
    private var updateAt: Long? = null
    private var confirmAt: Long? = null
    private val posts = ArrayList<Pair<Long, String>>()

    /** The state changes (a tap on +); publishApps re-arms the update timer. */
    private fun change(to: String) {
        state = to
        updateAt = now + pacer.delayFor(now)
    }

    private fun post(confirm: Boolean) {
        if (!pacer.shouldPost(state, confirm)) return
        posts += now to state
        confirmAt = pacer.posted(state, now, confirm)
    }

    /** Lets [ms] pass, firing the timers as they come due. */
    private fun after(ms: Long) {
        val end = now + ms
        while (true) {
            val next = listOfNotNull(updateAt, confirmAt).filter { it <= end }.minOrNull() ?: break
            now = next
            if (updateAt == next) {
                updateAt = null
                post(confirm = false)
            } else {
                confirmAt = null
                post(confirm = true)
            }
        }
        now = end
    }

    @Test
    fun aChangeWaitsAMomentForTheNext() {
        change("YouTube 43%")
        after(DEBOUNCE_MS - 1)
        assertTrue(posts.isEmpty())
        after(1)
        assertEquals(listOf(now to "YouTube 43%"), posts)
    }

    @Test
    fun quickTapsPostAtMostFourASecondAndTheLastLevelLands() {
        // 1% steps, + tapped five times a second for two seconds: each tap used to be posted
        // 150 ms later, five a second, past the rate at which Android drops updates.
        for (level in 43..52) {
            change("YouTube $level%")
            after(200)
        }
        after(5_000)
        val times = posts.map { it.first }
        assertTrue("gaps ${times.zipWithNext { a, b -> b - a }}", times.zipWithNext().all { (a, b) -> b - a >= MIN_GAP_MS })
        assertEquals("YouTube 52%", posts.last().second)
        // ...and once more a second later, in case Android dropped one anyway.
        assertEquals(posts[posts.size - 2].second, posts.last().second)
        assertEquals(CONFIRM_MS, posts.last().first - posts[posts.size - 2].first)
    }

    @Test
    fun aLoneUpdateIsNotPostedTwice() {
        change("YouTube 43%")
        after(10_000)
        change("YouTube 44%")
        after(10_000)
        assertEquals(2, posts.size)
        assertNull(confirmAt)
    }

    @Test
    fun anUnchangedStateIsLeftAlone() {
        change("YouTube 43%")
        after(1_000)
        change("YouTube 43%") // a scan that found the same
        after(1_000)
        assertEquals(1, posts.size)
        assertFalse(pacer.shouldPost("YouTube 43%", confirm = false))
        assertTrue(pacer.shouldPost("YouTube 43%", confirm = true))
    }
}
