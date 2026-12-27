package app.veil.ui

import app.veil.R
import app.veil.ui.theme.einkImageFilter
import app.veil.core.tr
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Translate
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import app.veil.ui.theme.VeilTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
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
import app.veil.core.Search
import app.veil.scan.ScanCode
import app.veil.scan.ScanContent
import app.veil.scan.ScanDecoder
import app.veil.scan.ScanImage
import app.veil.scan.ScanRequest
import app.veil.scan.ScanSource
import app.veil.ui.theme.C
import app.veil.ui.theme.styleBorder
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.ScanStyle
import app.veil.ui.theme.mediaSurface
import app.veil.ui.theme.styleSurface
import app.veil.ui.theme.StyleDialogWindow
import app.veil.ui.theme.T
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import kotlin.math.max
import kotlin.math.min

@Composable
fun ScannerScreen(app: AppState, request: ScanRequest) {
    var translating by remember(request) { mutableStateOf(request.translate) }
    if(translating){CameraTranslationScreen(app,request){translating=false};return}
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val hapticView = remember { arrayOf(view) }
    val lifecycle = LocalLifecycleOwner.current
    val c = C.c
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    fun permitted() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var permission by remember { mutableStateOf(permitted()) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torch by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf<ScanImage?>(null) }
    var selected by remember { mutableStateOf<ScanCode?>(null) }
    var loading by remember { mutableStateOf(request.imageUrl != null) }
    var picking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var decodeJob by remember { mutableStateOf<Job?>(null) }

    val accept: (ScanImage) -> Unit = { decoded ->
        image = decoded
        loading = false
        if (decoded.codes.isNotEmpty()) {
            hapticView[0].performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (decoded.codes.size == 1) selected = decoded.codes.first()
            message = if (decoded.codes.size > 1) tr(R.string.ui_qr_codes_found_tap_one_to_choose ,(decoded.codes.size).toString()) else tr(R.string.ui_tap_a_qr_code_to_see_its_result)
        } else message = tr(R.string.ui_no_qr_code_found_choose_another_image_or_scan_again)
    }
    val decode: (suspend () -> ScanSource) -> Unit = { source ->
        decodeJob?.cancel()
        loading = true
        selected = null
        image = null
        message = null
        decodeJob = scope.launch {
            try {
                val input = source()
                val decoded = withContext(Dispatchers.IO) { ScanDecoder().decode(input) }
                accept(decoded)
            } catch (e: CancellationException) { throw e }
            catch (_: OutOfMemoryError) { message = tr(R.string.ui_image_is_too_large_to_scan_select_a_cropped_screenshot) }
            catch (_: Exception) { message = tr(R.string.ui_could_not_read_or_scan_this_image_choose_again) }
            finally { loading = false }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = it
        if (!it) message = tr(R.string.ui_camera_permission_denied_you_can_still_scan_a_photo)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        request.pickingPhoto = false
        picking = false
        if (uri != null) decode {
            ScanSource { context.contentResolver.openInputStream(uri) ?: error(tr(R.string.ui_could_not_read_image)) }
        }
    }
    val pickPhoto = {
        request.pickingPhoto = true
        picking = true
        try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        catch (_: Exception) {
            request.pickingPhoto = false
            picking = false
            message = tr(R.string.ui_system_photo_picker_unavailable)
        }
    }
    LaunchedEffect(request) {
        val url = request.imageUrl
        if (url != null) decode {
            val bytes = request.tab?.images?.read(url) ?: error(tr(R.string.ui_tab_closed))
            ScanSource { ByteArrayInputStream(bytes) }
        } else if (hasCamera && !permission && !app.prefs.scanCameraAsked) {
            app.prefs.scanCameraAsked = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permission = permitted()
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = { if (selected != null) selected = null else app.closeScan() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = if (app.prefs.noScreenshots) SecureFlagPolicy.SecureOn else SecureFlagPolicy.SecureOff),
    ) {
        val dialogView = LocalView.current
        StyleDialogWindow(grayscaleMedia = true)
        SideEffect {
            hapticView[0] = dialogView
            (dialogView.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, dialogView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
        Box(Modifier.fillMaxSize().background(ScanStyle.background)) {
            val captured = image
            if (captured == null && permission && hasCamera && !loading && !picking) {
                ScanCamera(Modifier.fillMaxSize(), onCamera = { camera = it; if (it == null) torch = false },
                    onResult = accept, onError = { message = it })
                ScanFrame()
            }
            Column(Modifier.fillMaxSize().then(if (S.current.eink) Modifier else Modifier.background(Brush.verticalGradient(
                0f to ScanStyle.chromeShade, 0.2f to Color.Transparent,
                0.8f to Color.Transparent, 1f to ScanStyle.chromeShade,
            ))).systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().height(D.bar).padding(horizontal = D.s2),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(VeilIcons.Back, tr(R.string.ui_close_scanner), onClick = { app.closeScan() }, tint = ScanStyle.foreground)
                    Text(tr(R.string.ui_scan_qr_code), style = T.title, color = ScanStyle.foreground,
                        modifier = Modifier.weight(1f).padding(start = D.s1))
                    IconBtn(Icons.Rounded.Translate,tr(R.string.scan_photo_translation),onClick={translating=true},tint=ScanStyle.foreground)
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (captured != null) {
                        MarkedScanImage(captured, onSelect = { selected = it })
                    } else if (loading) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clip(RoundedCornerShape(S.card)).styleBorder().background(ScanStyle.message).padding(D.s6)) {
                            CircularProgressIndicator(color = ScanStyle.foreground, modifier = Modifier.size(D.icon))
                            Spacer(Modifier.height(D.s3))
                            Text(tr(R.string.ui_reading_image), style = T.body, color = ScanStyle.foreground)
                        }
                    } else if (!permission || !hasCamera) {
                        Column(Modifier.padding(D.s6), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (!hasCamera) tr(R.string.ui_no_camera_available_on_this_device) else tr(R.string.ui_allow_camera_access_to_scan),
                                style = T.body, color = ScanStyle.foreground, textAlign = TextAlign.Center)
                            if (hasCamera) TextButton(onClick = {
                                val activity = context as? android.app.Activity
                                if (app.prefs.scanCameraAsked && activity != null &&
                                    !activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                                } else {
                                    app.prefs.scanCameraAsked = true
                                    permissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            }) { Text(tr(R.string.ui_camera_permission), style = T.bodyStrong, color = ScanStyle.foreground) }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(bottom = D.s6), horizontalAlignment = Alignment.CenterHorizontally) {
                    val status = message ?: if (!permission || !hasCamera) tr(R.string.ui_you_can_choose_a_photo_directly) else null
                    if (status != null) {
                        Text(status, style = T.body, color = ScanStyle.foreground, textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = D.s6).clip(RoundedCornerShape(S.card)).styleBorder()
                                .background(ScanStyle.message).padding(horizontal = D.s4, vertical = D.s3)
                                .semantics { liveRegion = LiveRegionMode.Polite })
                        Spacer(Modifier.height(D.s6))
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = D.touch),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        ScannerButton(VeilIcons.Flashlight, if (torch) tr(R.string.ui_turn_flashlight_off) else tr(R.string.ui_turn_flashlight_on),
                            enabled = camera?.cameraInfo?.hasFlashUnit() == true, active = torch,
                            onClick = { torch = !torch; camera?.cameraControl?.enableTorch(torch) },
                            modifier = Modifier.semantics { stateDescription = if (torch) tr(R.string.ui_on) else tr(R.string.ui_off) })
                        if (captured != null || loading) ScannerButton(Icons.Rounded.Refresh, tr(R.string.ui_scan_again), onClick = {
                            decodeJob?.cancel(); loading = false; image = null; selected = null; message = null
                        })
                        ScannerButton(VeilIcons.Album, tr(R.string.ui_scan_from_photos), onClick = pickPhoto, enabled = !picking)
                    }
                }
            }
            if (app.shield) Box(Modifier.fillMaxSize().background(c.bg), contentAlignment = Alignment.Center) {
                VeilMark(Modifier.size(D.bar))
            }
        }
        if (!app.shield) selected?.let { code ->
            ScanResultPanel(app, request, ScanContent.parse(code.text), onDismiss = { selected = null })
        }
    }
}

@Composable
private fun ScanFrame() {
    val frame = D.scanFrame
    val shade = ScanStyle.scrim
    val frameColor = ScanStyle.frame
    Canvas(Modifier.fillMaxSize()) {
        val availableHeight = (size.height - D.touch.toPx() * 4).coerceAtLeast(0f)
        val grid = D.s1.toPx()
        val edge = (min(frame.toPx(), min(size.width * 0.75f, availableHeight)) / grid).toInt() * grid
        if (edge <= 0f) return@Canvas
        val x = (size.width - edge) / 2
        val y = (size.height - edge) / 2
        drawRect(shade, size = Size(size.width, y))
        drawRect(shade, topLeft = Offset(0f, y + edge), size = Size(size.width, size.height - y - edge))
        drawRect(shade, topLeft = Offset(0f, y), size = Size(x, edge))
        drawRect(shade, topLeft = Offset(x + edge, y), size = Size(x, edge))
        drawRect(frameColor, topLeft = Offset(x, y), size = Size(edge, edge), style = Stroke(D.hairline.toPx()))
        val corner = D.scanCorner.toPx()
        val corners = Path().apply {
            moveTo(x, y + corner); lineTo(x, y); lineTo(x + corner, y)
            moveTo(x + edge - corner, y); lineTo(x + edge, y); lineTo(x + edge, y + corner)
            moveTo(x + edge, y + edge - corner); lineTo(x + edge, y + edge); lineTo(x + edge - corner, y + edge)
            moveTo(x + corner, y + edge); lineTo(x, y + edge); lineTo(x, y + edge - corner)
        }
        drawPath(corners, ScanStyle.foreground, style = Stroke((D.hairline * 2).toPx(), cap = StrokeCap.Square))
    }
}

@Composable
private fun ScannerButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
) {
    IconBtn(icon, label, onClick, modifier.mediaSurface(if (active) ScanStyle.activeControl else ScanStyle.control,CircleShape), enabled = enabled,
        tint = if (active) ScanStyle.onActiveControl else ScanStyle.foreground)
}

