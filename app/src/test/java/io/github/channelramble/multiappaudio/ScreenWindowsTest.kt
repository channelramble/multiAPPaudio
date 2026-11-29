package io.github.channelramble.multiappaudio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** How the screens set up their windows: mistakes that only show on a phone, checked in the sources. */
class ScreenWindowsTest {

    /** The app module's folder. */
    private val app: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
        .let { File(it, "app") }

    @Test
    fun noScreenAsksTheWindowForItsInsetsController() {
        // Window.getInsetsController() throws until the window has its decor view, which
        // setContentView makes, and a screen's crash takes the helper's process with it. The decor
        // view's own controller is safe at any time.
        val call = Regex("""\bwindow\s*\.\s*(insetsController\b|getInsetsController\s*\()""")
        val comments = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val sources = File(app, "src/main/java").walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.any { it.name == "MixerActivity.kt" })
        for (file in sources) assertFalse(file.name, call.containsMatchIn(file.readText().replace(comments, "")))
    }
}
