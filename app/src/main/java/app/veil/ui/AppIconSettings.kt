package app.veil.ui

import app.veil.R
import app.veil.core.tr
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material3.*
import app.veil.ui.theme.VeilTextButton as TextButton
import app.veil.ui.theme.VeilButton as Button
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.core.AppIconPreset
import app.veil.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AppIconSettings(app: AppState) {
    val c = C.c; val scope = rememberCoroutineScope()
    val previewShape = RoundedCornerShape(16.dp)
    var custom by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { custom = withContext(Dispatchers.IO) { app.icons.loadCustom() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        app.pickingAppIcon = false
        if (uri != null) scope.launch {
            busy = true
            try { custom = withContext(Dispatchers.IO) { app.icons.importCustom(uri) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { app.browser.host?.toast(tr(R.string.ui_could_not_read_image)) }
            finally { busy = false }
        }
    }
    fun choose() {
        app.pickingAppIcon = true
        try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        catch (_: Exception) { app.pickingAppIcon = false; app.browser.host?.toast(tr(R.string.ui_could_not_open_photos)) }
    }
    Group {
        AppIconPreset.entries.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = D.s2),horizontalArrangement = Arrangement.spacedBy(D.s2)) {
                row.forEach { preset ->
                    val checked = app.icons.current == preset
                    val image = remember(preset) { app.icons.preview(preset).asImageBitmap() }
                    Column(Modifier.weight(1f).settingTarget(preset.label).clip(RoundedCornerShape(S.card))
                        .selectable(selected = checked,enabled = !applying,role = Role.RadioButton) {
                            applying = true
                            app.scope.launch {
                                try { app.icons.select(preset) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { app.browser.host?.toast(tr(R.string.ui_could_not_change_icon)) }
                                finally { applying = false }
                            }
                        }.padding(D.s4),horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Image(image,null,colorFilter = einkImageFilter(),modifier = Modifier.size(D.tile+D.s4)
                                .clip(previewShape).border(if (checked) 2.dp else D.hairline,if (checked) c.accent else c.line,previewShape))
                            if (checked) Box(Modifier.align(Alignment.TopEnd).offset(x = D.s1,y = -D.s1).size(20.dp)
                                .background(c.accent,CircleShape),contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Check,null,tint = c.onAccent,modifier = Modifier.size(12.dp))
                            }
                        }
                        Text(preset.label,style = if (checked) T.bodyStrong else T.body,color = if (checked) c.accent else c.text,
                            modifier = Modifier.padding(top = D.s2))
                    }
                }
            }
        }
    }
    Group(tr(R.string.ui_custom_home_screen_icon)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s3),verticalAlignment = Alignment.CenterVertically) {
            val image = custom
            if (image != null) Image(image.asImageBitmap(),tr(R.string.ui_custom_icon),colorFilter = einkImageFilter(),modifier = Modifier.size(D.tile+D.s4).clip(previewShape).border(S.stroke,c.line,previewShape))
            else Icon(Icons.Rounded.AddPhotoAlternate,null,tint = c.textDim,modifier = Modifier.size(D.tile))
            Spacer(Modifier.weight(1f))
            TextButton(enabled = !busy,onClick = { choose() }) { Text(if (busy) tr(R.string.ui_loading) else if (image == null) tr(R.string.ui_choose_image) else tr(R.string.ui_change_image)) }
        }
        if (custom != null) Button(enabled = !busy,onClick = {
            runCatching { app.icons.pinCustom() }.onSuccess { if (!it) app.browser.host?.toast(tr(R.string.ui_this_launcher_cannot_add_icons)) }
                .onFailure { app.browser.host?.toast(tr(R.string.ui_could_not_add_home_screen_icon)) }
        },shape = RoundedCornerShape(S.card),modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2).heightIn(min = D.touch)) {
            Text(tr(R.string.ui_add_to_home_screen),style = T.bodyStrong)
        }
    }
}
