package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LevelMetersTest {

    private class Fake(val session: Int) : LevelMeter {
        var level: Float? = -20f
        var dead = false
        var released = false
        override fun read(): Float? = if (dead) throw IllegalStateException("gone") else level
        override fun release() {
            released = true
        }
    }

    private val made = ArrayList<Fake>()
    private val refuse = HashSet<Int>()
    private val log = EventLog()
    private val meters = LevelMeters({ session ->
        if (session in refuse) throw UnsupportedOperationException("not on a low-latency session")
        Fake(session).also { made += it }
    }, log)

    @Test
    fun metersTheSessionsAskedForAndLetsGoOfTheRest() {
        meters.sync(mapOf(7 to "music", 9 to "video"), now = 0)
        assertEquals(mapOf(7 to "music", 9 to "video"), meters.sessions())
        meters.sync(mapOf(9 to "video"), now = 1_000)
        assertEquals(mapOf(9 to "video"), meters.sessions())
        assertEquals(true, made.first { it.session == 7 }.released)
        assertEquals(1, made.count { it.session == 9 }) // kept, not made again
        meters.releaseAll()
        assertEquals(0, meters.count())
        assertEquals(true, made.all { it.released })
    }

    @Test
    fun readsOnlySessionsWithSound() {
        meters.sync(mapOf(7 to "music", 9 to "video"), now = 0)
        made.first { it.session == 9 }.level = null
        assertEquals(mapOf(7 to -20f), meters.read())
        assertEquals("music", meters.appOn(7))
        assertNull(meters.appOn(8))
    }

    @Test
    fun aRefusedSessionIsTriedAgainLessAndLessOften() {
        refuse += 7
        meters.sync(mapOf(7 to "game"), now = 0)
        assertEquals(setOf("game"), meters.unmeasured(setOf("game", "music")))
        refuse -= 7
        meters.sync(mapOf(7 to "game"), now = 1_000) // too soon
        assertEquals(0, meters.count())
        meters.sync(mapOf(7 to "game"), now = 6_000)
        assertEquals(1, meters.count())
        assertEquals(emptySet<String>(), meters.unmeasured(setOf("game")))
        assertEquals(1, log.dump().lines().count { it.contains("can't measure session 7") })
    }

    @Test
    fun aMeterThatStopsWorkingIsDroppedAndPutOnAgain() {
        meters.sync(mapOf(7 to "music"), now = 0)
        made.single().dead = true
        assertEquals(emptyMap<Int, Float>(), meters.read())
        assertEquals(0, meters.count())
        meters.sync(mapOf(7 to "music"), now = 200)
        assertEquals(1, meters.count())
        assertEquals(2, made.size)
    }

    @Test
    fun theVisualizersFloorIsNoSound() {
        assertNull(VisualizerMeter.dbOf(-9600))
        assertEquals(-23.5f, VisualizerMeter.dbOf(-2350)!!, 0.001f)
        assertEquals(0f, VisualizerMeter.dbOf(0)!!, 0f)
    }
}
