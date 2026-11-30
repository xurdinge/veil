package app.veil.ui

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import app.veil.AppState
import app.veil.core.SniffDepth
import app.veil.ui.theme.*
import kotlin.math.roundToInt

@Composable
fun SniffSettings(app: AppState) {
    Group {
        SwitchRow(tr(R.string.ui_enable_sniffing_by_default),app.prefs.sniffEnabled) { app.setSniffEnabled(it) }
        SwitchRow(tr(R.string.sniff_floating_button),app.prefs.sniffFloatingButton) { app.prefs.sniffFloatingButton = it }
    }
    Group { Box(Modifier.settingTarget(tr(R.string.ui_sniffing_depth))) { SniffDepthControl(SniffDepth.from(app.prefs.sniffDepth),app::setSniffDepth) } }
}

/** A single-row scale keeps the resource panel focused on its results. */
@Composable
internal fun SniffDepthInline(value: SniffDepth, onChange: (SniffDepth) -> Unit) {
    var position by remember(value) { mutableFloatStateOf(value.ordinal.toFloat()) }
    val selected = SniffDepth.from(position.roundToInt())
    val c = C.c
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = D.s4)) {
    val labelWidth = with(density) { (measurer.measure(tr(R.string.ui_sniffing_depth),T.body).size.width+
        measurer.measure(selected.label,T.caption).size.width).toDp() }+D.s3
    val stacked = labelWidth+D.s3+96.dp > maxWidth
    Row(Modifier.fillMaxWidth().heightIn(min = D.bar),verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(D.s3)) {
        if (stacked) Column(Modifier.weight(1f).padding(vertical = D.s1)) {
            Text(tr(R.string.ui_sniffing_depth),style = T.body,color = c.text,maxLines = 2)
            Text(selected.label,style = T.caption,color = c.textDim,maxLines = 1)
        } else Row(horizontalArrangement = Arrangement.spacedBy(D.s3)) {
            Text(tr(R.string.ui_sniffing_depth),style = T.body,color = c.text,maxLines = 1,modifier = Modifier.alignByBaseline())
            Text(selected.label,style = T.caption,color = c.textDim,maxLines = 1,modifier = Modifier.alignByBaseline())
        }
        Box(if (stacked) Modifier.width(136.dp) else Modifier.weight(1f),contentAlignment = Alignment.CenterEnd) {
            SniffDepthSlider(position,{ position = it },{ onChange(SniffDepth.from(position.roundToInt())) },
                Modifier.widthIn(max = 176.dp).fillMaxWidth())
        }
    }
    }
}

/** The settings card keeps all three labels aligned with their track positions. */
@Composable
internal fun SniffDepthControl(value: SniffDepth, onChange: (SniffDepth) -> Unit, modifier: Modifier = Modifier) {
    var position by remember(value) { mutableFloatStateOf(value.ordinal.toFloat()) }
    val selected = SniffDepth.from(position.roundToInt())
    val c = C.c
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val idealWidth = with(density) { SniffDepth.entries.maxOf { measurer.measure(it.label,T.bodyStrong).size.width }.toDp()+D.s4 }.coerceAtLeast(D.touch)
    Column(modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2)) {
        Text(tr(R.string.ui_sniffing_depth),style = T.caption,color = c.textDim)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val labelWidth = idealWidth.coerceAtMost(maxWidth/3)
            Column {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement = Arrangement.SpaceBetween) {
            SniffDepth.entries.forEach { option ->
                val active = option == selected
                Box(Modifier.width(labelWidth).heightIn(min = D.touch).fillMaxHeight()
                    .semantics { this.selected = active }
                    .clickable(role = Role.RadioButton) { position = option.ordinal.toFloat(); onChange(option) },
                    contentAlignment = Alignment.Center) {
                    Text(option.label,style = if (active) T.bodyStrong else T.body,color = if (active) selectionTextColor(true) else c.textDim,
                        maxLines = 2,overflow = TextOverflow.Ellipsis,textAlign = TextAlign.Center,
                        modifier = Modifier.styleSurface(if (active) c.accent.copy(alpha = 0.1f) else androidx.compose.ui.graphics.Color.Transparent,
                            RoundedCornerShape(D.s1),selected = active,outline = false).padding(vertical = D.s1))
                }
            }
            }
        SniffDepthSlider(position,{ position = it },{ onChange(SniffDepth.from(position.roundToInt())) },
            Modifier.fillMaxWidth().padding(horizontal = (labelWidth-D.s4*2)/2))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SniffDepthSlider(position: Float, onValueChange: (Float) -> Unit, onFinish: () -> Unit, modifier: Modifier) {
    if (S.current.material.glass || S.current.eink) {
        VeilSlider(position,onValueChange,modifier.heightIn(min = D.touch).semantics {
            contentDescription = tr(R.string.ui_sniffing_depth); stateDescription = SniffDepth.from(position.roundToInt()).label
        },valueRange = 0f..2f,steps = 1,onValueChangeFinished = onFinish)
        return
    }
    val c = C.c
    val thumb = if (c.isDark) c.text else c.surface
    val colors = SliderDefaults.colors(thumbColor = thumb,activeTrackColor = c.accent,
        inactiveTrackColor = c.accent.copy(alpha = 0.16f),activeTickColor = c.onAccent.copy(alpha = 0.5f),inactiveTickColor = c.accent.copy(alpha = 0.5f))
    Slider(value = position,onValueChange = onValueChange,onValueChangeFinished = onFinish,
        valueRange = 0f..2f,steps = 1,colors = colors,
        modifier = modifier.heightIn(min = D.touch).semantics {
            contentDescription = tr(R.string.ui_sniffing_depth); stateDescription = SniffDepth.from(position.roundToInt()).label
        },
        thumb = { Box(Modifier.size(D.s4*2).background(thumb,CircleShape).border(D.hairline,c.textDim.copy(alpha = 0.3f),CircleShape)) },
        track = { SliderDefaults.Track(it,modifier = Modifier.height(D.icon),colors = colors,
            thumbTrackGapSize = 0.dp,drawStopIndicator = null) })
}
