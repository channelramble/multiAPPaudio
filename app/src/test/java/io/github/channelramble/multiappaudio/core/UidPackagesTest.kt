package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Test

class UidPackagesTest {

    private var now = 0L
    private val asked = ArrayList<Int>()
    private var installed = mapOf(10_234 to listOf("youtube"))
    private val cache = UidPackages({ uid -> asked += uid; installed[uid].orEmpty() }, { now })

    @Test
    fun asksPackageManagerOnceAWhile() {
        repeat(50) { assertEquals(listOf("youtube"), cache.get(10_234)) }
        assertEquals(1, asked.size)
        now += UidPackages.TTL_MS
        cache.get(10_234)
        assertEquals(2, asked.size)
    }

    @Test
    fun anUnknownUidIsAskedAboutAgainSoon() {
        assertEquals(emptyList<String>(), cache.get(10_999))
        installed = installed + (10_999 to listOf("new.app"))
        now += UidPackages.EMPTY_TTL_MS - 1
        assertEquals(emptyList<String>(), cache.get(10_999))
        now += 1
        assertEquals(listOf("new.app"), cache.get(10_999))
    }

    @Test
    fun clearForgetsEverything() {
        cache.get(10_234)
        installed = mapOf(10_234 to listOf("replaced"))
        cache.clear()
        assertEquals(listOf("replaced"), cache.get(10_234))
    }
}
