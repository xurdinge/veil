package app.veil.ui

import app.veil.R
import app.veil.core.tr
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import androidx.exifinterface.media.ExifInterface
import app.veil.AppState
import app.veil.browser.ResourceKind
import app.veil.download.*
import app.veil.ui.theme.*
import kotlinx.coroutines.*
import java.io.Closeable
import java.io.FileOutputStream
import java.io.InputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@Composable
fun PreviewScreen(app: AppState, task: DownloadTask) {
    LaunchedEffect(task.id) { app.previewMini = false }
    when {
        task.resource.kind == ResourceKind.IMAGE -> PreviewFrame(app, task.name) { ImagePreview(app, task) }
        task.pdf && Build.VERSION.SDK_INT >= 30 -> PreviewFrame(app, task.name) { PdfPreview(task.id) { openPdf(app.downloads.store, task) } }
        else -> MediaPreview(app, task.name, task = task)
    }
}

@Composable
fun ResourcePreviewScreen(app: AppState, request: ResourcePreview) {
    LaunchedEffect(request.id) { app.previewMini = false }
    val resource = request.resource
    val name = resource.name.ifBlank { resource.title }
    val session = remember(request.id) { ResourceSession(app.downloads.fetcher, resource) {
        app.sniffTab?.takeIf { it in app.browser.tabs && it.vault == resource.vault }?.sniffer?.resources?.lastOrNull {
            runCatching { java.net.URI(it.url).let { fresh -> java.net.URI(resource.url).let { old -> fresh.scheme == old.scheme && fresh.authority == old.authority && fresh.path == old.path } } }.getOrDefault(false)
        }
    } }
    DisposableEffect(session) { onDispose { session.close() } }
    when {
        resource.kind == ResourceKind.IMAGE -> PreviewFrame(app, name) { ImagePreview(app, session = session) }
        Build.VERSION.SDK_INT >= 30 && (resource.mime.equals("application/pdf", true) || resource.name.endsWith(".pdf", true)) ->
            PreviewFrame(app, name) { PdfPreview(request.id) { session.response().use { openPdfInput(it.body, it.header("Content-Length")?.toLongOrNull() ?: -1) } } }
        else -> MediaPreview(app, name, request = request, session = session)
    }
}

internal fun previewWindow(view: android.view.View): android.view.Window? =
    (view.parent as? DialogWindowProvider)?.window ?: view.context.activity()?.window

@Composable
internal fun PreviewFrame(app: AppState,name: String,overlay: Boolean = false,onClose: () -> Unit = { app.closePreview() },content: @Composable () -> Unit) {
    @Composable fun frame() {
        if (!overlay) StyleDialogWindow(grayscaleMedia = true)
        val view = LocalView.current
        DisposableEffect(view,overlay) {
            previewWindow(view)?.let {
                it.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                WindowCompat.setDecorFitsSystemWindows(it,false)
                if (!overlay) it.setLayout(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT)
                WindowCompat.getInsetsController(it,view).apply { isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false }
            }
            onDispose { if (overlay && !app.prefs.noScreenshots) previewWindow(view)?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        Box(Modifier.fillMaxSize().then(if (overlay && app.previewMini) Modifier else Modifier.background(Color.Black))) {
            if (overlay) content() else Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().height(D.bar).padding(horizontal = D.s2),verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(Icons.AutoMirrored.Rounded.ArrowBack,tr(R.string.ui_back),onClick = onClose,tint = Color.White)
                    Text(name,style = T.title,color = Color.White,maxLines = 1,overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = D.s2))
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
            if (app.shield && !app.inPip) Box(Modifier.fillMaxSize().background(C.c.bg),contentAlignment = Alignment.Center) { VeilMark(Modifier.size(D.bar)) }
        }
    }
    // Video belongs to the Activity window so Android PiP can retain its surface and player.
    // MainActivity applies FLAG_SECURE whenever previewing; image/PDF dialogs stay SecureOn.
    if (overlay) frame() else Dialog(onDismissRequest = onClose,properties = DialogProperties(
        usePlatformDefaultWidth = false,decorFitsSystemWindows = false,securePolicy = SecureFlagPolicy.SecureOn)) { frame() }
}

@Composable
private fun ImagePreview(app: AppState, task: DownloadTask? = null, session: ResourceSession? = null) {
    val identity = task?.id ?: session!!.owner
    var bitmap by remember(identity) { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { scale, offset, _ -> zoom = (zoom * scale).coerceIn(1f, 8f); pan = if (zoom <= 1f) Offset.Zero else pan + offset }
    LaunchedEffect(identity) {
        try { bitmap = withContext(Dispatchers.IO) {
            if (task != null) loadPreviewImage(app.downloads.store, task, 4096)
            else session!!.response().use { response ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(CryptoFile.BLOCK)
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = response.body.read(buffer); if (n < 0) break
                        if (out.size() + n > 32 * 1024 * 1024) throw DownloadFailure(tr(R.string.ui_image_file_is_too_large))
                        out.write(buffer, 0, n)
                    }
                } finally { buffer.fill(0) }
                val bytes = out.toByteArray()
                try { decodePreviewImage({ ByteArrayInputStream(bytes) }, 4096) } finally { bytes.fill(0) }
            }
        } }
        catch (_: Exception) { failed = true }
    }
    Box(Modifier.fillMaxSize().transformable(transform), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), task?.name ?: session!!.resource.name, contentScale = ContentScale.Fit,colorFilter = einkImageFilter(),
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }) }
        if (failed) Text(tr(R.string.ui_preview_unavailable), style = T.body, color = Color.White)
        else if (bitmap == null) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(D.icon))
    }
}

