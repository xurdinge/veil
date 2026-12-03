package app.veil.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.veil.AppState
import app.veil.R
import app.veil.core.tr
import app.veil.ui.theme.*
import kotlin.math.roundToInt

@Composable internal fun DownloadRulesSettings(app: AppState) {
    val p = app.prefs
    var speed by remember { mutableStateOf(false) }
    val limits = listOf(0,1,2,5,10)
    Group { SwitchRow(tr(R.string.download_wifi_only),p.downloadWifiOnly) { p.downloadWifiOnly = it } }
    Group {
        RuleSlider(tr(R.string.download_simultaneous),p.downloadSimultaneous,1..5) { p.downloadSimultaneous = it }
        RuleSlider(tr(R.string.download_connections),p.downloadConnections,1..8) { p.downloadConnections = it }
        ValueRow(tr(R.string.download_speed_limit),if (p.downloadMegabytes == 0) tr(R.string.download_unlimited) else tr(R.string.download_megabytes,p.downloadMegabytes)) { speed = true }
    }
    if (speed) PickDialog(tr(R.string.download_speed_limit),limits.map { if (it == 0) tr(R.string.download_unlimited) else tr(R.string.download_megabytes,it) },
        limits.indexOf(p.downloadMegabytes).coerceAtLeast(0),{ speed = false }) { p.downloadMegabytes = limits[it] }
}

@Composable private fun RuleSlider(title: String,value: Int,range: IntRange,onChange: (Int) -> Unit) {
    var position by remember(value) { mutableFloatStateOf(value.coerceIn(range).toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = D.s4,vertical = D.s2).settingTarget(title)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            Text(title,style = T.body,color = C.c.text,modifier = Modifier.weight(1f))
            Text(position.roundToInt().toString(),style = T.bodyStrong,color = C.c.textDim)
        }
        VeilSlider(position,{ position = it; onChange(it.roundToInt()) },Modifier.fillMaxWidth().heightIn(min = D.touch).semantics { contentDescription = title },
            valueRange = range.first.toFloat()..range.last.toFloat(),steps = range.last-range.first-1)
    }
}
