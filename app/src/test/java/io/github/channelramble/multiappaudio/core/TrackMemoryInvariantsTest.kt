package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Test
import java.util.Random

/**
 * TrackMemory under random use: what it keeps, what it forgets first, what it saves and reads
 * back, and that no saved text can make it throw. What it holds is read from saved(), which,
 * unlike known(), doesn't count as a use.
 */
class TrackMemoryInvariantsTest {

    /** What [memory] holds, least recently used first. */
    private fun held(memory: TrackMemory): LinkedHashMap<String, Float> {
        val held = LinkedHashMap<String, Float>()
        for (entry in memory.saved().split(';')) if (entry.isNotEmpty()) held[entry.substringBefore('=')] = entry.substringAfter('=').toFloat()
        return held
    }

    @Test
    fun randomUseKeepsTheRules() {
        for (seed in 0L until 24) {
            val r = Random(seed)
            val keys = KEY_COUNTS[r.nextInt(KEY_COUNTS.size)]
            var memory = TrackMemory()
            repeat(300 + r.nextInt(1_000)) { n ->
                val key = "k${r.nextInt(keys)}"
                val before = held(memory)
                val what = "seed $seed, call $n"
                memory.changed = false
                when (r.nextInt(12)) {
                    0, 1 -> {
                        val known = memory.known(key)
                        assertEquals(what, before[key], known)
                        assertFalse(what, memory.changed)
                        // Asked for, it is the last to go; nothing else moves.
                        assertEquals(what, (before.keys - key).toList() + listOfNotNull(key.takeIf { it in before }), held(memory).keys.toList())
                        assertEquals(what, before, held(memory))
                    }
                    2 -> {
                        val again = TrackMemory(memory.saved())
                        assertEquals(what, memory.saved(), again.saved())
                        assertEquals(what, memory.size, again.size)
                        assertFalse(what, again.changed)
                        memory = again
                    }
                    else -> {
                        val loud = if (r.nextInt(8) == 0) ODD[r.nextInt(ODD.size)] else -70f + r.nextFloat() * 80f
                        val whole = r.nextInt(3) == 0
                        memory.remember(key, loud, whole)
                        val after = held(memory)
                        val wanted = loud.coerceIn(-60f, 0f)
                        val was = before[key]
                        val kept = loud.isFinite() && wanted != was && (whole || (was != null && wanted > was))
                        val call = "$what: remember($key, $loud, whole = $whole) with $was known"
                        assertEquals(call, kept, memory.changed)
                        assertTrue("$call: ${after.size} tracks", after.size <= TrackMemory.MAX && after.size == memory.size)
                        for (value in after.values) assertTrue("$call: $value", value.isFinite() && value in -60f..0f)
                        if (!kept) {
                            // A part of a track never makes one known, and never one quieter. Nothing else changes either.
                            assertEquals(call, before, after)
                            return@repeat
                        }
                        assertEquals(call, wanted, after[key])
                        assertEquals("$call: the last to go", key, after.keys.last())
                        val gone = before.keys - after.keys
                        if (was == null && before.size == TrackMemory.MAX) {
                            assertEquals("$call: the least recently used goes", setOf(before.keys.first()), gone)
                        } else {
                            assertTrue("$call: gone $gone", gone.isEmpty())
                        }
                        for ((other, value) in before) if (other != key && other !in gone) assertEquals(call, value, after[other])
                    }
                }
            }
        }
    }

