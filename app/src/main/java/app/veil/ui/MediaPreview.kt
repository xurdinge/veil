package app.veil.ui

import app.veil.R
import app.veil.core.tr
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.view.TextureView
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import app.veil.AppState
import app.veil.browser.ResourceKind
import app.veil.download.*
import app.veil.ui.theme.*
import kotlinx.coroutines.*
import kotlin.math.abs

@OptIn(UnstableApi::class)
@Composable
internal fun MediaPreview(app: AppState, name: String, task: DownloadTask? = null, request: ResourcePreview? = null, session: ResourceSession? = null) {
    val context = LocalContext.current
    val accent = PlayerStyle.accent
    val inactiveTrack = PlayerStyle.inactiveTrack
    val lifecycle = LocalLifecycleOwner.current
    val activity = context.activity()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val gesturesEnabled = app.prefs.playerGestures
    val swipeSeekEnabled = gesturesEnabled && app.prefs.playerSwipeSeek
    val holdSpeedEnabled = gesturesEnabled && app.prefs.playerHoldSpeed
    val swipeVolumeEnabled = gesturesEnabled && app.prefs.playerSwipeVolume
    val swipeBrightnessEnabled = gesturesEnabled && app.prefs.playerSwipeBrightness
    val resource = task?.resource ?: request!!.resource
    val pipSupported = remember(context) { context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE) }
    val player = remember(task?.id, request?.id) {
        val data = if (task != null) EncryptedSource.factory(app.downloads.store, task) else session!!.factory()
        val captured = task != null && resource.url.contains("#veil-capture-")
        val paired = resource.audioUrl.isNotEmpty()
        val hls = !paired && !captured && (task?.media == true || resource.mime.contains("mpegurl") || resource.url.substringBefore('?').endsWith(".m3u8", true))
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true).setConstantBitrateSeekingAlwaysEnabled(true)
        ExoPlayer.Builder(context).setMediaSourceFactory(if (hls) CodecHlsExtractors.sourceFactory(data) else DefaultMediaSourceFactory(data,extractors)).build().apply {
            if (paired || captured) {
                val urls = if (captured) task!!.tracks.map { resource.url } else listOf(resource.url,resource.audioUrl)
                val streams = urls.mapIndexed { index,url ->
                    val source = if (task != null) "veil://${task.id}/t/$index/s/0.bin" else url
                    ProgressiveMediaSource.Factory(data,extractors).createMediaSource(MediaItem.fromUri(source))
                }
                setMediaSource(MergingMediaSource(*streams.toTypedArray()))
            } else setMediaItem(MediaItem.Builder().setUri(if (task != null) EncryptedSource.uri(task) else Uri.parse(resource.url))
                .setMimeType(if (hls) MimeTypes.APPLICATION_M3U8 else resource.mime.takeIf { it.isNotBlank() }).build())
            if (request != null) trackSelectionParameters = trackSelectionParameters.buildUpon().apply {
                setForceHighestSupportedBitrate(true)
                if (request.height > 0) setMaxVideoSize(Int.MAX_VALUE, request.height)
            }.build()
            setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA).setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(),true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(androidx.media3.common.C.WAKE_MODE_LOCAL)
            prepare(); playWhenReady = true
        }
    }
    val subtitleMenu = remember { mutableStateOf(false) }
    val rate = remember(player) { PreviewPlaybackRate(player) }
    val volume = remember(player) { PreviewVolume(player,app.prefs) }
    val brightness = remember(player) { PreviewBrightness(context) }
    var speedMenu by remember(player) { mutableStateOf(false) }
    var volumeMenu by remember(player) { mutableStateOf(false) }
    var pipMenu by remember(player) { mutableStateOf(false) }
    val mini = app.previewMini && !app.inPip
    var adjustingVolume by remember(player) { mutableStateOf(false) }
    var adjustingBrightness by remember(player) { mutableStateOf(false) }
    var volumeHud by remember(player) { mutableStateOf(false) }
    var brightnessHud by remember(player) { mutableStateOf(false) }
    var volumeInteraction by remember(player) { mutableIntStateOf(0) }
    var brightnessInteraction by remember(player) { mutableIntStateOf(0) }
    fun showVolume() { volumeHud = true; brightnessHud = false; volumeInteraction++ }
    fun showBrightness() { brightnessHud = true; volumeHud = false; brightnessInteraction++ }
    var startingDownload by remember(request?.id) { mutableStateOf(false) }
    var position by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var buffered by remember(player) { mutableLongStateOf(0L) }
    var playIntent by remember(player) { mutableStateOf(true) }
    var error by remember(player) { mutableStateOf(false) }
    var ended by remember(player) { mutableStateOf(false) }
    var buffering by remember(player) { mutableStateOf(true) }
    var readyOnce by remember(player) { mutableStateOf(false) }
    var aspect by remember(player) { mutableFloatStateOf(16f / 9f) }
    var dragging by remember(player) { mutableStateOf<Float?>(null) }
    var controls by remember(player) { mutableStateOf(true) }
    var interaction by remember(player) { mutableIntStateOf(0) }
    fun showControls() { controls = true; interaction++ }
    fun close() {
        if (landscape) { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT; showControls() }
        else app.closePreview()
    }
    fun seek(fraction: Float) {
        if (duration <= 0) return
        position = (duration * fraction.coerceIn(0f, 1f)).toLong().let { if (session?.rangeUnsupported == true) minOf(it,buffered) else it }
        player.seekTo(position); showControls()
    }
    val existing = if (request != null) app.downloads.find(resource) else null
    val downloaded = existing?.state == DownloadState.COMPLETE
    val downloading = existing?.active == true
    fun download() {
        showControls()
        if (request == null || startingDownload || downloaded || downloading) return
        startingDownload = true
        val height = player.videoFormat?.height?.takeIf { it > 0 } ?: request.height
        val epoch = app.downloads.store.currentEpoch()
        val privateSession = app.vault.opened
        val owner = "preview-download:${java.util.UUID.randomUUID()}"
        app.scope.launch {
            try {
                val selection = if (resource.playlist && existing == null) withContext(Dispatchers.IO) {
                    val plan = app.downloads.planner.inspect(owner, resource)
                    val options = plan.variants.filter { height <= 0 || it.height <= height }
                    (options.maxWithOrNull(compareBy<MediaVariant> { it.height }.thenBy { it.bitrate }) ?: plan.choose("")).id
                } else ""
                if (app.previewResource !== request || epoch != app.downloads.store.currentEpoch() || resource.vault && app.vault.opened !== privateSession) return@launch
                if (existing != null) app.downloads.resume(existing) else app.startDownloads(listOf(resource to selection))
                requestDownloadNotifications(app)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { app.browser.host?.toast(e.message ?: tr(R.string.ui_download_failed)) }
            finally { withContext(NonCancellable + Dispatchers.IO) { app.downloads.fetcher.cancel(owner) }; startingDownload = false }
        }
    }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition.coerceAtLeast(0)
            // A seek may temporarily report TIME_UNSET. Keep the established timeline.
            player.duration.takeIf { it > 0 }?.let { duration = it }
            buffered = player.bufferedPosition.coerceAtLeast(0)
            playIntent = player.playWhenReady
            ended = player.playbackState == Player.STATE_ENDED; error = player.playerError != null
            buffering = player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_IDLE
            if (player.playbackState == Player.STATE_READY) readyOnce = true
            val video = player.videoSize
            if (video.width > 0 && video.height > 0) { aspect = video.width * video.pixelWidthHeightRatio / video.height; app.playback.aspect = aspect }
            delay(200)
        }
    }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(controls, interaction, playIntent, readyOnce, ended, error, dragging != null, speedMenu, volumeMenu,pipMenu, adjustingVolume, adjustingBrightness, rate.boosting, app.shield) {
        if (controls && playIntent && readyOnce && !ended && !error && dragging == null && !speedMenu && !volumeMenu && !pipMenu && !adjustingVolume && !adjustingBrightness && !rate.boosting && !app.shield) {
            val timeout = accessibility?.calculateRecommendedTimeoutMillis(3500L, containsText = true, containsIcons = true, containsControls = true) ?: 3500L
            delay(timeout); controls = false
        }
    }
    LaunchedEffect(volumeInteraction, adjustingVolume) {
        if (volumeHud && !adjustingVolume) { delay(1200); volumeHud = false }
    }
    LaunchedEffect(brightnessInteraction, adjustingBrightness) {
        if (brightnessHud && !adjustingBrightness) { delay(1200); brightnessHud = false }
    }
    LaunchedEffect(playIntent, ended, error) { if (!playIntent || ended || error) showControls() }
    LaunchedEffect(mini) { if (mini) brightness.pause() else brightness.resume() }
    DisposableEffect(player, lifecycle) {
        app.playback.attach(player,resource.vault,resource.kind == ResourceKind.VIDEO)
        val orientation = activity?.requestedOrientation
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) {
            brightness.pause(); rate.endBoost(); volumeMenu = false; speedMenu = false; volumeHud = false; brightnessHud = false; showControls()
        } else if (event == Lifecycle.Event.ON_RESUME) brightness.resume() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            lifecycle.lifecycle.removeObserver(observer); app.playback.detach(player); session?.close(); rate.close(); player.release()
            if (orientation != null) activity.requestedOrientation = orientation
        }
    }
    PreviewFrame(app, name, overlay = true, onClose = { close() }) {
        val view = LocalView.current
        DisposableEffect(view, brightness) {
            previewWindow(view)?.let(brightness::attach)
            onDispose { brightness.detach() }
        }
        DisposableEffect(view, landscape,mini) {
            val window = previewWindow(view)
            window?.volumeControlStream = android.media.AudioManager.STREAM_MUSIC
            val controller = window?.let { WindowCompat.getInsetsController(it, view) }
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (landscape && !mini) controller?.hide(WindowInsetsCompat.Type.systemBars()) else controller?.show(WindowInsetsCompat.Type.systemBars())
            onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
        }
        DisposableEffect(view, playIntent, ended, error) {
            val window = previewWindow(view)
            window?.let {
                if (playIntent && !ended && !error) it.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else it.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        MiniPlayerLayout(app,aspect,mini,playIntent && readyOnce && !ended && !error,onPlayPause = {
            // Same as the full-screen button: at the end it starts over, after an error it retries.
            if (player.playWhenReady && !ended && !error) player.pause()
            else { if (error) player.prepare(); if (ended) player.seekTo(0); player.play() }
        },
            onExpand = { app.previewMini = false; showControls() }) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val videoWidth = minOf(maxWidth, maxHeight * aspect)
            AndroidView(factory = { TextureView(it).apply { player.setVideoTextureView(this) } }, modifier = Modifier.size(videoWidth, videoWidth / aspect),
                onRelease = { player.clearVideoTextureView(it) })
            PlayerSubtitles(app,player,task,request,session,subtitleMenu,Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls && !mini) 100.dp else D.s4))
            if (!mini) Box(Modifier.matchParentSize().semantics {
                contentDescription = tr(R.string.ui_video_display); stateDescription = PreviewPlaybackRate.label(rate.actual)
                onClick(tr(R.string.ui_show_playback_controls)) { showControls(); true }
            }.pointerInput(rate,swipeSeekEnabled,holdSpeedEnabled,swipeVolumeEnabled,swipeBrightnessEnabled) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val initialVolume = volume.fraction
                    brightness.refresh()
                    val initialBrightness = brightness.fraction
                    val initialPosition = position
                    var cancelled = false
                    val settled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || change.isConsumed || event.changes.count { it.pressed } > 1 ||
                                change.position.x < 0 || change.position.y < 0 || change.position.x > size.width || change.position.y > size.height) {
                                cancelled = true; break
                            }
                            if (!change.pressed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        }
                        true
                    }
                    if (cancelled) return@awaitEachGesture
                    if (settled != null) {
                        val up = currentEvent.changes.firstOrNull { it.id == down.id }
                        val delta = up?.let { it.position - down.position } ?: Offset.Zero
                        if (up != null && up.pressed && !up.isConsumed && swipeSeekEnabled && duration > 0 && player.isCurrentMediaItemSeekable &&
                            abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y) && currentEvent.changes.count { it.pressed } == 1) {
                            var target = initialPosition.toFloat()/duration
                            var released = false
                            fun adjust(x: Float) {
                                val span = minOf(duration,120000L)
                                val maximum = if (session?.rangeUnsupported == true) minOf(duration,buffered) else duration
                                target = ((initialPosition+(x-down.position.x)/size.width*span).coerceIn(0f,maximum.toFloat())/duration).coerceIn(0f,1f)
                                dragging = target
                            }
                            try {
                                adjust(up.position.x); up.consume()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (event.changes.count { it.pressed } > 1 || change.isConsumed) break
                                    adjust(change.position.x); change.consume()
                                    if (!change.pressed) { released = true; break }
                                }
                            } finally { dragging = null; interaction++ }
                            if (released) seek(target)
                            return@awaitEachGesture
                        }
                        if (up != null && up.pressed && !up.isConsumed &&
                            abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x) && currentEvent.changes.count { it.pressed } == 1) {
                            val right = down.position.x >= size.width / 2f
                            if (right && !swipeVolumeEnabled || !right && !swipeBrightnessEnabled) return@awaitEachGesture
                            adjustingVolume = right; adjustingBrightness = !right
                            fun adjust(y: Float) {
                                val delta = (down.position.y - y) / (size.height * 0.6f).coerceAtLeast(1f)
                                if (right) { volume.set(initialVolume + delta); showVolume() }
                                else { brightness.set(initialBrightness + delta); showBrightness() }
                            }
                            try {
                                adjust(up.position.y); up.consume()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (event.changes.count { it.pressed } > 1 || change.isConsumed) break
                                    adjust(change.position.y); change.consume()
                                    if (!change.pressed) break
                                }
                            } finally { adjustingVolume = false; adjustingBrightness = false; interaction++ }
                            return@awaitEachGesture
                        }
                        if (up != null && !up.pressed && !up.isConsumed && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                            controls = !controls; interaction++
                        }
                        return@awaitEachGesture
                    }
                    val held = currentEvent.changes.firstOrNull { it.id == down.id && it.pressed } ?: return@awaitEachGesture
                    if (!holdSpeedEnabled) return@awaitEachGesture
                    if (currentEvent.changes.count { it.pressed } != 1) return@awaitEachGesture
                    held.consume(); rate.beginBoost()
                    try { while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } != 1 || event.changes.none { it.id == held.id && it.pressed }) break
                        if (event.changes.any { it.position.x < 0 || it.position.y < 0 || it.position.x > size.width || it.position.y > size.height }) break
                        event.changes.forEach { it.consume() }
                    } } finally { rate.endBoost() }
                }
            })
            if (resource.kind == ResourceKind.AUDIO) Icon(Icons.Rounded.VolumeUp, null, tint = Color.White, modifier = Modifier.size(D.touch))
            if (error && !app.inPip && !mini) Column(horizontalAlignment = Alignment.CenterHorizontally,modifier = Modifier.padding(D.s6)) {
                val reason = generateSequence<Throwable>(player.playerError) { it.cause }.filterIsInstance<DownloadFailure>().firstOrNull()?.message
                    ?: when (player.playerError?.errorCode) {
                        3001,3002 -> tr(R.string.ui_could_not_load_media_the_address_or_format_may_be_invalid)
                        4001,4003,4004 -> tr(R.string.ui_this_media_codec_is_not_supported_on_this_device)
                        else -> tr(R.string.ui_playback_failed ,(player.playerError?.errorCodeName.orEmpty()).toString())
                    }
                Text(reason,style = T.body,color = Color.White)
                TextButton(onClick = { player.prepare(); player.play(); showControls() }) { Text(tr(R.string.ui_retry),color = Color.White) }
            }
            else if (buffering) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(D.icon))
            if (rate.boosting || dragging != null) Text(
                if (dragging != null) "${mediaTime((dragging!! * duration).toLong())} / ${mediaTime(duration)}" else PreviewPlaybackRate.label(rate.actual),
                style = T.caption, color = Color.White, modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .padding(top = D.bar + D.s2).mediaSurface(if (S.current.eink) Color.Black else Color.Black.copy(alpha = 0.6f)).padding(horizontal = D.s3, vertical = D.s2))
            AnimatedVisibility(volumeHud, modifier = Modifier.align(Alignment.CenterEnd).padding(end = D.s6), enter = fadeIn(), exit = fadeOut()) {
                PlayerGestureFeedback(if (volume.level == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,tr(R.string.ui_volume_feedback),volume.percent)
            }
            AnimatedVisibility(brightnessHud, modifier = Modifier.align(Alignment.CenterStart).padding(start = D.s6), enter = fadeIn(), exit = fadeOut()) {
                PlayerGestureFeedback(Icons.Rounded.Brightness6,tr(R.string.ui_brightness_feedback),brightness.percent)
            }
            AnimatedVisibility(controls && !app.inPip && !mini, modifier = Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.fillMaxWidth().then(if (S.current.eink) Modifier.background(Color.Black) else if (S.current.material.glass) Modifier.mediaSurface(shape = androidx.compose.ui.graphics.RectangleShape) else Modifier.background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent))))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)).height(D.touch).padding(horizontal = D.s2),
                    verticalAlignment = Alignment.CenterVertically) {
                    PlayerAction(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.ui_back), landscape, onClick = { close() })
                    Text(name, style = if (landscape) T.caption else T.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = D.s2))
                    PlayerAction(Icons.Rounded.ClosedCaption,tr(R.string.subtitle_title),landscape,onClick = { subtitleMenu.value = true; showControls() })
                    if (resource.kind == ResourceKind.VIDEO) Box {
                        PlayerAction(Icons.Rounded.PictureInPictureAlt,tr(R.string.ui_picture_in_picture),landscape,onClick = {
                            pipMenu = true; speedMenu = false; volumeMenu = false; showControls()
                        })
                        DropdownMenu(expanded = pipMenu,onDismissRequest = { pipMenu = false; showControls() },containerColor = PlayerStyle.panel,
                            shape = RoundedCornerShape(S.card),tonalElevation = 0.dp,shadowElevation = 0.dp,
                            properties = PopupProperties(focusable = true,securePolicy = SecureFlagPolicy.SecureOn)) {
                            BinaryWindow()
                            DropdownMenuItem(text = { Text(tr(R.string.ui_in_app_pip),style = T.caption,color = Color.White) },onClick = {
                                pipMenu = false; volumeHud = false; brightnessHud = false; rate.endBoost()
                                app.previewMini = true
                                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                            })
                            DropdownMenuItem(text = { Text(tr(R.string.ui_system_pip),style = T.caption,color = Color.White) },
                                enabled = pipSupported && !resource.vault && !app.prefs.autoClear && playIntent && readyOnce && !ended && !error,
                                onClick = {
                                    pipMenu = false; volumeHud = false; brightnessHud = false; rate.endBoost()
                                    if (app.enterPictureInPicture?.invoke() != true) app.browser.host?.toast(tr(R.string.ui_pip_unavailable))
                                })
                        }
                    }
                    Box {
                        PlayerAction(if (volume.level == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,tr(R.string.ui_volume),landscape,
                            onClick = { volumeMenu = !volumeMenu; speedMenu = false; showControls() })
                        DropdownMenu(expanded = volumeMenu,onDismissRequest = { volumeMenu = false; showControls() },
                            modifier = Modifier.width(280.dp), containerColor = PlayerStyle.panel, shape = RoundedCornerShape(S.card),
                            tonalElevation = 0.dp, shadowElevation = 0.dp,
                            properties = PopupProperties(focusable = true,securePolicy = SecureFlagPolicy.SecureOn)) {
                            BinaryWindow()
                            Row(Modifier.fillMaxWidth().padding(horizontal = D.s2),verticalAlignment = Alignment.CenterVertically) {
                                PlayerAction(if (volume.level == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                    if (volume.level == 0) tr(R.string.ui_unmute) else tr(R.string.ui_mute),true,enabled = volume.adjustable,onClick = { volume.toggleMute(); showVolume() })
                                PreviewSeekBar(volume.fraction,0f,volume.adjustable,adjustingVolume,
                                    { value -> adjustingVolume = value != null; if (value != null) { volume.set(value); showVolume() } },
                                    { volume.set(it); showVolume() },Modifier.weight(1f),label = tr(R.string.ui_volume_level),steps = (volume.maximum - 1).coerceAtLeast(0))
                                Text("${volume.percent}%",style = T.caption,color = Color.White,modifier = Modifier.padding(horizontal = D.s2))
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(controls && !app.inPip && !mini, modifier = Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                Column(Modifier.fillMaxWidth().then(if (S.current.eink) Modifier.background(Color.Black) else if (S.current.material.glass) Modifier.mediaSurface(shape = androidx.compose.ui.graphics.RectangleShape) else Modifier.background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)))))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(horizontal = D.s2)) {
                    val fraction = dragging ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                    val bufferedFraction = if (duration > 0) (buffered.toFloat() / duration).coerceIn(0f, 1f) else 0f
                    val onScrub: (Float?) -> Unit = { dragging = it; showControls() }
                    val canSeek = duration > 0 && player.isCurrentMediaItemSeekable
                    if (!landscape) PreviewSeekBar(fraction, bufferedFraction, canSeek, dragging != null, onScrub, { seek(it) })
                    Row(Modifier.fillMaxWidth().height(D.touch), verticalAlignment = Alignment.CenterVertically) {
                        PlayerAction(if (playIntent && !ended) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playIntent && !ended) tr(R.string.ui_pause) else tr(R.string.ui_play), landscape, onClick = {
                            if (player.playWhenReady && !ended) player.pause() else { if (ended) player.seekTo(0); player.play() }; showControls()
                        })
                        Text("${mediaTime(if (dragging != null) (dragging!! * duration).toLong() else position)} / ${mediaTime(duration)}", style = T.caption,
                            color = Color.White, modifier = if (landscape) Modifier.padding(horizontal = D.s1) else Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (landscape) PreviewSeekBar(fraction, bufferedFraction, canSeek, dragging != null, onScrub, { seek(it) }, Modifier.weight(1f))
                        Box {
                            TextButton(onClick = { speedMenu = true; volumeMenu = false; showControls() }, modifier = Modifier.height(D.touch).widthIn(min = D.touch)
                                .semantics { contentDescription = tr(R.string.ui_speed); stateDescription = PreviewPlaybackRate.label(rate.actual) }) {
                                Text(PreviewPlaybackRate.label(rate.selected), style = T.caption, color = Color.White)
                            }
                            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false; showControls() }, containerColor = PlayerStyle.panel,
                                shape = RoundedCornerShape(S.card), tonalElevation = 0.dp, shadowElevation = 0.dp,
                                properties = PopupProperties(focusable = true, securePolicy = SecureFlagPolicy.SecureOn)) {
                                BinaryWindow()
                                PreviewPlaybackRate.speeds.forEach { speed ->
                                    DropdownMenuItem(text = { Text(PreviewPlaybackRate.label(speed), style = T.caption, color = Color.White) },
                                        onClick = { rate.select(speed); speedMenu = false; showControls() },
                                        trailingIcon = { if (rate.selected == speed) Icon(Icons.Rounded.Check, null, tint = accent,modifier = Modifier.size(PlayerStyle.icon)) })
                                }
                            }
                        }
                        if (request != null) {
                            if (startingDownload || downloading) Box(Modifier.size(D.touch).semantics { contentDescription = tr(R.string.ui_downloading) }, contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(PlayerStyle.icon), color = Color.White)
                            } else PlayerAction(if (downloaded) Icons.Rounded.Check else Icons.Rounded.Download, if (downloaded) tr(R.string.ui_downloaded) else tr(R.string.ui_download_action), landscape,
                                enabled = !downloaded, onClick = { download() })
                        }
                        PlayerAction(if (landscape) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, if (landscape) tr(R.string.ui_exit_fullscreen) else tr(R.string.ui_landscape), landscape, onClick = {
                            activity?.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            showControls()
                        })
                    }
                }
            }
            if (!controls && duration > 0 && !app.inPip && !mini) Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(PlayerStyle.track)) {
                drawLine(inactiveTrack, Offset.Zero, Offset(size.width, 0f), size.height)
                drawLine(accent, Offset.Zero, Offset(size.width * (position.toFloat() / duration).coerceIn(0f, 1f), 0f), size.height)
            }
        }
        }
    }
}

