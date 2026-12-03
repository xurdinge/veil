package app.veil.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.veil.AppState
import app.veil.R
import app.veil.backup.*
import app.veil.core.*
import app.veil.ui.theme.*
import kotlinx.coroutines.*
import org.json.JSONArray
import java.io.ByteArrayOutputStream

/** Secrets are never saveable. Document providers only receive authenticated ciphertext. */
@Composable fun BackupSettings(app: AppState,active: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember(app) { BackupManager(app) }
    val secret = remember { BackupSecret() }; val confirm = remember { BackupSecret() }
    var options by remember { mutableStateOf(BackupManager.Options()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    var file by remember { mutableStateOf<ByteArray?>(null) }
    var outgoing by remember { mutableStateOf<ByteArray?>(null) }
    var document by remember { mutableStateOf<BackupDocument?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var waitingForSpace by remember { mutableStateOf(false) }
    val isActive by rememberUpdatedState(active)
    var alive by remember { mutableStateOf(true) }

    fun clear() {
        secret.clear(); confirm.clear()
        file?.fill(0); file = null; outgoing?.fill(0); outgoing = null
        document?.close(); document = null
        app.backupVaultReady = null; waitingForSpace = false
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_STOP && !app.pickingFiles && !context.isChangingBackupConfiguration()) {
                alive = false; job?.cancel(); clear()
            } else if (event == Lifecycle.Event.ON_START) alive = true
        }
        lifecycle.addObserver(observer)
        onDispose { alive = false; lifecycle.removeObserver(observer); job?.cancel(); clear() }
    }
    LaunchedEffect(active,app.vaultSetupOpen) {
        if (!active && !app.vaultSetupOpen) { job?.cancel(); clear() }
        if (waitingForSpace && !app.vaultSetupOpen) { waitingForSpace = false; app.backupVaultReady = null }
    }

    fun reportFailure(id: Int) { error = id; message = null }
    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        app.pickingFiles = false
        val bytes = outgoing; outgoing = null
        if (uri == null || bytes == null) bytes?.fill(0)
        else {
            busy = true
            job = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes); it.flush() }
                    }
                    message = R.string.backup_created
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(context.contentResolver,uri) } }
                    reportFailure(R.string.backup_write_failed)
                } finally { bytes.fill(0); busy = false }
            }
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        app.pickingFiles = false
        if (uri != null) {
            busy = true
            job = scope.launch {
                try { file = withContext(Dispatchers.IO) { readBackup(context,uri) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { reportFailure(R.string.backup_read_failed) }
                finally { busy = false }
            }
        }
    }

    fun restore(doc: BackupDocument,merge: Boolean) {
        if (doc.privateBookmarks != null && app.vault.opened == null) {
            if (app.vault.exists()) { reportFailure(R.string.backup_unlock_private); return }
            waitingForSpace = true
            app.backupVaultReady = {
                scope.launch {
                    withFrameNanos { }
                    if (alive && document === doc) restore(doc,merge)
                }
            }
            app.vaultSetupOpen = true
            return
        }
        busy = true; error = null
        job = scope.launch {
            try {
                manager.restore(doc,merge) { alive && isActive && document === doc }
                val language = if (doc.privateOnly || app.vault.inDecoy) AppLanguage.tag else doc.language
                clear(); message = R.string.backup_restored
                if (language != AppLanguage.tag) AppLanguage.select(context,language)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { reportFailure(R.string.backup_restore_failed) }
            finally { busy = false }
        }
    }

    val doc = document
    val restricted = app.vault.inDecoy
    if (doc != null) {
        Group(tr(R.string.backup_preview)) {
            if (!doc.privateOnly && !restricted) {
            ValueRow(tr(R.string.backup_bookmarks),doc.bookmarks.size.toString(),chevron = false) {}
            ValueRow(tr(R.string.backup_groups),doc.bookmarks.map { it.folder }.filter { it.isNotBlank() }.distinct().size.toString(),chevron = false) {}
            ValueRow(tr(R.string.backup_engines),JSONArray(doc.settings.getString("custom_engines")).length().toString(),chevron = false) {}
            ValueRow(tr(R.string.backup_login_sites),LoginSites.read(doc.settings.getString("login_sites")).size.toString(),chevron = false) {}
            ValueRow(tr(R.string.backup_menu),tr(R.string.ui_on),chevron = false) {}
            ValueRow(tr(R.string.backup_credentials),if (doc.credentialSites.isNotEmpty()) tr(R.string.ui_on) else tr(R.string.ui_off),chevron = false) {}
            }
            doc.privateBookmarks?.let { ValueRow(tr(R.string.backup_private),it.size.toString(),chevron = false) {} }
        }
        Column(Modifier.padding(horizontal = D.s4),verticalArrangement = Arrangement.spacedBy(D.s2)) {
            Text(tr(R.string.backup_merge_hint),style = T.caption,color = C.c.textDim)
            VeilButton(onClick = { restore(doc,true) },enabled = !busy,modifier = Modifier.fillMaxWidth().heightIn(min = D.touch)) { Text(tr(R.string.backup_merge)) }
            VeilOutlinedButton(onClick = { restore(doc,false) },enabled = !busy,modifier = Modifier.fillMaxWidth().heightIn(min = D.touch)) { Text(tr(R.string.backup_replace)) }
            VeilTextButton(onClick = { clear(); error = null },enabled = !busy,modifier = Modifier.fillMaxWidth().heightIn(min = D.touch)) { Text(tr(R.string.ui_cancel)) }
        }
    } else {
        if (file == null && !restricted) {
            Group {
                SwitchRow(tr(R.string.backup_identity_sites),options.identitySites,caption = tr(R.string.backup_identity_hint),enabled = !busy) { options = options.copy(identitySites = it) }
                SwitchRow(tr(R.string.backup_private),options.privateBookmarks && app.vault.opened != null,
                    caption = if (app.vault.opened == null) tr(R.string.backup_unlock_private) else null,enabled = !busy && app.vault.opened != null) { options = options.copy(privateBookmarks = it) }
                SwitchRow(tr(R.string.backup_credentials),options.credentials,caption = tr(R.string.backup_credentials_hint),enabled = !busy) { options = options.copy(credentials = it) }
            }
        }
        Group {
            Column(Modifier.padding(D.s4),verticalArrangement = Arrangement.spacedBy(D.s3)) {
                if (file != null) Text(tr(R.string.backup_restore),style = T.title,color = C.c.text)
                BackupSecretField(secret,tr(R.string.backup_password),!busy)
                if (file == null) BackupSecretField(confirm,tr(R.string.backup_confirm_password),!busy)
                Text(tr(R.string.backup_password_hint),style = T.caption,color = C.c.textDim)
                VeilButton(enabled = !busy && secret.length >= 8 && (file != null || confirm.length >= 8),modifier = Modifier.fillMaxWidth().heightIn(min = D.touch),onClick = {
                    error = null; message = null
                    val password = secret.copy(); val repeated = confirm.copy()
                    if (file == null && !password.contentEquals(repeated)) {
                        password.fill('\u0000'); repeated.fill('\u0000'); reportFailure(R.string.backup_password_mismatch)
                    } else {
                        repeated.fill('\u0000'); secret.clear(); confirm.clear(); busy = true
                        job = scope.launch {
                            try {
                                val selected = file
                                if (selected == null) {
                                    outgoing = manager.create(options.copy(privateBookmarks = options.privateBookmarks && app.vault.opened != null),password)
                                    app.pickingFiles = true
                                    try { createFile.launch("Veil-${java.time.LocalDate.now()}.veilbackup") }
                                    catch (e: Exception) { app.pickingFiles = false; outgoing?.fill(0); outgoing = null; throw e }
                                } else {
                                    document = manager.read(selected,password)
                                    selected.fill(0); file = null
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { reportFailure(if (file == null) R.string.backup_create_failed else R.string.backup_decrypt_failed) }
                            finally { password.fill('\u0000'); busy = false }
                        }
                    }
                }) { Text(tr(if (file == null) R.string.backup_create else R.string.backup_preview)) }
            }
        }
        Group {
            ListRow(tr(if (file == null) R.string.backup_choose_file else R.string.ui_cancel),onClick = {
                if (!busy) {
                    val cancel = file != null
                    clear(); error = null; message = null
                    if (!cancel) {
                        app.pickingFiles = true
                        try { openFile.launch(arrayOf("application/octet-stream","application/x-veil-backup","*/*")) }
                        catch (_: Exception) { app.pickingFiles = false; reportFailure(R.string.backup_read_failed) }
                    }
                }
            })
        }
    }
    if (busy) VeilLinearProgress(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2))
    (error ?: message)?.let { Text(tr(it),style = T.caption,color = if (error != null) C.c.danger else C.c.textDim,
        modifier = Modifier.padding(horizontal = D.s4,vertical = D.s3)) }
}

private fun android.content.Context.isChangingBackupConfiguration(): Boolean {
    var current = this
    while (current is android.content.ContextWrapper) {
        if (current is android.app.Activity) return current.isChangingConfigurations
        current = current.baseContext
    }
    return false
}

private fun readBackup(context: android.content.Context,uri: Uri): ByteArray {
    val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
    try {
        checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
            while (true) {
                val n = input.read(buffer); if (n < 0) break
                require(output.size()+n <= BackupCodec.MAX_FILE); output.write(buffer,0,n)
            }
        }
        return output.toByteArray()
    } finally { buffer.fill(0); output.close() }
}