@Composable
private fun MarkedScanImage(image: ScanImage, onSelect: (ScanCode) -> Unit) {
    val c = C.c
    val bitmap = remember(image) { image.bitmap.asImageBitmap() }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Image(bitmap, tr(R.string.ui_image_to_scan), contentScale = ContentScale.Fit,colorFilter = einkImageFilter(),
            modifier = Modifier.fillMaxSize())
        val width = with(density) { maxWidth.toPx() }
        val height = with(density) { maxHeight.toPx() }
        val scale = min(width / bitmap.width, height / bitmap.height)
        val dw = bitmap.width * scale
        val dh = bitmap.height * scale
        val ox = (width - dw) / 2
        val oy = (height - dh) / 2
        Canvas(Modifier.fillMaxSize()) {
            image.codes.forEach { code ->
                val path = Path().apply {
                    code.points.forEachIndexed { i, p ->
                        if (i == 0) moveTo(ox + p.x * dw, oy + p.y * dh) else lineTo(ox + p.x * dw, oy + p.y * dh)
                    }
                    close()
                }
                drawPath(path, Color.Black, style = Stroke(4.dp.toPx()))
                drawPath(path, Color.White, style = Stroke(2.dp.toPx()))
            }
        }
        image.codes.forEachIndexed { index, code ->
            val halfTouch = with(density) { (D.touch / 2).toPx() }
            val x = (ox + code.points.map { it.x }.average().toFloat() * dw).coerceIn(halfTouch, max(width - halfTouch, halfTouch))
            val y = (oy + code.points.map { it.y }.average().toFloat() * dh).coerceIn(halfTouch, max(height - halfTouch, halfTouch))
            Box(Modifier.offset(with(density) { x.toDp() } - D.touch / 2, with(density) { y.toDp() } - D.touch / 2)
                .size(D.touch).styleSurface(c.surface,CircleShape,web = true)
                .clickable(onClickLabel = tr(R.string.ui_view_qr_code ,(index + 1).toString())) { onSelect(code) }
                .semantics { contentDescription = tr(R.string.ui_qr_code ,(index + 1).toString()) }, contentAlignment = Alignment.Center) {
                Text("${index + 1}", style = T.bodyStrong, color = c.text)
            }
        }
    }
}

