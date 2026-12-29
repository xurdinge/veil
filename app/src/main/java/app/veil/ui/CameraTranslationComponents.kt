package app.veil.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.veil.R
import app.veil.core.tr
import app.veil.scan.RecognizedText
import app.veil.scan.OcrPacks
import app.veil.scan.TextFrame
import app.veil.ui.theme.*
import app.veil.ui.theme.VeilButton as Button
import app.veil.ui.theme.VeilOutlinedButton as OutlinedButton
import app.veil.ui.theme.VeilProgress as Progress
import app.veil.ui.theme.VeilTextButton as TextButton
import kotlin.math.min

internal enum class TranslationViewMode { TRANSLATED, BILINGUAL, ORIGINAL }

@Composable
internal fun LanguageSelectorBar(
    sourceLabel: String,
    targetLabel: String,
    canSwap: Boolean,
    onPickSource: () -> Unit,
    onSwap: () -> Unit,
    onPickTarget: () -> Unit,
) {
    Row(
        Modifier.padding(horizontal = D.s4).mediaSurface(ScanStyle.message, RoundedCornerShape(S.card)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = onPickSource,
            modifier = Modifier.weight(1f).heightIn(min = D.touch).semantics {
                contentDescription = tr(R.string.scan_translation_from, sourceLabel)
            },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Text(
                    sourceLabel,
                    style = T.bodyStrong,
                    color = ScanStyle.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(Icons.Rounded.KeyboardArrowDown, null, tint = ScanStyle.foreground.copy(alpha = 0.75f), modifier = Modifier.size(18.dp))
            }
        }
        IconBtn(
            Icons.Rounded.SwapHoriz,
            tr(R.string.scan_translation_swap),
            enabled = canSwap,
            onClick = onSwap,
            tint = ScanStyle.foreground,
        )
        TextButton(
            onClick = onPickTarget,
            modifier = Modifier.weight(1f).heightIn(min = D.touch).semantics {
                contentDescription = tr(R.string.scan_translation_to, targetLabel)
            },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Text(
                    targetLabel,
                    style = T.bodyStrong,
                    color = ScanStyle.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(Icons.Rounded.KeyboardArrowDown, null, tint = ScanStyle.foreground.copy(alpha = 0.75f), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun ShutterButton(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(72.dp)
            .clip(CircleShape)
            .border(3.dp, ScanStyle.foreground.copy(alpha = if (enabled || S.current.binary) 0.9f else 0.35f), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = tr(R.string.scan_translation_capture), onClick = onClick)
            .semantics { contentDescription = tr(R.string.scan_translation_capture) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(ScanStyle.activeControl)
                .alpha(if (enabled || S.current.binary) 1f else 0.45f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.CameraAlt, null, tint = ScanStyle.onActiveControl, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
internal fun BoxScope.CameraModeOverlay(
    hasCamera: Boolean,
    permission: Boolean,
    taking: Boolean,
    loading: Boolean,
    message: String?,
    onRequestPermission: () -> Unit,
) {
    if (loading || taking) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.Center)
                .mediaSurface(ScanStyle.message, RoundedCornerShape(S.card))
                .padding(D.s6),
        ) {
            Progress(color = ScanStyle.foreground, modifier = Modifier.size(D.icon))
            Spacer(Modifier.height(D.s3))
            Text(tr(R.string.ui_reading_image), style = T.body, color = ScanStyle.foreground)
        }
        return
    }
    if (!permission || !hasCamera) {
        Column(
            Modifier
                .align(Alignment.Center)
                .padding(D.s6)
                .mediaSurface(ScanStyle.message, RoundedCornerShape(S.card))
                .padding(D.s4),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                if (!hasCamera) tr(R.string.ui_no_camera_available_on_this_device) else tr(R.string.ui_allow_camera_access_to_scan),
                style = T.body,
                color = ScanStyle.foreground,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(D.s2))
            Text(
                tr(R.string.ui_you_can_choose_a_photo_directly),
                style = T.caption,
                color = ScanStyle.foreground.copy(alpha = 0.8f),
                textAlign = TextAlign.Center,
            )
            if (hasCamera) {
                Spacer(Modifier.height(D.s2))
                TextButton(onClick = onRequestPermission) {
                    Text(tr(R.string.ui_camera_permission), style = T.bodyStrong, color = ScanStyle.foreground)
                }
            }
        }
        return
    }
    val banner = message ?: tr(R.string.scan_translation_hint)
    Text(
        banner,
        style = if (message != null) T.body else T.caption,
        color = ScanStyle.foreground,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(horizontal = D.s6, vertical = D.s3)
            .mediaSurface(ScanStyle.message, RoundedCornerShape(S.card))
            .padding(horizontal = D.s4, vertical = D.s2)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
internal fun TranslatablePhotoPane(
    bitmap: Bitmap,
    frame: TextFrame?,
    selectedBlock: Int?,
    onSelectBlock: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val accent = C.c.accent
    val ink = C.c.text
    val eink = S.current.eink
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    val currentFrame by rememberUpdatedState(frame)
    val currentOnSelect by rememberUpdatedState(onSelectBlock)

    BoxWithConstraints(modifier.background(if (eink) C.c.bg else ScanStyle.background).clipToBounds()) {
        val viewW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val viewH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val fitScale = min(viewW / bitmap.width.coerceAtLeast(1), viewH / bitmap.height.coerceAtLeast(1))
        val dw = bitmap.width * fitScale
        val dh = bitmap.height * fitScale
        val ox = (viewW - dw) / 2f
        val oy = (viewH - dh) / 2f

        fun clamp(candidate: Offset, zoom: Float): Offset {
            val maxX = ((dw * zoom - viewW) / 2f).coerceAtLeast(0f)
            val maxY = ((dh * zoom - viewH) / 2f).coerceAtLeast(0f)
            return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
        }

        Box(
            Modifier.fillMaxSize()
                .pointerInput(bitmap, viewW, viewH) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val next = (scale * zoom).coerceIn(1f, 4f)
                        scale = next
                        offset = if (next <= 1.01f) Offset.Zero else clamp(offset + pan, next)
                    }
                }
                .pointerInput(bitmap, viewW, viewH) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.05f) { scale = 1f; offset = Offset.Zero }
                            else { scale = 2.2f; offset = Offset.Zero }
                        },
                        onTap = { tap ->
                            val active = currentFrame ?: return@detectTapGestures
                            if (active.blocks.isEmpty()) return@detectTapGestures
                            val cx = viewW / 2f; val cy = viewH / 2f
                            val bx = ((tap.x - cx - offset.x) / scale + cx - ox) / fitScale
                            val by = ((tap.y - cy - offset.y) / scale + cy - oy) / fitScale
                            val pad = with(density) { 10.dp.toPx() } / (fitScale * scale)
                            active.blocks.withIndex()
                                .filter { (_, b) -> bx in (b.bounds.left - pad)..(b.bounds.right + pad) && by in (b.bounds.top - pad)..(b.bounds.bottom + pad) }
                                .minByOrNull { (_, b) -> b.bounds.width() * b.bounds.height() }
                                ?.let { currentOnSelect(it.index) }
                        },
                    )
                },
        ) {
            Box(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }) {
                Image(imageBitmap, tr(R.string.scan_translation_photo), Modifier.fillMaxSize(), contentScale = ContentScale.Fit, colorFilter = einkImageFilter())
                if (frame != null && frame.blocks.isNotEmpty() && frame.width > 0 && frame.height > 0) {
                    Canvas(Modifier.fillMaxSize()) {
                        val sx = dw / frame.width; val sy = dh / frame.height
                        val corner = CornerRadius(4.dp.toPx() / scale)
                        frame.blocks.forEachIndexed { index, block ->
                            val topLeft = Offset(ox + block.bounds.left * sx, oy + block.bounds.top * sy)
                            val size = Size(block.bounds.width() * sx, block.bounds.height() * sy)
                            val selected = selectedBlock == index
                            val strokeColor = when {
                                eink && selected -> ink
                                eink -> ink.copy(alpha = 0.55f)
                                selected -> accent
                                else -> accent.copy(alpha = 0.35f)
                            }
                            if (selected && !eink) drawRoundRect(accent.copy(alpha = 0.2f), topLeft, size, corner)
                            drawRoundRect(strokeColor, topLeft, size, corner, Stroke((if (selected) 2.dp else 1.dp).toPx() / scale))
                        }
                    }
                }
            }
            if (scale > 1.05f) {
                IconBtn(
                    Icons.Rounded.FitScreen, tr(R.string.scan_translation_reset_zoom),
                    onClick = { scale = 1f; offset = Offset.Zero },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(D.s2).mediaSurface(ScanStyle.message, CircleShape),
                    tint = ScanStyle.foreground,
                )
            }
        }
    }
}

