package app.veil.ui

import app.veil.ui.theme.VeilSlider as Slider

import androidx.compose.foundation.background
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
    Column(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2)) {
        Text(title,style = T.body,color = c.text,modifier = Modifier.padding(bottom = D.s2))
        FlowRow(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement = Arrangement.spacedBy(D.s2),verticalArrangement = Arrangement.spacedBy(D.s2)) {
            labels.forEachIndexed { index,label ->
                val checked = index == selected
                Box(Modifier.heightIn(min = D.touch)
                    .styleSurface(if (checked) c.accent else c.pill,RoundedCornerShape(S.control),selected = checked,outline = S.current.eink)
                    .selectable(checked,role = Role.RadioButton,onClick = { onSelect(index) }).padding(horizontal = D.s4,vertical = D.s3),contentAlignment = Alignment.Center) {
                    Text(label,style = if (checked) T.bodyStrong else T.body,
                        color = if (S.current.material.glass) selectionTextColor(checked) else if (checked) c.onAccent else c.text)
                }
            }
        }
    }
}
@Composable private fun Modifier.clipStyle() = this.clip(RoundedCornerShape(S.control))

@Composable fun AppearanceSettings(app: AppState,onLanguage: () -> Unit,onClassicTheme: () -> Unit) {
    val p = app.prefs
    var zoomPicker by remember { mutableStateOf(false) }
    Group {
        ValueRow(tr(R.string.ui_app_language),AppLanguage.current.label,onClick = onLanguage)
        if (S.current.material.glass) StyleChoices(tr(R.string.ui_theme),listOf(tr(R.string.ui_follow_system),tr(R.string.ui_light),tr(R.string.ui_dark)),p.theme) {
            p.theme = it; app.applyAppearance()
        } else ValueRow(tr(R.string.ui_theme),listOf(tr(R.string.ui_follow_system),tr(R.string.ui_light),tr(R.string.ui_dark))[p.theme.coerceIn(0,2)],onClick = onClassicTheme)
        StyleChoices(tr(R.string.appearance_style),listOf(tr(R.string.appearance_classic),tr(R.string.appearance_glass)),p.interfaceStyle.coerceIn(0,1)) {
            p.interfaceStyle = it; app.applyAppearance()
        }
        if (p.interfaceStyle == 1 && !p.eink) {
            Text(tr(R.string.appearance_glass_tint),style = T.body,color = C.c.text,modifier = Modifier.padding(horizontal = D.s4,vertical = D.s2))
            Slider(value = p.glassTint.coerceIn(GlassStyle.minimumTint,100).toFloat(),onValueChange = { p.glassTint = it.toInt() },valueRange = GlassStyle.minimumTint.toFloat()..100f,
                modifier = Modifier.fillMaxWidth().heightIn(min = D.touch).padding(horizontal = D.s4).semantics { contentDescription = tr(R.string.appearance_glass_tint) })
            Row(Modifier.fillMaxWidth().padding(horizontal = D.s4)) {
                Text(tr(R.string.appearance_clear),style = T.caption,color = C.c.textDim,modifier = Modifier.weight(1f))
                Text(tr(R.string.appearance_tinted),style = T.caption,color = C.c.textDim)
            }
        }
        SwitchRow(tr(R.string.eink_mode),p.eink) { p.eink = it; p.einkPromptSeen = true; app.applyAppearance() }
        if (p.eink) ValueRow(tr(R.string.eink_settings),"") { app.settingsPage = SettingsPage.EINK }
    }
    Group {
        ValueRow(tr(R.string.ui_page_zoom),"${p.pageZoom}%") { zoomPicker = true }
        SwitchRow(tr(R.string.ui_tab_swipe),p.tabSwipe) { p.tabSwipe = it }
        SwitchRow(tr(R.string.ui_edge_gestures),p.edgeGestures) { p.edgeGestures = it }
        SwitchRow(tr(R.string.ui_volume_key_paging),p.volumeKeyPaging) { p.volumeKeyPaging = it }
    }
    if (zoomPicker) {
        val levels = listOf(50, 75, 85, 100, 115, 125, 150, 175, 200)
        PickDialog(tr(R.string.ui_page_zoom), levels.map { "$it%" }, levels.indices.minBy { kotlin.math.abs(levels[it]-p.pageZoom) }, { zoomPicker = false }) { idx ->
            val z = levels[idx]
            p.pageZoom = z
            app.browser.tabs.forEach { it.reader.setZoom(z) }
        }
    }
    Group {
        SwitchRow(tr(R.string.ui_show_menu_labels),p.menuLabels) { p.menuLabels = it }
        ValueRow(tr(R.string.ui_customize_menu),"") { app.openMenuEditor() }
        ValueRow(tr(R.string.ui_app_icon),app.icons.current.label) { app.settingsPage = SettingsPage.ICONS }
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

@Composable fun ReaderSettings(app: AppState) {
    val p = app.prefs
    VeilSheet({ app.readerSettingsOpen = false }) {
        Row(Modifier.fillMaxWidth().heightIn(min = D.bar).padding(start = D.s4,end = D.s2),verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.reader_format),style = T.title,color = C.c.text,modifier = Modifier.weight(1f))
            IconBtn(Icons.Rounded.VolumeUp,tr(R.string.ui_read_aloud),onClick = {
                app.browser.current?.let { app.toggleReaderTts(it) }; app.readerSettingsOpen = false
            },tint = C.c.accent)
        }
        Column(Modifier.weight(1f,false).verticalScrollStyle()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = D.s4)) {
                Text(tr(R.string.reader_font_size),style = T.body,color = C.c.text,modifier = Modifier.weight(1f))
                Text((15+2*p.readerFontSize.coerceIn(0,6)).toString(),style = T.body,color = C.c.textDim)
            }
            Slider(value = (15+2*p.readerFontSize.coerceIn(0,6)).toFloat(),onValueChange = { p.readerFontSize = ((it-15)/2).toInt(); app.updateReaders() },valueRange = 15f..27f,steps = 5,
                modifier = Modifier.fillMaxWidth().heightIn(min = D.touch).padding(horizontal = D.s4).semantics { contentDescription = tr(R.string.reader_font_size) })
            StyleChoices(tr(R.string.reader_line_height),listOf(tr(R.string.reader_compact),tr(R.string.reader_standard),tr(R.string.reader_relaxed)),p.readerLineHeight) { p.readerLineHeight = it; app.updateReaders() }
            StyleChoices(tr(R.string.reader_width),listOf(tr(R.string.reader_narrow),tr(R.string.reader_standard),tr(R.string.reader_wide)),p.readerWidth) { p.readerWidth = it; app.updateReaders() }
            StyleChoices(tr(R.string.reader_font),listOf(tr(R.string.reader_sans),tr(R.string.reader_serif),tr(R.string.reader_mono)),p.readerFont) { p.readerFont = it; app.updateReaders() }
            StyleChoices(tr(R.string.reader_alignment),listOf(tr(R.string.reader_left),tr(R.string.reader_justify)),if (p.readerJustify) 1 else 0) { p.readerJustify = it == 1; app.updateReaders() }
            StyleChoices(tr(R.string.reader_palette),listOf(tr(R.string.reader_follow),tr(R.string.ui_light),tr(R.string.reader_sepia),tr(R.string.ui_dark),tr(R.string.eink_mode)),p.readerPalette) { p.readerPalette = it; app.updateReaders() }
            SwitchRow(tr(R.string.reader_images),p.readerImages) { p.readerImages = it; app.updateReaders() }
            StyleChoices(tr(R.string.eink_paging),listOf(tr(R.string.eink_scroll),tr(R.string.reader_paginated)),if (p.readerPaging < 0) if (p.eink) 1 else 0 else p.readerPaging) { p.readerPaging = it; app.updateReaders() }
        }
    }
}
@Composable private fun Modifier.verticalScrollStyle() = this.verticalScroll(rememberScrollState())
