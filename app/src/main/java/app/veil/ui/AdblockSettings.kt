package app.veil.ui

import app.veil.browser.SYSTEM_WEBVIEW
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import app.veil.AppState
import app.veil.R
import app.veil.adblock.*
import app.veil.core.*
import app.veil.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

private data class UboGroup(val key: String,val title: Int)
private val uboGroups = listOf(
    UboGroup("user",R.string.ubo_group_user),UboGroup("default",R.string.ubo_group_builtin),
    UboGroup("ads",R.string.ubo_group_ads),UboGroup("privacy",R.string.ubo_group_privacy),
    UboGroup("malware",R.string.ubo_group_malware),UboGroup("multipurpose",R.string.ubo_group_multipurpose),
    UboGroup("cookies",R.string.ubo_group_cookies),UboGroup("social",R.string.ubo_group_social),
    UboGroup("annoyances",R.string.ubo_group_annoyances),UboGroup("regions",R.string.ubo_group_regions),
    UboGroup("unknown",R.string.ubo_group_other),UboGroup("custom",R.string.ubo_group_custom))

@Composable internal fun ColumnScope.AdblockSettings(app: AppState,active: Boolean) {
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<UboSettings?>(null) }
    var update by remember { mutableStateOf(FilterUpdate()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var editor by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf<String?>(null) }
    var interval by remember { mutableStateOf(false) }
    val enabled = app.prefs.adblock
    val available = enabled && UboBridge.connected && !busy && UboBridge.listOverrides.isEmpty() && !UboBridge.compiling
    val listAvailable = enabled && UboBridge.connected && data != null
    val overrides = UboBridge.listOverrides
    val language = AppLanguage.tag
    val locale = AppLanguage.locale
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val dates = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT,locale) }
    val listState = rememberLazyListState()
    val focus = LocalSettingsFocus.current
    val positions = mutableMapOf(R.string.ubo_overview to 0,R.string.ui_block_ads_and_trackers to 0)
    var position = 1+if (error != null) 1 else 0
    data?.let { current ->
        positions[R.string.ubo_filter_lists] = position++
        position++ // Recommended-list switch
        for (group in uboGroups) {
            val count = current.lists.count { if (group.key == "unknown") it.group !in uboGroups.map { g -> g.key } || it.group == "unknown" else it.group == group.key }
            if (count > 0) { position++; if (group.key in expanded) position += count }
        }
        position++ // Add list
        positions[R.string.ubo_custom_rules] = position++
        if (current.rules.elements.isNotEmpty()) position += 1+current.rules.elements.size
        positions[R.string.ubo_trusted_sites] = position++
        position += current.trusted.size
        positions[R.string.ubo_automatic_updates] = position++
    }
    positions[R.string.ubo_advanced] = position
    LaunchedEffect(focus?.token,data?.lists?.size,error) {
        if (data == null || focus == null) return@LaunchedEffect
        positions.entries.firstOrNull { tr(it.key) == focus.label }?.let { listState.scrollToItem(it.value) }
    }
    fun timestamp(time: Long) = if (time <= 0) tr(R.string.ubo_not_updated) else dates.format(Date(time))
    fun receive(reply: JSONObject) {
        data = UboSettings.read(reply); update = data!!.progress; error = null
    }
    fun operate(command: String,args: JSONObject = JSONObject()) {
        if (!available) return
        busy = true; error = null
        scope.launch {
            try { receive(UboBridge.command(command,args)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = uboError(e) }
            finally { busy = false }
        }
    }
    LaunchedEffect(UboBridge.selectionSnapshot) { UboBridge.selectionSnapshot?.let(::receive) }
    LaunchedEffect(UboBridge.selectionError) { UboBridge.selectionError?.let { error = uboError(it) } }
    LaunchedEffect(active,enabled,UboBridge.connected,refresh,language) {
        if (!active || !enabled) return@LaunchedEffect
        if (!UboBridge.connected) { delay(15000); error = R.string.ubo_operation_failed; return@LaunchedEffect }
        busy = true; error = null
        try { receive(UboBridge.command("snapshot")) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = uboError(e) }
        finally { busy = false }
    }
    LaunchedEffect(active,enabled) {
        if (!active || !enabled) return@LaunchedEffect
        UboBridge.events.collect { event ->
            if (event.optString("event") == "progress") update = FilterUpdate.read(event)
            if (event.optString("event") == "changed") refresh++
        }
    }
    // Counters do not need another list read or a full parse of the user's rules.
    LaunchedEffect(active,enabled,UboBridge.connected) {
        if (!active || !enabled || !UboBridge.connected) return@LaunchedEffect
        while (true) {
            delay(10000)
            if (!busy) try {
                val counters = UboBridge.command("stats")
                data = data?.copy(blocked = counters.getLong("blocked"))
                update = FilterUpdate.read(counters.getJSONObject("progress"))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = uboError(e) }
        }
    }
    LazyColumn(Modifier.weight(1f),state = listState,contentPadding = PaddingValues(bottom = D.s6)) {
        item {
            Group(tr(R.string.ubo_overview)) {
                SwitchRow(tr(R.string.ui_block_ads_and_trackers),enabled,enabled = !busy && overrides.isEmpty() && !UboBridge.compiling) {
                    app.prefs.adblock = it; Engine.setAdblock(it)
                    if (!it) { update = FilterUpdate(); error = null }
                }
                Metric(tr(R.string.ubo_blocked_total),data?.blocked?.let(numbers::format) ?: "—")
                Metric(tr(R.string.ubo_last_update),data?.lastUpdate?.let(::timestamp) ?: "—")
                if (busy || overrides.isNotEmpty() || UboBridge.compiling || enabled && !UboBridge.connected && error == null) VeilLinearProgress(Modifier.fillMaxWidth().padding(horizontal = D.s4))
                if (update.updating || update.failed > 0) Column(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2)) {
                    Text(if (update.failed > 0) tr(R.string.ubo_update_failed,update.failed) else tr(R.string.ubo_update_progress,update.done,update.total),
                        style = T.caption,color = if (update.failed > 0) C.c.danger else C.c.textDim)
                    if (update.updating) {
                        Spacer(Modifier.height(D.s2))
                        if (update.total > 0) VeilLinearProgress(progress = { update.fraction },modifier = Modifier.fillMaxWidth())
                        else VeilLinearProgress(Modifier.fillMaxWidth())
                    }
                }
                VeilButton(onClick = { operate("update") },enabled = available && !update.updating,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2).heightIn(min = D.touch)) { Text(tr(R.string.ubo_update_now),style = T.bodyStrong) }
            }
        }
        error?.let { id -> item { Group { ListRow(tr(id),titleColor = C.c.danger,onClick = { refresh++ },
            trailing = { Text(tr(R.string.ui_retry),color = C.c.accent) }) } } }
        if (data != null) {
            item { Box(Modifier.settingTarget(tr(R.string.ubo_filter_lists))) { SectionLabel(tr(R.string.ubo_filter_lists)) } }
            item {
                val defaults = data!!.lists.filter { it.key in data!!.defaults }
                Group {
                    SwitchRow(tr(R.string.ubo_default_lists),defaults.isNotEmpty() && defaults.all { overrides[it.key] ?: it.enabled },
                        enabled = listAvailable && defaults.isNotEmpty()) { checked ->
                        UboBridge.selectLists(defaults.associate { it.key to checked })
                    }
                }
            }
            for (group in uboGroups) {
                val lists = data!!.lists.filter { if (group.key == "unknown") it.group !in uboGroups.map { g -> g.key } || it.group == "unknown" else it.group == group.key }
                if (lists.isEmpty()) continue
                item(key = "group:${group.key}") {
                    Group {
                        ListRow(tr(group.title),onClick = { expanded = if (group.key in expanded) expanded-group.key else expanded+group.key },
                            trailing = { Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(tr(R.string.ubo_list_selection,lists.count { overrides[it.key] ?: it.enabled },lists.size),style = T.caption,color = C.c.textDim)
                                Icon(if (group.key in expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,tint = C.c.textDim,modifier = Modifier.size(D.icon))
                            } })
                    }
                }
                if (group.key in expanded) items(lists.sortedBy { it.title },key = { "list:${it.key}" }) { list ->
                    val title = if (list.key == "user-filters") tr(R.string.ubo_group_user) else list.title
                    val checked = overrides[list.key] ?: list.enabled
                    Group {
                        ListRow(title,
                            caption = tr(R.string.ubo_list_details,if (list.count < 0) "—" else numbers.format(list.count),timestamp(list.updated)),
                            onClick = if (listAvailable) ({ UboBridge.selectLists(mapOf(list.key to !checked)) }) else null,
                            trailing = { UboSwitch(checked,tr(R.string.ubo_toggle_list,title),listAvailable) {
                                UboBridge.selectLists(mapOf(list.key to it))
                            } })
                        if (list.custom) ListRow(tr(R.string.ui_delete),titleColor = C.c.danger,onClick = if (available) ({ operate("removeList",JSONObject().put("key",list.key)) }) else null)
                    }
                }
            }
            item { Group { ListRow(tr(R.string.ubo_add_list),onClick = if (available) ({ form = "list" }) else null,
                trailing = { Icon(Icons.Rounded.Add,null,tint = C.c.accent,modifier = Modifier.size(D.icon)) }) } }
            item { Group(tr(R.string.ubo_custom_rules)) {
                ListRow(tr(R.string.ubo_edit_rules),onClick = if (available) ({ editor = true }) else null,
                    trailing = { Icon(Icons.Rounded.Edit,null,tint = C.c.accent,modifier = Modifier.size(D.icon)) })
            } }
            if (data!!.rules.elements.isNotEmpty()) {
                item { SectionLabel(tr(R.string.ubo_blocked_elements)) }
                items(data!!.rules.elements,key = { "element:${it.line}" }) { element ->
                    Group { ListRow(element.rule,trailing = { IconBtn(Icons.Rounded.DeleteOutline,tr(R.string.ubo_remove_element,element.rule),
                        enabled = available,onClick = { operate("removeElement",JSONObject().put("line",element.line).put("rule",element.rule).put("expected",data!!.rules.revision)) }) }) }
                }
            }
            item { Group(tr(R.string.ubo_trusted_sites)) {
                ListRow(tr(R.string.ubo_add_site),onClick = if (available) ({ form = "site" }) else null,
                    trailing = { Icon(Icons.Rounded.Add,null,tint = C.c.accent,modifier = Modifier.size(D.icon)) })
            } }
            items(data!!.trusted,key = { "trust:$it" }) { site -> Group {
                ListRow(site,trailing = { IconBtn(Icons.Rounded.DeleteOutline,tr(R.string.ubo_remove_site,site),enabled = available,
                    onClick = { operate("trust",JSONObject().put("site",site).put("remove",true)) }) })
            } }
            item { Group(tr(R.string.ubo_automatic_updates)) {
                SwitchRow(tr(R.string.ubo_auto_update),data!!.autoUpdate,enabled = available) { operate("automatic",JSONObject().put("enabled",it)) }
                if (data!!.autoUpdate) ValueRow(tr(R.string.ubo_update_interval),tr(R.string.ubo_interval_hours,data!!.interval)) {
                    if (available && !data!!.intervalLocked) interval = true
                }
            } }
        }
        if (!SYSTEM_WEBVIEW) item { Group(tr(R.string.ubo_advanced)) { ListRow(tr(R.string.ubo_open_dashboard),onClick = { app.openUboDashboard() }) } }
    }
    if (interval) {
        val values = listOf(1,6,12,24,72,168)
        PickDialog(tr(R.string.ubo_update_interval),values.map { tr(R.string.ubo_interval_hours,it) },values.indexOf(data?.interval).coerceAtLeast(0),{ interval = false }) {
            operate("interval",JSONObject().put("hours",values[it]))
        }
    }
    form?.let { kind -> UboAddDialog(kind,{ form = null }) { value ->
        val reply = UboBridge.command(if (kind == "list") "importList" else "trust",JSONObject().put(if (kind == "list") "url" else "site",value))
        receive(reply)
    } }
    if (editor && data != null) UboRulesEditor(data!!.rules,{ editor = false }) { receive(it) }
}