@Composable
internal fun TranslationResultPane(
    viewMode: TranslationViewMode,
    onViewMode: (TranslationViewMode) -> Unit,
    frame: TextFrame?,
    translated: List<String>,
    selectedBlock: Int?,
    onSelectBlock: (Int) -> Unit,
    ocrBusy: Boolean,
    translateBusy: Boolean,
    preparing: Boolean,
    downloadingPack: Boolean,
    missing: Boolean,
    ocrError: String?,
    translateError: String?,
    pairLabel: String,
    onDownloadPack: () -> Unit,
    onRetryOcr: () -> Unit,
    onRetryTranslate: () -> Unit,
    onRotate: () -> Unit,
    onRetake: () -> Unit,
    onCopyParagraph: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = C.c
    val eink = S.current.eink
    Column(modifier.padding(horizontal = D.s4, vertical = D.s2)) {
        val tabs = listOf(
            TranslationViewMode.TRANSLATED to tr(R.string.scan_translation_translated),
            TranslationViewMode.BILINGUAL to tr(R.string.scan_translation_bilingual),
            TranslationViewMode.ORIGINAL to tr(R.string.scan_translation_original),
        )
        Row(
            Modifier.fillMaxWidth().styleSurface(c.pill, RoundedCornerShape(S.card), outline = eink).padding(D.s1),
            horizontalArrangement = Arrangement.spacedBy(D.s1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { (mode, label) ->
                val selected = viewMode == mode
                val tabMod = Modifier.weight(1f).heightIn(min = D.touch).clip(RoundedCornerShape(S.card))
                    .then(
                        when {
                            selected && eink -> Modifier.background(c.text)
                            selected -> Modifier.styleSurface(c.surface, RoundedCornerShape(S.card), outline = false)
                            else -> Modifier
                        },
                    )
                    .selectable(selected = selected, role = Role.Tab, onClick = { onViewMode(mode) })
                Box(tabMod, contentAlignment = Alignment.Center) {
                    Text(
                        label, style = T.bodyStrong,
                        color = when { selected && eink -> c.bg; selected -> c.accent; else -> c.textDim },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = D.s2),
                    )
                }
            }
        }
        Spacer(Modifier.height(D.s2))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            val blocks = frame?.blocks.orEmpty()
            when {
                ocrBusy -> CenteredStatus(tr(R.string.scan_translation_recognizing), loading = true)
                ocrError != null -> {
                    val emptyText = frame != null && blocks.isEmpty()
                    CenteredStatus(ocrError, if (emptyText) tr(R.string.scan_translation_no_text_hint) else null) {
                        if (emptyText) {
                            Row(horizontalArrangement = Arrangement.spacedBy(D.s2)) {
                                OutlinedButton(onClick = onRotate, shape = RoundedCornerShape(S.card)) { Text(tr(R.string.scan_translation_rotate)) }
                                Button(onClick = onRetake, shape = RoundedCornerShape(S.card)) { Text(tr(R.string.scan_translation_retake)) }
                            }
                        } else Button(onClick = onRetryOcr, shape = RoundedCornerShape(S.card)) { Text(tr(R.string.ui_retry)) }
                    }
                }
                viewMode != TranslationViewMode.ORIGINAL && translateBusy -> {
                    val label = when {
                        downloadingPack -> tr(R.string.scan_translation_downloading)
                        preparing -> tr(R.string.scan_translation_preparing)
                        else -> tr(R.string.scan_translation_translating)
                    }
                    CenteredStatus(label, pairLabel, loading = true)
                }
                viewMode != TranslationViewMode.ORIGINAL && missing -> {
                    CenteredStatus(tr(R.string.scan_translation_pack_required), pairLabel) {
                        Button(onClick = onDownloadPack, shape = RoundedCornerShape(S.card)) { Text(tr(R.string.ui_download_language_pack)) }
                        if (blocks.isNotEmpty()) {
                            Spacer(Modifier.height(D.s1))
                            TextButton(onClick = { onViewMode(TranslationViewMode.ORIGINAL) }) {
                                Text(tr(R.string.scan_translation_view_original), color = c.accent)
                            }
                        }
                    }
                }
                viewMode != TranslationViewMode.ORIGINAL && translateError != null -> {
                    CenteredStatus(translateError) {
                        Button(onClick = onRetryTranslate, shape = RoundedCornerShape(S.card)) { Text(tr(R.string.ui_retry)) }
                    }
                }
                else -> TranslationParagraphList(viewMode, blocks, translated, selectedBlock, onSelectBlock, onCopyParagraph)
            }
        }
    }
}
@Composable
private fun TranslationParagraphList(
    viewMode: TranslationViewMode,
    blocks: List<RecognizedText>,
    translated: List<String>,
    selectedBlock: Int?,
    onSelectBlock: (Int) -> Unit,
    onCopyParagraph: (String) -> Unit,
) {
    val c = C.c
    val eink = S.current.eink
    val count = when (viewMode) {
        TranslationViewMode.ORIGINAL -> blocks.size
        TranslationViewMode.TRANSLATED -> translated.size
        TranslationViewMode.BILINGUAL -> min(blocks.size, translated.size)
    }
    if (count == 0) return
    val listState = rememberLazyListState()
    LaunchedEffect(selectedBlock, count) {
        val targetIndex = selectedBlock ?: return@LaunchedEffect
        if (targetIndex in 0 until count) listState.animateScrollToItem(targetIndex)
    }
    SelectionContainer(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().styleSurface(outline = eink),
            contentPadding = PaddingValues(D.s3),
            verticalArrangement = Arrangement.spacedBy(D.s2),
        ) {
            itemsIndexed(List(count) { it }) { index, _ ->
                val selected = selectedBlock == index
                val primary = if (viewMode == TranslationViewMode.ORIGINAL) blocks[index].text else translated[index]
                val secondary = if (viewMode == TranslationViewMode.BILINGUAL) blocks[index].text else null
                val copyValue = if (secondary != null) "$primary\n$secondary" else primary
                val shape = RoundedCornerShape(S.card)
                val cardMod = Modifier.fillMaxWidth().clip(shape)
                    .then(
                        when {
                            selected && eink -> Modifier.border(S.stroke, c.text, shape)
                            selected -> Modifier.background(c.accent.copy(alpha = 0.12f)).border(D.hairline, c.accent.copy(alpha = 0.45f), shape)
                            else -> Modifier
                        },
                    )
                    .clickable { onSelectBlock(index) }
                    .padding(horizontal = D.s3, vertical = D.s2)
                Column(cardMod) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Text(primary, style = T.body, color = c.text, modifier = Modifier.weight(1f))
                        if (selected) {
                            IconBtn(
                                Icons.Rounded.ContentCopy,
                                tr(R.string.scan_translation_copy_paragraph),
                                onClick = { onCopyParagraph(copyValue) },
                                tint = c.accent,
                            )
                        }
                    }
                    if (secondary != null) {
                        Spacer(Modifier.height(D.s1))
                        Text(secondary, style = T.caption, color = c.textDim)
                    }
                }
            }
        }
    }
}

