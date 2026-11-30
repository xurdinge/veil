package app.veil.ui

import app.veil.ui.theme.VeilTextButton as TextButton

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.LocalTextStyle
import app.veil.AppState
import app.veil.BuildConfig
import app.veil.browser.UiRequest
import app.veil.browser.BrowserIdentity
import app.veil.core.Engine
import app.veil.core.Search
import app.veil.core.SearchEngine
import androidx.compose.material.icons.rounded.Edit
import app.veil.ui.theme.C
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.T
import app.veil.ui.theme.*

private val AUTO_CLEAR_DELAYS = listOf(3, 5)
private val THEMES get() = listOf(tr(R.string.ui_follow_system), tr(R.string.ui_light), tr(R.string.ui_dark))

@Composable
fun TopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = D.bar).padding(horizontal = D.s1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.ui_back), onClick = onBack)
        Text(title, style = T.title, color = C.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = D.s1))
        actions()
    }
}

/** Settings cards share the same spacing, with a title only when it adds a distinction. */
@Composable
internal fun Group(title: String? = null, rows: @Composable () -> Unit) {
    val c = C.c
    if (title != null) Text(
        title, style = T.caption, color = c.textDim,
        modifier = Modifier.settingTarget(title).padding(start = D.s4 * 2, end = D.s4, top = D.s6, bottom = D.s2),
    )
    else Spacer(Modifier.height(D.s4))
    GlassSurface(Modifier.padding(horizontal = D.s4).fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(vertical = D.s1),verticalArrangement = Arrangement.spacedBy(D.s2)) { rows() }
    }
}

/** Title on the left, current value and a chevron on the right. */
@Composable
internal fun ValueRow(title: String, value: String, chevron: Boolean = true, onClick: () -> Unit) {
    val c = C.c
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val rowStyle = LocalTextStyle.current.merge(T.body)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val textWidth = with(density) { (measurer.measure(title,rowStyle).size.width+measurer.measure(value,rowStyle).size.width).toDp() }
    if (value.isNotEmpty() && density.fontScale > 1.2f && textWidth+D.s4*4+D.icon > maxWidth) {
        ListRow(title,caption = value,onClick = onClick,trailing = {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint = if (chevron) c.textDim else Color.Transparent,
                modifier = Modifier.size(20.dp))
        })
        return@BoxWithConstraints
    }
    val valueWidth = maxWidth / 2
    ListRow(title, onClick = onClick, trailing = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (value.isNotEmpty()) Text(value, style = T.body, color = c.textDim, maxLines = 1,
                overflow = TextOverflow.Ellipsis,modifier = Modifier.widthIn(max = valueWidth))
            // Rows without a chevron keep its space so all values line up.
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
                tint = if (chevron) c.textDim else Color.Transparent,
                modifier = Modifier.padding(start = D.s1).size(20.dp),
            )
        }
    })
    }
}

@Composable
internal fun PickDialog(title: String, options: List<String>, selected: Int, onClose: () -> Unit, onPick: (Int) -> Unit) {
    val c = C.c
    VeilSheet(onClose) {
        Text(title, style = T.title, color = c.text, modifier = Modifier.padding(horizontal = D.s4, vertical = D.s3))
        Column(Modifier.fillMaxWidth().weight(1f,fill = false).verticalScroll(rememberScrollState())) {
        options.forEachIndexed { i, label ->
            ListRow(label, onClick = {
                onPick(i)
                onClose()
            }, trailing = {
                if (i == selected) Icon(Icons.Rounded.Check, null, tint = c.accent, modifier = Modifier.size(D.icon))
            })
        }
        }
    }
}

@Composable
internal fun EngineDialog(app: AppState, onClose: () -> Unit, onEdit: (SearchEngine?) -> Unit) {
    val c = C.c
    val p = app.prefs
    VeilSheet(onClose) {
        Text(tr(R.string.ui_search_engine), style = T.title, color = c.text, modifier = Modifier.padding(horizontal = D.s4, vertical = D.s3))
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            Search.all(p).forEach { e ->
                ListRow(
                    e.name,
                    caption = if (e.custom) e.template else null,
                    onClick = {
                        p.engineId = e.id
                        onClose()
                    },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (e.id == p.engineId) Icon(Icons.Rounded.Check, null, tint = c.accent, modifier = Modifier.size(D.icon))
                            if (e.custom) {
                                IconBtn(Icons.Rounded.Edit, tr(R.string.ui_edit), onClick = { onEdit(e) }, tint = c.textDim)
                                IconBtn(Icons.Rounded.Close, tr(R.string.ui_delete), onClick = { Search.removeCustom(p, e.id) }, tint = c.textDim)
                            }
                        }
                    },
                )
            }
        }
        Text(
            tr(R.string.ui_add_custom_search_engine), style = T.bodyStrong, color = c.accent,
            modifier = Modifier.fillMaxWidth().clickable { onEdit(null) }.padding(horizontal = D.s4, vertical = D.s4),
        )
    }
}

@Composable
internal fun EngineForm(app: AppState, engine: SearchEngine, onClose: () -> Unit) {
    val c = C.c
    val adding = engine.id.isEmpty()
    var name by remember { mutableStateOf(engine.name) }
    var template by remember { mutableStateOf(engine.template) }
    var error by remember { mutableStateOf<String?>(null) }
    VeilAlertDialog(
        onDismissRequest = onClose,
        containerColor = c.surface,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(S.control),
        title = { Text(if (adding) tr(R.string.ui_add_search_engine) else tr(R.string.ui_edit_search_engine), style = T.title, color = c.text) },
        text = { StyleDialogWindow();
            Column {
                FieldBox { PrivateField(name, { name = it }, Modifier.fillMaxWidth(), hint = tr(R.string.ui_name), autoFocus = true) }
                Spacer(Modifier.height(D.s2))
                FieldBox { PrivateField(template, { template = it }, Modifier.fillMaxWidth(), hint = "https://example.com/search?q=%s", kind = FieldKind.Url) }
                error?.let {
                    Spacer(Modifier.height(D.s2))
                    Text(it, style = T.caption, color = c.danger)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = if (adding) Search.addCustom(app.prefs, name, template)
                else Search.updateCustom(app.prefs, engine.id, name, template)
                if (error == null) onClose()
            }) { Text(if (adding) tr(R.string.ui_add) else tr(R.string.ui_save), style = T.bodyStrong, color = c.accent) }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text(tr(R.string.ui_cancel), style = T.bodyStrong, color = c.textDim) }
        },
    )
}
