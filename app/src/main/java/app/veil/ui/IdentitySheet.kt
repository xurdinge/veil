package app.veil.ui

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import app.veil.ui.theme.VeilButton as Button
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.browser.AgentChoice
import app.veil.browser.BrowserIdentity
import app.veil.browser.Tab
import app.veil.core.Engine
import app.veil.ui.theme.*

@Composable
fun IdentitySheet(app: AppState, tab: Tab? = null) {
    val c = C.c
    val host = tab?.let { BrowserIdentity.host(it.url) }.orEmpty()
    var choice by remember(tab) { mutableStateOf(tab?.identity ?: BrowserIdentity.global(app.prefs)) }
    var keep by remember(tab) { mutableStateOf(tab != null && !tab.vault && BrowserIdentity.remembered(app.prefs, host) != null) }
    var customOpen by remember { mutableStateOf(choice.id == "custom") }
    fun close() { app.identitySettings = false; app.identityTab = null }
    fun apply(next: AgentChoice, dismiss: Boolean = true) {
        if (!next.valid()) return
        choice = next
        if (tab == null) app.browser.setGlobalIdentity(next) else {
            if (!keep) BrowserIdentity.remember(app.prefs, host, null)
            app.browser.setIdentity(tab, next, keep)
        }
        if (dismiss) close()
    }
    VeilSheet({ close() }) {
        Row(Modifier.fillMaxWidth().height(D.bar).padding(start = D.s4, end = D.s2), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(tr(R.string.ui_user_agent), style = T.title, color = c.text, modifier = Modifier.weight(1f))
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).background(if (S.current.material.glass) androidx.compose.ui.graphics.Color.Transparent else c.bg).verticalScroll(rememberScrollState())) {
            @Composable fun preset(id: String) {
                val preset = BrowserIdentity.presets.first { it.id == id }
                val active = choice.id == id
                ListRow(preset.label,modifier = Modifier.background(if (active && !S.current.material.glass) c.accent.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.Transparent)
                    .semantics { selected = active },titleColor = selectionTextColor(active),
                    onClick = { apply(choice.copy(id = id,enhanced = id != "default" && choice.enhanced)) },trailing = {
                        if (active) Icon(Icons.Rounded.Check,null,tint = selectionTextColor(true),modifier = Modifier.size(D.icon))
                    })
            }
            Group { preset("default") }
            Group(tr(R.string.ui_mobile)) { BrowserIdentity.presets.filter { it.id != "default" && !it.desktop }.forEach { preset(it.id) } }
            Group(tr(R.string.ui_desktop)) { BrowserIdentity.presets.filter { it.desktop }.forEach { preset(it.id) } }
            Group {
                ListRow(tr(R.string.ui_custom),onClick = { customOpen = !customOpen },trailing = {
                    if (choice.id == "custom") Icon(Icons.Rounded.Check,null,tint = c.accent,modifier = Modifier.size(D.icon))
                })
                if (customOpen) {
                    var custom by remember { mutableStateOf(choice.custom) }
                    var desktop by remember { mutableStateOf(choice.desktop) }
                    val draft = choice.copy(id = "custom",custom = custom,desktop = desktop,enhanced = false)
                    FieldBox(Modifier.padding(horizontal = D.s4)) {
                        PrivateField(custom,{ custom = it.take(2048) },hint = "User-Agent",onAction = { apply(draft) })
                    }
                    SwitchRow(tr(R.string.ui_desktop_layout),desktop) { desktop = it }
                    Button(enabled = draft.valid(),onClick = { apply(draft) },modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4).heightIn(min = D.touch)) { Text(tr(R.string.ui_done)) }
                }
            }
            Group {
                SwitchRow(tr(R.string.ui_enhanced_matching),choice.enhanced) {
                    val next = choice.copy(enhanced = it)
                    if (choice.id !in listOf("default","custom")) apply(next,false) else choice = next
                }
                if (tab != null && !tab.vault) SwitchRow(tr(R.string.ui_remember_this_site),keep,enabled = !app.prefs.extremePrivacy) {
                    keep = it; BrowserIdentity.remember(app.prefs,host,if (it) tab.identity else null); Engine.updateBrowserIdentity(app.prefs)
                }
            }
            if (tab != null) Group { ListRow(tr(R.string.ui_use_global_default), onClick = {
                tab.identityOverrides.remove(host)
                if (!tab.vault) BrowserIdentity.remember(app.prefs, host, null)
                Engine.updateBrowserIdentity(app.prefs)
                app.browser.applyIdentity(tab, tab.url); tab.identityBridge.update { if (tab in app.browser.tabs) tab.session.reload() }; close()
            }) }
            Spacer(Modifier.height(D.s4))
        }
    }
}
