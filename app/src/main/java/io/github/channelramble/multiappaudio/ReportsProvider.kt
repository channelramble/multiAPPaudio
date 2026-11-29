package io.github.channelramble.multiappaudio

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands an automatic problem report (see [SavedReports]) to the app the user opens or shares it
 * with. The app has no AndroidX, so this is its own FileProvider, cut down to what that needs. It
 * isn't exported: another app can read a report only through the one-off grant on the intent the
 * user sends, only report files, and only read them. URIs are content://<package>.reports/<name>.
 */
class ReportsProvider : ContentProvider() {

    override fun onCreate() = true

    private fun fileFor(uri: Uri): File? {
        val context = context ?: return null
        if (uri.pathSegments.size != 1) return null
        return SavedReports.find(SavedReports.dir(context), uri.lastPathSegment)
    }

    override fun getType(uri: Uri): String? = if (fileFor(uri) != null) MIME else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Reports are read-only")
        val file = fileFor(uri) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** The name and size: what an app asks a shared file for, to show and attach it. */
    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?,
    ): Cursor? {
        val file = fileFor(uri) ?: return null
        val columns = (projection ?: COLUMNS).filter { it in COLUMNS }.toTypedArray()
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) file.name else file.length() })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException(READ_ONLY)

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException(READ_ONLY)

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException(READ_ONLY)

    companion object {
        const val MIME = "text/plain"
        private const val READ_ONLY = "Reports are read-only"
        private val COLUMNS = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)

        /** As in the manifest, which builds it from the package (debug builds have their own). */
        fun authority(context: Context) = "${context.packageName}.reports"

        fun uri(context: Context, file: File): Uri =
            Uri.Builder().scheme("content").authority(authority(context)).appendPath(file.name).build()
    }
}
