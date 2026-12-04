package app.veil.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.R
import app.veil.browser.Tab
import app.veil.core.tr
import app.veil.core.CookieMode
import app.veil.core.LoginSites
import app.veil.ui.theme.*

@Composable
internal fun SiteInfoSheet(app: AppState, tab: Tab) {
    val c = C.c
    val b = app.browser
    VeilSheet({ app.siteInfoOpen = false }) {
        Column(Modifier.fillMaxWidth().weight(1f,false).verticalScroll(rememberScrollState()).padding(bottom = D.s4)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = D.s4, vertical = D.s3), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (tab.vault) Icons.Rounded.Shield else if (tab.secure) Icons.Rounded.Lock else Icons.Rounded.Warning,
                    null,
                    tint = if (!tab.secure && !tab.vault) c.danger else c.accent,
                    modifier = Modifier.size(D.icon),
                )
                Spacer(Modifier.width(D.s3))
                Column(Modifier.weight(1f)) {
                    Text(tab.host.ifBlank { tab.label }, style = T.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (tab.secure) tr(R.string.ui_connection_secure) else tr(R.string.ui_connection_not_secure),
                        style = T.caption,
                        color = if (tab.secure) c.textDim else c.danger,
                    )
                }
            }
            Group {
                if (!tab.vault) LoginSites.normalize(tab.url)?.let { site ->
                    SwitchRow(tr(R.string.cookies_stay_signed_in),site in LoginSites.read(app.prefs.loginSites),enabled = !app.prefs.extremePrivacy && app.prefs.cookieMode != CookieMode.NONE) { keep ->
                        try { LoginSites.set(app.prefs,site,keep) }
                        catch (_: IllegalArgumentException) { b.host?.toast(tr(R.string.login_site_invalid)) }
                    }
                }
                SwitchRow(tr(R.string.ui_javascript), !tab.jsDisabled) { b.toggleTabJs(tab) }
                SwitchRow(tr(R.string.ui_allow_audible_autoplay), tab.allowAudibleAutoplay) { b.toggleTabAutoplay(tab) }
                ValueRow(tr(R.string.ui_user_agent), tab.identity.label) { app.identityTab = tab }
                ValueRow(tr(R.string.ui_page_zoom), "${tab.reader.zoomPercent}%") { app.zoomOpen = true }
                ValueRow(tr(R.string.ui_ad_blocking), if (app.prefs.adblock) tr(R.string.ui_on) else tr(R.string.ui_off)) {
                    app.siteInfoOpen = false
                    if (!b.openUboPanel()) b.host?.toast(tr(R.string.ui_ad_blocker_is_still_loading))
                }
            }
        }
    }
}

@Composable
internal fun TtsBar(app: AppState) {
    val c = C.c
    val tts = app.tts
    Row(
        Modifier.fillMaxWidth().heightIn(min = D.bar).padding(horizontal = D.s3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.VolumeUp, null, tint = c.accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(D.s2))
        Text(tr(R.string.ui_read_aloud), style = T.bodyStrong, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        VeilTextButton(onClick = { tts.cycleRate() }, modifier = Modifier.heightIn(min = D.touch)) {
            Text(tr(R.string.ui_rate_x, tts.rate.toString()), style = T.bodyStrong, color = c.accent)
        }
        IconBtn(if (tts.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (tts.paused) tr(R.string.ui_resume) else tr(R.string.ui_pause), onClick = { tts.togglePause() })
        IconBtn(Icons.Rounded.Stop, tr(R.string.ui_stop), onClick = { tts.stop() })
    }
}

@Composable
internal fun ZoomSheet(app: AppState, tab: Tab) {
    val c = C.c
    val z = tab.reader.zoomPercent
    VeilSheet({ app.zoomOpen = false }) {
        Column(Modifier.fillMaxWidth().weight(1f,false).verticalScroll(rememberScrollState()).padding(horizontal = D.s4, vertical = D.s3), verticalArrangement = Arrangement.spacedBy(D.s3)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.ui_page_zoom), style = T.title, color = c.text, modifier = Modifier.weight(1f))
                Text("$z%", style = T.bodyStrong, color = c.accent)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(D.s2), verticalAlignment = Alignment.CenterVertically) {
                VeilTextButton(onClick = { tab.reader.setZoom(z - 10) }, enabled = z > 50, modifier = Modifier.weight(1f).heightIn(min = D.touch)) {
                    Text("-10%", style = T.bodyStrong)
                }
                VeilTextButton(onClick = { tab.reader.setZoom(100) }, enabled = z != 100, modifier = Modifier.weight(1f).heightIn(min = D.touch)) {
                    Text("100%", style = T.bodyStrong)
                }
                VeilTextButton(onClick = { tab.reader.setZoom(z + 10) }, enabled = z < 200, modifier = Modifier.weight(1f).heightIn(min = D.touch)) {
                    Text("+10%", style = T.bodyStrong)
                }
            }
            ListRow(tr(R.string.ui_set_as_default), onClick = {
                app.prefs.pageZoom = z
                app.zoomOpen = false
                app.browser.host?.toast(tr(R.string.ui_saved))
            })
        }
    }
}

@Composable
internal fun FindBar(app: AppState) {
    val c = C.c
    Row(
        Modifier.fillMaxWidth().heightIn(min = D.bar).padding(horizontal = D.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).background(c.pill,RoundedCornerShape(8.dp))
            .then(if (S.current.eink) Modifier.border(S.stroke,c.text,RoundedCornerShape(8.dp)) else Modifier)) {
            PrivateField(
                app.findQuery,
                { app.updateFind(it) },
                modifier = Modifier.fillMaxWidth().height(D.touch).padding(horizontal = D.s2),
                hint = tr(R.string.ui_find_in_page),
                onAction = { app.stepFind(false) }, autoFocus = true,
            )
        }
        Text(
            if (app.findQuery.isEmpty()) "" else "${app.findCurrent}/${app.findTotal}",
            style = T.caption,
            color = c.textDim,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(min = 36.dp).padding(horizontal = D.s1),
        )
        IconBtn(Icons.Rounded.KeyboardArrowUp, tr(R.string.ui_find_previous), enabled = app.findTotal > 0, onClick = { app.stepFind(true) })
        IconBtn(Icons.Rounded.KeyboardArrowDown, tr(R.string.ui_find_next), enabled = app.findTotal > 0, onClick = { app.stepFind(false) })
        IconBtn(Icons.Rounded.Close, tr(R.string.ui_close), onClick = { app.closeFind() })
    }
}
