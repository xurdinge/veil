package app.veil.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.*
import app.veil.R
import app.veil.core.tr
import kotlinx.coroutines.launch

/** No ripple or frame-driven feedback on slow-refresh displays. */
private data class StyleIndication(val ink: Boolean,val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): Modifier.Node = object : Modifier.Node(), DrawModifierNode {
        private val presses = mutableSetOf<PressInteraction.Press>()
        override fun onAttach() { coroutineScope.launch { interactionSource.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> presses.add(event)
                is PressInteraction.Release -> presses.remove(event.press)
                is PressInteraction.Cancel -> presses.remove(event.press)
            }
            invalidateDraw()
        } } }
        override fun ContentDrawScope.draw() {
            drawContent()
            if (!ink && presses.isNotEmpty()) drawRect(color.copy(alpha = .05f))
            if (ink && presses.isNotEmpty()) drawRect(color,style = Stroke(1.5.dp.toPx()))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun StyleEffects(style: VeilStyle, content: @Composable () -> Unit) {
    // Keep one composition path so switching styles does not restart effects inside the app.
    val indication = if (style.eink || style.material.glass) StyleIndication(style.eink,style.colors.text) else LocalIndication.current
    CompositionLocalProvider(LocalIndication provides indication,
        LocalRippleConfiguration provides if (style.eink) null else LocalRippleConfiguration.current) { content() }
}

@Composable fun VeilProgress(modifier: Modifier = Modifier,color: Color = C.c.accent,strokeWidth: Dp = 4.dp) {
    if (S.current.eink) Text(tr(R.string.ui_loading),style = T.caption,color = color)
    else CircularProgressIndicator(modifier = modifier,color = color,strokeWidth = strokeWidth)
}
@Composable fun VeilProgress(progress: () -> Float,modifier: Modifier = Modifier,color: Color = C.c.accent,
    strokeWidth: Dp = 4.dp,trackColor: Color = ProgressIndicatorDefaults.circularDeterminateTrackColor) {
    CircularProgressIndicator(progress = progress,modifier = modifier,color = color,strokeWidth = strokeWidth,trackColor = trackColor)
}

@Composable fun VeilLinearProgress(modifier: Modifier = Modifier,color: Color = C.c.accent,trackColor: Color = ProgressIndicatorDefaults.linearTrackColor) {
    if (S.current.eink) Text(tr(R.string.ui_loading),style = T.caption,color = color)
    else LinearProgressIndicator(modifier = modifier,color = color,trackColor = trackColor)
}
@Composable fun VeilLinearProgress(progress: () -> Float,modifier: Modifier = Modifier,color: Color = C.c.accent,trackColor: Color = ProgressIndicatorDefaults.linearTrackColor) {
    val ink = S.current.eink
    LinearProgressIndicator(progress = { val value = progress(); if (ink) kotlin.math.ceil(value*4)/4 else value },
        modifier = modifier,color = color,trackColor = trackColor)
}
