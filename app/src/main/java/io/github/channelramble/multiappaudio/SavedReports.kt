package io.github.channelramble.multiappaudio

import android.content.Context
import java.io.File

/**
 * The automatic problem reports kept on the phone. ProblemReport.saveAutomatic writes them to the
 * app's own external files, where since Android 11 no file manager can reach them, so the main
 * screen lists, opens, shares and deletes them, and [ReportsProvider] hands them to other apps.
 */
object SavedReports {
    /** ProblemReport's folder under getExternalFilesDir. */
    const val DIR = "reports"

    /** How ProblemReport names them: report-yyyyMMdd-HHmmss.txt. */
    private val NAME = Regex("""report-\d{8}-\d{6}\.txt""")

    /** Null when shared storage isn't available. */
    fun dir(context: Context): File? = context.getExternalFilesDir(DIR)

    /** The reports in [dir], newest first (the name carries the time). Other files are left out. */
    fun list(dir: File?): List<File> =
        dir?.listFiles()?.filter { it.isFile && isReport(it.name) }?.sortedByDescending { it.name }.orEmpty()

    fun isReport(name: String): Boolean = NAME.matches(name)

    /** The report called [name] in [dir]; null for any other name, so no path can lead elsewhere. */
    fun find(dir: File?, name: String?): File? {
        if (dir == null || name == null || !isReport(name)) return null
        return File(dir, name).takeIf { it.isFile }
    }

    /** Deletes every report in [dir]; returns how many went. */
    fun deleteAll(dir: File?): Int = list(dir).count { it.delete() }
}
