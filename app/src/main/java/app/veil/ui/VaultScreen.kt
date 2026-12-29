package app.veil.ui

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import app.veil.ui.theme.VeilTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import app.veil.vault.VaultBiometric
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalView
import android.view.inputmethod.EditorInfo
import app.veil.AppState
import app.veil.browser.UiRequest
import app.veil.core.Search
import app.veil.vault.Vault
import app.veil.vault.VaultItem
import app.veil.ui.theme.styleSurface
import app.veil.ui.theme.selectionTextColor
import app.veil.ui.theme.C
import app.veil.ui.theme.styleBorder
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.NativeStylePage
import app.veil.ui.theme.T
import app.veil.ui.theme.VeilAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun VaultScreen(app: AppState) {
    val c = C.c
    val opened = app.vault.opened
    if (opened == null) {
        LaunchedEffect(Unit) { app.vaultOpen = false }
        return
    }
    val b = app.browser
    val from = app.vaultFrom
    val date = remember { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA) }
    var editing by remember { mutableStateOf<VaultItem?>(null) }
    var address by remember(opened) { mutableStateOf("") }
    val quickSearch = Search.shortcut(address,app.prefs)
    val view = LocalView.current
    fun go() {
        if (app.openVaultAddress(address)) { address = ""; hideKeyboard(view) }
    }
    editing?.let { item ->
        EditLinkDialog(
            item.title, item.url,
            onDismiss = { editing = null },
            onDelete = {
                app.vault.remove(item)
                editing = null
            },
            onSave = { t, u ->
                app.vault.update(item, t, u)
                editing = null
            },
        )
    }

    val glass = S.current.material.glass
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    @Composable fun addressBox() {
        Row(Modifier.fillMaxWidth().padding(horizontal = D.s4, vertical = D.s2), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(D.touch).styleSurface(c.pill,shape = RoundedCornerShape(S.control),outline = false).padding(start = D.s3),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, tint = c.textDim, modifier = Modifier.size(D.icon))
                Spacer(Modifier.width(D.s2))
                if (quickSearch != null) {
                    Text(quickSearch.engine.name,style = T.caption,color = selectionTextColor(true),maxLines = 1,overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 100.dp).styleSurface(c.accent.copy(alpha = 0.12f),RoundedCornerShape(D.s1),selected = true,outline = false)
                            .clickable { address = quickSearch.query }.padding(horizontal = D.s2,vertical = D.s1))
                    Spacer(Modifier.width(D.s2))
                }
                PrivateField(quickSearch?.query ?: address, { address = quickSearch?.let { quick -> quick.prefix+it } ?: it }, Modifier.weight(1f), hint = if (quickSearch != null) tr(R.string.ui_search) else tr(R.string.ui_search_or_enter_address), kind = FieldKind.Url,
                    imeAction = EditorInfo.IME_ACTION_GO, onAction = { go() })
                if (address.isNotEmpty()) IconBtn(Icons.Rounded.Cancel, tr(R.string.ui_clear), onClick = { address = "" }, tint = c.textDim)
            }
            Spacer(Modifier.width(D.s1))
            IconBtn(Icons.AutoMirrored.Rounded.ArrowForward, tr(R.string.ui_go), enabled = address.isNotBlank(), onClick = { go() }, tint = c.accent)
        }
    }
    val context = LocalContext.current
    val bioSupported = remember(context) { VaultBiometric.isSupported(context) }
    var bioEnabled by remember(context) { mutableStateOf(VaultBiometric.isEnrolled(context)) }
    var biometricHelp by remember { mutableStateOf(false) }
    var confirmBiometric by remember { mutableStateOf(false) }
    fun enableBiometric() {
        if (opened.slot != 0) { app.browser.host?.toast(tr(R.string.ui_biometric_failed)); return }
        VaultBiometric.enable(context, opened, tr(R.string.ui_biometric_unlock), tr(R.string.ui_cancel)) { ok ->
            if (app.vault.opened !== opened || !app.vaultOpen || app.shield) return@enable
            bioEnabled = ok
            if (ok) biometricHelp = true else app.browser.host?.toast(tr(R.string.ui_biometric_failed))
        }
    }
    if (confirmBiometric) VeilAlertDialog(onDismissRequest = { confirmBiometric = false },
        title = { Text(tr(R.string.ui_biometric_unlock)) },text = { Text(tr(R.string.vault_decoy_biometric_warning)) },
        confirmButton = { TextButton(onClick = { confirmBiometric = false; enableBiometric() }) { Text(tr(R.string.ui_ok)) } },
        dismissButton = { TextButton(onClick = { confirmBiometric = false }) { Text(tr(R.string.ui_cancel)) } })
    if (biometricHelp) VeilAlertDialog(onDismissRequest = { biometricHelp = false },
        title = { Text(tr(R.string.ui_biometric_enabled),color = c.text) },
        text = { Text(tr(R.string.ui_biometric_help),color = c.text) },
        confirmButton = { TextButton(onClick = { biometricHelp = false }) { Text(tr(R.string.ui_ok)) } })
    LaunchedEffect(app.vaultSetupOpen,opened) { bioEnabled = VaultBiometric.isEnrolled(context) }
    NativeStylePage {
    Column(Modifier.fillMaxSize().background(if (glass) androidx.compose.ui.graphics.Color.Transparent else c.bg).statusBarsPadding().imePadding().navigationBarsPadding()) {
        TopBar(if (glass && listState.firstVisibleItemIndex == 0) "" else tr(R.string.ui_private_space), { app.vaultOpen = false }) {
            IconBtn(Icons.Rounded.Download, tr(R.string.ui_downloads), onClick = { app.openDownloads(private = true) })
            IconBtn(VeilIcons.Scan, tr(R.string.ui_scan), onClick = { app.startScan() })
            if (bioSupported) {
                IconBtn(
                    Icons.Rounded.Fingerprint,
                    tr(R.string.ui_biometric_unlock),
                    tint = if (bioEnabled) c.accent else c.textDim,
                    onClick = {
                        if (opened.slot == 1) {
                            if (bioEnabled) app.openVaultBiometric(context) else app.browser.host?.toast(tr(R.string.ui_biometric_failed))
                        } else if (bioEnabled) {
                            VaultBiometric.disable(context)
                            bioEnabled = false
                            app.browser.host?.toast(tr(R.string.ui_biometric_disabled))
                        } else {
                            if (app.vault.decoyConfigured) confirmBiometric = true else enableBiometric()
                        }
                    },
                )
            }
            IconBtn(Icons.Rounded.Key, tr(R.string.ui_change_passphrase), onClick = { app.vaultSetupOpen = true })
            IconBtn(Icons.Rounded.Lock, tr(R.string.ui_lock), onClick = { app.lockVault() })
        }
        if (!glass) addressBox()
        LazyColumn(Modifier.weight(1f),state = listState) {
            if (glass) {
                item { Text(tr(R.string.ui_private_space),style = T.large,color = c.text,modifier = Modifier.padding(horizontal = D.s6,vertical = D.s2)) }
                stickyHeader { Box(Modifier.styleSurface(c.bg,outline = false)) { addressBox() } }
            }
            if (from != null && !app.vault.contains(from.url)) {
                item {
                    Row(
                        Modifier
                            .padding(horizontal = D.s4, vertical = D.s2)
                            .fillMaxWidth()
                            .styleSurface(c.surface,elevation = 2.dp)
                            .padding(start = D.s4, top = D.s2, bottom = D.s2, end = D.s2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(tr(R.string.ui_bookmark_the_previous_page), style = T.caption, color = c.textDim)
                            Spacer(Modifier.height(2.dp))
                            Text(from.label, style = T.body, color = c.text, maxLines = 1)
                        }
                        TextButton(onClick = {
                            app.vault.add(from.label, from.url)
                            app.vaultFrom = null
                        }) { Text(tr(R.string.ui_bookmark), style = T.bodyStrong, color = c.accent) }
                    }
                }
            }
            if (opened.items.isEmpty()) {
                item {
                    Text(
                        tr(R.string.ui_no_bookmarks_yet),
                        style = T.body, color = c.textDim, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = D.s6, vertical = 96.dp),
                    )
                }
            }
            items(opened.items, key = { it.url }) { item ->
                ListRow(
                    title = item.title,
                    caption = Search.host(item.url) + "  ·  " + date.format(Date(item.added)),
                    leading = { LetterTile(item.title, size = 40.dp) },
                    onClick = {
                        app.vaultOpen = false
                        b.newTab(item.url, vault = true)
                    },
                    onLongClick = { editing = item },
                )
            }
            item {
                Text(
                    tr(R.string.ui_delete_entire_private_space),
                    style = T.bodyStrong,
                    color = c.danger,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = D.s6)
                        .clip(RoundedCornerShape(S.card))
                        .clickable {
                            b.requests += UiRequest.Message(
                                b.nextId(), tr(R.string.ui_delete_private_space), tr(R.string.ui_everything_will_be_permanently_deleted_and_cannot_be_recovered_the_p),
                                confirm = tr(R.string.ui_delete_permanently), cancel = tr(R.string.ui_cancel), danger = true,
                            ) { ok ->
                                if (ok) {
                                    app.destroyVault()
                                }
                            }
                        }
                        .padding(vertical = D.s3),
                )
            }
        }
    }
    }
}

