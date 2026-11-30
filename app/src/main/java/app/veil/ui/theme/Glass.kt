package app.veil.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp

/** GPU-only backdrop of Veil's own content. A Gecko SurfaceView is never recorded. */
class VeilBackdrop(val layer: GraphicsLayer) {
    var origin = Offset.Zero
    var available = false
}
val LocalVeilBackdrop = staticCompositionLocalOf<VeilBackdrop?> { null }
// Modal windows own their native material; an Activity's recorded layer cannot cross windows.
val LocalNativeSheet = staticCompositionLocalOf { false }

@Composable fun nativePageBrush(): Brush = C.c.let { colors ->
    Brush.verticalGradient(listOf(colors.bg,colors.accent.copy(alpha = .10f).compositeOver(colors.bg),colors.bg))
}

fun Modifier.recordVeilBackdrop(backdrop: VeilBackdrop?) = if (backdrop == null) this else
    onGloballyPositioned { backdrop.origin = it.positionOnScreen() }.drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        backdrop.available = true
        drawLayer(backdrop.layer)
    }

@Composable fun NativeStylePage(content: @Composable () -> Unit) {
    if (!S.current.material.glass) { content(); return }
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { VeilBackdrop(layer) }
    CompositionLocalProvider(LocalVeilBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().recordVeilBackdrop(backdrop).background(nativePageBrush()))
            content()
        }
    }
}

/** Applied inside every native dialog so e-ink never receives a dimming layer or window animation. */
@Composable fun StyleDialogWindow(grayscaleMedia: Boolean = false) {
    BinaryWindow(grayscaleMedia)
    if (!S.current.eink) return
    val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
    SideEffect { window?.setDimAmount(0f); window?.setWindowAnimations(0) }
}

@Composable fun Modifier.styleBorder(shape: Shape = RoundedCornerShape(S.card)): Modifier = when {
    S.current.eink -> border(S.stroke,C.c.text,shape)
    S.current.material.glass -> border(1.dp,if (C.c.isDark) Color.White.copy(alpha = .12f) else Color.White.copy(alpha = .4f),shape)
    else -> this
}

/** Shared by cards and controls without adding layout nodes or changing their hit areas. */
@Composable fun Modifier.styleSurface(color: Color = C.c.surface,shape: Shape = RoundedCornerShape(S.card),
    outline: Boolean = true,elevation: Dp = 0.dp,selected: Boolean = false,
    web: Boolean = LocalVeilBackdrop.current == null): Modifier {
    val style = S.current; val colors = C.c; val backdrop = LocalVeilBackdrop.current
    val nativeSheet = LocalNativeSheet.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val glass = style.material.glass
    val canBlur = glass && !nativeSheet && !web && Build.VERSION.SDK_INT >= 31 && backdrop != null
    val blurLayer = if (canBlur) rememberGraphicsLayer() else null
    val blur = remember { BlurEffect(24f,24f,TileMode.Clamp) }
    val opacity = if (!glass) 1f else if (nativeSheet) style.material.tint.coerceAtLeast(GlassStyle.minimumFallbackTint)
        else if (web) style.material.tint.coerceAtLeast(GlassStyle.minimumWebTint)
        else if (!canBlur) style.material.tint.coerceAtLeast(GlassStyle.minimumFallbackTint) else style.material.tint
    val fill = when {
        glass -> colors.surface.copy(alpha = opacity)
        style.eink && selected -> colors.accent
        style.eink && color.alpha > 0f -> color.copy(alpha = 1f)
        else -> color
    }
    return then(if (glass && !nativeSheet && elevation > 0.dp) Modifier.shadow(elevation,shape) else Modifier).clip(shape)
        .onGloballyPositioned { origin = it.positionOnScreen() }
        .then(if (outline && !nativeSheet) Modifier.styleBorder(shape) else Modifier).drawWithContent {
        if (canBlur && backdrop?.available == true && blurLayer != null) {
            blurLayer.renderEffect = blur
            blurLayer.record {
                translate(backdrop.origin.x-origin.x,backdrop.origin.y-origin.y) { drawLayer(backdrop.layer) }
            }
            drawLayer(blurLayer)
        }
        drawRect(fill)
        if (glass && selected) drawRect(colors.accent.copy(alpha = .16f))
        drawContent()
    }
}

@Composable fun GlassSurface(modifier: Modifier = Modifier,web: Boolean = false,
    shape: Shape = RoundedCornerShape(S.card),outline: Boolean = true,elevation: Dp = 4.dp,
    content: @Composable BoxScope.() -> Unit) {
    Box(modifier.styleSurface(shape = shape,outline = outline,elevation = elevation,web = web),content = content)
}

@Composable fun selectionTextColor(selected: Boolean): Color = if (S.current.eink && selected) C.c.onAccent
    else if (selected) C.c.accent else C.c.text

/** Camera and video surfaces retain a dark palette over content that cannot be sampled. */
@Composable fun Modifier.mediaSurface(color: Color = PlayerStyle.panel,shape: Shape = RoundedCornerShape(S.card)): Modifier {
    val fill = if (S.current.eink) color.copy(alpha = 1f) else if (S.current.material.glass && color != Color.White) PlayerStyle.panel else color
    return clip(shape).background(fill).then(if (S.current.material.glass) Modifier.border(1.dp,Color.White.copy(alpha = .12f),shape) else Modifier)
}