@Composable
private fun MiniPlayerLayout(app: AppState,aspect: Float,mini: Boolean,playing: Boolean,onPlayPause: () -> Unit,onExpand: () -> Unit,content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().then(if (mini) Modifier.safeDrawingPadding() else Modifier)) {
        val density = LocalDensity.current
        val ratio = aspect.coerceAtLeast(.1f)
        val heightLimit = minOf(300.dp,(maxHeight-D.bar-D.s4*2).coerceAtLeast(D.touch))
        val width = minOf(240.dp,maxWidth-D.s4*2,heightLimit*ratio)
        val height = width/ratio
        val limitX = with(density) { (maxWidth-width-D.s4*2).toPx().coerceAtLeast(0f) }
        val limitY = with(density) { (maxHeight-height-D.bar-D.s4*2).toPx().coerceAtLeast(0f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        var origin by remember { mutableStateOf(Offset.Zero) }
        var controls by remember(mini) { mutableStateOf(true) }
        var dragging by remember { mutableStateOf(false) }
        var interaction by remember { mutableIntStateOf(0) }
        val accessibility = LocalAccessibilityManager.current
        fun reveal() { controls = true; interaction++ }
        LaunchedEffect(mini,controls,playing,dragging,interaction) {
            if (mini && controls && playing && !dragging) {
                delay(accessibility?.calculateRecommendedTimeoutMillis(3500L,containsIcons = true,containsControls = true) ?: 3500L)
                controls = false
            }
        }
        LaunchedEffect(playing) { if (!playing) reveal() }
        if (mini) Box(Modifier.align(Alignment.BottomEnd).padding(end = D.s4,bottom = D.bar+D.s4)
            .offset { IntOffset(offset.x.coerceIn(-limitX,0f).toInt(),offset.y.coerceIn(-limitY,0f).toInt()) }
            .size(width,height).shadow(4.dp,RoundedCornerShape(S.card)).clip(RoundedCornerShape(S.card)).background(PlayerStyle.panel)
            .onGloballyPositioned { origin = it.positionOnScreen() }
            .semantics { contentDescription = tr(R.string.ui_in_app_pip) }
            .clickable(onClickLabel = tr(R.string.ui_show_playback_controls)) { controls = !controls; interaction++ }
            .pointerInput(limitX,limitY) {
                var beganAt = Offset.Zero
                var initialOffset = Offset.Zero
                detectDragGestures(onDragStart = {
                    beganAt = origin+it; initialOffset = Offset(offset.x.coerceIn(-limitX,0f),offset.y.coerceIn(-limitY,0f)); dragging = true; reveal()
                },onDragEnd = { dragging = false; reveal() },onDragCancel = { dragging = false }) { change,_ ->
                    // Local deltas change as the window moves. Keep the gesture in screen coordinates.
                    val delta = origin+change.position-beganAt
                    change.consume(); offset = Offset((initialOffset.x+delta.x).coerceIn(-limitX,0f),(initialOffset.y+delta.y).coerceIn(-limitY,0f))
                }
            }) {
            content()
            AnimatedVisibility(controls,enter = fadeIn(),exit = fadeOut()) {
                Box(Modifier.size(width,height).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .65f),Color.Transparent)))) {
                    if (width >= D.touch*3) Row(Modifier.fillMaxWidth().height(D.touch),verticalAlignment = Alignment.CenterVertically) {
                        PlayerAction(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,tr(if (playing) R.string.ui_pause else R.string.ui_play),true,onClick = { onPlayPause(); reveal() })
                        Spacer(Modifier.weight(1f))
                        PlayerAction(Icons.Rounded.OpenInFull,tr(R.string.ui_expand_player),true,onClick = onExpand)
                        PlayerAction(Icons.Rounded.Close,tr(R.string.ui_close),true,onClick = { app.closePreview() })
                    } else Column(Modifier.align(Alignment.TopEnd)) {
                        PlayerAction(Icons.Rounded.OpenInFull,tr(R.string.ui_expand_player),true,onClick = onExpand)
                        PlayerAction(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,tr(if (playing) R.string.ui_pause else R.string.ui_play),true,onClick = { onPlayPause(); reveal() })
                        PlayerAction(Icons.Rounded.Close,tr(R.string.ui_close),true,onClick = { app.closePreview() })
                    }
                }
            }
        } else content()
    }
}

@Composable
private fun PlayerGestureFeedback(icon: ImageVector, label: String, percent: Int) {
    Row(Modifier.mediaSurface().padding(horizontal = D.s3,vertical = D.s2)
        .semantics { contentDescription = label; stateDescription = "$percent%" },verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(D.s2)) {
        Icon(icon,null,tint = Color.White,modifier = Modifier.size(PlayerStyle.icon))
        Text("$percent%",style = T.caption,color = Color.White)
    }
}

@Composable
private fun PlayerAction(icon: ImageVector, label: String, compact: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(D.touch).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = Color.White.copy(alpha = if (enabled || S.current.binary) 1f else 0.4f), modifier = Modifier.size(if (compact) PlayerStyle.icon else D.icon))
    }
}
