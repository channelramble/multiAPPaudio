package io.github.channelramble.multiappaudio

import org.junit.Assert.assertEquals
import org.junit.Test

class AppPickerTest {

    private fun app(pkg: String, label: String = pkg) = AppPicker.App(pkg, label)

    @Test
    fun leavesOutThisAppAndRepeats() {
        // An app with two launcher icons is listed once.
        val found = listOf(app("own"), app("b.app", "Beta"), app("b.app", "Beta"), app("a.app", "alpha"))
        assertEquals(listOf("a.app", "b.app"), AppPicker.arrange(found, emptySet(), own = "own").map { it.pkg })
    }

    @Test
    fun chosenAppsComeFirstEvenWithoutALauncherIcon() {
        val found = listOf(app("a.app", "Alpha"), app("z.app", "Zulu"))
        val apps = AppPicker.arrange(found, current = setOf("z.app", "hidden.app"), own = "own")
        assertEquals(listOf("hidden.app", "z.app", "a.app"), apps.map { it.pkg })
        assertEquals("hidden.app", apps.first().label)
    }

    @Test
    fun sortsByNameWhateverTheCase() {
        val found = listOf(app("c", "charlie"), app("a", "Alpha"), app("b", "bravo"))
        assertEquals(listOf("a", "b", "c"), AppPicker.arrange(found, emptySet(), own = "own").map { it.pkg })
    }
}
