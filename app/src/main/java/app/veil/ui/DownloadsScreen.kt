package app.veil.ui

import app.veil.ui.theme.VeilCheckbox as Checkbox

import app.veil.R
import app.veil.core.tr
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import app.veil.ui.theme.VeilTextButton as TextButton
import app.veil.ui.theme.VeilButton as Button
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.browser.ResourceKind
import app.veil.download.*
import app.veil.ui.theme.*
import app.veil.ui.theme.VeilAlertDialog as AlertDialog
import kotlinx.coroutines.*
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DownloadsScreen(app: AppState) {
    val c = C.c
    val all = app.downloads.tasks.filter { it.vault == app.downloadsPrivate }
    var filter by remember(app.downloadsPrivate) { mutableStateOf(DownloadCategory.ALL) }
    val visible = all.filter { filter.matches(it) }
    val ongoing = visible.filter { it.state != DownloadState.COMPLETE }
    val completed = visible.filter { it.state == DownloadState.COMPLETE }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selecting by remember(app.downloadsPrivate) { mutableStateOf(false) }
    var selected by remember(app.downloadsPrivate,filter) { mutableStateOf(setOf<String>()) }
    val visibleIds = if (selecting) visible.mapTo(mutableSetOf()) { it.id } else emptySet<String>()
    LaunchedEffect(visibleIds) { selected = selected.intersect(visibleIds) }
    var menu by remember { mutableStateOf<DownloadTask?>(null) }
    var newDownload by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<DownloadTask?>(null) }
    var export by remember { mutableStateOf<List<DownloadTask>?>(null) }
    var requestAudio by remember { mutableStateOf(false) }
    val audioFormats = remember { mutableStateMapOf<String,AudioExportFormat?>() }
    LaunchedEffect(menu?.id,export?.map { it.id }) {
        (listOfNotNull(menu)+export.orEmpty()).filter { it.state == DownloadState.COMPLETE && it.resource.kind in listOf(ResourceKind.VIDEO,ResourceKind.AUDIO) && it.id !in audioFormats }.forEach { task ->
            audioFormats[task.id] = withContext(Dispatchers.IO) { runCatching { AudioExport.inspect(app.downloads.store,task) }.getOrNull() }
        }
    }
    val date = remember { SimpleDateFormat("MM-dd", Locale.CHINA) }
    fun toggle(task: DownloadTask) { selected = if (task.id in selected) selected - task.id else selected + task.id }
    val glass = S.current.material.glass
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    @Composable fun filters() {
        LazyRow(Modifier.fillMaxWidth().padding(vertical = D.s2),contentPadding = PaddingValues(horizontal = D.s4),
            horizontalArrangement = Arrangement.spacedBy(D.s2)) {
            items(DownloadCategory.entries) { category ->
                DownloadFilter(category.label,filter == category) { filter = category }
            }
        }
    }
    NativeStylePage {
    Column(Modifier.fillMaxSize().background(if (glass) androidx.compose.ui.graphics.Color.Transparent else c.bg).statusBarsPadding().navigationBarsPadding()) {
        TopBar(if (selecting) tr(R.string.ui_selected ,(selected.size).toString()) else if (glass && listState.firstVisibleItemIndex == 0) "" else tr(R.string.ui_downloads), { if (selecting) { selecting = false; selected = emptySet() } else app.downloadsOpen = false }) {
            if (selecting) {
                val checked = visibleIds.isNotEmpty() && selected.containsAll(visibleIds)
                IconBtn(if (checked) Icons.Rounded.Deselect else Icons.Rounded.SelectAll,
                    tr(if (checked) R.string.download_deselect_all else R.string.download_select_all),
                    enabled = visibleIds.isNotEmpty(), onClick = { selected = if (checked) emptySet() else visibleIds })
                TextButton(enabled = completed.any { it.id in selected }, onClick = { export = completed.filter { it.id in selected } }) { Text(tr(R.string.ui_export), style = T.bodyStrong) }
                IconBtn(Icons.Rounded.DeleteOutline, tr(R.string.ui_delete), enabled = selected.isNotEmpty(), onClick = {
                    val deleting = visible.filter { it.id in selected }; selected = emptySet(); selecting = false
                    scope.launch { deleting.forEach { app.downloads.delete(it) } }
                })
            } else {
                IconBtn(Icons.Rounded.Add, tr(R.string.download_new), onClick = { newDownload = true })
                IconBtn(Icons.Rounded.Settings, tr(R.string.ui_download_settings), onClick = { app.openSettings(SettingsPage.DOWNLOAD) })
                TextButton(onClick = { selecting = true }) { Text(tr(R.string.ui_select), style = T.bodyStrong) }
            }
        }
        if (!glass) filters()
        LazyColumn(Modifier.weight(1f),state = listState, contentPadding = PaddingValues(bottom = D.s6)) {
            if (glass) {
                item { Text(tr(R.string.ui_downloads),style = T.large,color = c.text,modifier = Modifier.padding(horizontal = D.s6,vertical = D.s2)) }
                stickyHeader { Box(Modifier.styleSurface(c.bg,outline = false)) { filters() } }
            }
            if (app.downloads.loading) item { Box(Modifier.fillMaxWidth().padding(D.touch), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = c.accent, modifier = Modifier.size(D.icon))
            } }
            if (!app.downloads.loading && visible.isEmpty()) item {
                Text((if (app.downloadsPrivate) app.downloads.privateError else app.downloads.loadError).ifBlank { if (filter == DownloadCategory.ALL) tr(R.string.ui_no_downloads_yet) else tr(R.string.ui_no_downloads_in ,(filter.label).toString()) }, style = T.body, color = c.textDim, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = D.touch * 2))
            }
            if (!app.downloadsPrivate && app.downloads.automaticExports.hasFailures) item {
                ListRow(tr(R.string.ui_auto_export_failed),trailing = {
                    TextButton(onClick = { app.downloads.automaticExports.retry(app.downloads.tasks.toList()) }) { Text(tr(R.string.ui_retry)) }
                })
            }
            if (ongoing.isNotEmpty()) item { SectionLabel(tr(R.string.ui_in_progress)) }
            items(ongoing, key = { it.id }) { task ->
                Column(Modifier.padding(horizontal = D.s4, vertical = D.s1).fillMaxWidth().styleSurface(c.surface,elevation = 2.dp).combinedClickable(onClick = { if (selecting) toggle(task) }, onLongClick = { menu = task })) {
                    ListRow(task.name, caption = if (task.error.isNotEmpty()) task.error else listOf(task.state.label,
                        if (task.total > 0) "${(task.progress * 100).toInt()}%" else fileSize(task.received),
                        if (task.speed > 0) "${fileSize(task.speed)}/s" else "").filter { it.isNotEmpty() }.joinToString(" · "),
                        leading = { ResourceTile(task.resource.kind) }, trailing = {
                            if (selecting) Checkbox(task.id in selected, { toggle(task) })
                            else IconBtn(when { task.state == DownloadState.RECORDING -> Icons.Rounded.Stop; task.active -> Icons.Rounded.Pause; else -> Icons.Rounded.PlayArrow },
                                if (task.state == DownloadState.RECORDING) tr(R.string.ui_stop_recording) else if (task.active) tr(R.string.ui_pause) else tr(R.string.ui_resume), onClick = {
                                    if (task.state == DownloadState.RECORDING) app.downloads.stopRecording(task)
                                    else if (task.active) app.downloads.pause(task) else { app.downloads.resume(task); requestDownloadNotifications(app) }
                                })
                        })
                    LinearProgressIndicator(progress = { task.progress },modifier = Modifier.fillMaxWidth().height(D.s1),
                        color = c.accent,trackColor = c.pill)
                }
            }
            if (completed.isNotEmpty()) item { SectionLabel(tr(R.string.ui_completed)) }
            items(completed, key = { it.id }) { task ->
                Row(Modifier.padding(horizontal = D.s4, vertical = D.s1).fillMaxWidth().styleSurface(c.surface,elevation = 2.dp).combinedClickable(onClick = {
                        if (selecting) toggle(task)
                        else if (task.resource.kind !in listOf(ResourceKind.OTHER,ResourceKind.SUBTITLE) || (task.pdf && Build.VERSION.SDK_INT >= 30)) app.previewTask = task
                        else app.openDownloadedFile?.invoke(task)
                    }, onLongClick = { menu = task }).padding(D.s4), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(D.s4)) {
                    DownloadThumbnail(app, task)
                    Column(Modifier.weight(1f)) {
                        Text(task.name, style = T.body, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(D.s1))
                        val host = runCatching { URI(task.resource.page.ifBlank { task.resource.url }).host }.getOrNull().orEmpty()
                        Text(listOf(fileSize(task.total), host, date.format(Date(task.added))).filter { it.isNotBlank() }.joinToString(" · "), style = T.caption, color = c.textDim)
                    }
                    if (selecting) Checkbox(task.id in selected, { toggle(task) })
                }
            }
        }
    }
    }
    if (newDownload) NewDownloadSheet(app) { newDownload = false }
    menu?.let { task -> VeilSheet({ menu = null }) {
        if (task.state == DownloadState.COMPLETE && !task.media) ListRow(tr(R.string.ui_open),onClick = { menu = null; app.openDownloadedFile?.invoke(task) })
        if (task.state == DownloadState.COMPLETE) ListRow(tr(R.string.ui_export), onClick = { menu = null; export = listOf(task) })
        if (task.state == DownloadState.COMPLETE && task.resource.kind == ResourceKind.VIDEO) {
            val audio = audioFormats[task.id]
            ListRow(tr(R.string.audio_export),titleColor = if (audio != null) c.text else c.textDim,
                caption = if (task.id in audioFormats && audio == null) tr(R.string.audio_unavailable) else null,
                onClick = if (audio != null) ({ menu = null; requestAudio = true; export = listOf(task) }) else null)
        }
        if (task.subtitleFailed) ListRow(tr(R.string.subtitle_download_failed),titleColor = c.danger)
        ListRow(tr(R.string.ui_rename), onClick = { menu = null; rename = task })
        ListRow(tr(R.string.ui_copy_source_url), onClick = { menu = null; copySensitive(context, task.resource.page.ifBlank { task.resource.url }); app.browser.host?.toast(tr(R.string.ui_copied)) })
        ListRow(tr(R.string.ui_delete), titleColor = c.danger, onClick = { menu = null; scope.launch { app.downloads.delete(task) } })
    } }
    rename?.let { task ->
        var name by remember(task) { mutableStateOf(task.name) }
        AlertDialog(onDismissRequest = { rename = null }, title = { Text(tr(R.string.ui_rename), style = T.title) },
            text = { StyleDialogWindow(); FieldBox { PrivateField(name, { name = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_name), autoFocus = true, selectAll = true) } },
            confirmButton = { TextButton(onClick = { rename = null; scope.launch { app.downloads.rename(task, name) } }) { Text(tr(R.string.ui_save)) } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text(tr(R.string.ui_cancel)) } }, containerColor = c.surface)
    }
    export?.let { tasks ->
        var deleteAfter by remember(tasks) { mutableStateOf(false) }
        var onlyAudio by remember(tasks) { mutableStateOf(requestAudio) }
        val canAudio = tasks.isNotEmpty() && tasks.all { audioFormats[it.id] != null }
        VeilSheet({ export = null; requestAudio = false }) {
            if (tasks.any { it.resource.kind == ResourceKind.VIDEO || it.resource.kind == ResourceKind.AUDIO }) {
                SwitchRow(tr(R.string.audio_only),onlyAudio,enabled = canAudio) { onlyAudio = it }
                if (onlyAudio && tasks.any { audioFormats[it.id]?.webm == true }) Text(tr(R.string.audio_webm_notice),style = T.caption,color = c.textDim,modifier = Modifier.padding(horizontal = D.s4))
            }
            SwitchRow(tr(R.string.ui_delete_the_copy_in_veil_after_exporting), deleteAfter) { deleteAfter = it }
            Button(enabled = tasks.isNotEmpty() && (!onlyAudio || canAudio),modifier = Modifier.fillMaxWidth().padding(D.s4).heightIn(min = D.touch),
                shape = RoundedCornerShape(S.card),onClick = {
                    export = null; requestAudio = false
                    if (tasks.isNotEmpty()) {
                        if (onlyAudio) app.exportAudioFiles?.invoke(tasks,deleteAfter) else app.exportFiles?.invoke(tasks, deleteAfter)
                    }
                }) { Text(tr(R.string.ui_export),style = T.bodyStrong) }
        }
    }
}

@Composable
private fun DownloadThumbnail(app: AppState, task: DownloadTask) {
    var image by remember(task.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(task.id) {
        val bitmap = withContext(Dispatchers.IO) { runCatching { previewThumbnail(app.downloads.store, task) }.getOrNull() }
        image = bitmap?.asImageBitmap()
    }
    Box(Modifier.size(D.tile).styleSurface(C.c.pill,outline = S.current.eink), contentAlignment = Alignment.Center) {
        if (image != null) Image(image!!, null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,colorFilter = einkImageFilter())
        else Icon(resourceIcon(task.resource.kind), null, tint = C.c.textDim, modifier = Modifier.size(D.icon))
    }
}
