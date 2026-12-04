package app.veil.ui

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.core.Engine
import app.veil.core.AppLanguage
import app.veil.core.MenuSlot
import app.veil.ui.theme.*
import kotlinx.coroutines.launch

internal data class MenuAction(val icon: ImageVector, val label: String, val enabled: Boolean = true,
    val active: Boolean = false, val danger: Boolean = false, val count: Int = 0, val toggle: Boolean = false, val run: () -> Unit)

internal object MenuMetrics {
    val maxWidth = 640.dp
    val labelLines get() = if (AppLanguage.fontScale <= 1.2f) {
        if (AppLanguage.locale.language == "zh") 1 else 2
    } else if (AppLanguage.locale.language == "zh") 2 else 4
    fun cell(labels: Boolean) = if (labels)
        (kotlin.math.ceil((56+16*AppLanguage.fontScale*labelLines)/4)*4).coerceAtLeast(80f).dp else 56.dp
    fun grid(labels: Boolean, rows: Int) = cell(labels) * rows + D.s2 * (rows - 1).coerceAtLeast(0)
}

@Composable
internal fun menuActions(app: AppState): Map<String,MenuAction> {
    val b = app.browser; val tab = b.current; val onPage = tab != null && !tab.home
    val context = LocalContext.current; val dark = C.c.isDark
    val saved = onPage && tab?.let { if (it.vault) app.vault.contains(it.url) else app.bookmarks.contains(it.url) } == true
    fun done(action: () -> Unit): () -> Unit = { app.menuOpen = false; action() }
    return linkedMapOf(
        "refresh" to MenuAction(Icons.Rounded.Refresh,tr(R.string.ui_reload),onPage,run = done { tab?.let(app.browser::reload) }),
        "forward" to MenuAction(Icons.AutoMirrored.Rounded.ArrowForward,tr(R.string.ui_forward),onPage && tab?.canForward == true,run = done { tab?.session?.goForward() }),
        "bookmark" to MenuAction(if (saved) Icons.Rounded.Star else Icons.Rounded.StarBorder,if (saved) tr(R.string.ui_bookmarked) else tr(R.string.ui_bookmark),onPage,active = saved,run = done {
            tab?.let { t -> if (t.vault) {
                b.host?.toast(if (app.vault.add(t.label,t.url)) tr(R.string.ui_added) else tr(R.string.ui_already_in_the_list))
            } else b.host?.toast(if (app.bookmarks.toggle(t.label,t.url)) tr(R.string.ui_bookmarked_on_home_page) else tr(R.string.ui_bookmark_removed)) }
        }),
        "share" to MenuAction(Icons.Rounded.Share,tr(R.string.ui_share),onPage,run = done { tab?.let { app.showShare(it.url,it.vault) } }),
        "qrcode" to MenuAction(Icons.Rounded.QrCode,tr(R.string.qr_code),onPage,run = { tab?.let { app.showQr(it.url,it.vault) } }),
        "copy_link" to MenuAction(Icons.Rounded.ContentCopy,tr(R.string.ui_copy_link),onPage,run = done { tab?.let { copySensitive(context,it.url); b.host?.toast(tr(R.string.ui_copied)) } }),
        "desktop" to MenuAction(Icons.Rounded.Language,tr(R.string.ui_user_agent),onPage,active = tab?.identity?.id?.let { it != "default" } == true,run = { app.identityTab = tab }),
        "translate" to MenuAction(Icons.Rounded.Translate,tr(R.string.ui_translate),onPage,active = tab?.translation?.translated == true,run = done { app.translations.tab = tab }),
        "find" to MenuAction(Icons.Rounded.FindInPage,tr(R.string.ui_find_in_page),onPage,active = app.finding,run = done { app.startFind() }),
        "zoom" to MenuAction(Icons.Rounded.ZoomIn,tr(R.string.ui_page_zoom),onPage,active = tab?.reader?.zoomPercent != 100,run = { app.zoomOpen = true }),
        "reader" to MenuAction(Icons.AutoMirrored.Rounded.MenuBook,tr(R.string.reader_mode),onPage && tab?.reader?.available == true,active = tab?.reader?.active == true,run = done { tab?.reader?.toggle() }),
        "downloads" to MenuAction(Icons.Rounded.Download,tr(R.string.ui_downloads),count = app.downloads.tasks.count { it.vault == (tab?.vault == true) && it.active },run = { app.openDownloads(tab?.vault == true) }),
        "sniff" to MenuAction(Icons.Rounded.Radar,tr(R.string.ui_sniffer),count = tab?.sniffer?.defaultCount ?: 0,run = { app.openSniffer() }),
        "adblock" to MenuAction(Icons.Rounded.Shield,tr(R.string.ui_ad_blocking),onPage && app.prefs.adblock,run = done { if (!b.openUboPanel()) b.host?.toast(tr(R.string.ui_ad_blocker_is_still_loading)) }),
        "scan" to MenuAction(VeilIcons.Scan,tr(R.string.ui_qr_scanner),run = { app.startScan() }),
        "theme" to MenuAction(if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,if (dark) tr(R.string.ui_light_mode) else tr(R.string.ui_dark_mode),active = dark,run = {
            val theme = if (dark) 1 else 2; app.prefs.theme = theme; app.applyAppearance()
        }),
        "eink" to MenuAction(Icons.Rounded.Contrast,tr(R.string.eink_mode),active = app.prefs.eink,run = {
            app.prefs.eink = !app.prefs.eink; app.prefs.einkPromptSeen = true; app.applyAppearance()
        }),
        "extreme_privacy" to MenuAction(Icons.Rounded.PrivacyTip,tr(R.string.privacy_extreme),active = app.prefs.extremePrivacy,toggle = true,
            run = done { app.setExtremePrivacy(!app.prefs.extremePrivacy) }),
        "autoclear" to MenuAction(Icons.Rounded.AutoDelete,tr(R.string.ui_auto_clear),active = app.prefs.autoClear,run = {
            app.prefs.autoClear = !app.prefs.autoClear; app.downloads.onChanged?.invoke()
            if (!app.prefs.autoClear && app.downloads.activeCount > 0) requestDownloadNotifications(app)
            b.host?.toast(if (app.prefs.autoClear) tr(R.string.ui_auto_clear_seconds_after_leaving ,(app.prefs.autoClearDelay).toString()) else tr(R.string.ui_auto_clear_is_off))
        }),
        "panic" to MenuAction(Icons.Rounded.LocalFireDepartment,tr(R.string.ui_clear_all),danger = true,run = done { app.panic(); b.host?.toast(tr(R.string.ui_all_tabs_closed_and_data_cleared)) }),
        "new_tab" to MenuAction(Icons.Rounded.Add,tr(R.string.ui_new_tab),run = done { b.newTab(vault = tab?.vault == true) }),
        "menu_edit" to MenuAction(Icons.Rounded.DashboardCustomize,tr(R.string.ui_customize_menu),run = { app.openMenuEditor(true) }),
        "collapse" to MenuAction(Icons.Rounded.KeyboardArrowDown,tr(R.string.ui_collapse),run = { app.menuOpen = false }),
        "settings" to MenuAction(Icons.Rounded.Settings,tr(R.string.ui_settings),run = { app.openSettings() }),
        "exit" to MenuAction(Icons.Rounded.PowerSettingsNew,tr(R.string.ui_exit),run = done { b.host?.exitBrowser() }),
    )
}

