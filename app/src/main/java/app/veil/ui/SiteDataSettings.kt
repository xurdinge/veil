package app.veil.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.veil.AppState
import app.veil.R
import app.veil.core.*
import app.veil.ui.theme.*
import kotlinx.coroutines.CancellationException

@Composable internal fun SiteDataSettings(app: AppState,active: Boolean) {
    val context = LocalContext.current
    val retained = LoginSites.read(app.prefs.loginSites)
    var known by remember { mutableStateOf(retained) }
    var value by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(active,refresh) {
        if (active) {
            loading = true; failed = false
            try { known = (known+Engine.siteData().sites).distinct().sorted() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { loading = false }
        }
    }
    Group {
        Column(Modifier.padding(D.s4),verticalArrangement = Arrangement.spacedBy(D.s3)) {
            FieldBox { PrivateField(value,{ value = it; invalid = false },Modifier.fillMaxWidth(),hint = tr(R.string.login_site_address),kind = FieldKind.Url) }
            if (invalid) Text(tr(R.string.login_site_invalid),style = T.caption,color = C.c.danger)
            VeilButton(onClick = {
                PublicSuffix.load(context)
                val site = LoginSites.normalize(value)
                if (site == null || (site !in retained && retained.size >= LoginSites.MAX_SITES)) invalid = true
                else { LoginSites.set(app.prefs,site,true); known = (known+site).distinct().sorted(); value = "" }
            },modifier = Modifier.fillMaxWidth().heightIn(min = D.touch),enabled = value.isNotBlank()) { Text(tr(R.string.ui_add)) }
        }
    }
    if (loading) VeilLinearProgress(Modifier.fillMaxWidth().padding(horizontal = D.s4))
    if (failed) Group { ListRow(tr(R.string.site_data_load_failed),onClick = { refresh++ },trailing = { Text(tr(R.string.ui_retry),color = C.c.accent) }) }
    val sites = (known+retained).distinct().sorted()
    if (sites.isNotEmpty()) Group(tr(R.string.cookies_stay_signed_in)) { sites.forEach { site ->
        SwitchRow(site,site in retained) { keep ->
            if (keep && retained.size >= LoginSites.MAX_SITES) app.browser.host?.toast(tr(R.string.login_site_invalid))
            else LoginSites.set(app.prefs,site,keep)
        }
    } }
    else if (!loading && !failed) Text(tr(R.string.site_data_empty),style = T.body,color = C.c.textDim,modifier = Modifier.padding(D.s4))
}
