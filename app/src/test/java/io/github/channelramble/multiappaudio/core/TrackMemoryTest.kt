package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMemoryTest {

    @Test
    fun aTrackHeardThroughIsKnownAtThat() {
        val memory = TrackMemory()
        assertNull(memory.known("a"))
        memory.remember("a", -11.5f, whole = true)
        assertEquals(-11.5f, memory.known("a")!!, 0f)
        assertTrue(memory.changed)
        // Heard through again and quieter (a wrong reading the first time): at that now.
        memory.remember("a", -13.5f, whole = true)
        assertEquals(-13.5f, memory.known("a")!!, 0f)
    }

    @Test
    fun aPartOfATrackOnlySaysItGetsAtLeastThatLoud() {
        val memory = TrackMemory()
        // Its intro, then skipped: not remembered as a quiet song.
        memory.remember("a", -22f, whole = false)
        assertNull(memory.known("a"))
        assertFalse(memory.changed)
        memory.remember("a", -11.5f, whole = true)
        memory.changed = false
        // The intro again, any number of times: what is known stands.
        repeat(5) { memory.remember("a", -22f, whole = false) }
        assertEquals(-11.5f, memory.known("a")!!, 0f)
        assertFalse(memory.changed)
        // A part louder than what was known: it gets at least that loud.
        memory.remember("a", -9.5f, whole = false)
        assertEquals(-9.5f, memory.known("a")!!, 0f)
    }

    @Test
    fun itIsSavedAndReadBackInOrder() {
        val memory = TrackMemory()
        memory.remember("1f", -11.5f, whole = true)
        memory.remember("a0", -16f, whole = true)
        memory.remember("77", -9.5f, whole = true)
        memory.known("1f") // used again: the last to go
        val again = TrackMemory(memory.saved())
        assertEquals(memory.saved(), again.saved())
        assertEquals("a0=-16.0;77=-9.5;1f=-11.5", again.saved())
        assertFalse(again.changed)
    }

    @Test
    fun theLeastRecentlyUsedGoFirst() {
        val memory = TrackMemory()
        repeat(TrackMemory.MAX + 10) { memory.remember("t$it", -12f, whole = true) }
        assertEquals(TrackMemory.MAX, memory.size)
        assertNull(memory.known("t0"))
        assertEquals(-12f, memory.known("t${TrackMemory.MAX + 9}")!!, 0f)
    }

    @Test
    fun aDamagedFileDoesNoHarm() {
        val memory = TrackMemory("a=-11.5;;b;=3;c=NaN;d=Infinity;e=12;f=-200;g=-10.5=x")
        assertEquals(-11.5f, memory.known("a")!!, 0f)
        assertNull(memory.known("b"))
        assertNull(memory.known("c"))
        assertNull(memory.known("d"))
        assertEquals("no louder than full scale", 0f, memory.known("e")!!, 0f)
        assertEquals(-60f, memory.known("f")!!, 0f)
        memory.remember("h", Float.NaN, whole = true)
        assertNull(memory.known("h"))
    }

    @Test
    fun aTrackIsKeptByAHashOfItsNameWithoutItsLength() {
        val key = TrackMemory.key("music.app", "id1|Some Song|215000")!!
        assertFalse("no title in it", key.contains("Song"))
        assertEquals("the length came a moment later", key, TrackMemory.key("music.app", "id1|Some Song|0"))
        assertNotEquals(key, TrackMemory.key("music.app", "id2|Other Song|215000"))
        assertNotEquals("another app's", key, TrackMemory.key("other.app", "id1|Some Song|215000"))
        assertNull("an app that says nothing to tell it by", TrackMemory.key("music.app", "null|null|0"))
        assertEquals(215_000L, TrackMemory.lengthMs("id1|Some Song|215000"))
        assertNull(TrackMemory.lengthMs("id1|Some Song|0"))
        assertNull(TrackMemory.lengthMs("id1|Some Song"))
    }
}
