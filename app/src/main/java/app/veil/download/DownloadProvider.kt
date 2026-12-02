package app.veil.download

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import app.veil.VeilApp
import java.io.FileNotFoundException

/** Unexported: Android grants access only to the content URI explicitly opened by the user. */
class DownloadProvider : ContentProvider() {
    private val files get() = (requireNotNull(context).applicationContext as VeilApp).state.downloads.openings
    override fun onCreate() = true
    override fun getType(uri: Uri) = OpenDownloads.mime(files.task(uri))
    override fun query(uri: Uri,projection: Array<out String>?,selection: String?,selectionArgs: Array<out String>?,sortOrder: String?): Cursor {
        val task = files.task(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns).apply { addRow(columns.map { when (it) {
            OpenableColumns.DISPLAY_NAME -> task.name
            OpenableColumns.SIZE -> task.parts.sumOf { part -> part.length }
            else -> null
        } }) }
    }
    override fun openFile(uri: Uri,mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        return files.open(uri)
    }
    override fun insert(uri: Uri,values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri,values: ContentValues?,selection: String?,selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri,selection: String?,selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}
