package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.CarWatcher.Companion.ACTION_CAR_CONNECTION_UPDATED
import io.github.channelramble.multiappaudio.core.CarWatcher.Companion.MIN_GAP_MS
import io.github.channelramble.multiappaudio.core.CarWatcher.Companion.POLL_MS
import io.github.channelramble.multiappaudio.core.CarWatcher.Companion.READ_TIMEOUT_MS
import io.github.channelramble.multiappaudio.core.CarWatcher.Companion.RETRY_MS
import io.github.channelramble.multiappaudio.core.CarWatcher.Companion.SECOND_LOOK_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarWatcherTest {

    /** Android's side: a clock and timer of its own, and reads that answer when the test says so. */
    private class FakePlatform : CarWatcher.Platform {
        /** elapsedRealtime. */
        var time = 1_000_000L
        var carMode = false
        private val tasks = ArrayList<Pair<Long, Runnable>>()
        private var onBroadcast: ((String) -> Unit)? = null

        /** Reads asked for and not answered yet, oldest first. */
        val reads = ArrayList<(CarWatcher.Reading) -> Unit>()
        var readsAsked = 0

        override fun now() = time

        override fun schedule(task: Runnable, delayMs: Long) {
            tasks += (time + delayMs) to task
        }

        override fun cancel(task: Runnable) {
            tasks.removeAll { it.second === task }
        }

        override fun listen(onBroadcast: (action: String) -> Unit) {
            this.onBroadcast = onBroadcast
        }

        override fun stopListening() {
            onBroadcast = null
        }

        override fun carMode() = carMode

        override fun read(done: (CarWatcher.Reading) -> Unit) {
            readsAsked++
            reads += done
        }

        /** Lets [ms] pass, running whatever was scheduled meanwhile. */
        fun after(ms: Long) {
            val end = time + ms
            while (true) {
                val next = tasks.filter { it.first <= end }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                time = maxOf(time, next.first)
                next.second.run()
            }
            time = end
        }

        /** Answers the oldest read still waiting: a CarConnectionState, or null for a failed read. */
        fun answer(state: Int?, which: Int = 0) {
            reads.removeAt(which)(CarWatcher.Reading(state, if (state == null) "DeadObjectException" else null))
        }

        fun broadcast(action: String = ACTION_CAR_CONNECTION_UPDATED) {
            onBroadcast?.invoke(action)
        }
    }

    private val platform = FakePlatform()
    private val changes = ArrayList<Boolean>()
    private val car = CarWatcher(platform, EventLog()) { changes += it }

    /** Started, and Android Auto read as connected. */
    private fun connected() {
        car.start()
        platform.answer(PROJECTION)
        assertTrue(car.isConnected)
        platform.after(SECOND_LOOK_MS)
        changes.clear()
    }

    /** Lets every read that comes up answer [state], for [ms]. */
    private fun answering(state: Int?, ms: Long) {
        val end = platform.time + ms
        while (true) {
            while (platform.reads.isNotEmpty()) platform.answer(state)
            if (platform.time >= end) break
            platform.after(minOf(1_000, end - platform.time))
        }
    }

    @Test
    fun readsOnceAtStartAndNeverOnATimerWhileNotConnected() {
        car.start()
        assertEquals(1, platform.readsAsked)
        platform.answer(NOT_CONNECTED)
        assertFalse(car.isConnected)
        assertEquals("not connected", car.description)
        platform.after(24 * 3_600_000L)
        assertEquals(1, platform.readsAsked)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun connectsOnAndroidAutosBroadcast() {
        car.start()
        platform.answer(NOT_CONNECTED)
        platform.after(60_000)
        platform.broadcast()
        platform.answer(PROJECTION)
        assertTrue(car.isConnected)
        assertTrue(car.isProjecting)
        assertEquals("Android Auto connected", car.description)
        assertEquals(listOf(true), changes)
        // The second look agrees: nothing more to say.
        platform.after(SECOND_LOOK_MS)
        platform.answer(PROJECTION)
        assertEquals(listOf(true), changes)
    }

    @Test
    fun aBroadcastThatBeatsTheProviderIsLookedAtAgain() {
        // Android Auto tells its provider with a one-way call and broadcasts straight away.
        car.start()
        platform.answer(NOT_CONNECTED)
        platform.after(60_000)
        platform.broadcast()
        platform.answer(NOT_CONNECTED)
        assertFalse(car.isConnected)
        platform.after(SECOND_LOOK_MS)
        platform.answer(PROJECTION)
        assertTrue(car.isConnected)
        assertEquals(listOf(true), changes)
    }

    @Test
    fun aFailedReadKeepsTheCar() {
        connected()
        platform.broadcast()
        platform.answer(null)
        assertTrue(car.isConnected)
        platform.after(SECOND_LOOK_MS)
        platform.answer(null)
        platform.after(RETRY_MS)
        platform.answer(null)
        assertTrue(car.isConnected)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun failedReadsAreRetriedOnlyAFewTimes() {
        car.start()
        answering(null, 10 * 60_000L)
        assertEquals(1 + CarWatcher.MAX_RETRIES, platform.readsAsked)
        assertFalse(car.isConnected)
    }

    @Test
    fun oneNotConnectedIsCheckedBeforeLettingGo() {
        connected()
        // Android Auto's provider process restarted: it says "not connected" until told again.
        platform.broadcast()
        platform.answer(NOT_CONNECTED)
        assertTrue(car.isConnected)
        platform.after(SECOND_LOOK_MS)
        platform.answer(PROJECTION)
        assertTrue(car.isConnected)
        assertTrue(changes.isEmpty())
        // A real disconnect: said twice.
        platform.after(60_000)
        platform.broadcast()
        platform.answer(NOT_CONNECTED)
        assertTrue(car.isConnected)
        platform.after(SECOND_LOOK_MS)
        platform.answer(NOT_CONNECTED)
        assertFalse(car.isConnected)
        assertEquals(listOf(false), changes)
    }

    @Test
    fun saysWhileItDoubtsTheConnection() {
        connected()
        assertFalse(car.isDoubting)
        platform.broadcast()
        platform.answer(NOT_CONNECTED)
        assertTrue("still connected, but probably leaving", car.isConnected && car.isDoubting)
        platform.after(SECOND_LOOK_MS)
        platform.answer(PROJECTION)
        assertFalse("the provider had restarted", car.isDoubting)
        platform.after(60_000)
        platform.broadcast()
        platform.answer(NOT_CONNECTED)
        platform.after(SECOND_LOOK_MS)
        platform.answer(NOT_CONNECTED)
        assertFalse(car.isConnected)
        assertFalse(car.isDoubting)
    }

    @Test
    fun checksNowAndThenOnlyWhileConnected() {
        connected()
        val before = platform.readsAsked
        answering(PROJECTION, 3 * POLL_MS)
        assertEquals(before + 3, platform.readsAsked)
        // Android Auto crashed with the cable out: no broadcast, the next check notices.
        answering(NOT_CONNECTED, POLL_MS + SECOND_LOOK_MS)
        assertFalse(car.isConnected)
        val after = platform.readsAsked
        answering(NOT_CONNECTED, 24 * 3_600_000L)
        assertEquals(after, platform.readsAsked)
    }

    @Test
    fun aSlowReadHoldsNothingUpAndBroadcastsDontPileUp() {
        car.start() // the read takes a while: Android Auto's provider process is starting
        repeat(50) {
            platform.broadcast()
            platform.after(10)
        }
        assertEquals(1, platform.readsAsked)
        platform.answer(NOT_CONNECTED)
        // The broadcasts that came meanwhile make one more read, once the gap has passed.
        platform.after(MIN_GAP_MS)
        assertEquals(2, platform.readsAsked)
        platform.answer(PROJECTION)
        assertTrue(car.isConnected)
        // Plus the second look after the last broadcast.
        platform.after(SECOND_LOOK_MS)
        assertEquals(3, platform.readsAsked)
    }

    @Test
    fun aReadThatNeverAnswersIsGivenUpOn() {
        car.start()
        platform.after(READ_TIMEOUT_MS)
        platform.broadcast()
        assertEquals(2, platform.readsAsked)
        platform.answer(PROJECTION, which = 1)
        assertTrue(car.isConnected)
        // The first one answering late changes nothing.
        platform.answer(NOT_CONNECTED, which = 0)
        assertTrue(car.isConnected)
        assertEquals(listOf(true), changes)
    }

    @Test
    fun carModeCountsAsConnectedButNotAsAndroidAuto() {
        platform.carMode = true
        car.start()
        assertTrue(car.isConnected)
        assertFalse(car.isProjecting)
        assertEquals("car mode", car.description)
        assertEquals(listOf(true), changes)
        platform.answer(NOT_CONNECTED)
        assertEquals("car mode", car.description)
        // Android Auto connecting while in car mode is still news.
        platform.after(60_000)
        platform.broadcast()
        platform.answer(PROJECTION)
        assertTrue(car.isProjecting)
        assertEquals("Android Auto connected", car.description)
        assertEquals(listOf(true, true), changes)
        platform.after(SECOND_LOOK_MS)
        platform.answer(PROJECTION)
        // Car mode ending leaves Android Auto connected.
        platform.carMode = false
        platform.broadcast(EXIT_CAR_MODE)
        assertTrue(car.isConnected)
        assertEquals(listOf(true, true), changes)
    }

    @Test
    fun carModeOnItsOwnComesAndGoesWithItsBroadcasts() {
        car.start()
        platform.answer(NOT_CONNECTED)
        platform.carMode = true
        platform.broadcast(ENTER_CAR_MODE)
        assertEquals("car mode", car.description)
        platform.after(MIN_GAP_MS)
        platform.answer(NOT_CONNECTED)
        platform.carMode = false
        platform.broadcast(EXIT_CAR_MODE)
        assertEquals("not connected", car.description)
        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun stoppingDropsAnAnswerOnItsWay() {
        car.start()
        car.stop()
        assertFalse(car.isRunning)
        platform.answer(PROJECTION)
        assertFalse(car.isConnected)
        assertTrue(changes.isEmpty())
        platform.after(24 * 3_600_000L)
        assertEquals(1, platform.readsAsked)
    }

    private companion object {
        const val PROJECTION = CarWatcher.CONNECTION_TYPE_PROJECTION
        const val NOT_CONNECTED = 0

        // UiModeManager's own constants aren't final, so they read null without a phone.
        const val ENTER_CAR_MODE = "android.app.action.ENTER_CAR_MODE"
        const val EXIT_CAR_MODE = "android.app.action.EXIT_CAR_MODE"
    }
}