/**
 * Hidden sheet to create or change the code. It looks the same whether or not a private space
 * exists, and only ever says "saved" or "not saved".
 */
@Composable
fun VaultSetupSheet(app: AppState) {
    val c = C.c
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var decoyExpanded by remember { mutableStateOf(false) }
    var decoy by remember { mutableStateOf("") }
    var decoyConfirm by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(Vault.DecoyMode.SPACE) }
    var confirmation by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val maxHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() * .75f }
    val restoring = app.backupVaultReady != null
    val unlockingBackup = restoring && app.vault.exists()
    fun configure(remove: Boolean = false) {
        if (busy) return
        if (!remove && (decoy.trim().length < Vault.MIN_LEN || decoy != decoyConfirm)) {
            message = tr(if (decoy != decoyConfirm) R.string.ui_the_new_passphrases_do_not_match else R.string.vault_decoy_invalid)
            return
        }
        busy = true
        scope.launch {
            try {
                val ok = app.configureDecoy(current,if (remove) null else decoy,mode)
                message = tr(if (ok) R.string.ui_saved else R.string.ui_not_saved)
            } finally { current = ""; decoy = ""; decoyConfirm = ""; busy = false }
        }
    }
    confirmation?.let { action ->
        VeilAlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(tr(if (action == 1) R.string.vault_decoy_destroy_mode else R.string.vault_decoy_remove)) },
            text = { Text(tr(if (action == 1) R.string.vault_decoy_destroy_confirmation else R.string.vault_decoy_replace_warning)) },
            confirmButton = { TextButton(onClick = { confirmation = null; configure(action == 2) }) { Text(tr(R.string.ui_ok),color = c.danger) } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text(tr(R.string.ui_cancel)) } })
    }
    // After the seventh tap the version row is behind the scrim. Ignore the rest of the burst.
    val fromVersion = app.settingsPage == SettingsPage.ABOUT
    fun dismiss() { if (!busy) app.vaultSetupOpen = false }
    VeilSheet(::dismiss, dismissOnClickOutside = !fromVersion) {
        Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()).imePadding().padding(horizontal = D.s4), verticalArrangement = Arrangement.spacedBy(D.s2)) {
            Text(tr(R.string.ui_passphrase), style = T.title, color = c.text, modifier = Modifier.padding(vertical = D.s1))
            FieldBox { PrivateField(current, { current = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_current_passphrase_leave_empty_for_first_setup), kind = FieldKind.Password) }
            if (!unlockingBackup) {
                FieldBox { PrivateField(next, { next = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_new_passphrase_at_least_characters ,(Vault.MIN_LEN).toString()), kind = FieldKind.Password) }
                FieldBox { PrivateField(confirm, { confirm = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_enter_new_passphrase_again), kind = FieldKind.Password) }
            }
            Text(
                message ?: tr(R.string.ui_enter_the_passphrase_in_the_address_bar_to_open_this_space_avoid_com),
                style = T.caption, color = if (message != null) c.accent else c.textDim,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (fromVersion) TextButton(enabled = !busy, onClick = ::dismiss) {
                    Text(tr(R.string.ui_cancel), style = T.bodyStrong, color = c.textDim)
                }
                TextButton(enabled = !busy, onClick = {
                    when {
                        !unlockingBackup && next.trim().length < Vault.MIN_LEN -> message = tr(R.string.ui_use_at_least_characters_for_the_new_passphrase ,(Vault.MIN_LEN).toString())
                        !unlockingBackup && next != confirm -> message = tr(R.string.ui_the_new_passphrases_do_not_match)
                        else -> {
                            busy = true
                            scope.launch {
                                val continueBackup = app.backupVaultReady
                                var ok = withContext(Dispatchers.Default) {
                                    val creating = !app.vault.exists()
                                    if (continueBackup != null && !creating) app.vault.unlockForRestore(current) { app.backupVaultReady === continueBackup }
                                    else app.vault.setCode(current,next)
                                }
                                if (ok && continueBackup != null && !unlockingBackup) ok = withContext(Dispatchers.Default) {
                                    app.vault.unlock(next) { app.backupVaultReady === continueBackup }
                                }
                                busy = false
                                current = ""
                                next = ""
                                confirm = ""
                                message = if (ok) tr(R.string.ui_saved) else tr(R.string.ui_not_saved)
                                if (ok && continueBackup != null && app.backupVaultReady === continueBackup) {
                                    app.backupVaultReady = null; app.vaultSetupOpen = false; continueBackup()
                                }
                            }
                        }
                    }
                }) { Text(if (busy) tr(R.string.ui_saving) else tr(R.string.ui_save), style = T.bodyStrong, color = c.accent) }
            }
            if (app.backupVaultReady == null) {
                TextButton(enabled = !busy,onClick = { decoyExpanded = !decoyExpanded },modifier = Modifier.fillMaxWidth().heightIn(min = D.touch)) {
                    Text(tr(R.string.vault_decoy_passphrase),style = T.bodyStrong,color = c.text)
                }
                if (decoyExpanded) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(D.s2),verticalArrangement = Arrangement.spacedBy(D.s2)) {
                        ChoiceChip(tr(R.string.vault_decoy_space_mode),mode == Vault.DecoyMode.SPACE) { if (!busy) mode = Vault.DecoyMode.SPACE }
                        ChoiceChip(tr(R.string.vault_decoy_destroy_mode),mode == Vault.DecoyMode.DESTROY) { if (!busy) mode = Vault.DecoyMode.DESTROY }
                    }
                    FieldBox { PrivateField(decoy,{ if (!busy) decoy = it },Modifier.fillMaxWidth(),hint = tr(R.string.vault_decoy_passphrase),kind = FieldKind.Password) }
                    FieldBox { PrivateField(decoyConfirm,{ if (!busy) decoyConfirm = it },Modifier.fillMaxWidth(),hint = tr(R.string.vault_decoy_confirm),kind = FieldKind.Password) }
                    Text(tr(R.string.vault_decoy_limit),style = T.caption,color = c.textDim)
                    Text(tr(R.string.vault_decoy_biometric_warning),style = T.caption,color = c.textDim)
                    Text(tr(R.string.vault_decoy_replace_warning),style = T.caption,color = c.textDim)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = !busy,onClick = { confirmation = 2 }) { Text(tr(R.string.vault_decoy_remove),color = c.danger) }
                        TextButton(enabled = !busy,onClick = { if (mode == Vault.DecoyMode.DESTROY) confirmation = 1 else configure() }) {
                            Text(tr(if (busy) R.string.ui_saving else R.string.ui_save),color = c.accent)
                        }
                    }
                }
            }
        }
    }
}
