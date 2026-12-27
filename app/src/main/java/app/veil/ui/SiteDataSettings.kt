package app.veil.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.veil.AppState
import app.veil.R
import app.veil.browser.UiRequest
import app.veil.core.*
import app.veil.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun ColumnScope.SiteDataSettings(app: AppState,active: Boolean) {
    val retained = LoginSites.read(app.prefs.loginSites)
    var sites by remember { mutableStateOf(emptyList<Engine.StoredSite>()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _,event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) refresh++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(active,refresh) {
        if (active) {
            loading = true; error = null
            try { Engine.awaitSiteClearing(); sites = Engine.storedSites() }
            catch (e: CancellationException) { throw e }
            catch (_: SiteStorage.Incompatible) { error = R.string.site_storage_incompatible; sites = emptyList() }
            catch (_: Exception) { error = R.string.site_data_load_failed }
            finally { loading = false }
        }
    }
    fun clear(selected: List<Engine.StoredSite>) {
        if (selected.isEmpty() || loading) return
        app.browser.requests += UiRequest.Message(app.browser.nextId(),tr(R.string.site_data_clear),
            if (selected.size == 1) tr(R.string.site_data_clear_one,selected.single().site) else tr(R.string.site_data_clear_many,selected.size),
            confirm = tr(R.string.ui_clear),cancel = tr(R.string.ui_cancel),danger = true) { yes ->
            if (yes) scope.launch {
                loading = true; error = null
                try { Engine.clearStoredSites(selected.map { it.site }); refresh++ }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = R.string.site_data_clear_failed }
                finally { loading = false }
            }
        }
    }
    val visible = sites.filter { it.site.contains(query.trim(),ignoreCase = true) }
    val threshold = with(LocalDensity.current) { D.touch.toPx() }
    val clearLabel = tr(R.string.site_data_clear)
    LazyColumn(Modifier.weight(1f),contentPadding = PaddingValues(bottom = D.s2)) {
        item {
            Group {
                SwitchRow(tr(R.string.site_data_clear_on_leave),app.prefs.clearUnretainedOnLeave,
                    enabled = !app.prefs.extremePrivacy && app.prefs.cookieMode != CookieMode.ALL) { app.prefs.clearUnretainedOnLeave = it }
                Box(Modifier.padding(D.s4)) { FieldBox {
                    PrivateField(query,{ query = it },Modifier.fillMaxWidth().heightIn(min = D.touch),hint = tr(R.string.site_data_search))
                } }
                ListRow(tr(R.string.site_data_clear_unretained),titleColor = C.c.danger,centered = true,
                    onClick = { clear(sites.filter { it.site !in retained }) })
            }
        }
        if (loading) item { VeilLinearProgress(Modifier.fillMaxWidth().padding(horizontal = D.s4)) }
        error?.let { id -> item { Group { ListRow(tr(id),onClick = { refresh++ },trailing = { Text(tr(R.string.ui_retry),color = C.c.accent) }) } } }
        if (visible.isEmpty() && !loading && error == null) item {
            Text(tr(R.string.site_data_empty),style = T.body,color = C.c.textDim,modifier = Modifier.padding(D.s4))
        }
        items(visible,key = { it.site }) { site ->
            val requestClear by rememberUpdatedState({ clear(listOf(site)) })
            Group {
                Row(Modifier.fillMaxWidth().semantics {
                    customActions = listOf(CustomAccessibilityAction(clearLabel) { requestClear(); true })
                }.combinedClickable(onClick = {},onLongClick = { requestClear() })
                    .pointerInput(site.site,threshold) {
                        var distance = 0f
                        detectHorizontalDragGestures(onDragStart = { distance = 0f },onDragEnd = { if (distance < -threshold) requestClear() },
                            onHorizontalDrag = { change,amount -> distance += amount; change.consume() })
                    }.padding(start = D.s4,end = D.s2,top = D.s2,bottom = D.s2),
                    verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(D.s3)) {
                    LetterTile(site.site)
                    Column(Modifier.weight(1f)) {
                        Text(site.site,style = T.body,color = C.c.text,maxLines = 2,overflow = TextOverflow.Ellipsis)
                        Text(tr(R.string.site_data_usage,site.cookies,fileSize(site.bytes)),style = T.caption,color = C.c.textDim)
                    }
                    VeilSwitch(site.site in retained,{ keep ->
                        if (!keep || retained.size < LoginSites.MAX_SITES) LoginSites.set(app.prefs,site.site,keep)
                    },Modifier.semantics { contentDescription = tr(R.string.site_data_keep,site.site) },enabled = !app.prefs.extremePrivacy && app.prefs.cookieMode != CookieMode.NONE,colors = SwitchDefaults.colors(
                        checkedThumbColor = if (S.current.material.glass) Color.White else C.c.onAccent,
                        checkedTrackColor = S.current.controls.switchColor,uncheckedThumbColor = C.c.textDim,
                        uncheckedTrackColor = C.c.pill,uncheckedBorderColor = C.c.line))
                }
            }
        }
    }
    Group { ListRow(tr(R.string.site_data_clear_all),titleColor = C.c.danger,centered = true,onClick = { clear(sites) }) }
}
