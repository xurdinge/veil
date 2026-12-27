package app.veil.ui

import app.veil.ui.theme.VeilCheckbox as Checkbox

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Translate
import app.veil.ui.theme.VeilAlertDialog as AlertDialog
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import app.veil.ui.theme.VeilTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.browser.UiRequest
import app.veil.ui.theme.C
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.StyleDialogWindow
import app.veil.ui.theme.T
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import java.util.Calendar

@Composable
fun RequestDialog(app: AppState, req: UiRequest) {
    key(req.id) {
        // Each request leaves the queue when answered. Requests that answer themselves
        // (prompts) also remove themselves; the others are removed here.
        val b = app.browser
        val finish: () -> Unit = { b.requests.removeAll { it.id == req.id }; b.answered(req.id) }
        when (req) {
            is UiRequest.Message -> MessageDialog(req, finish)
            is UiRequest.TextInput -> TextDialog(req, finish)
            is UiRequest.Auth -> AuthDialog(req, finish)
            is UiRequest.Choice -> ChoiceDialog(req, finish)
            is UiRequest.DateTime -> DateTimeDialog(req, finish)
            is UiRequest.Context -> ContextSheet(app, req, finish)
        }
    }
}

@Composable
private fun VeilDialog(
    title: String?,
    onDismiss: () -> Unit,
    confirm: String,
    onConfirm: () -> Unit,
    cancel: String?,
    onCancel: () -> Unit,
    danger: Boolean = false,
    body: @Composable () -> Unit,
) {
    val c = C.c
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        titleContentColor = c.text,
        textContentColor = c.text,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(S.control),
        title = title?.let { { Text(it, style = T.title) } },
        text = { StyleDialogWindow(); body() },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirm, style = T.bodyStrong, color = if (danger) c.danger else c.accent) }
        },
        dismissButton = cancel?.let { { TextButton(onClick = onCancel) { Text(it, style = T.bodyStrong, color = c.textDim) } } },
    )
}

@Composable
private fun MessageDialog(r: UiRequest.Message, finish: () -> Unit) {
    val answer: (Boolean) -> Unit = { ok ->
        finish()
        r.onResult(ok)
    }
    VeilDialog(
        title = r.title,
        onDismiss = { answer(false) },
        confirm = r.confirm, onConfirm = { answer(true) },
        cancel = r.cancel, onCancel = { answer(false) },
        danger = r.danger,
    ) {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            Text(r.message, style = T.body, color = C.c.text)
        }
    }
}

@Composable
private fun TextDialog(r: UiRequest.TextInput, finish: () -> Unit) {
    var text by remember { mutableStateOf(r.initial) }
    val answer: (String?) -> Unit = { v ->
        finish()
        r.onResult(v)
    }
    VeilDialog(r.title, { answer(null) }, tr(R.string.ui_ok), { answer(text) }, tr(R.string.ui_cancel), { answer(null) }) {
        Column {
            r.message?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = T.body, color = C.c.text)
                Spacer(Modifier.height(D.s3))
            }
            FieldBox { PrivateField(text, { text = it }, Modifier.fillMaxWidth(), autoFocus = true, onAction = { answer(text) }) }
        }
    }
}

@Composable
private fun AuthDialog(r: UiRequest.Auth, finish: () -> Unit) {
    var user by remember { mutableStateOf(r.username) }
    var pass by remember { mutableStateOf("") }
    val answer: (Pair<String, String>?) -> Unit = { v ->
        finish()
        r.onResult(v)
    }
    VeilDialog(r.title ?: tr(R.string.ui_sign_in_required), { answer(null) }, tr(R.string.ui_sign_in), { answer(user to pass) }, tr(R.string.ui_cancel), { answer(null) }) {
        Column {
            r.message?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = T.body, color = C.c.text)
                Spacer(Modifier.height(D.s3))
            }
            if (!r.passwordOnly) {
                FieldBox { PrivateField(user, { user = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_username), autoFocus = true) }
                Spacer(Modifier.height(D.s2))
            }
            FieldBox {
                PrivateField(pass, { pass = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_password), kind = FieldKind.Password,
                    autoFocus = r.passwordOnly, onAction = { answer(user to pass) })
            }
        }
    }
}

