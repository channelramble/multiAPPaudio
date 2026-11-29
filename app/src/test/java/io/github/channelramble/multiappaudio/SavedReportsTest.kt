package io.github.channelramble.multiappaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SavedReportsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Named the way ProblemReport.saveAutomatic names them: the kind, then the time. */
    private val older = "report-car-20261128-224330.txt"
    private val newer = "report-bt-20261129-001055.txt"

    /** Named the way the test builds up to 0.6.0-rc8 named theirs (as seen on the razr): no kind. */
    private val unredacted = "report-20261129-001534.txt"

    private fun folder(vararg files: String): File = tmp.newFolder(SavedReports.DIR).also { dir ->
        for (name in files) File(dir, name).writeText(name)
    }

    @Test
    fun listsOnlyReportsNewestFirst() {
        val dir = folder(older, newer, "notes.txt", "$newer.tmp")
        File(dir, "report-car-20261130-000000.txt").mkdir() // a folder, whatever its name
        assertEquals(listOf(newer, older), SavedReports.list(dir).map { it.name })
    }

    @Test
    fun listsTheReportsOfEveryKindByTheirTime() {
        // The kind comes first, so their names don't sort by time, and a second report in the
        // same second ends in "-2".
        val dir = folder(
            older, "report-car-20261128-235959.txt", "report-bt-20261129-001055.txt",
            "report-car-20261129-001056.txt", "report-car-20261129-001056-2.txt", "report-other-20261128-120000.txt",
        )
        assertEquals(
            listOf(
                "report-car-20261129-001056-2.txt", "report-car-20261129-001056.txt", "report-bt-20261129-001055.txt",
                "report-car-20261128-235959.txt", older, "report-other-20261128-120000.txt",
            ),
            SavedReports.list(dir).map { it.name },
        )
        assertNotNull(SavedReports.find(dir, "report-bt-20261129-001055.txt"))
        assertNull(SavedReports.find(dir, "report-car-x.txt"))
        assertNull(SavedReports.find(dir, "report-car-20261129-001056-2.txt/../../secret.txt"))
    }

    @Test
    fun findsAReportByItsNameAndNothingElse() {
        val dir = folder(newer)
        tmp.newFile("secret.txt")
        assertNotNull(SavedReports.find(dir, newer))
        assertNull(SavedReports.find(dir, "../secret.txt"))
        assertNull(SavedReports.find(dir, "$newer/../../secret.txt"))
        assertNull(SavedReports.find(dir, "report-car-20261130-000000.txt")) // not there
        assertNull(SavedReports.find(dir, null))
        assertNull(SavedReports.find(null, newer))
    }

    @Test
    fun reportsNothingWasTakenOutOfAreNeitherListedNorHandedOut() {
        // The test builds up to rc8 saved full Bluetooth addresses and device names in them, and
        // an update keeps them: the screen would list them, and ReportsProvider share them as
        // they are.
        val dir = folder(unredacted, newer)
        assertEquals(listOf(newer), SavedReports.list(dir).map { it.name })
        assertFalse(SavedReports.isReport(unredacted))
        assertNull(SavedReports.find(dir, unredacted))
        // Delete all takes them too, counting only what the screen showed.
        assertEquals(1, SavedReports.deleteAll(dir))
        assertEquals(emptyList<String>(), dir.list()?.toList())
    }

    @Test
    fun deletesEveryReportAndNothingElse() {
        val dir = folder(older, newer, "notes.txt")
        assertEquals(2, SavedReports.deleteAll(dir))
        assertTrue(SavedReports.list(dir).isEmpty())
        assertTrue(File(dir, "notes.txt").exists())
    }

    @Test
    fun deletingAllAlsoTakesWhatACutShortSaveLeft() {
        // A save the process died in leaves nearly a whole report. It isn't listed, but it must go.
        val dir = folder(older, "report-4821.tmp", "notes.txt")
        assertEquals("only real reports are counted", 1, SavedReports.deleteAll(dir))
        assertEquals(listOf("notes.txt"), dir.list()?.sorted())
    }

    @Test
    fun withoutStorageThereAreNone() {
        assertTrue(SavedReports.list(null).isEmpty())
        assertEquals(0, SavedReports.deleteAll(null))
    }
}
