package app.veil.ui

import app.veil.browser.SYSTEM_WEBVIEW

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import app.veil.ui.theme.VeilTextButton as TextButton
import app.veil.ui.theme.VeilOutlinedButton as OutlinedButton
import app.veil.ui.theme.VeilButton as Button
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.browser.Tab
import app.veil.core.Engine
import app.veil.scan.TextRecognition
import app.veil.ui.theme.*
import app.veil.ui.theme.VeilAlertDialog as AlertDialog
import kotlinx.coroutines.launch
import kotlin.math.ceil

@Composable
fun TranslationSettings(app: AppState) {
    val model = app.translations; val p = app.prefs; val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { model.load() }
    Group {
        ValueRow(tr(R.string.ui_target_language),model.targetLabel) { picker = "target" }
        ValueRow(tr(R.string.ui_translation_mode),listOf(tr(R.string.ui_manual),tr(R.string.ui_ask),tr(R.string.ui_automatic))[p.translationMode.coerceIn(0,2)]) { picker = "mode" }
        ValueRow(tr(R.string.ui_languages_not_to_translate),p.translationExcluded.split(',').filter { it.isNotBlank() }.joinToString("、") { model.label(it) }) { picker = "excluded" }
    }
    Group(tr(R.string.ui_downloaded_language_packs)) {
        model.models.filter { it.isDownloaded == true }.forEach { entry ->
            ListRow(model.label(entry.language.code),modifier = Modifier.heightIn(min = D.bar+D.s2),caption = "${ceil(entry.size / 1048576.0).toInt()} MB",trailing = {
                OutlinedButton(enabled = model.download == null,onClick = { app.scope.launch { model.deleteModel(entry.language.code) } },shape = RoundedCornerShape(S.card)) { Text(tr(R.string.ui_delete),color = C.c.danger) }
            })
        }
        if (model.busy) ListRow(tr(R.string.ui_loading))
        else if (model.models.none { it.isDownloaded == true }) ListRow(model.error ?: tr(R.string.ui_no_language_packs_yet))
        if (model.error != null) ListRow(tr(R.string.ui_retry),onClick = { scope.launch { model.load() } })
    }
    val available = model.models.filter { !it.isDownloaded && (SYSTEM_WEBVIEW || it.language.code in model.commonLanguages) }.sortedBy { model.commonLanguages.indexOf(it.language.code) }
    if (available.isNotEmpty()) Group(tr(R.string.ui_available_to_install)) {
        available.forEach { entry ->
            val code = entry.language.code
            val downloading = model.download?.takeIf { it.code == code }
            val failed = model.downloadErrors[code]
            Column {
                ListRow(model.label(code),modifier = Modifier.heightIn(min = D.bar+D.s2),caption = failed ?: "${ceil(entry.size/1048576.0).toInt()} MB",trailing = {
                    OutlinedButton(enabled = model.download == null,onClick = { app.scope.launch { model.installModel(code) } },shape = RoundedCornerShape(S.card),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = C.c.accent)) {
                        Text(if (downloading != null) tr(R.string.ui_downloading) else if (failed != null) tr(R.string.ui_retry) else tr(R.string.ui_download_action))
                    }
                })
                if (downloading != null) Column(Modifier.fillMaxWidth().padding(start = D.s4,end = D.s4,bottom = D.s3)) {
                    if (downloading.total > 0 && downloading.completed > 0) {
                        LinearProgressIndicator(progress = { downloading.fraction },modifier = Modifier.fillMaxWidth(),color = C.c.accent)
                        Text("${(downloading.fraction*100).toInt()}%",style = T.caption,color = C.c.textDim,modifier = Modifier.align(Alignment.End).padding(top = D.s1))
                    } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(),color = C.c.accent)
                }
            }
        }
    }
    OcrPackSettings(app)
    when (picker) {
        "target" -> PickDialog(tr(R.string.ui_target_language),model.targets.map { model.label(it.code) },model.targets.indexOfFirst { it.code == p.translationTarget },{ picker = null }) {
            p.translationTarget = model.targets[it].code
        }
        "mode" -> PickDialog(tr(R.string.ui_translation_mode),listOf(tr(R.string.ui_manual),tr(R.string.ui_ask),tr(R.string.ui_automatic)),p.translationMode,{ picker = null }) { p.translationMode = it; if (it > 0) Engine.enableTranslationDetection() }
        "excluded" -> VeilSheet({ picker = null }) {
            Column(Modifier.fillMaxWidth().weight(1f,false).verticalScroll(rememberScrollState())) {
                model.languages.forEach { language ->
                    val excluded = p.translationExcluded.split(',').filter { it.isNotBlank() }.toSet()
                    SwitchRow(model.label(language.code),language.code in excluded) { enabled ->
                        p.translationExcluded = (if (enabled) excluded+language.code else excluded-language.code).joinToString(",")
                    }
                }
            }
        }
    }
}

