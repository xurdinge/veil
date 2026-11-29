package app.veil.ui

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import app.veil.ui.theme.VeilAlertDialog as AlertDialog
import androidx.compose.material3.Text
import app.veil.ui.theme.VeilTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.veil.ui.theme.C
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.StyleDialogWindow
import app.veil.ui.theme.T

/** Edit or delete a saved link (home bookmarks and private-space items share this). */
@Composable
fun EditLinkDialog(
    title: String,
    url: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (title: String, url: String) -> Unit,
    folder: String? = null,
    onSaveWithFolder: ((title: String, url: String, folder: String) -> Unit)? = null,
) {
    val c = C.c
    var t by remember { mutableStateOf(title) }
    var u by remember { mutableStateOf(url) }
    var f by remember { mutableStateOf(folder.orEmpty()) }
    val save = {
        val link = u.trim().let { if (it.isNotEmpty() && "://" !in it) "https://$it" else it }
        if (link.isNotEmpty()) {
            val cleanTitle = t.trim().ifEmpty { link }
            if (onSaveWithFolder != null) onSaveWithFolder(cleanTitle, link, f.trim())
            else onSave(cleanTitle, link)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(S.control),
        title = { Text(tr(R.string.ui_edit_bookmark), style = T.title, color = c.text) },
        text = { StyleDialogWindow();
            Column {
                FieldBox { PrivateField(t, { t = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_name)) }
                Spacer(Modifier.height(D.s2))
                FieldBox { PrivateField(u, { u = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_address), kind = FieldKind.Url, onAction = save) }
                if (folder != null) {
                    Spacer(Modifier.height(D.s2))
                    FieldBox { PrivateField(f, { f = it.take(40) }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_bookmark_group), onAction = save) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = save) { Text(tr(R.string.ui_save), style = T.bodyStrong, color = c.accent) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text(tr(R.string.ui_delete), style = T.bodyStrong, color = c.danger) }
                Spacer(Modifier.width(D.s2))
                TextButton(onClick = onDismiss) { Text(tr(R.string.ui_cancel), style = T.bodyStrong, color = c.textDim) }
            }
        },
    )
}
