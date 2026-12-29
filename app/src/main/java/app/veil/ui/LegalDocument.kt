package app.veil.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.veil.R
import app.veil.core.tr
import app.veil.ui.theme.*

/** Bundled documents stay readable offline and follow the current app language. */
@Composable internal fun LegalDocument(privacy: Boolean) {
    val sections = if (privacy) listOf(
        R.string.privacy_local_title to R.string.privacy_local_body,
        R.string.system_autofill to R.string.system_autofill_privacy,
        R.string.privacy_backup_title to R.string.privacy_backup_body,
        R.string.privacy_network_title to if (app.veil.browser.SYSTEM_WEBVIEW) R.string.lite_network else R.string.privacy_network_body,
        R.string.privacy_permissions_title to R.string.privacy_permissions_body,
        R.string.privacy_media_title to R.string.privacy_media_body,
        R.string.privacy_clear_title to if (app.veil.browser.SYSTEM_WEBVIEW) R.string.lite_privacy else R.string.privacy_clear_body,
        R.string.privacy_choices_title to R.string.privacy_choices_body,
    ) else listOf(
        R.string.terms_scope_title to R.string.terms_scope_body,
        R.string.terms_content_title to R.string.terms_content_body,
        R.string.terms_components_title to R.string.terms_components_body,
        R.string.terms_limits_title to R.string.terms_limits_body,
        R.string.terms_changes_title to R.string.terms_changes_body,
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = D.s6).padding(top = D.s2)) {
        Text(tr(R.string.legal_updated,java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG)
            .withLocale(app.veil.core.AppLanguage.locale).format(java.time.LocalDate.of(2026,12,if (privacy) 12 else 3))),style = T.caption,color = C.c.textDim)
        sections.forEach { (heading,body) ->
            Text(tr(heading),style = T.bodyStrong,color = C.c.text,modifier = Modifier.padding(top = D.s6,bottom = D.s2))
            Text(if (app.veil.browser.SYSTEM_WEBVIEW && body == R.string.terms_components_body) tr(body).replace("GeckoView","Android WebView").replace("uBlock Origin","uAssets") else tr(body),style = T.body.copy(lineHeight = T.body.fontSize * 1.6f),color = C.c.text)
        }
    }
}
