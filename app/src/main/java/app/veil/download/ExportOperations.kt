package app.veil.download

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.*
import java.util.UUID

/** Progress belongs to the operation, so leaving a screen does not hide or restart it. */
class ExportOperations(private val context: Context, private val store: DownloadStore) {
    private val running = mutableStateMapOf<String, Float>()
    private val handler = Handler(Looper.getMainLooper())
    val progress: Float? get() = running.values.takeIf { it.isNotEmpty() }?.average()?.toFloat()
    var onChanged: (() -> Unit)? = null

    suspend fun export(task: DownloadTask, uri: Uri, original: Boolean = false) {
        val id = UUID.randomUUID().toString()
        withContext(Dispatchers.Main.immediate) { running[id] = 0f; onChanged?.invoke() }
        try {
            withContext(Dispatchers.IO) {
                Exporter(context, store).export(task, uri, original) { value ->
                    handler.post { if (id in running) running[id] = value }
                }
            }
        } finally { withContext(NonCancellable + Dispatchers.Main.immediate) { running.remove(id); onChanged?.invoke() } }
    }

    suspend fun toFolder(task: DownloadTask, tree: Uri): Uri = withContext(Dispatchers.IO) {
        val exporter = Exporter(context, store)
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var result: Uri? = null
        val sidecars = mutableListOf<Uri>()
        try {
            result = DocumentsContract.createDocument(resolver, parent, exporter.mime(task), exporter.filename(task)) ?: error("create")
            try { export(task, result) }
            catch (_: OriginalExportRequired) {
                DocumentsContract.deleteDocument(resolver, result); result = null
                check(exporter.canExportOriginal(task))
                result = DocumentsContract.createDocument(resolver, parent, exporter.mime(task, true), exporter.filename(task, true)) ?: error("create")
                export(task, result, true)
            }
            if (task.audioExport == null && task.subtitles.isNotEmpty()) {
                val actual = resolver.query(result,arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: exporter.filename(task)
                val base = actual.substringBeforeLast('.')
                task.subtitles.forEachIndexed { index,subtitle ->
                    val language = subtitle.language.filter { it.isLetterOrDigit() || it == '-' }.take(24)
                    val name = base+(if (index == 0) "" else ".${language.ifBlank { "sub" }}-${index+1}")+".srt"
                    val bytes = DecryptedInput(store,task,subtitle.parts).use { input ->
                        val buffer = input.readBytes(); try { app.veil.subtitle.SubtitleText.srt(app.veil.subtitle.SubtitleText.parse(app.veil.subtitle.SubtitleText.decode(buffer))).toByteArray() }
                        finally { buffer.fill(0) }
                    }
                    try {
                        val uri = DocumentsContract.createDocument(resolver,parent,"application/x-subrip",name) ?: error("create subtitle")
                        sidecars += uri
                        resolver.openOutputStream(uri,"wt")!!.use { it.write(bytes) }
                    } finally { bytes.fill(0) }
                }
            }
            result
        } catch (e: Throwable) {
            withContext(NonCancellable) { (sidecars+listOfNotNull(result)).forEach { runCatching { DocumentsContract.deleteDocument(resolver,it) } } }
            throw e
        }
    }
}
