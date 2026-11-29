package io.github.channelramble.multiappaudio

import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.ProblemReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

/**
 * The README and the release notes state facts about the app: its commands, how long an effect is
 * kept, how many reports are kept. Each test ties one of them to the code, so changing either side
 * alone fails here instead of leaving the docs wrong.
 */
class DocsTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** The repository's root: unit tests run in the app module's folder. */
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val readme = File(root, "README.md").readText()
    private val notes = File(root, ".github/release-notes.md").readText()

    /** The `adb shell` lines of the first ```sh block: the install and setup block in both files. */
    private fun setupLines(doc: String): List<String> =
        doc.substringAfter("```sh\n").substringBefore("```").lines().map { it.trim() }.filter { it.startsWith("adb shell ") }

    private fun word(n: Int) = listOf("no", "one", "two", "three", "four", "five", "six", "seven", "eight")[n]

    @Test
    fun readmeAndReleaseNotesRunTheSameSetup() {
        val setup = setupLines(readme)
        assertEquals(setup, setupLines(notes))
        for (line in listOf(Adb.passThrough(Config.YOUTUBE, true), Adb.MULTI_FOCUS_ON, Adb.REBOOT)) {
            assertTrue(line, line in setup)
        }
    }

    @Test
    fun readmeHasTheAppsFocusFlagCommandsAndTheirUndo() {
        for (line in listOf(Adb.FIX_FLAG_ON, Adb.FIX_FLAG_OFF, Adb.REBOOT)) assertTrue(line, line in readme)
    }

    @Test
    fun readmeSaysHowLongAnIdleEffectIsKept() {
        val minutes = "${AppVolumes.KEEP_MS / 60_000} minutes"
        assertTrue(minutes, minutes in readme)
    }

    @Test
    fun readmeSaysHowManyAutomaticReportsAreKept() {
        val dir = folder.newFolder(SavedReports.DIR)
        val start = LocalDateTime.of(2026, 11, 29, 3, 16, 16)
        for (i in 0L until 8L) {
            ProblemReport.saveInto(dir, "car $i", ProblemReport.TRIGGER_CAR, start.plusMinutes(i))
            ProblemReport.saveInto(dir, "bt $i", ProblemReport.TRIGGER_BLUETOOTH, start.plusMinutes(i))
        }
        val names = dir.list().orEmpty()
        val car = names.count { it.startsWith("report-${ProblemReport.TRIGGER_CAR}-") }
        val bluetooth = names.count { it.startsWith("report-${ProblemReport.TRIGGER_BLUETOOTH}-") }
        val claim = "newest ${word(car)} from the car and ${word(bluetooth)} from Bluetooth"
        assertTrue(claim, claim in readme)
    }

    @Test
    fun readmeCopiesTheReportsFolder() {
        val pull = "adb pull /sdcard/Android/data/io.github.channelramble.multiappaudio/files/${SavedReports.DIR}"
        assertTrue(pull, pull in readme)
    }

    /** What .github/scripts/release-notes.sh checks for a test build, before a tag finds out. */
    @Test
    fun releaseNotesFillInForATestBuild() {
        val filled = notes.replace("{{TAG}}", "v0.6.0-rc9")
        assertFalse("a placeholder other than {{TAG}} is left", "{{" in filled)
        // releases/latest serves the last full release, not the test build being installed.
        assertFalse("releases/latest/download" in filled)
        assertTrue("releases/download/v0.6.0-rc9/MultiAppAudio.apk" in filled)
        assertTrue("blob/v0.6.0-rc9/README.md" in filled)
    }

    /** The part for testers is marked, so it can be found and taken out before a full release. */
    @Test
    fun releaseNotesMarkTheTestBuildPart() {
        val start = notes.indexOf("<!-- Test builds only")
        val end = notes.indexOf("<!-- End of the test-build part. -->")
        assertTrue(start >= 0 && end > start)
        assertTrue(notes.indexOf("### New in 0.6.0") > end)
    }
}