@RequiresApi(30)
internal class MemoryPdf(val renderer: PdfRenderer) : Closeable {
    @Synchronized fun render(index: Int, width: Int): Bitmap = renderer.openPage(index).use { page ->
        val scale = minOf(width.toDouble() / page.width, 4096.0 / page.height)
        val targetWidth = (page.width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (page.height * scale).toInt().coerceAtLeast(1)
        Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(android.graphics.Color.WHITE)
            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }
    @Synchronized override fun close() = renderer.close()
}

@RequiresApi(30)
internal suspend fun openPdf(store: DownloadStore, task: DownloadTask): MemoryPdf {
    return openPdfInput(DecryptedInput(store, task), task.total)
}

@RequiresApi(30)
private suspend fun openPdfInput(input: InputStream, expected: Long): MemoryPdf = input.use {
    if (expected > 128L * 1024 * 1024) throw DownloadFailure(tr(R.string.ui_file_is_too_large_to_preview))
    val fd = Os.memfd_create("veil-preview", OsConstants.MFD_CLOEXEC)
    val descriptor = ParcelFileDescriptor.dup(fd)
    try {
        FileOutputStream(fd).use { output ->
            val buffer = ByteArray(CryptoFile.BLOCK)
            var count = 0L
            try { while (true) {
                currentCoroutineContext().ensureActive(); val n = input.read(buffer); if (n < 0) break
                count += n; if (count > 128L * 1024 * 1024) throw DownloadFailure(tr(R.string.ui_file_is_too_large_to_preview))
                output.write(buffer, 0, n)
            } }
            finally { buffer.fill(0) }
        }
        Os.lseek(descriptor.fileDescriptor, 0, OsConstants.SEEK_SET)
        return MemoryPdf(PdfRenderer(descriptor))
    } catch (e: Throwable) { descriptor.close(); throw e }
}

@RequiresApi(30)
@Composable
private fun PdfPreview(identity: String, load: suspend () -> MemoryPdf) {
    var document by remember(identity) { mutableStateOf<MemoryPdf?>(null) }
    var failed by remember { mutableStateOf(false) }
    val window = LocalWindowInfo.current
    val width = window.containerSize.width.coerceIn(320, 1600)
    LaunchedEffect(identity) {
        var opened: MemoryPdf? = null
        try {
            withContext(Dispatchers.IO) { opened = load() }
            document = opened
            awaitCancellation()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { withContext(NonCancellable + Dispatchers.IO) { opened?.close() } }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val opened = document
        if (opened != null) LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(D.s2)) {
            items((0 until opened.renderer.pageCount).toList()) { index ->
                var bitmap by remember(opened, index, width) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(opened, index, width) {
                    try { bitmap = withContext(Dispatchers.IO) { opened.render(index, width) } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                }
                bitmap?.let { image -> Image(image.asImageBitmap(), tr(R.string.ui_page ,(index + 1).toString()), modifier = Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth,colorFilter = einkImageFilter()) }
            }
        } else if (failed) Text(tr(R.string.ui_preview_unavailable), style = T.body, color = Color.White)
        else CircularProgressIndicator(color = Color.White, modifier = Modifier.size(D.icon))
    }
}

fun loadPreviewImage(store: DownloadStore, task: DownloadTask, edge: Int): Bitmap {
    return decodePreviewImage({ DecryptedInput(store, task) }, edge)
}

internal fun decodePreviewImage(open: () -> InputStream, edge: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > edge) sample *= 2
    val bitmap = open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
        inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888
    }) } ?: throw DownloadFailure(tr(R.string.ui_could_not_read_image))
    val matrix = runCatching { open().use { input ->
        val exif = ExifInterface(input)
        Matrix().apply { postRotate(exif.rotationDegrees.toFloat()); if (exif.isFlipped) postScale(-1f, 1f) }
    } }.getOrDefault(Matrix())
    return if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { if (it !== bitmap) bitmap.recycle() }
}

fun previewThumbnail(store: DownloadStore, task: DownloadTask): Bitmap? = when (task.resource.kind) {
    ResourceKind.IMAGE -> loadPreviewImage(store, task, 128)
    ResourceKind.VIDEO -> {
        val parts = if (task.media) {
            val track = task.tracks.first()
            val segment = track.segments.firstOrNull { !it.id.startsWith("init:") }
            val init = segment?.init?.let { id -> track.segments.firstOrNull { it.id == id } }
            Exporter.ordered(init?.parts.orEmpty() + segment?.parts.orEmpty())
        } else task.parts
        EncryptedMediaSource(store, task, parts).use { source ->
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(source)
                if (Build.VERSION.SDK_INT >= 27) retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 128, 128)
                else retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally { retriever.release() }
        }
    }
    else -> null
}

internal tailrec fun Context.activity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
