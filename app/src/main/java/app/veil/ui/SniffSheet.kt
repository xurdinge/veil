package app.veil.ui

import app.veil.ui.theme.VeilRadioButton as RadioButton

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import app.veil.core.SniffDepth
import app.veil.download.*
import app.veil.subtitle.SubtitleTrack
import app.veil.ui.theme.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Composable
fun SniffSheet(app: AppState) {
    val c = C.c
    val tab = app.sniffTab
    val resources = tab?.sniffer?.displayResources.orEmpty()
    var filter by remember(tab,tab?.sniffer?.generation) { mutableStateOf<ResourceKind?>(null) }
    var showSmall by remember(tab,tab?.sniffer?.generation) { mutableStateOf(false) }
    val hiddenImages = resources.count { !it.defaultVisible }
    val shownResources = resources.filter { showSmall || it.defaultVisible }
    val filtered = shownResources.filter { filter == null || it.kind == filter }
    val plans = remember(tab, tab?.sniffer?.generation) { mutableStateMapOf<String, MediaPlan>() }
    val rejected = remember(tab, tab?.sniffer?.generation) { mutableStateMapOf<String, Boolean>() }
    var inspection by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf<Resource?>(null) }
    var binding by remember { mutableStateOf<Resource?>(null) }
    var bulk by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val thumbnails = remember(tab, tab?.sniffer?.generation) { ResourceThumbnails(app.downloads.fetcher, app.downloads.planner) }
    DisposableEffect(thumbnails) { onDispose { thumbnails.close() } }
    val owner = remember { "inspect:${java.util.UUID.randomUUID()}" }
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val scrollControls = LocalDensity.current.fontScale > 1.2f || window < 480.dp
    val panelScroll = rememberScrollState()
    val active = app.downloads.tasks.count { it.vault == (tab?.vault == true) && it.active }
    LaunchedEffect(resources.map { it.url }, inspection) {
        val slots = Semaphore(2)
        resources.filter { it.playlist && it.url !in plans && it.url !in rejected }.map { resource -> launch {
            slots.withPermit {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val root = app.downloads.planner.inspect(owner, resource)
                        if (root.variants.any { v -> v.tracks.any { it.playlist != null } }) {
                            val selected = app.downloads.planner.load(owner, resource, root.choose("").id)
                            root.copy(live = selected.live, durationUs = selected.durationUs)
                        } else root
                    }
                    plans[resource.url] = result
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    val drm = e is DownloadFailure && e.drm
                    rejected[resource.url] = drm
                    if (drm) tab?.sniffer?.reject(resource.url)
                }
            }
        } }.joinAll()
    }
    DisposableEffect(owner) { onDispose { app.downloads.scope.launch(Dispatchers.IO) { app.downloads.fetcher.cancel(owner) } } }
    fun start(resource: Resource, selection: String = "") {
        scope.launch {
            try {
                app.startDownloads(listOf(resource.copy(title = tab?.label.orEmpty()) to selection))
                requestDownloadNotifications(app)
            } catch (e: Exception) { app.browser.host?.toast(e.message ?: tr(R.string.ui_download_failed)) }
        }
    }
    VeilSheet({ app.sniffOpen = false }) {
        Column(Modifier.fillMaxWidth().weight(1f,fill = false).then(if (scrollControls) Modifier.verticalScroll(panelScroll) else Modifier)) {
        Row(Modifier.fillMaxWidth().height(D.bar).padding(start = D.s4, end = D.s2), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.ui_sniffer_e3a26 ,(shownResources.size).toString()), style = T.title, color = c.text, modifier = Modifier.weight(1f))
            TextButton(onClick = { app.openDownloads(tab?.vault == true) }) {
                Text(if (active > 0) tr(R.string.ui_downloads_e2488 ,(active).toString()) else tr(R.string.ui_downloads), style = T.bodyStrong, color = c.accent)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = c.accent, modifier = Modifier.size(D.icon))
            }
        }
        LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = D.s4),
            horizontalArrangement = Arrangement.spacedBy(D.s2)) {
            items(listOf<ResourceKind?>(null) + ResourceKind.entries) { kind ->
                val count = shownResources.count { kind == null || it.kind == kind }
                DownloadFilter((kind?.label ?: tr(R.string.ui_all)) + if (count > 0 && kind != null) " $count" else "",filter == kind) { filter = kind }
            }
        }
        Hairline()
        SniffDepthInline(tab?.sniffer?.depth ?: SniffDepth.from(app.prefs.sniffDepth),app::setSniffDepth)
        if (tab != null) SwitchRow(tr(R.string.ui_record_playback),tab.sniffer.recording) { enabled -> scope.launch {
            if (!enabled || app.confirmRecordingStart()) {
                if (tab in app.browser.tabs) { tab.sniffer.requestRecording(enabled); if (enabled) tab.session.reload() }
            }
        } }
        if (tab?.sniffer?.recordingError?.isNotEmpty() == true) Text(tab.sniffer.recordingError,style = T.caption,color = c.danger,modifier = Modifier.padding(horizontal = D.s4))
        val visible = filtered.filter { rejected[it.url] != true }
        LazyColumn(Modifier.fillMaxWidth().then(if (scrollControls) Modifier else Modifier.weight(1f,fill = false))
            .heightIn(min = 128.dp, max = window * 0.48f)) {
            if (visible.isEmpty()) item {
                Text(tr(R.string.ui_no_downloadable_resources_on_this_page), style = T.body, color = c.textDim, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = D.touch))
            }
            items(visible, key = { it.url }) { resource ->
                val plan = plans[resource.url]
                val existing = app.downloads.find(resource)
                val format = when {
                    resource.mime.contains("mpegurl") || resource.url.substringBefore('?').endsWith(".m3u8", true) -> "HLS"
                    resource.mime.contains("dash+xml") || resource.url.substringBefore('?').endsWith(".mpd", true) -> "DASH"
                    else -> resource.name.substringAfterLast('.', resource.mime.substringAfter('/')).uppercase().take(12)
                }
                val caption = listOf(format, plan?.choose("")?.height?.takeIf { it > 0 }?.let { "${it}p" },
                    if (plan?.live == true) tr(R.string.ui_live) else plan?.durationUs?.takeIf { it > 0 }?.let { mediaTime(it / 1000) }, fileSize(resource.size).ifEmpty { null })
                    .filterNotNull().joinToString(" · ")
                val action = { if (resource.playlist) choosing = resource else start(resource) }
                val canPreview = resource.kind !in listOf(ResourceKind.OTHER,ResourceKind.SUBTITLE) || (android.os.Build.VERSION.SDK_INT >= 30 &&
                    (resource.mime.equals("application/pdf", true) || resource.name.endsWith(".pdf", true)))
                val preview = {
                    if (resource.kind == ResourceKind.SUBTITLE) binding = resource
                    else if (existing?.state == DownloadState.COMPLETE && canPreview) app.previewTask = existing
                    else if (canPreview) app.previewResource = ResourcePreview(resource.copy(headers = resource.headers.toMap()), plan?.choose("")?.height ?: 0)
                    else action()
                }
                ListRow(if (resource.playlist) tab?.label ?: resource.name else resource.name, caption = caption,
                    leading = { SniffThumbnail(thumbnails, resource) }, onClick = preview,
                    trailing = { IconBtn(if (existing != null && existing.state != DownloadState.FAILED) Icons.Rounded.Check else Icons.Rounded.Download,
                        tr(R.string.ui_download_action), onClick = action, tint = if (existing != null) c.accent else c.text) })
                if (resource.kind == ResourceKind.VIDEO) {
                    val subtitles = (resource.subtitles+plan?.choose("")?.subtitles.orEmpty()).distinctBy { it.id }
                    subtitles.forEach { subtitle ->
                        ListRow(subtitle.label.ifBlank { tr(R.string.subtitle_title) },caption = subtitle.language.ifBlank { tr(R.string.subtitle_language_unknown) },
                            leading = { Icon(Icons.Rounded.ClosedCaption,null,tint = c.textDim) },
                            modifier = Modifier.padding(start = D.s6),onClick = {})
                    }
                }
            }
            if (hiddenImages > 0 && (filter == null || filter == ResourceKind.IMAGE)) item {
                SwitchRow(tr(R.string.ui_show_small_images_and_icons ,(hiddenImages).toString()),showSmall) { showSmall = it }
            }
        }
        Hairline()
        if (app.prefs.autoClear) Text(tr(R.string.ui_unfinished_downloads_are_deleted_when_you_leave_veil), style = T.caption, color = c.textDim,
            modifier = Modifier.padding(horizontal = D.s4, vertical = D.s2))
        Button(enabled = visible.isNotEmpty() && !bulk, modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2).heightIn(min = D.touch),
            shape = RoundedCornerShape(S.card),onClick = {
            bulk = true
            scope.launch {
                try {
                    app.startDownloads(visible.filter { app.downloads.find(it) == null }.map { r ->
                        r.copy(title = tab?.label.orEmpty()) to plans[r.url]?.choose("")?.id.orEmpty()
                    })
                    requestDownloadNotifications(app)
                } catch (e: Exception) { app.browser.host?.toast(e.message ?: tr(R.string.ui_download_failed)) }
                finally { bulk = false }
            }
        }) { Text(tr(R.string.ui_download_all ,(visible.size).toString()), style = T.bodyStrong) }
        }
    }
    binding?.let { subtitle -> VeilSheet({ binding = null }) {
        Text(tr(R.string.subtitle_bind_title),style = T.title,color = c.text,modifier = Modifier.padding(D.s4))
        val videos = resources.filter { it.kind == ResourceKind.VIDEO }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = window*.5f)) {
            items(videos,key = { it.url }) { video -> ListRow(video.title.ifBlank { video.name },caption = video.name,onClick = {
                binding = null
                val source = subtitle.subtitles.firstOrNull() ?: SubtitleTrack(subtitle.url,label = subtitle.name,mime = subtitle.mime)
                tab?.sniffer?.attachSubtitle(video.url,source)
                app.downloads.find(video)?.takeIf { it.state == DownloadState.COMPLETE }?.let { task -> scope.launch {
                    try { app.downloads.attachSubtitle(task,source,subtitle); app.browser.host?.toast(tr(R.string.subtitle_bound)) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { app.browser.host?.toast(tr(R.string.subtitle_download_failed)) }
                } }
            }) }
        }
    } }
    choosing?.let { resource ->
        val plan = plans[resource.url]
        var selected by remember(resource, plan) { mutableStateOf(plan?.choose("")?.id.orEmpty()) }
        VeilSheet({ choosing = null }) {
            Text(tr(R.string.ui_quality), style = T.title, color = c.text, modifier = Modifier.padding(D.s4))
            if (plan == null) Box(Modifier.fillMaxWidth().height(D.touch), contentAlignment = Alignment.Center) {
                if (resource.url in rejected) TextButton(onClick = { rejected.remove(resource.url); inspection++ }) {
                    Text(tr(R.string.ui_retry), style = T.bodyStrong)
                } else CircularProgressIndicator(color = c.accent, modifier = Modifier.size(D.icon))
            }
            if (plan != null) LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                items(plan.variants.sortedByDescending { it.height * 1_000_000L + it.bitrate }, key = { it.id }) { variant ->
                    val estimate = if (plan.durationUs > 0 && variant.bitrate > 0) fileSize(variant.bitrate * plan.durationUs / 8_000_000) else ""
                    ListRow(variant.label, caption = estimate.takeIf { it.isNotEmpty() }?.let { tr(R.string.ui_about_e6772 ,(it).toString()) }, onClick = { selected = variant.id },
                        trailing = { RadioButton(selected == variant.id, onClick = { selected = variant.id }) })
                }
            }
            Button(enabled = plan != null, modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2).heightIn(min = D.touch),
                shape = RoundedCornerShape(S.card),onClick = {
                choosing = null; start(resource, selected)
            }) { Text(if (plan?.live == true) tr(R.string.ui_record) else tr(R.string.ui_download_action), style = T.bodyStrong) }
        }
    }
}

@Composable
private fun SniffThumbnail(loader: ResourceThumbnails, resource: Resource) {
    var image by remember(resource.url, resource.headers) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(loader, resource.url, resource.headers) {
        try { image = withTimeout(15_000) { loader.load(resource) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { }
    }
    Box(Modifier.size(72.dp, 56.dp).styleSurface(C.c.pill,outline = S.current.eink), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,colorFilter = einkImageFilter())
        else Icon(resourceIcon(resource.kind), null, tint = C.c.textDim, modifier = Modifier.size(D.icon))
    }
}

fun requestDownloadNotifications(app: AppState) {
    if (!app.prefs.autoClear && android.os.Build.VERSION.SDK_INT >= 33 && !app.prefs.downloadNotificationAsked) {
        app.prefs.downloadNotificationAsked = true
        app.browser.host?.requestAndroidPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS)) { }
    }
}
