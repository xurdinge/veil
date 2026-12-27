package app.veil.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.veil.AppState
import app.veil.R
import app.veil.core.*
import app.veil.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun CookieSettings(app: AppState) {
    val p = app.prefs; val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var migrate by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var existing by remember { mutableStateOf(emptyList<String>()) }
    fun apply(mode: CookieMode) {
        val previous = p.cookieMode
        if (mode == previous) return
        p.cookieMode = mode; Engine.updateLoginSites(p)
        if (mode != CookieMode.ALL) Engine.clearUnretainedSites()
        val persistent = setOf(CookieMode.ALL,CookieMode.SELECTED)
        if (previous !in persistent || mode !in persistent) app.browser.refreshCookieSessions()
    }
    fun fetch() {
        loading = true; failed = false
        scope.launch {
            try { existing = Engine.siteData().cookieSites }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { loading = false }
        }
    }
    ValueRow(tr(R.string.ui_keep_cookies),p.cookieMode.label) { if (!p.extremePrivacy) picking = true }
    if (picking) PickDialog(tr(R.string.ui_keep_cookies),CookieMode.entries.map { it.label },p.cookieMode.ordinal,{ picking = false }) { index ->
        picking = false
        val mode = CookieMode.entries[index]
        if (mode == CookieMode.SELECTED && mode != p.cookieMode && !p.cookieSelectionPromptSeen) { migrate = true; fetch() }
        else apply(mode)
    }
    if (migrate) VeilAlertDialog(onDismissRequest = { migrate = false },containerColor = C.c.surface,
        title = { Text(tr(R.string.cookies_first_selected_title),style = T.title) },
        text = { StyleDialogWindow(); Column(verticalArrangement = Arrangement.spacedBy(D.s3)) {
            Text(tr(R.string.cookies_first_selected_body),style = T.body)
            if (loading) VeilLinearProgress(Modifier.fillMaxWidth())
            if (failed) {
                Text(tr(R.string.site_data_load_failed),style = T.caption,color = C.c.danger)
                VeilTextButton(onClick = { fetch() }) { Text(tr(R.string.ui_retry)) }
            }
        } },confirmButton = { Column(Modifier.fillMaxWidth()) {
            VeilButton(enabled = !loading && !failed,onClick = {
                val sites = (LoginSites.read(p.loginSites)+existing).distinct()
                if (sites.size > LoginSites.MAX_SITES) { failed = true; return@VeilButton }
                LoginSites.write(p,sites); p.cookieSelectionPromptSeen = true
                apply(CookieMode.SELECTED); migrate = false
            },modifier = Modifier.fillMaxWidth().heightIn(min = D.touch)) { Text(tr(R.string.cookies_add_existing)) }
            VeilTextButton(onClick = { p.cookieSelectionPromptSeen = true; apply(CookieMode.SELECTED); migrate = false },
                modifier = Modifier.fillMaxWidth().heightIn(min = D.touch)) { Text(tr(R.string.cookies_use_current)) }
            VeilTextButton(onClick = { migrate = false },modifier = Modifier.fillMaxWidth().heightIn(min = D.touch)) { Text(tr(R.string.ui_cancel)) }
        } })
}
