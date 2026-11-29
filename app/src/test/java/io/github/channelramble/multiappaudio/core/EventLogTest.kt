package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime

class EventLogTest {

    @Test
    fun linesCarryTheDateLikeTheSystemDumps() {
        val at = ZonedDateTime.of(2026, 11, 28, 22, 41, 49, 7_000_000, ZoneId.of("America/New_York"))
        val log = EventLog(now = { at })
        log.add("proxy", "took focus")
        assertEquals("11-28 22:41:49.007 [proxy] took focus", log.dump())
    }

    @Test
    fun eachLineUsesTheZoneOfTheMoment() {
        // The same instant, after travelling from New York to Los Angeles.
        val instant = ZonedDateTime.of(2026, 11, 29, 3, 0, 0, 0, ZoneId.of("America/New_York"))
        var zone = ZoneId.of("America/New_York")
        val log = EventLog(now = { instant.withZoneSameInstant(zone) })
        log.add("car", "connected")
        zone = ZoneId.of("America/Los_Angeles")
        log.add("car", "connected")
        assertEquals(
            listOf("11-29 03:00:00.000 [car] connected", "11-29 00:00:00.000 [car] connected"),
            log.dump().lines(),
        )
    }

    @Test
    fun keepsOnlyTheNewestLines() {
        val log = EventLog(capacity = 2)
        log.add("a", "1")
        log.add("a", "2")
        log.add("a", "3")
        assertEquals(listOf("2", "3"), log.dump().lines().map { it.substringAfter("] ") })
    }

    @Test
    fun aBriefTraceKeepsTheRootCause() {
        val root = IOException("dump pipe closed")
        val wrapped = IllegalStateException("scan failed", RuntimeException("dump failed", root))
        val brief = EventLog.brief(wrapped)
        val parts = brief.split(" | ")
        assertEquals("java.lang.IllegalStateException: scan failed", parts.first())
        assertTrue(brief, parts.any { it == "Caused by: java.io.IOException: dump pipe closed" })
        // The root cause's own top frame says where it was thrown.
        val cause = parts.indexOfFirst { it.startsWith("Caused by: java.io.IOException") }
        assertTrue(brief, parts.getOrNull(cause + 1)?.startsWith("at ") == true)
        assertFalse(brief, brief.contains("\n"))
    }

    @Test
    fun guardLogsInsteadOfThrowing() {
        val log = EventLog()
        log.guard("rescan") { throw IllegalArgumentException("bad dump") }
        assertTrue(log.dump(), log.dump().contains("[error] rescan: java.lang.IllegalArgumentException: bad dump"))
    }
}
