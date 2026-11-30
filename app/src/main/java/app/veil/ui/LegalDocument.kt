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
        R.string.privacy_network_title to R.string.privacy_network_body,
        R.string.privacy_permissions_title to R.string.privacy_permissions_body,
        R.string.privacy_media_title to R.string.privacy_media_body,
        R.string.privacy_clear_title to R.string.privacy_clear_body,
        R.string.privacy_choices_title to R.string.privacy_choices_body,
    ) else listOf(
        R.string.terms_scope_title to R.string.terms_scope_body,
        R.string.terms_content_title to R.string.terms_content_body,
        R.string.terms_components_title to R.string.terms_components_body,
        R.string.terms_limits_title to R.string.terms_limits_body,
        R.string.terms_changes_title to R.string.terms_changes_body,
    )
    Text(tr(R.string.legal_updated,"2026-12-01"),style = T.caption,color = C.c.textDim,
        modifier = Modifier.padding(horizontal = D.s6,vertical = D.s3))
    sections.forEach { (heading,body) -> Group {
        Column(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s3),verticalArrangement = Arrangement.spacedBy(D.s2)) {
            Text(tr(heading),style = T.bodyStrong,color = C.c.text)
            Text(tr(body),style = T.body,color = C.c.text)
        }
    } }
}
