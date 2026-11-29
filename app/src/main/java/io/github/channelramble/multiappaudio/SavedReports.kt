package io.github.channelramble.multiappaudio

import android.content.Context
import io.github.channelramble.multiappaudio.core.ProblemReport
import java.io.File

/**
 * The automatic problem reports kept on the phone. ProblemReport.saveAutomatic writes them to the
 * app's own external files, where since Android 11 no file manager can reach them, so the main
 * screen lists, opens, shares and deletes them, and [ReportsProvider] hands them to other apps.
 */
object SavedReports {
    /** ProblemReport's folder under getExternalFilesDir. */
    const val DIR = ProblemReport.DIR

    /** Null when shared storage isn't available. */
    fun dir(context: Context): File? = context.getExternalFilesDir(DIR)

    /**
     * The reports in [dir], every kind, newest first by the time in their names (the kind comes
     * before it, so the names alone don't sort that way). Other files are left out, and so are
     * the test builds' reports that nothing was taken out of (ProblemReport.unredacted).
     */
    fun list(dir: File?): List<File> = dir?.listFiles().orEmpty()
        .filter { it.isFile && isReport(it.name) }
        .mapNotNull { f -> ProblemReport.REPORT_FILE.matchEntire(f.name)?.let { f to it } }
        .sortedWith(
            compareByDescending<Pair<File, MatchResult>> { it.second.groupValues[2] }
                .thenByDescending { it.second.groupValues[3].toIntOrNull() ?: 1 }
        )
        .map { it.first }

    /**
     * Whether [name] is how ProblemReport names a report (ProblemReport.REPORT_FILE) with the
     * addresses and names taken out: one without (ProblemReport.unredacted) can't be opened or
     * shared, even by its name.
     */
    fun isReport(name: String): Boolean = ProblemReport.REPORT_FILE.matches(name) && !ProblemReport.unredacted(name)

    /** The report called [name] in [dir]; null for any other name, so no path can lead elsewhere. */
    fun find(dir: File?, name: String?): File? {
        if (dir == null || name == null || !isReport(name)) return null
        return File(dir, name).takeIf { it.isFile }
    }

    /**
     * Deletes every report in [dir]; returns how many went. What a cut-short save left (nearly a
     * whole report, not listed) goes too, whatever its age, and so do the unredacted reports (not
     * listed either, nor counted): the user asked for all of them to go.
     */
    fun deleteAll(dir: File?): Int {
        val gone = list(dir).count { it.delete() }
        if (dir != null) {
            ProblemReport.dropUnfinished(dir, before = Long.MAX_VALUE)
            dir.listFiles().orEmpty().filter { it.isFile && ProblemReport.unredacted(it.name) }.forEach { it.delete() }
        }
        return gone
    }
}
