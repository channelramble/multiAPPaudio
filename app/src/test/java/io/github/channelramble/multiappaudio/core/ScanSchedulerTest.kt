package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.ScanScheduler.Companion.BUDGET
import io.github.channelramble.multiappaudio.core.ScanScheduler.Companion.MAX_DUE
import io.github.channelramble.multiappaudio.core.ScanScheduler.Companion.MAX_GAP_MS
import io.github.channelramble.multiappaudio.core.ScanScheduler.Companion.MIN_GAP_MS
import io.github.channelramble.multiappaudio.core.ScanScheduler.Companion.REFILL_MS
import io.github.channelramble.multiappaudio.core.ScanScheduler.Companion.SLOW_AFTER_MS
import io.github.channelramble.multiappaudio.core.ScanScheduler.Companion.SLOW_REFILL_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanSchedulerTest {

    /** elapsedRealtime. */
    private val t0 = 1_000_000L
    private var now = t0
    private val scans = ScanScheduler { now }

    /** How long each simulated dump takes. */
    private var dumpMs = 20L

    /** Whether each simulated scan finds a new session of an adjusted app. */
    private var findsNew = false

    /** Start times of the scans run so far, in ms after [t0]. */
    private val ran = ArrayList<Long>()

    /** Runs the scans that come due until [ms] after [t0], the way the service does. */
    private fun runUntil(ms: Long) {
        val end = t0 + ms
        while (true) {
            val at = scans.nextAt() ?: break
            if (at > end) break
            now = maxOf(now, at)
            assertTrue("a scan was due at $at", scans.start())
            ran += now - t0
            now += dumpMs
            scans.finished(dumpMs, findsNew)
        }
        now = maxOf(now, end)
    }

    /** An anonymous playback change every [everyMs] from now until [untilMs] after [t0]. */
    private fun events(everyMs: Long, untilMs: Long, vararg delaysMs: Long = longArrayOf(0)) {
        while (now - t0 < untilMs) {
            scans.request(*delaysMs)
            runUntil(now - t0 + everyMs)
        }
    }

    private fun scansBetween(fromMs: Long, toMs: Long) = ran.count { it in fromMs until toMs }

    @Test
    fun aRequestKeepsEachOfItsTimes() {
        // The old merge check let 300 ms cover 550, 900 cover 1400 and 2000 cover 3000, so the
        // last look after a session cue came a second early.
        scans.request(*SESSION)
        runUntil(10_000)
        assertEquals(SESSION.toList(), ran)
    }

    @Test
    fun aPlayerThatJustStartedDoesntWaitOutTheLastScansGap() {
        // A slow dump (200 ms, as on a Pixel 10 Pro Fold while music starts) ends, and a player
        // starts right after: its scan used to wait 400 ms more, with the player at full volume.
        dumpMs = 200
        scans.request(0)
        runUntil(250)
        assertEquals(listOf(0L), ran)
        scans.request(0, urgent = true)
        assertEquals(now, scans.nextAt())
        runUntil(450)
        assertEquals(listOf(0L, 250L), ran)
        // Once only: the scan after that keeps its distance again.
        scans.request(0)
        assertEquals(t0 + 450 + 400, scans.nextAt())
    }

    @Test
    fun anUrgentScanStillWaitsForTheOneThatIsRunning() {
        dumpMs = 200
        scans.request(0)
        assertTrue(scans.start())
        now += 50
        scans.request(0, urgent = true)
        assertNull("never two dumps at once", scans.nextAt())
        now += 150
        scans.finished(200)
        assertTrue("but right after it", scans.nextAt()!! <= now)
    }

    @Test
    fun urgencyDoesntOutrunTheBudget() {
        dumpMs = 1
        repeat(BUDGET) {
            scans.request(0, urgent = true)
            runUntil(now - t0)
        }
        val used = ran.size
        scans.request(0, urgent = true)
        runUntil(now - t0 + 10)
        assertEquals("out of budget: it waits like any other", used, ran.size)
    }

    @Test
    fun aBurstOfEventsSharesOneSchedule() {
        scans.request(*PLAYBACK)
        now += 10
        scans.request(*PLAYBACK)
        now += 10
        scans.request(*PLAYBACK)
        runUntil(5_000)
        assertEquals(listOf(20L, 120L, 400L, 1_200L), ran)
    }

    @Test
    fun aLaterEventAddsOnlyWhatIsNotCoveredYet() {
        scans.request(*PLAYBACK)
        runUntil(300)
        // 420 is close enough to the 400 still due, and 1500 to the 1200; 300 and 700 aren't.
        scans.request(*PLAYBACK)
        runUntil(5_000)
        assertEquals(listOf(0L, 120L, 300L, 400L, 700L, 1_200L), ran)
    }

    @Test
    fun aRequestDuringAScanGetsItsOwnScan() {
        scans.request(0)
        assertTrue(scans.start())
        now += 5
        // That scan may have read the players before whatever this is about happened.
        scans.request(0)
        assertNull("one scan at a time", scans.nextAt())
        assertTrue(scans.isRunning)
        now += 15
        scans.finished(20)
        assertEquals(now + MIN_GAP_MS, scans.nextAt())
    }

    @Test
    fun scansWaitTwiceTheLastDumpAfterItEnds() {
        dumpMs = 600
        scans.request(0, 100, 200)
        runUntil(10_000)
        // The dump ended at 600; the next starts 1200 later and covers both scans due by then.
        assertEquals(listOf(0L, 1_800L), ran)
    }

    @Test
    fun quickDumpsAreStillSpacedALittle() {
        dumpMs = 5
        scans.request(0, 1, 2, 3)
        runUntil(1_000)
        assertEquals(listOf(0L, 5 + MIN_GAP_MS), ran)
    }

    @Test
    fun aHungDumpDelaysTheNextScanOnlySoMuch() {
        dumpMs = 30_000
        scans.request(0, 100)
        runUntil(100_000)
        assertEquals(listOf(0L, 30_000 + MAX_GAP_MS), ran)
    }

    @Test
    fun slowDumpsAreSpacedByTheirTimeEvenWhenThrottled() {
        // Use the budget up, then let dumps get slow: twice their time beats the refill time.
        events(everyMs = 100, untilMs = 10_000)
        dumpMs = 600
        val from = ran.size
        events(everyMs = 100, untilMs = 30_000)
        val starts = ran.drop(from)
        assertTrue(starts.size > 5)
        starts.zipWithNext().forEach { (a, b) -> assertTrue("$a then $b", b - (a + 600) >= 2 * 600) }
    }

    @Test
    fun aStreamOfEventsIsHeldToTheBudget() {
        events(everyMs = 200, untilMs = 30_000)
        // The budget's worth back to back, then one per refill.
        val first = ran.take(BUDGET)
        assertTrue("the first ones run as asked: $first", first.zipWithNext().all { (a, b) -> b - a == 200L })
        val steady = scansBetween(20_000, 30_000)
        assertTrue("$steady scans in 10 s", steady in (10_000 / REFILL_MS - 1)..(10_000 / REFILL_MS + 1))
        assertFalse(scans.isSlowedDown)
    }

    @Test
    fun aStreamThatNeverStopsSlowsScansDown() {
        events(everyMs = 200, untilMs = 5 * 60_000)
        assertTrue(scans.isSlowedDown)
        assertTrue("about 80 a minute at first", scansBetween(0, 60_000) > 70)
        val late = scansBetween(3 * 60_000, 4 * 60_000)
        val expected = 60_000 / SLOW_REFILL_MS
        assertTrue("$late scans in the 4th minute", late in (expected - 1)..(expected + 1))
    }

    @Test
    fun noSlowdownWhileTheScansKeepFindingNewSessions() {
        // An adjusted app is making the new players itself: each needs its level quickly.
        findsNew = true
        events(everyMs = 200, untilMs = 5 * 60_000)
        assertFalse(scans.isSlowedDown)
        assertTrue(scansBetween(3 * 60_000, 4 * 60_000) > 70)
    }

    @Test
    fun aScanThatFindsANewSessionEndsTheSlowdown() {
        events(everyMs = 200, untilMs = SLOW_AFTER_MS + 30_000)
        assertTrue(scans.isSlowedDown)
        findsNew = true
        events(everyMs = 200, untilMs = SLOW_AFTER_MS + 50_000)
        assertFalse(scans.isSlowedDown)
        val gaps = ran.zipWithNext { a, b -> b - a }.takeLast(5)
        assertTrue("back to one per refill: $gaps", gaps.all { it <= REFILL_MS + dumpMs + 1 })
    }

    @Test
    fun anImportantRequestEndsTheSlowdown() {
        events(everyMs = 200, untilMs = SLOW_AFTER_MS + 30_000)
        assertTrue(scans.isSlowedDown)
        val last = ran.last()
        val askedAt = now - t0
        // An adjusted app's media session is getting ready to play.
        scans.request(*SESSION, important = true)
        assertFalse(scans.isSlowedDown)
        runUntil(askedAt + 3_000)
        // One refill after the last scan at most, not the slow one.
        val next = ran.first { it > last }
        assertTrue("asked at $askedAt, last scan at $last, next at $next", next <= maxOf(askedAt, last + dumpMs + REFILL_MS))
    }

    @Test
    fun theSlowdownEndsOnceThingsCalmDown() {
        events(everyMs = 200, untilMs = SLOW_AFTER_MS + 30_000)
        assertTrue(scans.isSlowedDown)
        runUntil(SLOW_AFTER_MS + 50_000)
        assertFalse(scans.isSlowedDown)
        // A new burst runs as asked again, as far as the budget earned back goes.
        val from = ran.size
        scans.request(*PLAYBACK)
        runUntil(SLOW_AFTER_MS + 60_000)
        assertEquals(PLAYBACK.map { SLOW_AFTER_MS + 50_000 + it }.take(2), ran.drop(from).take(2))
    }

    @Test
    fun theQueueIsBounded() {
        scans.request(*LongArray(MAX_DUE + 10) { it * 10_000L })
        runUntil(10 * 60_000)
        assertEquals("the latest were dropped", (0 until MAX_DUE).map { it * 10_000L }, ran)
    }

    @Test
    fun nothingDueNothingToDo() {
        assertNull(scans.nextAt())
        assertFalse(scans.start())
        assertFalse(scans.hasDue)
        assertNull(scans.lastEndAt)
        scans.request(500)
        assertTrue(scans.hasDue)
        assertFalse("not due yet", scans.start())
        now += 500
        assertTrue(scans.start())
        scans.finished(10)
        assertEquals(now, scans.lastEndAt)
        assertFalse(scans.hasDue)
    }

    private companion object {
        /** The service's schedules, as of writing. */
        val PLAYBACK = longArrayOf(0, 120, 400, 1_200)
        val SESSION = longArrayOf(0, 120, 300, 550, 900, 1_400, 2_000, 3_000)
    }
}