@Composable
private fun ChoiceDialog(r: UiRequest.Choice, finish: () -> Unit) {
    val c = C.c
    var selected by remember { mutableStateOf(r.options.filter { it.selected }.map { it.id }.toSet()) }
    val answer: (List<String>?) -> Unit = { v ->
        finish()
        r.onResult(v)
    }
    VeilDialog(
        title = r.title,
        onDismiss = { answer(null) },
        confirm = if (r.multiple) tr(R.string.ui_ok) else tr(R.string.ui_cancel),
        onConfirm = { if (r.multiple) answer(selected.toList()) else answer(null) },
        cancel = if (r.multiple) tr(R.string.ui_cancel) else null,
        onCancel = { answer(null) },
    ) {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(r.options) { o ->
                if (o.group) {
                    Text(o.label.trim(), style = T.caption, color = c.textDim, modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4, vertical = D.s2))
                    return@items
                }
                val isSel = o.id in selected
                ListRow(
                    title = o.label,
                    titleColor = if (o.enabled) c.text else c.textDim,
                    trailing = {
                        if (r.multiple) {
                            Checkbox(
                                checked = isSel, onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = c.accent, uncheckedColor = c.textDim, checkmarkColor = c.onAccent),
                            )
                        } else if (isSel) {
                            Icon(Icons.Rounded.Check, null, tint = c.accent, modifier = Modifier.size(D.icon))
                        }
                    },
                    onClick = if (!o.enabled) null else {
                        {
                            if (r.multiple) selected = if (isSel) selected - o.id else selected + o.id
                            else answer(listOf(o.id))
                        }
                    },
                )
            }
        }
    }
}

/** Native date/time pickers; week and month inputs fall back to typing. */
@Composable
private fun DateTimeDialog(r: UiRequest.DateTime, finish: () -> Unit) {
    val answer: (String?) -> Unit = { v ->
        finish()
        r.onResult(v)
    }
    when (r.kind) {
        DateTimePrompt.Type.DATE, DateTimePrompt.Type.TIME, DateTimePrompt.Type.DATETIME_LOCAL -> {
            StyledDateTimePicker(r,answer)
        }
        else -> {
            val hint = if (r.kind == DateTimePrompt.Type.MONTH) tr(R.string.ui_format_2026_11) else tr(R.string.ui_format_2026_w47)
            TextDialog(UiRequest.TextInput(r.id, tr(R.string.ui_enter_date), hint, r.initial.orEmpty()) { r.onResult(it) }, finish)
        }
    }
}

@Composable
private fun ContextSheet(app: AppState, r: UiRequest.Context, finish: () -> Unit) {
    val c = C.c
    val b = app.browser
    val context = LocalContext.current
    VeilSheet(finish) {
        val head = r.linkText?.takeIf { it.isNotBlank() } ?: r.link ?: r.image.orEmpty()
        Text(
            head, style = T.caption, color = c.textDim, maxLines = 2,
            modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4, vertical = D.s2),
        )
        r.link?.let { link ->
            ListRow(tr(R.string.ui_open_in_new_tab), leading = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = c.text) }, onClick = {
                finish(); b.newTab(link, vault = r.tab.vault, parent = r.tab, select = false); b.host?.toast(tr(R.string.ui_opened_in_background))
            })
            ListRow(tr(R.string.ui_copy_link), leading = { Icon(Icons.Rounded.ContentCopy, null, tint = c.text) }, onClick = {
                finish(); copySensitive(context, link); b.host?.toast(tr(R.string.ui_copied))
            })
            ListRow(tr(R.string.ui_share_link), leading = { Icon(Icons.Rounded.Share, null, tint = c.text) }, onClick = {
                finish(); app.showShare(link,r.tab.vault)
            })
            ListRow(tr(R.string.qr_generate), leading = { Icon(Icons.Rounded.QrCode, null, tint = c.text) }, onClick = {
                finish(); app.showQr(link,r.tab.vault)
            })
        }
        r.image?.let { img ->
            ListRow(tr(R.string.ui_scan_qr_code_in_image), leading = { Icon(VeilIcons.Scan, null, tint = c.text) }, onClick = {
                finish(); app.startScan(r.tab, img)
            })
            ListRow(tr(R.string.scan_translate_image), leading = { Icon(Icons.Rounded.Translate, null, tint = c.text) }, onClick = {
                finish(); app.startScan(r.tab, img, translate = true)
            })
            ListRow(tr(R.string.ui_open_image), leading = { Icon(Icons.Rounded.Image, null, tint = c.text) }, onClick = {
                finish(); b.newTab(img, vault = r.tab.vault, parent = r.tab)
            })
            ListRow(tr(R.string.ui_copy_image_link), leading = { Icon(Icons.Rounded.ContentCopy, null, tint = c.text) }, onClick = {
                finish(); copySensitive(context, img); b.host?.toast(tr(R.string.ui_copied))
            })
        }
    }
}