@Composable
private fun ScanResultPanel(app: AppState, request: ScanRequest, content: ScanContent, onDismiss: () -> Unit) {
    val c = C.c
    val context = LocalContext.current
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    VeilSheet(onDismiss, securePolicy = if (app.prefs.noScreenshots) SecureFlagPolicy.SecureOn else SecureFlagPolicy.SecureOff) {
      Column(Modifier.fillMaxWidth().heightIn(max = windowHeight * 0.8f).verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth().heightIn(max = minOf(320.dp, windowHeight * 0.4f))
            .verticalScroll(rememberScrollState()).padding(D.s4)) {
            Text(content.domain ?: tr(R.string.ui_scan_result), style = T.title, color = c.text)
            if (content.suspiciousDomain) {
                Spacer(Modifier.height(D.s3))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(D.s2)) {
                    Icon(Icons.Rounded.Warning, null, tint = c.danger, modifier = Modifier.size(D.icon))
                    Text(tr(R.string.ui_potential_lookalike_domain), style = T.bodyStrong, color = c.danger)
                }
            }
            Spacer(Modifier.height(D.s3))
            Text(content.url ?: content.text, style = T.body, color = c.text)
            if (content.url != null && content.url != content.text.trim()) {
                Spacer(Modifier.height(D.s3))
                Text(tr(R.string.ui_original ,(content.text).toString()), style = T.caption, color = c.textDim)
            }
        }
        if (content.url != null) ListRow(tr(R.string.ui_open_in_new_tab), titleColor = c.accent, onClick = {
            app.openScanResult(request, content.url)
        })
        ListRow(tr(R.string.ui_copy), onClick = {
            copySensitive(context, content.text)
            app.browser.host?.toast(tr(R.string.ui_copied))
        })
        if (content.searchable) ListRow(tr(R.string.ui_search_with ,(Search.current(app.prefs).name).toString()), onClick = {
            app.openScanResult(request, Search.current(app.prefs).urlFor(content.text))
        })
      }
    }
}