@Composable
internal fun OcrPackPrompt(packs: OcrPacks, code: String, language: String) {
    val pack = packs.catalog[code]
    if (pack == null) {
        CenteredStatus(tr(R.string.ui_loading), loading = true)
        return
    }
    val downloading = packs.active == code
    val error = packs.errors[code]
    CenteredStatus(
        tr(if (downloading) R.string.ui_downloading else error ?: R.string.scan_ocr_pack_required),
        tr(R.string.scan_ocr_pack_details, language, fileSize(pack.bytes)),
    ) {
        if (downloading) {
            OcrDownloadProgress(packs.progress)
            TextButton(onClick = packs::cancel, modifier = Modifier.heightIn(min = D.touch)) { Text(tr(R.string.ui_cancel)) }
        } else Button(onClick = { packs.change(pack) }, enabled = packs.active == null,
            modifier = Modifier.heightIn(min = D.touch), shape = RoundedCornerShape(S.card)) {
            Text(tr(if (error == null) R.string.ui_download_action else R.string.ui_retry))
        }
    }
}

@Composable
private fun CenteredStatus(
    title: String,
    caption: String? = null,
    loading: Boolean = false,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    val c = C.c
    Column(
        Modifier.fillMaxSize().styleSurface(outline = S.current.eink).verticalScroll(rememberScrollState()).padding(D.s4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            Progress(Modifier.size(D.icon), color = c.accent)
            Spacer(Modifier.height(D.s3))
        }
        Text(title, style = T.bodyStrong, color = c.text, textAlign = TextAlign.Center)
        if (caption != null) {
            Spacer(Modifier.height(D.s2))
            Text(caption, style = T.caption, color = c.textDim, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(D.s4))
        actions()
    }
}