@Composable
internal fun OcrDownloadProgress(fraction: Float) {
    if (fraction > 0f) {
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = C.c.accent)
    } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = C.c.accent)
}

@Composable
private fun OcrPackSettings(app: AppState) {
    val packs = app.ocrPacks
    LaunchedEffect(packs) { packs.refresh() }
    Group(tr(R.string.scan_ocr_packs)) {
        for ((language, code) in TextRecognition.models) {
            val pack = packs.catalog[code] ?: continue
            val installed = code in packs.installed
            val downloading = packs.active == code && !installed
            val error = packs.errors[code]
            Column {
                ListRow(app.translations.label(language), modifier = Modifier.heightIn(min = D.bar+D.s2),
                    caption = error?.let { tr(it) } ?: fileSize(pack.bytes), trailing = {
                        OutlinedButton(enabled = packs.active == null || downloading,
                            onClick = { if (downloading) packs.cancel() else packs.change(pack, installed) },
                            modifier = Modifier.heightIn(min = D.touch), shape = RoundedCornerShape(S.card)) {
                            Text(tr(when {
                                downloading -> R.string.ui_cancel
                                installed -> R.string.ui_delete
                                error != null -> R.string.ui_retry
                                else -> R.string.ui_download_action
                            }), color = if (installed) C.c.danger else C.c.accent)
                        }
                    })
                if (downloading) Box(Modifier.fillMaxWidth().padding(horizontal = D.s4).padding(bottom = D.s3)) {
                    OcrDownloadProgress(packs.progress)
                }
            }
        }
    }
}

