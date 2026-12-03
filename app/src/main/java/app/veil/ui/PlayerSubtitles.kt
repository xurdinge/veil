package app.veil.ui

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C as MediaC
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.CaptionStyleCompat
import app.veil.AppState
import app.veil.R
import app.veil.core.tr
import app.veil.download.*
import app.veil.subtitle.*
import app.veil.ui.theme.*
import kotlinx.coroutines.*

/** External text-only Media3 tracks share the video clock and encrypted random-read source. */
@OptIn(UnstableApi::class)
@Composable internal fun PlayerSubtitles(app: AppState,video: ExoPlayer,task: DownloadTask?,request: ResourcePreview?,
    session: ResourceSession?,menu: MutableState<Boolean>,modifier: Modifier) {
    val context = LocalContext.current
    val resource = task?.resource ?: request!!.resource
    var remote by remember(video) { mutableStateOf(resource.subtitles) }
    var selected by remember(video) { mutableStateOf<String?>(null) }
    var available by remember(video) { mutableStateOf<List<androidx.media3.common.text.Cue>>(emptyList()) }
    var failed by remember(video) { mutableStateOf(false) }
    val player = remember(video) { ExoPlayer.Builder(context).build().apply { volume = 0f } }
    val saved = task?.subtitles.orEmpty()
    LaunchedEffect(video) {
        if (task == null && resource.playlist && session != null) {
            try { remote = (remote+withContext(Dispatchers.IO) {
                app.downloads.planner.inspect(session.owner,resource).choose("").subtitles
            }).distinctBy { it.id } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) { available = cueGroup.cues }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) { failed = true }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener); player.release(); available = emptyList() }
    }
    LaunchedEffect(selected,saved) {
        player.stop(); player.clearMediaItems(); available = emptyList(); failed = false
        val id = selected ?: return@LaunchedEffect
        var bytes: ByteArray? = null
        try {
            val stored = saved.firstOrNull { it.id == id }
            val factory: DataSource.Factory
            val uri: Uri
            if (stored != null && task != null) {
                uri = Uri.parse("veil://${task.id}/sub/${stored.id}.vtt")
                factory = EncryptedSource.factory(app.downloads.store,task)
            } else {
                val source = remote.firstOrNull { it.id == id } ?: return@LaunchedEffect
                val owner = "subtitle-preview:${java.util.UUID.randomUUID()}"
                try { bytes = withContext(Dispatchers.IO) { SubtitleLoader(app.downloads.fetcher,app.downloads.planner).load(owner,resource,source) } }
                finally { withContext(NonCancellable+Dispatchers.IO) { app.downloads.fetcher.cancel(owner) } }
                val data = bytes!!
                factory = DataSource.Factory { ByteArrayDataSource(data) }
                uri = Uri.parse("veil-subtitle://$id")
            }
            val format = androidx.media3.common.Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setSelectionFlags(MediaC.SELECTION_FLAG_DEFAULT).build()
            val extractors = ExtractorsFactory { arrayOf(SubtitleExtractor(DefaultSubtitleParserFactory().create(format),format)) }
            player.setMediaSource(ProgressiveMediaSource.Factory(factory,extractors).createMediaSource(MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.TEXT_VTT).build()))
            player.prepare(); player.seekTo(video.currentPosition); player.playWhenReady = video.isPlaying
            awaitCancellation()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { player.stop(); player.clearMediaItems(); bytes?.fill(0) }
    }
    LaunchedEffect(video,player) {
        while (isActive) {
            if (selected != null) {
                if (kotlin.math.abs(player.currentPosition-video.currentPosition) > 200) player.seekTo(video.currentPosition)
                player.setPlaybackSpeed(video.playbackParameters.speed)
                player.playWhenReady = video.isPlaying && !app.shield
            }
            delay(100)
        }
    }
    if (selected != null) AndroidView(factory = { SubtitleView(it).apply { setApplyEmbeddedStyles(false); setApplyEmbeddedFontSizes(false) } },
        modifier = modifier.fillMaxWidth().heightIn(min = 64.dp),update = { view ->
            val background = app.prefs.subtitleBackground
            view.setStyle(CaptionStyleCompat(android.graphics.Color.WHITE,if (background == 2) 0xc0000000.toInt() else android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,if (background == 1) CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW else CaptionStyleCompat.EDGE_TYPE_NONE,
                android.graphics.Color.BLACK,null))
            view.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,app.prefs.subtitleSize.coerceIn(12,32).toFloat())
            view.setCues(available)
            view.contentDescription = available.mapNotNull { it.text?.toString() }.joinToString("\n")
        })
    if (menu.value) VeilSheet({ menu.value = false },securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn) {
        Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
            Text(tr(R.string.subtitle_title),style = T.title,color = C.c.text,modifier = Modifier.padding(D.s4))
            ListRow(tr(R.string.subtitle_off),onClick = { selected = null; menu.value = false },trailing = { VeilRadioButton(selected == null,onClick = { selected = null }) })
            val choices = (saved.map { Triple(it.id,it.label,it.language) }+remote.map { Triple(it.id,it.label,it.language) }).distinctBy { it.first }
            choices.forEach { (id,label,language) -> ListRow(label.ifBlank { tr(R.string.subtitle_title) },caption = language.ifBlank { tr(R.string.subtitle_language_unknown) },
                onClick = { selected = id; menu.value = false },trailing = { VeilRadioButton(selected == id,onClick = { selected = id }) }) }
            if (failed) Text(tr(R.string.subtitle_invalid),style = T.caption,color = C.c.danger,modifier = Modifier.padding(horizontal = D.s4))
            Text(tr(R.string.subtitle_font_size),style = T.caption,color = C.c.textDim,modifier = Modifier.padding(horizontal = D.s4))
            VeilSlider(value = app.prefs.subtitleSize.coerceIn(12,32).toFloat(),onValueChange = { app.prefs.subtitleSize = it.toInt() },valueRange = 12f..32f,steps = 9,
                modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4))
            Text(tr(R.string.subtitle_background),style = T.caption,color = C.c.textDim,modifier = Modifier.padding(horizontal = D.s4))
            listOf(R.string.subtitle_background_none,R.string.subtitle_background_shadow,R.string.subtitle_background_box).forEachIndexed { index,label ->
                ListRow(tr(label),onClick = { app.prefs.subtitleBackground = index },trailing = { VeilRadioButton(app.prefs.subtitleBackground == index,onClick = { app.prefs.subtitleBackground = index }) })
            }
        }
    }
}