    @Test
    fun noSavedTextMakesItThrowOrKeepsSomethingOdd() {
        var kept = 0
        for (seed in 0L until 1_000) {
            val r = Random(seed)
            // Nonsense, with entries among it that are right, or nearly.
            val text = buildString {
                repeat(r.nextInt(80)) {
                    if (r.nextInt(3) == 0) append(TOKENS[r.nextInt(TOKENS.size)]).append('=').append(TOKENS[r.nextInt(TOKENS.size)]).append(';')
                    else append(TOKENS[r.nextInt(TOKENS.size)])
                }
            }
            val memory = try {
                TrackMemory(text)
            } catch (t: Throwable) {
                fail("seed $seed: TrackMemory(${text.take(300)}) threw $t")
                return
            }
            for ((key, value) in held(memory)) {
                assertTrue("seed $seed: \"$key\" is kept at $value", key.isNotEmpty() && value.isFinite() && value in -60f..0f)
                assertEquals("seed $seed", value, memory.known(key))
            }
            // What it saves, it reads back as the same.
            assertEquals("seed $seed", memory.saved(), TrackMemory(memory.saved()).saved())
            assertFalse(memory.changed)
            kept += memory.size
            memory.remember("", Float.NaN, whole = true)
            memory.remember("a=b;c", -200f, whole = false)
            assertFalse(memory.changed)
        }
        assertTrue("only $kept entries were ever kept: the texts are all nonsense", kept > 1_000)
    }

    @Test
    fun aTracksKeyIsTheSameForTheSameNameAndNoOther() {
        val r = Random(3)
        val seen = HashMap<String, String>()
        repeat(20_000) {
            val pkg = PACKAGES[r.nextInt(PACKAGES.size)]
            val parts = List(r.nextInt(5)) { PARTS[r.nextInt(PARTS.size)] + if (r.nextInt(3) == 0) r.nextInt(1_000).toString() else "" }
            val track = parts.joinToString("|")
            val name = track.substringBeforeLast('|')
            val key = TrackMemory.key(pkg, track)
            if (name.isEmpty() || name == "null|null") {
                assertNull("$pkg, \"$track\"", key)
            } else {
                assertNotNull("$pkg, \"$track\"", key)
                assertTrue("$key", key!!.length in 1..16 && key.all { it in "0123456789abcdef" })
                assertEquals(key, TrackMemory.key(pkg, track))
                assertEquals("its length left out", key, TrackMemory.key(pkg, "$name|${r.nextInt()}"))
                seen.put(key, "$pkg|$name")?.let { assertEquals("two names with the key $key", it, "$pkg|$name") }
            }
            val length = track.substringAfterLast('|', "").toLongOrNull()?.takeIf { it > 0 }
            assertEquals(length, TrackMemory.lengthMs(track))
        }
        assertTrue("${seen.size} different names", seen.size > 1_000)
    }

    /**
     * REPRODUCES: a saved text with more than MAX tracks in it is taken whole; only the next
     * track that is learned brings it back to MAX. (saved() never writes more than MAX, so it
     * takes a damaged or foreign file.)
     */
    @Ignore("defect: TrackMemory(saved) keeps more than MAX tracks until the next one is learned")
    @Test
    fun readBackItHoldsNoMoreThanMaxTracks() {
        val memory = TrackMemory((0 until TrackMemory.MAX * 10).joinToString(";") { "k$it=-12.0" })
        assertTrue("${memory.size}", memory.size <= TrackMemory.MAX)
    }

    private companion object {
        /** How many different tracks a sequence plays: a few, about as many as are kept, and many more. */
        val KEY_COUNTS = intArrayOf(3, 40, TrackMemory.MAX + 100, TrackMemory.MAX * 4)
        val ODD = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, -Float.MAX_VALUE, 0f, -0f, -60f, 40f)
        val TOKENS = listOf(
            ";", ";", ";", "=", "=", "==", "k1", "k2", "a", "", " ", "\t", "\n", "-12.5", "-11", "3", "0", "-0.0", "NaN", "Infinity", "-Infinity",
            "1e40", "-1e40", "1e-50", "0x1p-3", "-0x1.8p3", "abc", "1e", "--5", "+3", ".5", "5.", "-7f", "-7d", "\u0000", "\u00e9", "\uD83C\uDFB5",
            "9".repeat(5_000), "-".repeat(100), "e".repeat(1_000), "1e99999999999", "0".repeat(10_000) + ".5", "null", "|",
        )
        val PACKAGES = listOf("music.app", "radio.app", "a", "")
        val PARTS = listOf("", "null", "id", "Some Song", "a", "215000", "0", "-5", " ", "\u00e9t\u00e9", "x=y;z")
    }
}
