package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class ProblemReportTest {

    @get:Rule
    val folder = TemporaryFolder()

    // Shape of `dumpsys activity service com.google.android.projection.gearhead` on a razr fold
    // (Android Auto 18.1): two services print the same audio log, and the session end is noisy.
    private val dump = """
        |SERVICE com.google.android.projection.gearhead/com.google.android.apps.auto.carservice.gmscorecompat.CarChimeraService ee2cdc3 pid=13760 user=0
        |  Client:
        |    [AUDIO] Dumping the last 3 logs.
        |    11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus
        |    11-28 22:41:49.008 I CAR.AUDIO.FOCUS : Sending AUDIO_FOCUS_RELEASE to HU for app null due to Android focus change: LOSS
        |    11-28 22:41:49.050 I CAR.GAL.AUDIO.LITE : Got audio focus state from car:AUDIO_FOCUS_STATE_LOSS
        |    11-28 22:41:49.221 I CAR.AUDIO.AFM : Received onAudioFocusGrant. gainRequest: GAIN_TR_MAY_DUCK, requestResult: GRANTED, clientId: android.media.AudioManager@7d0c6d4, packageName: com.android.systemui, clientUid: 10449
        |    11-28 22:41:49.371 I CAR.AUDIO.MEDIA : Requesting bottom half for stream
        |    11-28 22:41:49.871 I CAR.AUDIO.CHANNEL : Couldn't get bottom half for 0
        |    11-28 22:43:09.680 W CAR.AUDIO.FOCUS : Car audio focus handler didn't start or already stopped
        |SERVICE com.google.android.projection.gearhead/com.google.android.apps.auto.carservice.service.impl.GearheadCarStartupService 62db54d pid=13760 user=0
        |    [AUDIO] Dumping the last 3 logs.
        |    11-28 22:41:49.008 I CAR.AUDIO.FOCUS : Sending AUDIO_FOCUS_RELEASE to HU for app null due to Android focus change: LOSS
        |    11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus
        |    11-28 22:43:09.687 W CAR.SERVICE : Critical error 3 detail: 52 msg: io error
    """.trimMargin()

    @Test
    fun keepsWhatAndroidAutoAskedTheCarForInOrderWithoutDuplicates() {
        val lines = ProblemReport.androidAutoFocusLines(dump)
        assertEquals(
            listOf(
                "11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus",
                "11-28 22:41:49.008 I CAR.AUDIO.FOCUS : Sending AUDIO_FOCUS_RELEASE to HU for app null due to Android focus change: LOSS",
                "11-28 22:41:49.050 I CAR.GAL.AUDIO.LITE : Got audio focus state from car:AUDIO_FOCUS_STATE_LOSS",
                "11-28 22:41:49.371 I CAR.AUDIO.MEDIA : Requesting bottom half for stream",
                "11-28 22:41:49.871 I CAR.AUDIO.CHANNEL : Couldn't get bottom half for 0",
                "11-28 22:43:09.687 W CAR.SERVICE : Critical error 3 detail: 52 msg: io error",
            ),
            lines,
        )
    }

    @Test
    fun keepsOnlyTheNewestLines() {
        val lines = ProblemReport.androidAutoFocusLines(dump, max = 2)
        assertEquals(2, lines.size)
        assertTrue(lines.last().contains("Critical error"))
    }

    @Test
    fun anUnrelatedDumpGivesNothing() {
        assertTrue(ProblemReport.androidAutoFocusLines("Permission Denial: can't dump").isEmpty())
    }

    // ---- fitting a report into an issue

    private val head = "Multi-App Audio report\napp: 0.6.0-rc9\n"
    private fun logLines(n: Int) = (1..n).map { "11-28 22:%02d:%02d.000 [proxy] line $it ".format(it / 60 % 60, it % 60).padEnd(80, '.') }

    @Test
    fun withoutALimitEverythingIsKept() {
        val log = logLines(600)
        val text = ProblemReport.layout(head, listOf(ProblemReport.Section("helper log", log, newestLast = true)))
        assertTrue(text.startsWith(head))
        assertTrue(text.contains("---- helper log ----\n" + log.first()))
        assertTrue(text.trimEnd().endsWith(log.last()))
        assertFalse(text.contains("left out"))
    }

    @Test
    fun anIssueKeepsTheSummaryAndTheNewestLogLines() {
        val aa = (1..60).map { "11-28 22:41:%02d.007 I CAR.AUDIO.AFM : Received onAudioFocusGrant. gainRequest: GAIN, requestResult: GRANTED, packageName: x".format(it % 60) }
        val sections = listOf(
            ProblemReport.Section("focus (dumpsys audio)", listOf("Audio Focus stack entries (last is top of stack):"), maxChars = 6_000),
            ProblemReport.Section("players", (1..400).map { "com.example.app$it Player(piid=$it, state=idle)" }, maxChars = 6_000),
            ProblemReport.Section("Android Auto audio", aa, newestLast = true, maxChars = 12_000),
            ProblemReport.Section("helper log", logLines(600), newestLast = true),
        )
        val limit = 20_000
        val text = ProblemReport.layout(head, sections, limit)
        assertTrue(text.length.toString(), text.length <= limit)
        assertTrue(text.startsWith(head))
        // The newest log lines are there, the oldest are counted, not lost without a word.
        assertTrue(text.trimEnd().lines().dropLast(1).last() == logLines(600).last())
        assertTrue(text.contains("older line(s) left out here; Save full report has them all."))
        assertTrue(text.contains("more line(s) left out here"))
        assertTrue(text.contains("---- Android Auto audio ----\n" + aa.first()))
    }

    @Test
    fun theWholeIssueFitsGitHubsLimit() {
        val sections = listOf(ProblemReport.Section("helper log", logLines(600).map { it + "x".repeat(600) }, newestLast = true))
        val text = ProblemReport.layout(head, sections, ProblemReport.ISSUE_CHARS)
        assertTrue(text.length.toString(), text.length <= ProblemReport.ISSUE_CHARS)
        assertTrue(ProblemReport.ISSUE_CHARS + 8 < 65_536)
    }

    // ---- automatic reports on the phone

    private val now = LocalDateTime.of(2026, 11, 29, 3, 16, 16)

    private fun names(dir: File) = dir.list().orEmpty().sorted()

    @Test
    fun earbudsCantPushOutTheCarsReports() {
        val dir = folder.newFolder("reports")
        // A drive: two car reports.
        ProblemReport.saveInto(dir, "car 1", ProblemReport.TRIGGER_CAR, now)
        ProblemReport.saveInto(dir, "car 2", ProblemReport.TRIGGER_CAR, now.plusSeconds(55))
        // At home the earbuds connect five times, two reports each.
        for (i in 1..10) ProblemReport.saveInto(dir, "bt $i", ProblemReport.TRIGGER_BLUETOOTH, now.plusHours(1).plusMinutes(i.toLong()))
        assertEquals(
            listOf(
                "report-bt-20261129-042516.txt", "report-bt-20261129-042616.txt",
                "report-car-20261129-031616.txt", "report-car-20261129-031711.txt",
            ),
            names(dir),
        )
    }

    @Test
    fun keepsTheNewestFourCarReports() {
        val dir = folder.newFolder("reports")
        for (i in 0..5) ProblemReport.saveInto(dir, "car $i", ProblemReport.TRIGGER_CAR, now.plusMinutes(i.toLong()))
        assertEquals(
            (2..5).map { "report-car-20261129-03${16 + it}16.txt" },
            names(dir),
        )
        assertEquals("car 5", File(dir, "report-car-20261129-032116.txt").readText())
    }

    @Test
    fun twoReportsInTheSameSecondBothKeepTheirText() {
        val dir = folder.newFolder("reports")
        val first = ProblemReport.saveInto(dir, "first", ProblemReport.TRIGGER_CAR, now)
        val second = ProblemReport.saveInto(dir, "second", ProblemReport.TRIGGER_CAR, now)
        assertEquals("report-car-20261129-031616.txt", first?.name)
        assertEquals("report-car-20261129-031616-2.txt", second?.name)
        assertEquals("first", first?.readText())
        assertEquals("second", second?.readText())
    }

    @Test
    fun aSaveLeavesNoTemporaryFileAndOldOnesAreCleanedUp() {
        val dir = folder.newFolder("reports")
        val leftover = File(dir, "report-123.tmp").apply { writeText("half a rep") }
        leftover.setLastModified(System.currentTimeMillis() - 3_600_000)
        val saved = ProblemReport.saveInto(dir, "whole report", ProblemReport.TRIGGER_BLUETOOTH, now)
        assertNotNull(saved)
        assertEquals(listOf("report-bt-20261129-031616.txt"), names(dir))
    }

    @Test
    fun aFailedSaveLeavesNothingBehind() {
        val dir = folder.newFolder("reports")
        // Somewhere the report can't be written (the folder is gone).
        val gone = File(dir, "missing")
        assertNull(ProblemReport.saveInto(gone, "text", ProblemReport.TRIGGER_CAR, now))
        assertFalse(gone.exists())
        assertTrue(names(dir).isEmpty())
    }

    @Test
    fun reportsFromBeforeKindsAreTrimmedAsOthers() {
        val dir = folder.newFolder("reports")
        for (stamp in listOf("20261127-101010", "20261128-101010", "20261128-111111")) File(dir, "report-$stamp.txt").writeText("old")
        ProblemReport.saveInto(dir, "car", ProblemReport.TRIGGER_CAR, now)
        assertEquals(
            listOf("report-20261128-101010.txt", "report-20261128-111111.txt", "report-car-20261129-031616.txt"),
            names(dir),
        )
    }

    private val day = 24 * 3_600_000L

    /** A file in [dir] called [name], last written [ageMs] before [at]. */
    private fun written(dir: File, name: String, ageMs: Long, at: Long): File =
        File(dir, name).apply { writeText(name) }.also { it.setLastModified(at - ageMs) }

    @Test
    fun reportsOlderThanTheLimitAreDeletedOfEveryKind() {
        val dir = folder.newFolder("reports")
        val at = 1_800_000_000_000L
        written(dir, "report-car-20261101-080000.txt", 28 * day, at)
        written(dir, "report-bt-20261110-080000-2.txt", 15 * day, at)
        written(dir, "report-20261028-080000.txt", 32 * day, at) // from before kinds
        written(dir, "report-car-20261120-080000.txt", 13 * day, at)
        written(dir, "report-bt-20261128-080000.txt", day, at)
        assertEquals(3, ProblemReport.trimAutomatic(dir, 14 * day, at))
        assertEquals(listOf("report-bt-20261128-080000.txt", "report-car-20261120-080000.txt"), names(dir))
    }

    @Test
    fun trimmingLeavesEverythingButReportsAlone() {
        val dir = folder.newFolder("reports")
        val at = 1_800_000_000_000L
        written(dir, "notes.txt", 60 * day, at)
        written(dir, "other.tmp", 60 * day, at) // not a save of this app's
        File(dir, "report-car-20261001-080000.txt").apply { mkdir() }.setLastModified(at - 60 * day) // a folder
        assertEquals(0, ProblemReport.trimAutomatic(dir, 14 * day, at))
        assertEquals(listOf("notes.txt", "other.tmp", "report-car-20261001-080000.txt"), names(dir))
        assertEquals("no folder, no reports", 0, ProblemReport.trimAutomatic(File(dir, "missing"), 14 * day, at))
    }

    @Test
    fun whatACutShortSaveLeftGoesWithoutWaitingForASave() {
        // With automatic reports off no save comes to clean up, so the trim at each start does.
        val dir = folder.newFolder("reports")
        val at = 1_800_000_000_000L
        written(dir, "report-123.tmp", 60 * day, at)
        written(dir, "report-456.tmp", 11 * 60_000L, at)
        written(dir, "report-789.tmp", 60_000L, at) // may be being written right now
        assertEquals("not counted as reports", 0, ProblemReport.trimAutomatic(dir, 14 * day, at))
        assertEquals(listOf("report-789.tmp"), names(dir))
    }
}