@Composable private fun Metric(label: String,value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2),horizontalArrangement = Arrangement.spacedBy(D.s3),verticalAlignment = Alignment.CenterVertically) {
        Text(label,style = T.body,color = C.c.text,modifier = Modifier.weight(1f))
        Text(value,style = T.caption,color = C.c.textDim)
    }
}

@Composable private fun UboSwitch(checked: Boolean,label: String,enabled: Boolean,onChange: (Boolean) -> Unit) {
    VeilSwitch(checked,onChange,Modifier.semantics { contentDescription = label },enabled = enabled,colors = SwitchDefaults.colors(
        checkedThumbColor = if (S.current.material.glass) Color.White else C.c.onAccent,checkedTrackColor = S.current.controls.switchColor,
        uncheckedThumbColor = C.c.textDim,uncheckedTrackColor = C.c.pill,uncheckedBorderColor = C.c.line))
}

internal fun uboError(e: Exception): Int = when ((e as? UboBridge.Failure)?.code) {
    "conflict" -> R.string.ubo_rules_conflict
    "url" -> R.string.ubo_invalid_list_url
    "site" -> R.string.ubo_invalid_site
    "size" -> R.string.ubo_rules_too_large
    else -> R.string.ubo_operation_failed
}

@Composable private fun UboAddDialog(kind: String,onClose: () -> Unit,onAdd: suspend (String) -> Unit) {
    var value by remember { mutableStateOf("") }; var error by remember { mutableStateOf<Int?>(null) }; var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    VeilAlertDialog(onDismissRequest = { if (!busy) onClose() },title = { Text(tr(if (kind == "list") R.string.ubo_add_list else R.string.ubo_add_site),style = T.title) },
        text = { Column {
            FieldBox { PrivateField(value,{ value = it; error = null },Modifier.fillMaxWidth().heightIn(min = D.touch),hint = tr(if (kind == "list") R.string.ubo_list_url else R.string.ubo_website),kind = FieldKind.Url) }
            if (busy) VeilLinearProgress(Modifier.fillMaxWidth())
            error?.let { Text(tr(it),style = T.caption,color = C.c.danger) }
        } },
        confirmButton = { VeilTextButton(enabled = !busy && value.isNotBlank(),onClick = { busy = true; scope.launch {
            try { onAdd(value.trim()); onClose() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = uboError(e) }
            finally { busy = false }
        } }) { Text(tr(R.string.ui_add)) } },
        dismissButton = { VeilTextButton(enabled = !busy,onClick = onClose) { Text(tr(R.string.ui_cancel)) } })
}

