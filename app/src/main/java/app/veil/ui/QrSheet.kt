package app.veil.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.veil.AppState
import app.veil.R
import app.veil.Screen
import app.veil.core.tr
import app.veil.qr.QrImage
import app.veil.qr.UrlPanel
import app.veil.ui.theme.*
import kotlinx.coroutines.*

@Composable fun ShareSheet(app: AppState,request: UrlPanel) {
    val context = LocalContext.current
    VeilSheet({ app.nav.close(Screen.Share) }) {
        val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        Column(Modifier.fillMaxWidth().heightIn(max = height-D.touch).verticalScroll(rememberScrollState())) {
        PanelTitle(tr(R.string.ui_share)) { app.nav.close(Screen.Share) }
        Text(request.url,style = T.caption,color = C.c.textDim,maxLines = 3,
            modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2))
        ListRow(tr(R.string.ui_copy_link),leading = { Icon(Icons.Rounded.ContentCopy,null,tint = C.c.text) },onClick = {
            copySensitive(context,request.url); app.browser.host?.toast(tr(R.string.ui_copied))
        })
        ListRow(tr(R.string.qr_code),leading = { Icon(Icons.Rounded.QrCode,null,tint = C.c.text) },onClick = {
            app.showQr(request.url,request.vault)
        })
        ListRow(tr(R.string.share_other_apps),leading = { Icon(Icons.Rounded.Share,null,tint = C.c.text) },onClick = {
            app.nav.close(Screen.Share); app.browser.host?.share(request.url)
        })
        }
    }
}

@Composable fun QrSheet(app: AppState,request: UrlPanel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember(request) { mutableStateOf(false) }
    var saving by remember(request) { mutableStateOf(false) }
    val image by produceState<android.graphics.Bitmap?>(null,request) {
        try { value = withContext(Dispatchers.Default) { QrImage.bitmap(request.url) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    VeilSheet({ app.nav.close(Screen.Qr) },securePolicy = if (app.prefs.noScreenshots) SecureFlagPolicy.SecureOn else SecureFlagPolicy.SecureOff) {
        QrBrightness()
        val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val size = minOf(240.dp,(height-200.dp).coerceAtLeast(144.dp))
        Column(Modifier.fillMaxWidth().heightIn(max = height-D.touch).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            PanelTitle(tr(R.string.qr_code)) { app.nav.close(Screen.Qr) }
            Box(Modifier.padding(horizontal = D.s4,vertical = D.s2).size(size).background(Color.White),contentAlignment = Alignment.Center) {
                image?.let { Image(it.asImageBitmap(),tr(R.string.qr_code),Modifier.fillMaxSize(),filterQuality = androidx.compose.ui.graphics.FilterQuality.None) }
                    ?: if (failed) Text(tr(R.string.qr_error),style = T.body,color = Color.Black,modifier = Modifier.padding(D.s4))
                    else CircularProgressIndicator(color = Color.Black)
            }
            Text(request.url,style = T.caption,color = C.c.text,modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2))
            Row(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2),horizontalArrangement = Arrangement.spacedBy(D.s2)) {
                VeilOutlinedButton(onClick = { copySensitive(context,request.url); app.browser.host?.toast(tr(R.string.ui_copied)) },
                    modifier = Modifier.weight(1f).heightIn(min = D.touch)) { Text(tr(R.string.ui_copy_link)) }
                VeilButton(onClick = {
                    saving = true
                    scope.launch {
                        var bytes: ByteArray? = null
                        try {
                            bytes = withContext(Dispatchers.Default) { QrImage.png(request.url) }
                            app.downloads.saveGeneratedImage(bytes,request.vault)
                            app.browser.host?.toast(tr(R.string.ui_saved))
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { app.browser.host?.toast(tr(R.string.qr_save_failed)) }
                        finally { bytes?.fill(0); saving = false }
                    }
                },enabled = image != null && !saving,modifier = Modifier.weight(1f).heightIn(min = D.touch)) {
                    Text(tr(if (saving) R.string.ui_saving else R.string.qr_save_image))
                }
            }
        }
    }
}

@Composable private fun PanelTitle(title: String,close: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = D.bar).padding(start = D.s4,end = D.s2),verticalAlignment = Alignment.CenterVertically) {
        Text(title,style = T.title,color = C.c.text,modifier = Modifier.weight(1f))
        IconBtn(Icons.Rounded.Close,tr(R.string.ui_close),onClick = close)
    }
}

/** Override only this sheet's window and restore the exact previous value, including system mode. */
@Composable private fun QrBrightness() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(window,lifecycle) {
        val original = window?.attributes?.screenBrightness ?: -1f
        fun set(value: Float) { window?.let { it.attributes = it.attributes.apply { screenBrightness = value } } }
        val observer = LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_RESUME) set(1f)
            else if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) set(original)
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) set(1f)
        onDispose { lifecycle.removeObserver(observer); set(original) }
    }
}
