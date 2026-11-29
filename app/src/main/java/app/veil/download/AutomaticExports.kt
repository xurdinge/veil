package app.veil.download

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import app.veil.core.Prefs
import kotlinx.coroutines.*

/** A serial queue keeps simultaneous completions from skipping or overlapping an export. */
class AutomaticExports(private val context: Context,private val prefs: Prefs,private val store: DownloadStore,
    private val exports: ExportOperations,private val scope: CoroutineScope) {
    private val pending = ArrayDeque<DownloadTask>()
    private val failed = mutableStateListOf<String>()
    private var job: Job? = null
    private var generation = 0L
    private var activeId: String? = null
    var running by mutableStateOf(false); private set
    val hasFailures get() = failed.isNotEmpty()
    var onChanged: (() -> Unit)? = null
    fun enqueue(task: DownloadTask) {
        if (!prefs.autoExport || task.vault || !task.authorized || task.state != DownloadState.COMPLETE ||
            prefs.exportFolder.isBlank() || prefs.askExportLocation || activeId == task.id || pending.any { it.id == task.id }) return
        pending.addLast(task); failed.remove(task.id)
        if (job?.isActive == true) return
        val epoch = generation
        running = true; onChanged?.invoke()
        job = scope.launch {
            try { while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                if (!next.authorized || !prefs.autoExport || prefs.askExportLocation || prefs.exportFolder.isBlank()) continue
                activeId = next.id
                var ticket: DownloadTask? = null
                try { ticket = Exporter(context,store).reserve(next); exports.toFolder(ticket,Uri.parse(prefs.exportFolder)) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (next.authorized && next.id !in failed) failed.add(next.id) }
                finally { ticket?.key?.fill(0); ticket?.authorized = false; if (generation == epoch) activeId = null }
            } } finally { if (generation == epoch) { running = false; job = null; onChanged?.invoke() } }
        }
    }
    fun retry(tasks: List<DownloadTask>) { val ids = failed.toSet(); tasks.filter { it.id in ids }.forEach(::enqueue) }
    fun cancel() { generation++; job?.cancel(); job = null; activeId = null; pending.clear(); failed.clear(); running = false; onChanged?.invoke() }
}
