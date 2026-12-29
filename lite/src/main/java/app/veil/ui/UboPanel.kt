package app.veil.ui

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import app.veil.AppState
import app.veil.R
import app.veil.adblock.UboBridge
import app.veil.core.tr
import app.veil.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun UboPanel(app: AppState) {
    val browser = app.browser
    val tab = browser.popup ?: return
    val site = UboBridge.trustedSite(tab.host) ?: tab.host
    var busy by remember { mutableStateOf(false) }
    val trusted = UboBridge.trusted(site)
    VeilSheet({ browser.closePopup() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=D.s4)) {
            if (!tab.home && site.isNotEmpty()) {
                Group(site) {
                    SwitchRow(tr(R.string.lite_block_site),!trusted && app.prefs.adblock,enabled = !busy && app.prefs.adblock) {
                        busy = true
                        app.scope.launch {
                            try {
                                UboBridge.command("trust",JSONObject().put("site",site).put("remove",it))
                                browser.closePopup()
                                if (tab in browser.tabs) browser.reload(tab)
                            } catch (_: Exception) { browser.host?.toast(tr(R.string.ubo_operation_failed)) }
                            finally { busy = false }
                        }
                    }
                    ValueRow(tr(R.string.lite_page_blocked),tab.blocked.toString(),chevron=false) {}
                    if (!trusted && app.prefs.adblock && !tab.jsDisabled && !tab.vault)
                        ListRow(tr(R.string.lite_hide_element),onClick = { browser.closePopup(); browser.pick(tab) })
                }
            }
            Group { ValueRow(tr(R.string.ui_ad_blocking),"") { browser.closePopup(); app.openSettings(SettingsPage.ADBLOCK) } }
        }
    }
}