@Composable private fun UboRulesEditor(initial: FilterRules,onClose: () -> Unit,onSaved: (JSONObject) -> Unit) {
    var content by remember { mutableStateOf(initial.content) }
    var revision by remember { mutableStateOf(initial.revision) }
    var invalid by remember { mutableStateOf(emptyList<Int>()) }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val label = tr(R.string.ubo_edit_rules)
    val density = LocalDensity.current
    val height = with(density) { LocalWindowInfo.current.containerSize.height.toDp()-WindowInsets.ime.getBottom(this).toDp() }
    val editorHeight = (height*.38f).coerceIn(80.dp,320.dp)
    VeilSheet(onClose) {
        Text(tr(R.string.ubo_custom_rules),style = T.title,color = C.c.text,modifier = Modifier.padding(D.s4))
        Box(Modifier.padding(horizontal = D.s4).fillMaxWidth().height(editorHeight)
            .styleSurface(C.c.pill,RoundedCornerShape(D.s3),outline = S.current.eink).padding(D.s3)) {
            RulesField(content,{ content = it; invalid = emptyList(); error = null },label,!busy,
                Modifier.fillMaxSize())
        }
        if (invalid.isNotEmpty()) Text(tr(R.string.ubo_invalid_rules,invalid.take(20).joinToString(", ")),style = T.caption,color = C.c.danger,modifier = Modifier.padding(D.s4))
        error?.let { Text(tr(it),style = T.caption,color = C.c.danger,modifier = Modifier.padding(D.s4)) }
        if (busy) VeilLinearProgress(Modifier.fillMaxWidth().padding(horizontal = D.s4))
        Row(Modifier.fillMaxWidth().padding(D.s4),horizontalArrangement = Arrangement.spacedBy(D.s3)) {
            VeilTextButton(enabled = !busy,onClick = { busy = true; scope.launch {
                try { val reply = UboBridge.command("snapshot"); val current = UboSettings.read(reply).rules
                    content = current.content; revision = current.revision; invalid = emptyList(); error = null; onSaved(reply)
                } catch (e: CancellationException) { throw e } catch (e: Exception) { error = uboError(e) } finally { busy = false }
            } }) { Text(tr(R.string.ubo_reload_rules)) }
            VeilButton(enabled = !busy,onClick = { busy = true; scope.launch {
                try { val reply = UboBridge.command("saveRules",JSONObject().put("content",content).put("expected",revision))
                    val failures = reply.optJSONArray("validation")
                    if (failures != null) invalid = (0 until failures.length()).map(failures::getInt)
                    else { onSaved(reply); onClose() }
                } catch (e: CancellationException) { throw e } catch (e: Exception) { error = uboError(e) } finally { busy = false }
            } },modifier = Modifier.weight(1f).heightIn(min = D.touch)) { Text(tr(R.string.ui_save),style = T.bodyStrong) }
        }
    }
}

/** Platform editor retains Veil's private IME flags and disables saved state/autofill. */
@Composable private fun RulesField(value: String,onChange: (String) -> Unit,label: String,enabled: Boolean,modifier: Modifier) {
    val change by rememberUpdatedState(onChange)
    val c = C.c; val textSize = T.body.fontSize.value
    val host = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) { onDispose { hideKeyboard(host) } }
    AndroidView(modifier = modifier,factory = { context -> EditText(context).apply {
        background = null; setPadding(0,0,0,0); gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        typeface = android.graphics.Typeface.MONOSPACE; minLines = 6
        isSaveEnabled = false; isSaveFromParentEnabled = false; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        filters = arrayOf(android.text.InputFilter.LengthFilter(2*1024*1024))
        setText(value); doAfterTextChanged { change(it?.toString().orEmpty()) }
    } },update = { field ->
        field.contentDescription = label; field.isEnabled = enabled; field.textSize = textSize
        field.setTextColor(c.text.toArgb()); field.setHintTextColor(c.textDim.toArgb())
        if (field.text.toString() != value) { field.setText(value); field.setSelection(value.length) }
    })
}
