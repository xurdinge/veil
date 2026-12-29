package app.veil.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.veil.AppState
import app.veil.R
import app.veil.core.tr
import app.veil.scan.*
import app.veil.ui.theme.*
import app.veil.ui.theme.VeilProgress as Progress
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A photograph is captured to memory before any OCR or translation starts. */
@Composable
internal fun CameraTranslationScreen(app: AppState, request: ScanRequest, onScan: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val hapticView = remember { arrayOf(view) }
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    fun permitted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var permission by remember { mutableStateOf(permitted()) }
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val targetLanguages = remember { (TextRecognition.sources + app.translations.commonLanguages).distinct() }
    var target by remember { mutableStateOf(app.prefs.translationTarget) }
    var source by remember {
        mutableStateOf(
            app.prefs.scanTranslationSource.takeIf { it in TextRecognition.sources && it != target }
                ?: if (target == "en") "zh-Hans" else "en",
        )
    }
    var choosing by remember { mutableStateOf<String?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var capture by remember { mutableStateOf<ScanPhotoCapture?>(null) }
    var torch by remember { mutableStateOf(false) }
    var taking by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var ocrBusy by remember { mutableStateOf(false) }
    var translateBusy by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var downloadingPack by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf(false) }
    var cameraMessage by remember { mutableStateOf<String?>(null) }
    var ocrError by remember { mutableStateOf<String?>(null) }
    var translateError by remember { mutableStateOf<String?>(null) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var recognized by remember { mutableStateOf<TextFrame?>(null) }
    var translated by remember { mutableStateOf<List<String>>(emptyList()) }
    var viewMode by remember { mutableStateOf(TranslationViewMode.TRANSLATED) }
    var selectedBlock by remember { mutableStateOf<Int?>(null) }
    var photo by remember { mutableStateOf<android.net.Uri?>(null) }
    var photoSelection by remember { mutableIntStateOf(0) }
    var webImagePending by remember { mutableStateOf(request.imageUrl != null) }
    var ocrAttempt by remember { mutableIntStateOf(0) }
    var translateAttempt by remember { mutableIntStateOf(0) }
    var allowDownload by remember { mutableStateOf(false) }
    var copiedToken by remember { mutableIntStateOf(0) }
    var copiedFeedback by remember { mutableStateOf(false) }
    val recognition = remember { TextRecognition(context.applicationContext) }
    val packs = app.ocrPacks
    val modelCode = TextRecognition.models.getValue(source)
    val ocrReady = modelCode in packs.installed
    LaunchedEffect(packs) { packs.refresh() }
    val gate = remember { Mutex() }
    val busy = ocrBusy || translateBusy

    fun selectSource(next: String) {
        if (next == source) return
        if (next == target && source in targetLanguages) target = source
        source = next; app.prefs.scanTranslationSource = source; allowDownload = false; selectedBlock = null
    }
    fun selectTarget(next: String) {
        if (next == target) return
        if (next == source && target in TextRecognition.sources) {
            source = target; app.prefs.scanTranslationSource = source; selectedBlock = null
        }
        target = next; allowDownload = false
    }
    fun swapLanguages() {
        if (target !in TextRecognition.sources || taking) return
        val previous = source; source = target; target = previous
        app.prefs.scanTranslationSource = source; allowDownload = false; selectedBlock = null
    }
    fun copyText(text: String) {
        if (text.isBlank()) return
        copySensitive(context, text); app.browser.host?.toast(tr(R.string.ui_copied)); copiedToken++
    }
    fun copyableText(): String {
        val blocks = recognized?.blocks.orEmpty()
        return when (viewMode) {
            TranslationViewMode.TRANSLATED -> translated.joinToString("\n\n")
            TranslationViewMode.ORIGINAL -> blocks.joinToString("\n\n") { it.text }
            TranslationViewMode.BILINGUAL -> blocks.indices.mapNotNull { i ->
                val t = translated.getOrNull(i) ?: return@mapNotNull null; "$t\n${blocks[i].text}"
            }.joinToString("\n\n")
        }
    }
    LaunchedEffect(copiedToken) {
        if (copiedToken == 0) return@LaunchedEffect
        copiedFeedback = true; delay(1400); copiedFeedback = false
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = granted
        if (!granted) cameraMessage = tr(R.string.ui_camera_permission_denied_you_can_still_scan_a_photo)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        request.pickingPhoto = false
        if (uri != null) {
            allowDownload = false; photo = uri; photoSelection++; picture = null; cameraMessage = null; viewMode = TranslationViewMode.TRANSLATED
        }
    }
    val pickPhoto = {
        request.pickingPhoto = true
        try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        catch (_: Exception) {
            request.pickingPhoto = false
            cameraMessage = tr(R.string.ui_system_photo_picker_unavailable)
        }
    }
    LaunchedEffect(request) {
        if (request.imageUrl == null && hasCamera && !permission && !app.prefs.scanCameraAsked) {
            app.prefs.scanCameraAsked = true; permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    LaunchedEffect(photo, photoSelection, resumed) {
        val uri = photo
        if (uri != null && resumed) {
            loading = true
            try {
                picture = withContext(Dispatchers.IO) { TextRecognition.image(ScanSource { context.contentResolver.openInputStream(uri) ?: error("image") }) }
                cameraMessage = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { cameraMessage = tr(R.string.ui_could_not_read_or_scan_this_image_choose_again) }
            finally { loading = false }
        }
    }
    LaunchedEffect(request.imageUrl, resumed) {
        if (webImagePending && resumed) {
            webImagePending = false; loading = true
            try {
                val bytes = checkNotNull(request.tab?.images?.read(checkNotNull(request.imageUrl)))
                picture = withContext(Dispatchers.IO) { TextRecognition.image(ScanSource { java.io.ByteArrayInputStream(bytes) }) }
                cameraMessage = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { cameraMessage = tr(R.string.ui_could_not_read_or_scan_this_image_choose_again) }
            finally { loading = false }
        }
    }
    // Stage 1: OCR only re-runs when the image or source language changes.
    DisposableEffect(picture, source, resumed, ocrAttempt, ocrReady) { onDispose { recognition.stop() } }
    LaunchedEffect(picture, source, resumed, ocrAttempt, ocrReady) {
        recognized = null; translated = emptyList(); missing = false; ocrError = null; translateError = null; selectedBlock = null
        val bitmap = picture
        if (bitmap == null || !resumed || !ocrReady) { ocrBusy = false; return@LaunchedEffect }
        ocrBusy = true
        try {
            val frame = withContext(Dispatchers.Default) { gate.withLock { recognition.read(bitmap, source) } }
            ensureActive(); recognized = frame
            if (frame.blocks.isEmpty()) ocrError = tr(R.string.scan_translation_no_text)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { ocrError = tr(R.string.scan_translation_failed); packs.refresh() }
        finally { if (currentCoroutineContext().isActive) ocrBusy = false }
    }
    // Stage 2: Translation reuses recognized blocks when switching target language or downloading packs.
    LaunchedEffect(recognized, source, target, resumed, translateAttempt) {
        translated = emptyList(); missing = false; translateError = null
        val frame = recognized; val download = allowDownload; allowDownload = false
        if (frame == null || frame.blocks.isEmpty() || !resumed) {
            translateBusy = false; preparing = false; downloadingPack = false; return@LaunchedEffect
        }
        val translator = OfflineTextTranslation()
        translateBusy = true; preparing = true; downloadingPack = download
        try {
            val response = translator.prepare(source, target, download)
            ensureActive()
            missing = response.optString("reason") == "missing"
            if (!response.optBoolean("ok")) {
                if (!missing) translateError = tr(R.string.scan_translation_unavailable)
                return@LaunchedEffect
            }
            preparing = false; downloadingPack = false
            translated = translator.translate(frame.blocks.map { it.text })
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { translateError = tr(R.string.scan_translation_failed) }
        finally {
            val active = currentCoroutineContext().isActive
            translator.close()
            if (active) { translateBusy = false; preparing = false; downloadingPack = false }
        }
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) { resumed = true; permission = permitted() }
            if (event == Lifecycle.Event.ON_PAUSE) {
                resumed = false; recognition.stop()
                picture = null; photo = null; recognized = null; translated = emptyList()
                selectedBlock = null; taking = false; allowDownload = false
                ocrBusy = false; translateBusy = false; preparing = false; downloadingPack = false
                ocrError = null; translateError = null
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer); recognition.stop()
            // Displayed bitmaps are released with composition rather than recycling
            // a bitmap while Compose may still hold its previous display list.
            app.scope.launch { withContext(Dispatchers.Default) { gate.withLock { recognition.close() } } }
        }
    }
    val darkTheme = C.c.isDark
    Dialog(
        onDismissRequest = { app.closeScan() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = if (app.prefs.noScreenshots) SecureFlagPolicy.SecureOn else SecureFlagPolicy.SecureOff,
        ),
    ) {
        StyleDialogWindow(grayscaleMedia = true)
        val dialogView = LocalView.current
        SideEffect {
            hapticView[0] = dialogView
            (dialogView.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, dialogView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = picture != null && !darkTheme
                }
            }
        }
        val activePicture = picture
        val rotatePhoto: () -> Unit = {
            val current = picture
            if (current != null && !ocrBusy && !loading) {
                recognition.stop(); allowDownload = false; picture = TextRecognition.rotate90(current)
            }
        }
        val retakePhoto: () -> Unit = {
            recognition.stop(); allowDownload = false
            photo = null; picture = null; recognized = null; translated = emptyList()
            selectedBlock = null; ocrError = null; translateError = null; cameraMessage = null
            viewMode = TranslationViewMode.TRANSLATED
        }
        Box(Modifier.fillMaxSize().background(if (activePicture == null) ScanStyle.background else C.c.bg)) {
            if (permission && hasCamera && activePicture == null && !loading && resumed) {
                ScanCamera(
                    Modifier.fillMaxSize(),
                    onCamera = { camera = it; if (it == null) torch = false },
                    onResult = { it.bitmap.recycle() },
                    onError = { taking = false; cameraMessage = it },
                    onPhotoReady = { capture = it },
                    onPhoto = { bitmap ->
                        taking = false; allowDownload = false; cameraMessage = null
                        picture = bitmap; viewMode = TranslationViewMode.TRANSLATED
                    },
                )
            }
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal))) {
                Column(Modifier.fillMaxWidth().background(ScanStyle.background).statusBarsPadding()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = D.bar).padding(horizontal = D.s2), verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(VeilIcons.Back, tr(R.string.ui_close_scanner), onClick = { app.closeScan() }, tint = ScanStyle.foreground)
                        Text(tr(R.string.scan_photo_translation), style = T.title, color = ScanStyle.foreground,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = D.s1))
                        if (busy || taking || loading) Progress(Modifier.padding(end = D.s2).size(16.dp), color = ScanStyle.foreground)
                        IconBtn(VeilIcons.Scan, tr(R.string.ui_scan_qr_code), onClick = onScan, tint = ScanStyle.foreground)
                    }
                    LanguageSelectorBar(
                        sourceLabel = app.translations.label(source),
                        targetLabel = app.translations.label(target),
                        canSwap = target in TextRecognition.sources && !taking,
                        onPickSource = { choosing = "source" },
                        onSwap = ::swapLanguages,
                        onPickTarget = { choosing = "target" },
                    )
                    Spacer(Modifier.height(D.s2))
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (activePicture != null) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val photoPane: @Composable (Modifier) -> Unit = { mod ->
                                TranslatablePhotoPane(activePicture, recognized, selectedBlock,
                                    { idx -> selectedBlock = if (selectedBlock == idx) null else idx }, mod)
                            }
                            val resultPane: @Composable (Modifier) -> Unit = { mod ->
                                if (!ocrReady) Box(mod) {
                                    OcrPackPrompt(packs, modelCode, app.translations.label(source))
                                } else TranslationResultPane(
                                    viewMode = viewMode, onViewMode = { viewMode = it },
                                    frame = recognized, translated = translated,
                                    selectedBlock = selectedBlock, onSelectBlock = { idx -> selectedBlock = if (selectedBlock == idx) null else idx },
                                    ocrBusy = ocrBusy, translateBusy = translateBusy, preparing = preparing,
                                    downloadingPack = downloadingPack, missing = missing,
                                    ocrError = ocrError, translateError = translateError,
                                    pairLabel = "${app.translations.label(source)} → ${app.translations.label(target)}",
                                    onDownloadPack = { allowDownload = true; translateAttempt++ },
                                    onRetryOcr = { ocrAttempt++ }, onRetryTranslate = { allowDownload = false; translateAttempt++ },
                                    onRotate = rotatePhoto, onRetake = retakePhoto, onCopyParagraph = ::copyText, modifier = mod,
                                )
                            }
                            if (maxWidth > maxHeight) Row(Modifier.fillMaxSize()) {
                                photoPane(Modifier.weight(1f).fillMaxHeight())
                                Box(Modifier.fillMaxHeight().width(D.hairline).background(C.c.line))
                                resultPane(Modifier.weight(1f).fillMaxHeight())
                            } else Column(Modifier.fillMaxSize()) {
                                photoPane(Modifier.weight(2f).fillMaxWidth())
                                Box(Modifier.fillMaxWidth().height(D.hairline).background(C.c.line))
                                resultPane(Modifier.weight(3f).fillMaxWidth())
                            }
                        }
                    } else {
                        CameraModeOverlay(hasCamera, permission, taking, loading, cameraMessage) {
                            val activity = context as? android.app.Activity
                            if (app.prefs.scanCameraAsked && activity != null &&
                                !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                            ) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                            else { app.prefs.scanCameraAsked = true; permissionLauncher.launch(Manifest.permission.CAMERA) }
                        }
                    }
                }
                if (activePicture == null) {
                    val bottomScrim = if (S.current.eink) Modifier.background(ScanStyle.background)
                    else Modifier.background(Brush.verticalGradient(0f to Color.Transparent, 1f to ScanStyle.chromeShade))
                    Row(Modifier.fillMaxWidth().then(bottomScrim).navigationBarsPadding().padding(horizontal = D.s6, vertical = D.s4),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        val torchMod = Modifier.mediaSurface(if (torch) ScanStyle.activeControl else ScanStyle.control, CircleShape)
                            .semantics { stateDescription = if (torch) tr(R.string.ui_on) else tr(R.string.ui_off) }
                        IconBtn(VeilIcons.Flashlight, if (torch) tr(R.string.ui_turn_flashlight_off) else tr(R.string.ui_turn_flashlight_on),
                            onClick = { torch = !torch; camera?.cameraControl?.enableTorch(torch) },
                            enabled = camera?.cameraInfo?.hasFlashUnit() == true, modifier = torchMod,
                            tint = if (torch) ScanStyle.onActiveControl else ScanStyle.foreground)
                        ShutterButton(enabled = capture != null && !taking && !loading) {
                            hapticView[0].performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            taking = true; cameraMessage = null; capture?.takePhoto()
                        }
                        IconBtn(VeilIcons.Album, tr(R.string.ui_scan_from_photos), onClick = pickPhoto,
                            enabled = !taking && !loading, modifier = Modifier.mediaSurface(ScanStyle.control, CircleShape), tint = ScanStyle.foreground)
                    }
                } else {
                    val copyPayload = copyableText()
                    val control = Modifier.styleSurface(C.c.pill, CircleShape, outline = S.current.eink)
                    Column(Modifier.fillMaxWidth().background(C.c.bg)) {
                        Box(Modifier.fillMaxWidth().height(D.hairline).background(C.c.line))
                        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = D.s4, vertical = D.s3),
                            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                            IconBtn(Icons.Rounded.Replay, tr(R.string.scan_translation_retake), onClick = retakePhoto, modifier = control, tint = C.c.text)
                            IconBtn(Icons.Rounded.Rotate90DegreesCw, tr(R.string.scan_translation_rotate), onClick = rotatePhoto,
                                enabled = !ocrBusy && !loading, modifier = control, tint = C.c.text)
                            IconBtn(if (copiedFeedback) Icons.Rounded.Check else Icons.Rounded.ContentCopy, tr(R.string.ui_copy),
                                onClick = { copyText(copyPayload) }, enabled = copyPayload.isNotBlank(),
                                modifier = if (copiedFeedback) Modifier.styleSurface(C.c.accent, CircleShape, outline = false) else control,
                                tint = if (copiedFeedback) C.c.onAccent else C.c.text)
                            IconBtn(VeilIcons.Album, tr(R.string.ui_scan_from_photos), onClick = pickPhoto,
                                enabled = !taking && !loading, modifier = control, tint = C.c.text)
                        }
                    }
                }
            }
            if (app.shield) Box(Modifier.fillMaxSize().background(C.c.bg), contentAlignment = Alignment.Center) { VeilMark(Modifier.size(D.bar)) }
        }
        when (choosing) {
            "source" -> PickDialog(tr(R.string.ui_source_language), TextRecognition.sources.map(app.translations::label),
                TextRecognition.sources.indexOf(source), { choosing = null }) { selectSource(TextRecognition.sources[it]) }
            "target" -> PickDialog(tr(R.string.ui_target_language), targetLanguages.map(app.translations::label),
                targetLanguages.indexOf(target), { choosing = null }) { selectTarget(targetLanguages[it]) }
        }
    }
}
