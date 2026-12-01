package app.veil.ui

import app.veil.ui.theme.VeilSlider as Slider

import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.R
import app.veil.core.*
import app.veil.ui.theme.*

/** Wrap choices at large font scales instead of squeezing native touch targets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable fun StyleChoices(title: String,labels: List<String>,selected: Int,onSelect: (Int) -> Unit) {
    val c = C.c
    Column(Modifier.fillMaxWidth().settingTarget(title).padding(horizontal = D.s4,vertical = D.s2)) {
        Text(title,style = T.body,color = c.text,modifier = Modifier.padding(bottom = D.s2))
        FlowRow(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement = Arrangement.spacedBy(D.s2),verticalArrangement = Arrangement.spacedBy(D.s2)) {
            labels.forEachIndexed { index,label -> ChoiceChip(label,index == selected) { onSelect(index) } }
        }
    }
}
@Composable internal fun ChoiceChip(label: String,checked: Boolean,onClick: () -> Unit) {
    val c = C.c; val shape = RoundedCornerShape(S.control); val glass = S.current.material.glass
    Box(Modifier.heightIn(min = D.touch)
        .then(if (glass) Modifier.clip(shape).background(if (checked) c.accent.copy(alpha = .18f) else c.text.copy(alpha = .08f))
            else Modifier.styleSurface(if (checked) c.accent else c.pill,shape,selected = checked,outline = S.current.eink))
        .selectable(checked,role = Role.RadioButton,onClick = onClick).padding(horizontal = D.s4,vertical = D.s3),contentAlignment = Alignment.Center) {
        Text(label,style = if (checked) T.bodyStrong else T.body,maxLines = 1,
            color = if (glass) selectionTextColor(checked) else if (checked) c.onAccent else c.text)
    }
}
@Composable private fun Modifier.clipStyle() = this.clip(RoundedCornerShape(S.control))

@Composable fun AppearanceSettings(app: AppState,onLanguage: () -> Unit,onClassicTheme: () -> Unit) {
    val p = app.prefs
    Group {
        ValueRow(tr(R.string.ui_app_language),AppLanguage.current.label,onClick = onLanguage)
        if (S.current.material.glass) StyleChoices(tr(R.string.ui_theme),listOf(tr(R.string.ui_follow_system),tr(R.string.ui_light),tr(R.string.ui_dark)),p.theme) {
            p.theme = it; app.applyAppearance()
        } else ValueRow(tr(R.string.ui_theme),listOf(tr(R.string.ui_follow_system),tr(R.string.ui_light),tr(R.string.ui_dark))[p.theme.coerceIn(0,2)],onClick = onClassicTheme)
        ValueRow(tr(R.string.ui_app_icon),app.icons.current.label) { app.openSettings(SettingsPage.ICONS) }
    }
    InterfaceStyleCards(app)
    Group {
        if (p.interfaceStyle == 1 && !p.eink) {
            Text(tr(R.string.appearance_glass_tint),style = T.body,color = C.c.text,modifier = Modifier.settingTarget(tr(R.string.appearance_glass_tint)).padding(horizontal = D.s4,vertical = D.s2))
            Slider(value = p.glassTint.coerceIn(GlassStyle.minimumTint,100).toFloat(),onValueChange = { p.glassTint = it.toInt() },valueRange = GlassStyle.minimumTint.toFloat()..100f,
                modifier = Modifier.fillMaxWidth().heightIn(min = D.touch).padding(horizontal = D.s4).semantics { contentDescription = tr(R.string.appearance_glass_tint) })
            Row(Modifier.fillMaxWidth().padding(horizontal = D.s4)) {
                Text(tr(R.string.appearance_clear),style = T.caption,color = C.c.textDim,modifier = Modifier.weight(1f))
                Text(tr(R.string.appearance_tinted),style = T.caption,color = C.c.textDim)
            }
        }
        SwitchRow(tr(R.string.eink_mode),p.eink) { p.eink = it; p.einkPromptSeen = true; app.applyAppearance() }
        if (p.eink) ValueRow(tr(R.string.eink_settings),"") { app.openSettings(SettingsPage.EINK) }
    }
    Group {
        SwitchRow(tr(R.string.ui_show_menu_labels),p.menuLabels) { p.menuLabels = it }
        ValueRow(tr(R.string.ui_customize_menu),"") { app.openMenuEditor() }
    }
}

@Composable fun EinkSettings(app: AppState) {
    val p = app.prefs
    Group {
        if (BinaryDisplay.supported) SwitchRow(tr(R.string.eink_two_colors),p.einkBinary) { p.einkBinary = it; app.applyAppearance() }
        SwitchRow(tr(R.string.eink_contrast),p.einkContrast) { p.einkContrast = it; app.applyAppearance() }
        SwitchRow(tr(R.string.eink_reduced_motion),p.einkReducedMotion) { p.einkReducedMotion = it; app.applyAppearance() }
    }
    Group {
        StyleChoices(tr(R.string.eink_paging),listOf(tr(R.string.eink_scroll),tr(R.string.eink_volume),tr(R.string.eink_edges)),p.einkPaging.coerceIn(0,2)) { p.einkPaging = it; app.applyAppearance() }
        StyleChoices(tr(R.string.eink_refresh),listOf(tr(R.string.ui_off),tr(R.string.eink_every_five),tr(R.string.eink_every_ten)),p.einkRefresh.coerceIn(0,2)) { p.einkRefresh = it }
    }
}

/** The reading options, read and written in one place for the quick panel and the settings page. */
private class ReaderOption(val title: String, val labels: List<String>, val selected: Int, val select: (Int) -> Unit)

