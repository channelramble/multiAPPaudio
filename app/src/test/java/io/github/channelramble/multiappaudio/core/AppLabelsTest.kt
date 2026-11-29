package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLabelsTest {

    private val asked = ArrayList<String>()
    private var installed = mapOf(YOUTUBE to "YouTube")
    private val labels = AppLabels { pkg -> asked += pkg; installed[pkg] ?: error("$pkg isn't installed") }

    @Test
    fun asksForEachNameOnce() {
        repeat(20) { assertEquals("YouTube", labels.label(YOUTUBE)) }
        assertEquals(listOf(YOUTUBE), asked)
    }

    @Test
    fun anAppWithoutANameShowsItsPackage() {
        assertEquals("gone.app", labels.label("gone.app"))
    }

    @Test
    fun clearPicksUpAnUpdatedName() {
        labels.label(YOUTUBE)
        installed = mapOf(YOUTUBE to "YouTube Premium")
        assertEquals("cached until cleared", "YouTube", labels.label(YOUTUBE))
        labels.clear()
        assertEquals("YouTube Premium", labels.label(YOUTUBE))
    }

    @Test
    fun clearPicksUpAnAppInstalledSinceItWasAskedFor() {
        assertEquals("new.app", labels.label("new.app"))
        installed = installed + ("new.app" to "New App")
        labels.clear()
        assertEquals("New App", labels.label("new.app"))
    }

    private companion object {
        const val YOUTUBE = "com.google.android.youtube"
    }
}