/** Both surfaces use this geometry; an empty position still occupies an entire cell. */
@Composable
internal fun MenuSlotGrid(ids: List<String?>, labels: Boolean, modifier: Modifier = Modifier, cell: @Composable (Int,String?) -> Unit) {
    Column(modifier.fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(D.s2)) {
        repeat((ids.size + 3) / 4) { row ->
            Row(Modifier.fillMaxWidth().height(MenuMetrics.cell(labels))) {
                repeat(4) { column ->
                    val i = row * 4 + column
                    Box(Modifier.weight(1f).fillMaxHeight()) { cell(i,ids.getOrNull(i)) }
                }
            }
        }
    }
}

@Composable
internal fun MenuTile(item: MenuAction?, labels: Boolean, modifier: Modifier = Modifier, edit: Boolean = false,
    onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null) {
    val c = C.c
    val cardRadius = S.card
    val ink = S.current.eink
    val captionHeight = with(LocalDensity.current) { T.caption.lineHeight.toDp() }
    val inset = if (labels) ((MenuMetrics.cell(true) - D.touch - captionHeight*MenuMetrics.labelLines) / 2).coerceIn(0.dp,D.s1) else D.s1
    val tint = when { ink && item?.active == true -> c.onAccent; item?.danger == true -> c.danger; item?.active == true -> c.accent; else -> c.text }
    Column(modifier.fillMaxWidth().height(MenuMetrics.cell(labels)).clip(RoundedCornerShape(S.card))
        .then(if (onClick != null || onLongClick != null) Modifier.combinedClickable(onClick = { onClick?.invoke() },onLongClick = onLongClick) else Modifier)
        .then(if (edit) Modifier.clearAndSetSemantics { } else Modifier.semantics(mergeDescendants = true) {
            if (item != null) { contentDescription = item.label; if (item.count > 0) stateDescription = tr(R.string.ui_items ,(item.count).toString()) }
            if (item?.toggle == true) {
                role = Role.Switch
                toggleableState = androidx.compose.ui.state.ToggleableState(item.active)
                stateDescription = tr(if (item.active) R.string.ui_on else R.string.ui_off)
            }
            if (!edit && item?.enabled == false) disabled()
        })
        .alpha(if (!edit && item?.enabled == false && !S.current.binary) 0.35f else 1f).padding(top = inset),horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(D.touch),contentAlignment = Alignment.Center) {
            if (item != null) {
                if (S.current.material.glass) GlassSurface(Modifier.matchParentSize(),
                    web = LocalVeilBackdrop.current == null,shape = CircleShape,outline = false,elevation = 2.dp) {}
                else Box(Modifier.matchParentSize().clip(CircleShape).background(if (ink && item.active) c.accent else c.pill))
                Icon(item.icon,null,tint = tint,modifier = Modifier.size(D.icon))
                if (item.count > 0) Text(if (item.count > 99) "99+" else item.count.toString(),style = T.caption,color = c.onAccent,textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.TopEnd).widthIn(min = D.s4).background(c.accent,CircleShape).padding(horizontal = D.s1))
            } else if (edit) Canvas(Modifier.fillMaxSize()) {
                drawRoundRect(c.line,cornerRadius = CornerRadius(cardRadius.toPx()),style = Stroke(D.hairline.toPx(),pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),4.dp.toPx()))))
            }
        }
        if (labels && item != null) {
            Spacer(Modifier.height(inset))
            Text(item.label,style = T.caption.copy(fontWeight = if (ink && item.danger) androidx.compose.ui.text.font.FontWeight.Bold else T.caption.fontWeight,platformStyle = PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center,LineHeightStyle.Trim.Both)),color = c.text,
                maxLines = MenuMetrics.labelLines,overflow = TextOverflow.Ellipsis,textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun CustomMenuSheet(app: AppState) {
    val c = C.c; val layout = app.menu.layout; val actions = menuActions(app); val labels = app.prefs.menuLabels
    val ink = S.current.eink
    val pager = rememberPagerState(initialPage = 0,pageCount = { layout.pages.size })
    val scope = rememberCoroutineScope()
    VeilSheet({ app.menuOpen = false },maxWidth = MenuMetrics.maxWidth) {
        Column(Modifier.fillMaxWidth().weight(1f,fill = false).verticalScroll(rememberScrollState())) {
        HorizontalPager(pager,userScrollEnabled = layout.pages.size > 1,modifier = Modifier.fillMaxWidth().height(MenuMetrics.grid(labels,2))) { page ->
            MenuSlotGrid(layout.pages[page],labels,Modifier.padding(horizontal = D.s4)) { i,id ->
                id?.let { actions[it] }?.let { item -> MenuTile(item,labels,onClick = { if (item.enabled) item.run() },
                    onLongClick = { app.openMenuEditor(true,MenuSlot(page,i)) }) }
            }
        }
        if (layout.pages.size > 1) Box(Modifier.fillMaxWidth().height(D.touch)) {
            Row(Modifier.align(Alignment.Center),verticalAlignment = Alignment.CenterVertically) {
                repeat(layout.pages.size) { page ->
                    Box(Modifier.width(D.s4).height(D.touch).combinedClickable(onClick = { scope.launch { pager.animateScrollToPage(page) } })
                        .semantics { contentDescription = tr(R.string.ui_page_of ,(page + 1).toString(), (layout.pages.size).toString()); selected = page == pager.currentPage },contentAlignment = Alignment.Center) {
                        Box(Modifier.size(D.s1).then(if (ink) Modifier.border(1.dp,c.text,CircleShape) else Modifier)
                            .background(if (page == pager.currentPage) c.accent else if (ink) c.bg else c.line,CircleShape))
                    }
                }
            }
        }
        if (layout.fixed.any { it != null }) MenuSlotGrid(layout.fixed,labels,Modifier.padding(horizontal = D.s4)) { i,id ->
            id?.let { actions[it] }?.let { item -> MenuTile(item,labels,onClick = { if (item.enabled) item.run() },
                onLongClick = { app.openMenuEditor(true,MenuSlot(-1,i)) }) }
        }
        }
    }
}
