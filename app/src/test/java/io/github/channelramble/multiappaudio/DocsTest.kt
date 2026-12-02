package io.github.channelramble.multiappaudio

import android.media.AudioManager
import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.core.EventLog
import io.github.channelramble.multiappaudio.core.FocusProxy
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
 * The README, the release notes and the other docs state facts about the app: its commands, how
 * long an effect is kept, how many reports are kept. Each test ties one of them to the code (or to
 * what Android and GitHub accept), so changing either side alone fails here instead of leaving the
 * docs wrong.
 */
class DocsTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** The repository's root: unit tests run in the app module's folder. */
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val readme = File(root, "README.md").readText()
    private val notes = File(root, ".github/release-notes.md").readText()

    /** The first ```sh block: the install and setup block in both files. */
    private fun setupBlock(doc: String): List<String> =
        doc.substringAfter("```sh\n").substringBefore("```").lines().map { it.trim() }

    /** Its `adb shell` lines. */
    private fun setupLines(doc: String): List<String> = setupBlock(doc).filter { it.startsWith("adb shell ") }

    /** A file's text with every run of whitespace as one space, so rewrapping it can't fail a check. */
    private fun flat(path: String) = File(root, path).readText().replace(Regex("""\s+"""), " ")

    private fun word(n: Int) = listOf("no", "one", "two", "three", "four", "five", "six", "seven", "eight")[n]

    @Test
    fun readmeAndReleaseNotesRunTheSameSetup() {
        val setup = setupLines(readme)
        assertEquals(setup, setupLines(notes))
        for (line in listOf(Adb.passThrough(Config.YOUTUBE, true), Adb.MULTI_FOCUS_ON, Adb.REBOOT)) {
            assertTrue(line, line in setup)
        }
    }

    /** Android 12 has no POST_NOTIFICATIONS, so the block warns that its grant fails there. */
    @Test
    fun android12NoteIsRightAboveTheNotificationGrant() {
        for (doc in listOf(readme, notes)) {
            val block = setupBlock(doc)
            val note = block.indexOf("# On Android 12 the next line prints an error: ignore it")
            assertTrue("no Android 12 note", note >= 0)
            assertTrue(block[note + 1], block[note + 1].endsWith(" android.permission.POST_NOTIFICATIONS"))
        }
    }

    /**
     * zsh, macOS's shell, doesn't take # as a comment in pasted commands unless interactivecomments
     * is set: it runs "#" as a command, which fails harmlessly, but a quote in a note would swallow
     * the commands after it, and a bracket, $ or glob can break the paste too.
     */
    @Test
    fun setupNotesAreSafeToPaste() {
        for (doc in listOf(readme, notes)) {
            for (line in setupBlock(doc).filter { it.startsWith("#") }) {
                assertFalse(line, line.any { it in "'\"`\$()[]{}<>|&;*?!\\" })
            }
        }
    }

    /**
     * The check before raising targetSdk. Android 16's help calls it set-enable-hardening, but
     * only set-hardening is a command: any other word prints nothing and exits 0, so the check
     * would pass without testing anything.
     */
    @Test
    fun hardeningCheckIsACommandAndroidHas() {
        for (path in listOf("docs/RESEARCH.md", "app/build.gradle.kts")) {
            val text = flat(path)
            assertTrue(path, "cmd audio set-hardening 1" in text)
            assertFalse(path, "cmd audio set-enable-hardening" in text)
        }
    }

    /**
     * A full release can follow a pre-release of the same tag (signed with a one-off key, or made
     * on GitHub's page). gh release edit sends only the flags it's given, and GitHub won't make a
     * pre-release the latest, so a full release has to clear the flag itself.
     */
    @Test
    fun aFullReleaseClearsThePreReleaseFlag() {
        val workflow = File(root, ".github/workflows/release.yml").readText()
        val full = workflow.lines().map { it.trim() }.single { it.startsWith("kind=(--latest") }
        assertTrue(full, "--prerelease=false" in full)
    }

    @Test
    fun readmeHasTheAppsFocusFlagCommandsAndTheirUndo() {
        for (line in listOf(Adb.FIX_FLAG_ON, Adb.FIX_FLAG_OFF, Adb.REBOOT)) assertTrue(line, line in readme)
    }

    @Test
    fun readmeSaysHowLongAnIdleEffectIsKept() {
        assertTrue("as long as that app is running" in readme)
        val hours = "${AppVolumes.KEEP_MS / 3_600_000} hours"
        assertTrue(hours, hours in readme)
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

    /**
     * The docs promise that picking the radio sticks. On Android 17 the app only gets
     * AudioFlinger's dump, which doesn't say who holds focus, so the car helper can't tell the car
     * taking focus from another app taking it. As long as a navigation prompt ending still makes
     * it ask there, the README, the release notes and RESEARCH must say so; once it doesn't, not.
     */
    @Test
    fun docsSayWhereThePickedRadioDoesntStick() {
        val flinger = AudioDump.parse(
            checkNotNull(javaClass.getResource("/dumps/razr-audio_flinger-youtube.txt")).readText(), AudioDump.AUDIO_FLINGER,
        )
        assertFalse(flinger.focusReadable)
        assertTrue(flinger.focusEvents.isEmpty())
        var requests = 0
        val gate = object : FocusProxy.Gate {
            override fun request(): Int {
                requests++
                return AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }

            override fun abandon() = Unit
        }
        val proxy = FocusProxy(gate, EventLog())
        var now = 1_000_000L
        // Without the focus stack and its log, as AudioControlService passes it: no holder.
        fun update(othersHaveCar: Boolean) {
            proxy.update(FocusProxy.Inputs(car = true, passThroughPlaying = true, othersHaveCar = othersHaveCar), now)
        }
        update(othersHaveCar = false) // YouTube alone in the car: the helper takes focus
        now += FocusProxy.CONNECT_GRACE_MS + 60_000
        proxy.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, now) // the driver picks the radio
        update(othersHaveCar = false)
        now += 30_000
        update(othersHaveCar = true) // a navigation prompt
        now += 5_000
        update(othersHaveCar = false)
        now += FocusProxy.SETTLE_MS
        update(othersHaveCar = false)
        val asksAgain = requests > 1
        for (path in listOf("README.md", ".github/release-notes.md", "docs/RESEARCH.md")) {
            assertEquals(path, asksAgain, "Android 17, which doesn't let apps see who has audio focus" in flat(path))
        }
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