@Composable
fun TranslationPanel(app: AppState, tab: Tab) {
    val model = app.translations; val c = C.c; val state = tab.translation; val scope = rememberCoroutineScope()
    if (tab.reader.active) {
        LaunchedEffect(tab) { model.tab = null; app.browser.host?.toast(tr(R.string.reader_translate_first)) }
        return
    }
    var source by remember(tab) { mutableStateOf(state.source) }
    var choosing by remember { mutableStateOf<String?>(null) }
    var bytes by remember { mutableStateOf<Long?>(null) }
    var checking by remember { mutableStateOf(false) }
    val url = remember(tab) { tab.url }
    LaunchedEffect(tab) { model.load(); if (source.isBlank()) source = model.languages.firstOrNull { it.code == "en" }?.code.orEmpty() }
    LaunchedEffect(tab.url) { if (tab.url != url) model.tab = null }
    fun run(download: Boolean) {
        if (tab !in app.browser.tabs || tab.url != url) { model.tab = null; return }
        // Translation outlives the sheet that starts it.
        app.scope.launch { model.translate(tab,source,download) }
        bytes = null; model.tab = null
    }
    VeilSheet({ model.tab = null }) {
        Column(Modifier.fillMaxWidth().weight(1f,false).verticalScroll(rememberScrollState())) {
        Text(tr(R.string.ui_page_translation),style = T.title,color = c.text,modifier = Modifier.padding(D.s4))
        ValueRow(tr(R.string.ui_source_language),model.label(source).ifBlank { tr(R.string.ui_choose_language) }) { choosing = "source" }
        ValueRow(tr(R.string.ui_target_language),model.targetLabel) { choosing = "target" }
        if (model.error != null) ListRow(model.error ?: "")
        if (state.error != null) ListRow(state.error ?: "")
        Button(enabled = !checking && !model.busy && source.isNotBlank() && source != app.prefs.translationTarget,
            modifier = Modifier.fillMaxWidth().padding(D.s4).heightIn(min = D.touch),shape = RoundedCornerShape(S.card),onClick = {
            checking = true
            val from = source; val to = app.prefs.translationTarget
            scope.launch {
                try {
                    val size = model.downloadSize(from)
                    if (from == source && to == app.prefs.translationTarget) { if (size > 0) bytes = size else run(false) }
                }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { model.error = tr(R.string.ui_could_not_load_language_packs_try_again) }
                finally { checking = false }
            }
        }) {
            if (checking || model.busy) { CircularProgressIndicator(modifier = Modifier.size(D.icon),strokeWidth = 2.dp); Spacer(Modifier.width(D.s2)) }
            Text(if (checking || model.busy) tr(R.string.ui_loading) else tr(R.string.ui_translate),style = T.bodyStrong)
        }
        }
    }
    when (choosing) {
        "source" -> PickDialog(tr(R.string.ui_source_language),model.languages.map { model.label(it.code) },model.languages.indexOfFirst { it.code == source },{ choosing = null }) {
            source = model.languages[it].code; bytes = null
        }
        "target" -> PickDialog(tr(R.string.ui_target_language),model.targets.map { model.label(it.code) },model.targets.indexOfFirst { it.code == app.prefs.translationTarget },{ choosing = null }) {
            app.prefs.translationTarget = model.targets[it].code; bytes = null
        }
    }
    bytes?.let { size -> AlertDialog(onDismissRequest = { bytes = null },containerColor = c.surface,
        title = { Text(tr(R.string.ui_download_language_pack),style = T.title) },
        text = { StyleDialogWindow(); Text("${model.label(source)} → ${model.targetLabel} · ${ceil(size / 1048576.0).toInt()} MB",style = T.body) },
        confirmButton = { Button(onClick = { run(true) }) { Text(tr(R.string.ui_download_and_translate)) } },
        dismissButton = { TextButton(onClick = { bytes = null }) { Text(tr(R.string.ui_cancel)) } }) }
}

@Composable
fun TranslationBar(app: AppState,tab: Tab?) {
    if (tab == null) return
    val state = tab.translation; val c = C.c; val scope = rememberCoroutineScope()
    val excluded = state.source in app.prefs.translationExcluded.split(',')
    val foreign = state.source.isNotBlank() && state.source != app.prefs.translationTarget && !excluded
    LaunchedEffect(tab.id,tab.url,state.source,app.prefs.translationMode) {
        if (app.prefs.translationMode == 2 && foreign && !state.translated && !state.busy && !state.suppressAuto) {
            app.translations.translate(tab,state.source,false)
        }
    }
    if (state.translated || state.busy || state.error != null || foreign && app.prefs.translationMode == 1) {
        Row(Modifier.fillMaxWidth().styleSurface(c.surface,androidx.compose.ui.graphics.RectangleShape,outline = false).padding(horizontal = D.s3)) {
            Text(if (state.busy) tr(R.string.ui_translating) else if (state.translated) tr(R.string.ui_translated_to ,(app.translations.label(state.target)).toString()) else state.error ?: tr(R.string.ui_translate_this_page),
                style = T.caption,color = c.textDim,modifier = Modifier.weight(1f).padding(vertical = D.s4))
            if (state.translated) TextButton(onClick = { scope.launch { app.translations.restore(tab) } }) { Text(tr(R.string.ui_show_original),style = T.caption) }
            TextButton(onClick = { app.translations.tab = tab }) { Text(if (state.translated) tr(R.string.ui_source_language) else tr(R.string.ui_translate),style = T.caption) }
        }
    }
}
