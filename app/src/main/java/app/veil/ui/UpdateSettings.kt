package app.veil.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import app.veil.ui.theme.VeilButton as Button
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.veil.AppState
import app.veil.BuildConfig
import app.veil.R
import app.veil.core.tr
import app.veil.update.UpdateStage
import app.veil.update.AppUpdater
import app.veil.update.UpdateMirror
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.veil.ui.theme.*

@Composable
internal fun UpdateSettings(app: AppState) {
    UpdateSettings(app.updater)
    Group { ValueRow(tr(R.string.update_mirrors),app.updater.mirrors?.let {
        if (it.selectedId == UpdateMirror.AUTO) tr(R.string.update_mirror_auto)
        else it.entries.firstOrNull { entry -> entry.id == it.selectedId }?.let(::mirrorLabel).orEmpty()
    }.orEmpty()) { app.settingsPage = SettingsPage.UPDATE_MIRRORS } }
}

@Composable internal fun AutomaticUpdateDialog(model: AppUpdater,onView: () -> Unit) {
    val candidate = model.automaticPrompt ?: return
    VeilAlertDialog(onDismissRequest = { model.dismissAutomaticPrompt() },
        title = { Text(tr(R.string.update_new_version),style = T.title) },
        text = { Text(tr(R.string.update_available_message,candidate.versionName),style = T.body) },
        confirmButton = { VeilTextButton(onClick = { model.dismissAutomaticPrompt(snooze = false); onView() }) { Text(tr(R.string.update_view)) } },
        dismissButton = { VeilTextButton(onClick = { model.dismissAutomaticPrompt() }) { Text(tr(R.string.update_later)) } })
}

@Composable
internal fun UpdateSettings(model: AppUpdater) {
    val context = LocalContext.current
    val c = C.c
    var canInstall by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = context.packageManager.canRequestPackageInstalls() }
    if (model.hasAutomaticSettings) Group { SwitchRow(tr(R.string.update_auto_check),model.automaticChecksEnabled) { model.setAutomaticChecks(it) } }
    Group {
        ValueRow(tr(R.string.update_current_version),BuildConfig.VERSION_NAME,chevron = false,onClick = {})
        when (model.stage) {
            UpdateStage.CHECKING -> Row(Modifier.fillMaxWidth().padding(D.s4),verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(D.s3)) {
                CircularProgressIndicator(Modifier.size(D.icon),color = c.accent)
                Text(tr(R.string.update_checking),style = T.body,color = c.text)
            }
            UpdateStage.CURRENT -> ListRow(tr(R.string.update_up_to_date))
            else -> model.release?.let { candidate ->
                ValueRow(tr(R.string.update_new_version),candidate.versionName,chevron = false,onClick = {})
                ListRow(tr(R.string.update_package_size),caption = fileSize(candidate.size))
            }
        }
        model.error?.let { ListRow(tr(it),titleColor = c.danger) }
        if (model.stage == UpdateStage.DOWNLOADING) Column(Modifier.fillMaxWidth().padding(D.s4)) {
            model.mirrors?.let { mirrors ->
                val label = if (mirrors.testing) tr(R.string.update_mirror_testing) else mirrors.activeMirror?.let(::mirrorLabel)
                if (label != null) Text(label,style = T.caption,color = c.textDim,modifier = Modifier.padding(bottom = D.s2))
            }
            Text(tr(R.string.update_progress,(model.progress*100).toInt(),fileSize(model.received),fileSize(model.release?.size ?: 0)),
                style = T.caption,color = c.textDim)
            Spacer(Modifier.height(D.s2))
            LinearProgressIndicator(progress = { model.progress },modifier = Modifier.fillMaxWidth(),color = c.accent,trackColor = c.pill)
        }
    }
    model.release?.notes?.takeIf { it.isNotBlank() }?.let { notes ->
        Group(tr(R.string.update_release_notes)) {
            Text(notes,style = T.body,color = c.text,modifier = Modifier.padding(D.s4))
        }
    }
    val busy = model.stage in listOf(UpdateStage.CHECKING,UpdateStage.DOWNLOADING)
    Button(enabled = !model.installing,onClick = {
        when {
            busy -> model.cancel()
            model.stage == UpdateStage.READY -> model.install(context)
            model.release != null && model.stage in listOf(UpdateStage.AVAILABLE,UpdateStage.FAILED) -> model.download()
            else -> model.check()
        }
    },modifier = Modifier.fillMaxWidth().padding(D.s4).heightIn(min = D.touch),shape = RoundedCornerShape(S.card)) {
        Text(tr(when {
            busy -> R.string.ui_cancel
            model.stage == UpdateStage.READY -> if (canInstall) R.string.update_install else R.string.update_allow_install
            model.release != null && model.stage in listOf(UpdateStage.AVAILABLE,UpdateStage.FAILED) -> R.string.update_download
            else -> R.string.update_check
        }),style = T.bodyStrong)
    }
    if (model.stage == UpdateStage.READY) ListRow(tr(R.string.update_check),onClick = { model.check() })
}