@Composable private fun readerOptions(app: AppState): Map<String, ReaderOption> {
    val p = app.prefs
    return linkedMapOf(
        "palette" to ReaderOption(tr(R.string.reader_palette),listOf(tr(R.string.reader_follow),tr(R.string.ui_light),tr(R.string.reader_sepia),tr(R.string.ui_dark),tr(R.string.eink_mode)),
            p.readerPalette) { i -> p.readerPalette = i; app.updateReaders() },
        "font" to ReaderOption(tr(R.string.reader_font),listOf(tr(R.string.reader_sans),tr(R.string.reader_serif),tr(R.string.reader_mono)),p.readerFont) { i -> p.readerFont = i; app.updateReaders() },
        "line" to ReaderOption(tr(R.string.reader_line_height),listOf(tr(R.string.reader_compact),tr(R.string.reader_standard),tr(R.string.reader_relaxed)),p.readerLineHeight) { i -> p.readerLineHeight = i; app.updateReaders() },
        "width" to ReaderOption(tr(R.string.reader_width),listOf(tr(R.string.reader_narrow),tr(R.string.reader_standard),tr(R.string.reader_wide)),p.readerWidth) { i -> p.readerWidth = i; app.updateReaders() },
        "align" to ReaderOption(tr(R.string.reader_alignment),listOf(tr(R.string.reader_left),tr(R.string.reader_justify)),if (p.readerJustify) 1 else 0) { i -> p.readerJustify = i == 1; app.updateReaders() },
        "paging" to ReaderOption(tr(R.string.eink_paging),listOf(tr(R.string.eink_scroll),tr(R.string.reader_paginated)),
            if (p.readerPaging < 0) if (p.eink) 1 else 0 else p.readerPaging) { i -> p.readerPaging = i; app.updateReaders() },
    )
}

private fun readerFontSize(level: Int) = 15 + 2 * level.coerceIn(0, 6)

@Composable private fun ReaderFontSize(app: AppState, compact: Boolean) {
    val p = app.prefs; val c = C.c
    val size = readerFontSize(p.readerFontSize)
    val slider: @Composable (Modifier) -> Unit = { modifier ->
        Slider(value = size.toFloat(),onValueChange = { p.readerFontSize = ((it-15)/2).toInt(); app.updateReaders() },valueRange = 15f..27f,steps = 5,
            modifier = modifier.heightIn(min = D.touch).semantics { contentDescription = tr(R.string.reader_font_size) })
    }
    if (compact) Row(Modifier.fillMaxWidth().settingTarget(tr(R.string.reader_font_size)).padding(horizontal = D.s4),verticalAlignment = Alignment.CenterVertically) {
        Text(tr(R.string.reader_font_size),style = T.caption,color = c.textDim,maxLines = 3,modifier = Modifier.width(ReaderPanel.label))
        slider(Modifier.weight(1f))
        Text(size.toString(),style = T.body,color = c.text,modifier = Modifier.widthIn(min = D.s6).padding(start = D.s2))
    } else Column(Modifier.fillMaxWidth().settingTarget(tr(R.string.reader_font_size)).padding(start = D.s4,end = D.s4,top = D.s3)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.reader_font_size),style = T.body,color = c.text,modifier = Modifier.weight(1f))
            Text(size.toString(),style = T.body,color = c.textDim)
        }
        slider(Modifier.fillMaxWidth())
    }
}

