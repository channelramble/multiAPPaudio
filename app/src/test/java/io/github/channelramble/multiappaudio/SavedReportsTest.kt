package io.github.channelramble.multiappaudio

import org.junit.Assert.assertEquals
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

    /** Named the way ProblemReport.saveAutomatic named them before 0.6.0 (as seen on the razr). */
    private val older = "report-20261128-224330.txt"
    private val newer = "report-20261129-001055.txt"

    private fun folder(vararg files: String): File = tmp.newFolder(SavedReports.DIR).also { dir ->
        for (name in files) File(dir, name).writeText(name)
    }

    @Test
    fun listsOnlyReportsNewestFirst() {
        val dir = folder(older, newer, "notes.txt", "$newer.tmp")
        File(dir, "report-20261130-000000.txt").mkdir() // a folder, whatever its name
        assertEquals(listOf(newer, older), SavedReports.list(dir).map { it.name })
    }

    @Test
    fun listsTheReportsOfEveryKindByTheirTime() {
        // As ProblemReport names them since 0.6.0: the kind comes first, so their names don't
        // sort by time, and a second report in the same second ends in "-2".
        val dir = folder(
            older, "report-car-20261128-235959.txt", "report-bt-20261129-001055.txt",
            "report-car-20261129-001056.txt", "report-car-20261129-001056-2.txt",
        )
        assertEquals(
            listOf(
                "report-car-20261129-001056-2.txt", "report-car-20261129-001056.txt", "report-bt-20261129-001055.txt",
                "report-car-20261128-235959.txt", older,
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
        assertNull(SavedReports.find(dir, "report-20261130-000000.txt")) // not there
        assertNull(SavedReports.find(dir, null))
        assertNull(SavedReports.find(null, newer))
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
