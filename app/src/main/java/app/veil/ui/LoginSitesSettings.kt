package app.veil.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.veil.AppState
import app.veil.R
import app.veil.core.*
import app.veil.ui.theme.*

@Composable fun LoginSitesSettings(app: AppState) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sites = LoginSites.read(app.prefs.loginSites)
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    Group {
        Column(Modifier.padding(D.s4),verticalArrangement = Arrangement.spacedBy(D.s3)) {
            Text(tr(R.string.login_sites_hint),style = T.caption,color = C.c.textDim)
            FieldBox { PrivateField(value,{ value = it; error = false },Modifier.fillMaxWidth(),hint = tr(R.string.login_site_address),kind = FieldKind.Url) }
            if (error) Text(tr(R.string.login_site_invalid),style = T.caption,color = C.c.danger)
            VeilButton(onClick = {
                PublicSuffix.load(context)
                val site = LoginSites.normalize(value)
                if (site == null || sites.size >= 500) error = true else { LoginSites.write(app.prefs,sites+site); value = "" }
            },modifier = Modifier.fillMaxWidth().heightIn(min = D.touch),enabled = value.isNotBlank()) { Text(tr(R.string.ui_add)) }
        }
    }
    if (sites.isNotEmpty()) Group { sites.forEach { site -> ListRow(site,onClick = {},trailing = {
        IconBtn(Icons.Rounded.DeleteOutline,tr(R.string.login_site_remove,site),onClick = { LoginSites.write(app.prefs,sites-site) })
    }) } }
}