/** One option per line: label on the left, its choices scrolling sideways. */
@Composable private fun CompactChoices(option: ReaderOption) {
    val c = C.c
    Row(Modifier.fillMaxWidth().settingTarget(option.title).heightIn(min = D.bar),verticalAlignment = Alignment.CenterVertically) {
        Text(option.title,style = T.caption,color = c.textDim,maxLines = 3,modifier = Modifier.padding(start = D.s4).width(ReaderPanel.label))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup().padding(end = D.s4),
            horizontalArrangement = Arrangement.spacedBy(D.s2),verticalAlignment = Alignment.CenterVertically) {
            option.labels.forEachIndexed { index,label -> ChoiceChip(label,index == option.selected) { option.select(index) } }
        }
    }
}

internal object ReaderPanel {
    /** The quick panel never covers more than 2/5 of the screen, so the page above stays visible. */
    const val share = .4f
    val label = 88.dp
}

/**
 * Quick text settings while reading: a panel over the lower 2/5 of the screen. The page stays
 * visible and scrollable above it and redraws with every change.
 */
@Composable fun ReaderSettings(app: AppState) {
    val c = C.c
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight * ReaderPanel.share
        val shape = RoundedCornerShape(topStart = S.panel,topEnd = S.panel)
        // Solid, not glass: the article right behind it would otherwise show through the controls.
        Box(Modifier.align(Alignment.BottomCenter).widthIn(max = MenuMetrics.maxWidth).fillMaxWidth().heightIn(max = height)
            .then(if (S.current.eink) Modifier else Modifier.shadow(8.dp,shape)).clip(shape).background(c.surface).styleBorder(shape)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().heightIn(min = D.touch).padding(start = D.s4,end = D.s1),verticalAlignment = Alignment.CenterVertically) {
                    Text(tr(R.string.reader_format),style = T.title,color = c.text,modifier = Modifier.weight(1f))
                    IconBtn(Icons.Rounded.VolumeUp,tr(R.string.ui_read_aloud),onClick = {
                        app.browser.current?.let { app.toggleReaderTts(it) }; app.readerSettingsOpen = false
                    },tint = c.accent)
                    IconBtn(Icons.Rounded.Close,tr(R.string.ui_close),onClick = { app.readerSettingsOpen = false },tint = c.textDim)
                }
                val options = readerOptions(app)
                Column(Modifier.weight(1f,false).verticalScroll(rememberScrollState()).padding(bottom = D.s2)) {
                    ReaderFontSize(app,compact = true)
                    listOf("palette","font","line","width","align","paging").forEach { CompactChoices(options.getValue(it)) }
                    SwitchRow(tr(R.string.reader_images),app.prefs.readerImages) { app.prefs.readerImages = it; app.updateReaders() }
                }
            }
        }
    }
}

/** The settings page: the same options, grouped by what they change. */
@Composable internal fun ReaderAppearanceControls(app: AppState) {
    val options = readerOptions(app)
    @Composable fun choices(key: String) = options.getValue(key).let { StyleChoices(it.title,it.labels,it.selected,it.select) }
    Group(tr(R.string.reader_group_text)) {
        ReaderFontSize(app,compact = false)
        choices("font")
        choices("line")
    }
    Group(tr(R.string.reader_group_layout)) {
        choices("width")
        choices("align")
        choices("paging")
    }
    Group(tr(R.string.reader_group_page)) {
        choices("palette")
        SwitchRow(tr(R.string.reader_images),app.prefs.readerImages) { app.prefs.readerImages = it; app.updateReaders() }
    }
}
@Composable private fun Modifier.verticalScrollStyle() = this.verticalScroll(rememberScrollState())
