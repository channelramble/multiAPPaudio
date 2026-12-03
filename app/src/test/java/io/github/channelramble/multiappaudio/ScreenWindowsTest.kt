package io.github.channelramble.multiappaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** How the screens set up their windows: mistakes that only show on a phone, checked in the sources. */
class ScreenWindowsTest {

    /** The app module's folder. */
    private val app: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
        .let { File(it, "app") }

    private fun themeItems(name: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(app, "src/main/res/values/themes.xml"))
        val styles = doc.getElementsByTagName("style")
        val style = (0 until styles.length).map { styles.item(it) as Element }.single { it.getAttribute("name") == name }
        val items = style.getElementsByTagName("item")
        return (0 until items.length).map { items.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }

    @Test
    fun theTranslucentMainScreenStillCountsAsCoveringTheScreen() {
        // Android lets a translucent activity set the orientation only if it shows the wallpaper
        // (ActivityRecord: occludes = !(translucent || floating) || showWallpaper). Without it the
        // main screen takes the orientation of the app behind it, and doesn't rotate.
        val main = themeItems("Theme.MultiAppAudio")
        assertEquals("true", main["android:windowIsTranslucent"])
        assertEquals("true", main["android:windowShowWallpaper"])
    }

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

    @Test
    fun theTileShowsThePanelAsADialogAndOnlyFallsBackToAScreen() {
        // A tile that opens a screen gets Android's launch animation in the tile's colour, a flash
        // across the screen for this see-through panel (see MixerDialog). The screen stays as the
        // way out if a phone refuses the dialog.
        val comments = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val tile = File(app, "src/main/java/io/github/channelramble/multiappaudio/MixerTileService.kt").readText().replace(comments, "")
        val open = tile.substringAfter("private fun openPanel()").substringBefore("private fun launch(")
        assertTrue(open, Regex("""try\s*\{\s*showDialog\(MixerDialog\(""").containsMatchIn(open))
        assertTrue(open, open.substringAfter("catch").contains("MixerActivity::class.java"))
    }

    @Test
    fun theTilesDialogClosesWhenTheUserLeaves() {
        // Nothing closes a tile's dialog for the user: it stays above the home screen and every
        // app (seen on a Pixel 10 Pro Fold). Each of these was needed there.
        val comments = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val dialog = File(app, "src/main/java/io/github/channelramble/multiappaudio/MixerDialog.kt").readText().replace(comments, "")
        assertTrue("Home and Recents", dialog.contains("addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)"))
        assertTrue("the screen turning off", dialog.contains("addAction(Intent.ACTION_SCREEN_OFF)"))
        assertTrue("the home gesture on the home screen", Regex("""ACTION_CANCEL -> if \(fromNavigationStrip""").containsMatchIn(dialog))
        assertTrue("the screen turned or folded", dialog.contains("registerComponentCallbacks(reshaped)"))
        assertTrue("another window in front", dialog.contains("postDelayed(focusGone"))
    }
}
