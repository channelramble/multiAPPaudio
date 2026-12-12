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
    fun aRefusedSessionIsTriedAgainBetweenScans() {
        refuse += 9
        meters.sync(mapOf(7 to "music", 9 to "video"), now = 0)
        assertEquals(setOf(9), meters.refused())
        refuse -= 9
        assertEquals("too soon", false, meters.retry(now = 1_000))
        assertEquals(true, meters.retry(now = 5_000))
        assertEquals(mapOf(7 to "music", 9 to "video"), meters.sessions())
        assertEquals(emptySet<Int>(), meters.refused())
        assertEquals(5_000L, meters.since(9))
        assertEquals("nothing left to try", false, meters.retry(now = 5_200))
    }

    @Test
    fun aMeterLostOnceIsBackAtTheNextStep() {
        meters.sync(mapOf(7 to "music"), now = 0)
        made.single().dead = true
        meters.read(now = 10_000)
        assertEquals(setOf(7), meters.refused())
        assertEquals(setOf("music"), meters.unmeasured(setOf("music")))
        assertEquals(true, meters.retry(now = 10_200))
        assertEquals(1, meters.count())
        assertEquals(emptySet<Int>(), meters.refused())
        assertEquals(mapOf(7 to -20f), meters.read(now = 10_400))
    }

    @Test
    fun aMeterThatKeepsBeingLostIsLeftAloneForAWhile() {
        // Another app's visualizer on the same session takes the engine back each time.
        meters.sync(mapOf(7 to "music"), now = 0)
        made.last().dead = true
        meters.read(now = 10_000)
        assertEquals(true, meters.retry(now = 10_200))
        made.last().dead = true
        meters.read(now = 12_000)
        assertEquals(false, meters.retry(now = 12_200))
        assertEquals(false, meters.retry(now = 200_000))
        // A scan doesn't put it back either.
        meters.sync(mapOf(7 to "music"), now = 200_000)
        assertEquals(0, meters.count())
        assertEquals(1, log.dump().lines().count { it.contains("leaving it alone") })
        assertEquals(true, meters.retry(now = 312_000))
        // Lost again much later: an accident again, not a pattern.
        made.last().dead = true
        meters.read(now = 900_000)
        assertEquals(true, meters.retry(now = 900_200))
    }

    @Test
    fun withMorePlayersThanMetersTheFirstAskedForHaveThem() {
        val many = (1..LevelMeters.MAX_METERS + 2).associateWith { if (it == 1) "music" else "feed$it" }
        meters.sync(many, now = 0)
        assertEquals(LevelMeters.MAX_METERS, meters.count())
        assertEquals((1..LevelMeters.MAX_METERS).toSet(), meters.sessions().keys)
        assertEquals(setOf("feed9", "feed10"), meters.crowdedOut())
        // One that matters more comes first the next time: the last of the others gives way.
        val reordered = LinkedHashMap<Int, String>().apply {
            put(1, "music")
            put(10, "feed10")
            for (i in 2..9) put(i, "feed$i")
        }
        meters.sync(reordered, now = 1_000)
        assertEquals(LevelMeters.MAX_METERS, meters.count())
        assertEquals(true, 10 in meters.sessions())
        assertEquals(false, 8 in meters.sessions())
        assertEquals(setOf("feed8", "feed9"), meters.crowdedOut())
        assertEquals(emptySet<String>(), LevelMeters(LevelMeterFactory { Fake(it) }, log).crowdedOut())
    }

    @Test
    fun countsTheMetersItPutOn() {
        meters.sync(mapOf(7 to "music"), now = 0)
        assertEquals(1, meters.attachments)
        meters.sync(mapOf(7 to "music"), now = 1_000)
        assertEquals("kept, not put on again", 1, meters.attachments)
        meters.sync(mapOf(7 to "music", 9 to "video"), now = 2_000)
        assertEquals(2, meters.attachments)
    }

    @Test
    fun knowsWhenAMeterWentOn() {
        meters.sync(mapOf(7 to "music"), now = 1_000)
        meters.sync(mapOf(7 to "music", 9 to "video"), now = 4_000)
        assertEquals(1_000L, meters.since(7))
        assertEquals(4_000L, meters.since(9))
        assertNull(meters.since(8))
    }

    @Test
    fun takesOffMetersAStoppedHelperLeftBehind() {
        meters.sync(mapOf(7 to "music"), now = 0)
        refuse += 12
        meters.clearLeftovers(listOf(7, 9, 12, 0))
        // Only where it has none of its own; put on and let go of at once.
        assertEquals(listOf(7, 9), made.map { it.session })
        assertEquals(true, made.first { it.session == 9 }.released)
        assertEquals(false, made.first { it.session == 7 }.released)
        assertEquals(1, log.dump().lines().count { it.contains("took off 1 meter(s)") })
    }

    @Test
    fun theVisualizersFloorIsNoSound() {
        assertNull(VisualizerMeter.dbOf(-9600))
        assertEquals(-23.5f, VisualizerMeter.dbOf(-2350)!!, 0.001f)
        assertEquals(0f, VisualizerMeter.dbOf(0)!!, 0f)
    }
}
