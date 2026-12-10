package app.veil.ui

import app.veil.R
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.core.MutableTransitionState
import app.veil.NavEntry
import app.veil.Screen
import app.veil.core.tr
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import app.veil.ui.theme.VeilProgress as CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import app.veil.ui.theme.VeilLinearProgress as LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.rememberGraphicsLayer
import app.veil.ui.theme.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import app.veil.AppState
import app.veil.browser.Tab
import app.veil.ui.theme.C
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.T
import org.mozilla.geckoview.GeckoView
import app.veil.browser.VeilGeckoView

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(app: AppState, onExit: () -> Unit) {
    val c = C.c
    val b = app.browser
    val tab = b.current
    val showHome = tab == null || tab.home || tab.covering && !tab.reader.active
    val imeVisible = WindowInsets.isImeVisible
    val floating = S.current.chrome.floating
    val collapsed = floating && !showHome && tab?.reader?.collapsed == true && !app.editing && !app.readerSettingsOpen && !app.finding && !app.tts.speaking
    val expandedWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() - D.s4*2 }.coerceIn(D.touch,MenuMetrics.maxWidth)
    val chromeWidth by animateDpAsState(if (collapsed) minOf(expandedWidth,240.dp) else expandedWidth,S.current.motion.springSpec())
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { VeilBackdrop(layer) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(tab?.id,tab?.reader?.active) {
        if (tab?.reader?.active != true) {
            app.readerSettingsOpen = false
            app.tts.stop()
        }
    }
    LaunchedEffect(tab?.id,tab?.home) {
        if (app.finding) app.closeFind()
        if (app.tts.owner != tab?.id) app.tts.stop()
        app.zoomOpen = false; app.siteInfoOpen = false
    }
    LaunchedEffect(app.downloads.notice?.id) {
        val task = app.downloads.notice ?: return@LaunchedEffect
        if (snackbar.showSnackbar(tr(R.string.ui_added_to_downloads), tr(R.string.ui_view), duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) app.openDownloads(task.vault)
        if (app.downloads.notice === task) app.downloads.notice = null
    }
    // The keyboard of the address editor must not resize the web page underneath (Gecko would
    // re-layout the page on every animation frame). Only a keyboard opened by the page itself
    // shrinks the page; the flag flips back once the editor's keyboard is fully gone.
    var pageOwnsIme by remember { mutableStateOf(true) }
    val exportProgress = app.downloads.exports.progress
    LaunchedEffect(app.editing,app.finding, imeVisible) {
        if (app.editing || app.finding) pageOwnsIme = false else if (!imeVisible) pageOwnsIme = true
    }

    CompositionLocalProvider(LocalVeilBackdrop provides if (floating && showHome) backdrop else null) {
    Box(Modifier.fillMaxSize().background(c.bg)) {
        Box(Modifier.fillMaxSize().padding(top = if (exportProgress != null) D.touch + D.s1 else 0.dp)) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (b.fullscreen || app.inPip) Modifier else Modifier.statusBarsPadding())
                .then(if (pageOwnsIme || app.finding && !floating) Modifier.imePadding() else Modifier),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                GeckoHost(app)
                if (showHome) Box(Modifier.fillMaxSize().recordVeilBackdrop(if (floating) backdrop else null)) { HomePage(app) }
                tab?.reader?.takeIf { it.transitioning }?.let { ReaderTransition(app,it) }
                if (app.prefs.edgeGestures && !showHome && !b.fullscreen && !app.inPip && !app.finding && !app.editing) {
                    val edgeThreshold = with(LocalDensity.current) { 56.dp.toPx() }
                    if (tab?.canBack == true) {
                        Box(
                            Modifier.align(Alignment.CenterStart).width(16.dp).fillMaxSize()
                                .pointerInput(tab.id, tab.canBack) {
                                    var drag = 0f
                                    detectHorizontalDragGestures(
                                        onDragStart = { drag = 0f },
                                        onDragEnd = { if (drag > edgeThreshold) tab.session.goBack() },
                                    ) { _, amount -> drag += amount }
                                },
                        )
                    }
                    if (tab?.canForward == true) {
                        Box(
                            Modifier.align(Alignment.CenterEnd).width(16.dp).fillMaxSize()
                                .pointerInput(tab.id, tab.canForward) {
                                    var drag = 0f
                                    detectHorizontalDragGestures(
                                        onDragStart = { drag = 0f },
                                        onDragEnd = { if (drag < -edgeThreshold) tab.session.goForward() },
                                    ) { _, amount -> drag += amount }
                                },
                        )
                    }
                }
            }
            if (!floating && !b.fullscreen && !app.inPip && !(imeVisible && pageOwnsIme && !app.finding)) {
                Column(Modifier.background(c.surface).navigationBarsPadding()) {
                    if (app.tts.speaking && tab?.reader?.active == true) TtsBar(app)
                    if (app.finding && !showHome) FindBar(app) else {
                        TranslationBar(app,tab)
                        ProgressLine(tab)
                        BottomBar(app, tab)
                    }
                }
            }
        }

        if (floating && !b.fullscreen && !app.inPip && !(imeVisible && pageOwnsIme && !app.finding)) {
            Box(Modifier.align(Alignment.BottomCenter).then(if (app.finding) Modifier.imePadding() else Modifier).navigationBarsPadding().padding(D.s4)) {
                if (app.finding && !showHome) {
                    CompositionLocalProvider(LocalVeilBackdrop provides null,LocalNativeSheet provides true) {
                        Box(Modifier.width(chromeWidth).clip(RoundedCornerShape(12.dp)).background(nativePageBrush())) { FindBar(app) }
                    }
                } else if (collapsed && tab != null) {
                    GlassSurface(Modifier.width(chromeWidth).heightIn(min = D.touch).semantics { contentDescription = tr(R.string.chrome_expand) }.clickable { tab.reader.expandChrome() },web = true,shape = RoundedCornerShape(100.dp)) {
                        Text(tab.host,style = T.bodyStrong,color = c.text,maxLines = 1,overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.Center).padding(horizontal = D.s6,vertical = D.s3))
                    }
                } else GlassSurface(Modifier.width(chromeWidth),web = !showHome,shape = RoundedCornerShape(100.dp)) {
                    Column {
                        if (app.tts.speaking && tab?.reader?.active == true) TtsBar(app)
                        TranslationBar(app,tab); ProgressLine(tab); BottomBar(app,tab)
                    }
                }
            }
        }
        if (tab?.reader?.active == true) Box(Modifier.align(Alignment.TopStart).statusBarsPadding().fillMaxWidth(tab.reader.progress.coerceIn(0f,1f)).height(2.dp).background(c.accent))

        SniffFloatingButton(app,imeVisible)
        if (app.editing) androidx.compose.runtime.key(app.browser.current?.id) { AddressEditor(app) }
        NavScreens(app, tab)
        if (b.popup != null) UboPanel(app)
        app.translations.tab?.takeIf { it in b.tabs }?.let { TranslationPanel(app,it) }
        b.requests.firstOrNull()?.let { RequestDialog(app, it) }
        if (!app.shield && !app.editing && !app.settingsOpen && !app.menuOpen && !app.tabsOpen &&
            !app.vaultOpen && !app.vaultSetupOpen && !app.unlocking && !app.previewing && app.scan == null &&
            !app.menuEditorOpen && !app.sniffOpen && !app.downloadsOpen && !app.identitySettings && app.identityTab == null &&
            !app.readerSettingsOpen && app.translations.tab == null && b.popup == null && !b.fullscreen &&
            b.current?.vault != true && b.requests.isEmpty()) {
            AutomaticUpdateDialog(app.updater) { app.openSettings(SettingsPage.UPDATE) }
        }
        if (app.unlocking) Box(Modifier.fillMaxSize().background(c.bg), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = c.textDim, strokeWidth = 2.dp, modifier = Modifier.size(D.icon))
        }
        app.previewTask?.let { task -> androidx.compose.runtime.key(task.id) { PreviewScreen(app, task) } }
        app.previewResource?.let { request -> androidx.compose.runtime.key(request.id) { ResourcePreviewScreen(app, request) } }
        SnackbarHost(snackbar, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = D.bar))
        }
        exportProgress?.let { progress ->
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().styleSurface(c.surface,androidx.compose.ui.graphics.RectangleShape,outline = false).statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().height(D.touch).padding(horizontal = D.s4), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr(R.string.ui_exporting), style = T.caption, color = c.text, modifier = Modifier.weight(1f))
                    Text("${(progress * 100).toInt()}%", style = T.caption, color = c.textDim)
                }
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(D.s1), color = c.accent, trackColor = c.pill)
            }
        }
        if (app.shield) Shield(app)
        if (app.einkFlash != 0 && app.prefs.eink) Box(Modifier.fillMaxSize().background(if (app.einkFlash == 1) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White))
    }
    }

    // Back: previews and panels first, then the screen stack (each screen returns to the one it
    // was opened from), then page history, then the tab; on the empty home page, a second back
    // within 2 s exits and wipes everything.
    var lastBack by remember { mutableLongStateOf(0L) }
    BackHandler(enabled = true) {
        when {
            app.previewing && !app.previewMini -> app.closePreview()
            b.popup != null -> b.closePopup()
            app.back() -> Unit
            app.editing -> app.editing = false
            app.finding -> app.closeFind()
            app.returnFromTab() -> Unit
            b.back() -> Unit
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBack < 2000) onExit() else {
                    lastBack = now
                    b.host?.toast(if (app.prefs.keepCookies) tr(R.string.ui_press_back_again_to_exit) else tr(R.string.ui_press_back_again_to_exit_and_clear_all_browsing_data))
                }
            }
        }
    }
}

@Composable
private fun GeckoHost(app: AppState) {
    val bg = C.c.bg.toArgb()
    val b = app.browser
    val binary = S.current.binary
    val contrast = app.prefs.eink && app.prefs.einkContrast
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            VeilGeckoView(ctx).apply {
                setInkDisplay(contrast,binary)
                // No Android autofill: it slows typing and hands form contents to the autofill app.
                setAutofillEnabled(false)
                coverUntilFirstPaint(bg)
                b.attach(this)
            }
        },
        update = {
            it.setInkDisplay(contrast,binary)
            it.importantForAccessibility = if (b.current?.reader?.transitioning == true) android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        },
        onRelease = { b.detach(it) },
    )
}

@Composable
private fun ProgressLine(tab: Tab?) {
    val c = C.c
    val eink = S.current.eink
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (tab != null && tab.loading && !tab.home) {
            Box(
                Modifier
                    .fillMaxWidth((if (eink) ((tab.progress.coerceIn(1,100)+24)/25)*25 else tab.progress.coerceIn(5,100))/100f)
                    .height(2.dp)
                    .background(c.accent),
            )
        } else {
            Box(Modifier.fillMaxWidth().height(D.hairline).background(c.line))
        }
    }
}

@Composable
private fun BottomBar(app: AppState, tab: Tab?) {
    val c = C.c
    val onPage = tab != null && !tab.home
    Row(
        Modifier.fillMaxWidth().height(D.bar).padding(horizontal = D.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Address pill. 8dp side margin + 48dp buttons keep everything on the 4dp grid.
        val swipeThreshold = with(LocalDensity.current) { 56.dp.toPx() }
        BottomAddressSurface(
            Modifier.weight(1f).pointerInput(app.browser.tabs.size, app.browser.currentId,app.prefs.tabSwipe) {
                if (!app.prefs.tabSwipe) return@pointerInput
                var drag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onDragEnd = {
                        if (drag < -swipeThreshold) app.browser.switchAdjacent(1)
                        else if (drag > swipeThreshold) app.browser.switchAdjacent(-1)
                    },
                ) { _, amount -> drag += amount }
            },
            D.touch,
            onClick = { app.editing = true },
        ) {
            val leading = when {
                !onPage -> Icons.Rounded.Search
                tab!!.vault -> Icons.Rounded.Shield
                tab.secure -> Icons.Rounded.Lock
                else -> Icons.Rounded.Warning
            }
            if (onPage) IconBtn(leading,tr(R.string.ui_site_info),{ app.siteInfoOpen = true },tint = if (!tab!!.secure && !tab.vault) c.danger else c.textDim)
            else Icon(leading,null,tint = c.textDim,modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(D.s2))
            Text(
                if (tab?.reader?.active == true) tr(R.string.reader_status,tab.reader.site) else if (onPage) tab!!.title.ifBlank { tab.host } else tr(R.string.ui_search_or_enter_address),
                style = T.body,
                color = if (onPage) c.text else c.textDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onPage) {
                if (tab!!.reader.active) {
                    IconBtn(Icons.Rounded.TextFields,tr(R.string.reader_format),{ app.readerSettingsOpen = true },size = D.touch,tint = c.textDim,text = tr(R.string.reader_format_short))
                } else if (tab.reader.available) {
                    IconBtn(Icons.AutoMirrored.Rounded.MenuBook,tr(R.string.reader_mode),{ tab.reader.toggle() },size = D.touch,tint = c.textDim)
                }
                IconBtn(
                    if (tab.reader.active || tab.loading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                    if (tab.reader.active) tr(R.string.reader_exit) else if (tab.loading) tr(R.string.ui_stop) else tr(R.string.ui_reload),
                    onClick = { if (tab.reader.active) tab.reader.exit() else if (tab.loading) app.browser.stop(tab) else app.browser.reload(tab) },
                    size = D.touch,
                    tint = c.textDim,
                )
            } else {
                Spacer(Modifier.width(D.s3))
            }
        }
        Spacer(Modifier.width(D.s3))
        Row(horizontalArrangement = Arrangement.spacedBy(D.s1), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Rounded.Home, tr(R.string.ui_home), enabled = onPage, onClick = { tab?.let { app.browser.goHome(it) } })
            TabCountButton(app.browser.tabs.count { it.vault == (tab?.vault == true) }) { app.tabsOpen = true }
            Box(contentAlignment = Alignment.Center) {
                if (app.downloads.activeCount > 0) CircularProgressIndicator(progress = { app.downloads.aggregateProgress.coerceAtLeast(0.02f) },
                    color = c.accent, trackColor = androidx.compose.ui.graphics.Color.Transparent, strokeWidth = 1.5.dp,
                    modifier = Modifier.size(D.touch - D.s1))
                IconBtn(Icons.Rounded.MoreHoriz, tr(R.string.ui_menu), onClick = { app.menuOpen = true })
            }
        }
    }
}

@Composable private fun BottomAddressSurface(modifier: Modifier,height: Dp,onClick: () -> Unit,content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(S.control)
    if (S.current.material.glass) GlassSurface(modifier.height(height).clickable(onClick = onClick),
        web = LocalVeilBackdrop.current == null,shape = shape,outline = false,elevation = 0.dp) {
        Row(Modifier.fillMaxSize().padding(start = D.s3),verticalAlignment = Alignment.CenterVertically,content = content)
    } else Row(modifier.height(height).clip(shape).background(C.c.pill).clickable(onClick = onClick).padding(start = D.s3),
        verticalAlignment = Alignment.CenterVertically,content = content)
}

@Composable
private fun TabCountButton(count: Int, onClick: () -> Unit) {
    val c = C.c
    Box(
        Modifier.size(D.touch).clip(RoundedCornerShape(S.card)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(22.dp).border(1.5.dp, c.text, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (count > 99) "∞" else count.toString(),
                style = T.caption.copy(fontSize = T.caption.fontSize * 0.85f),
                color = c.text,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Covers the screen whenever Veil is not in the foreground. */
@Composable
private fun Shield(app: AppState) {
    val c = C.c
    Box(Modifier.fillMaxSize().background(c.bg), contentAlignment = Alignment.Center) {
        val img = app.shieldImage.takeUnless { S.current.eink }
        if (img != null && Build.VERSION.SDK_INT >= 31) {
            Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(32.dp))
            Box(Modifier.fillMaxSize().background(c.bg.copy(alpha = 0.45f)))
        } else {
            NativeStylePage { Box(Modifier.fillMaxSize()) }
        }
        VeilMark(Modifier.size(56.dp))
    }
    DisposableEffect(Unit) { onDispose { app.shieldImage = null } }
}

/**
 * The screens of [AppState.nav], in the order they were opened. Screens in the main window stay
 * composed while covered, so their scroll position and search survive the round trip; only the
 * topmost one is reachable by touch, back and accessibility. A screen that closes keeps showing its
 * own content while it fades, instead of switching to whatever its state has become.
 */
@Composable
private fun NavScreens(app: AppState, tab: Tab?) {
    val live = app.nav.entries.toList()
    val top = live.lastOrNull()
    val topMain = live.lastOrNull { !it.screen.window }
    val fade = S.current.motion.duration(160)
    val memory = remember { NavFadeMemory() }
    // Shrinking a preview to the mini player means going back to the page: sheets close.
    LaunchedEffect(app.previewing && app.previewMini) { if (app.previewing && app.previewMini) app.nav.closeIf { it.window } }
    val shown = memory.reconcile(live)
    shown.forEachIndexed { index, entry ->
        androidx.compose.runtime.key(entry.id) {
            val alive = live.any { it.id == entry.id }
            // Between two pages the switch is immediate: a cross-fade would show both pages' text at once.
            val overPage = shown.subList(0, index).any { !it.screen.window }
            if (entry.screen.window) {
                // Sheets are separate windows and would float above a video drawn in this window.
                if (entry === top && !(app.previewing && !app.previewMini)) WindowScreen(app, entry.screen, tab)
            } else if (!alive && (overPage || fade == 0)) {
                memory.forget(entry.id)
            } else {
                val state = memory.state(entry.id, fade == 0 || overPage)
                if (!alive) state.targetState = false
                AnimatedVisibility(state, enter = fadeIn(androidx.compose.animation.core.tween(fade)),
                    exit = fadeOut(androidx.compose.animation.core.tween(fade))) {
                    val active = alive && entry === topMain
                    val panel = entry.screen == Screen.ReaderSettings
                    Box(Modifier.fillMaxSize()
                        .then(if (active) Modifier else Modifier.clearAndSetSemantics {})
                        // A full-screen page takes every touch, so nothing below it can be tapped through it.
                        .then(if (panel) Modifier else Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })) {
                        MainScreen(app, entry.screen, active)
                    }
                }
                if (!alive && state.isIdle && !state.currentState) memory.forget(entry.id)
            }
        }
    }
}

private class NavFadeMemory {
    private val states = HashMap<Long, MutableTransitionState<Boolean>>()
    private val leaving = LinkedHashMap<Long, Pair<Int, NavEntry>>()
    private var last: List<NavEntry> = emptyList()

    fun reconcile(live: List<NavEntry>): List<NavEntry> {
        last.forEachIndexed { index, entry ->
            if (!entry.screen.window && live.none { it.id == entry.id }) leaving.getOrPut(entry.id) { index to entry }
        }
        last = live
        val merged = live.toMutableList()
        leaving.values.sortedBy { it.first }.forEach { (index, entry) -> merged.add(index.coerceIn(0, merged.size), entry) }
        return merged
    }

    fun state(id: Long, instant: Boolean) = states.getOrPut(id) { MutableTransitionState(instant).apply { targetState = true } }
    fun forget(id: Long) { states.remove(id); leaving.remove(id) }
}

@Composable
private fun WindowScreen(app: AppState, screen: Screen, tab: Tab?) {
    when (screen) {
        Screen.Menu -> MenuSheet(app)
        Screen.Tabs -> TabsSheet(app)
        Screen.Sniff -> SniffSheet(app)
        Screen.SiteInfo -> if (tab != null && !tab.home) SiteInfoSheet(app, tab)
        Screen.Zoom -> if (tab != null) ZoomSheet(app, tab)
        Screen.Identity -> IdentitySheet(app, app.identityTab)
        Screen.VaultSetup -> VaultSetupSheet(app)
        Screen.Scan -> app.scan?.let { request -> androidx.compose.runtime.key(request) { ScannerScreen(app, request) } }
        Screen.Qr -> app.qr?.let { QrSheet(app,it) }
        Screen.Share -> app.share?.let { ShareSheet(app,it) }
        else -> Unit
    }
}

@Composable
private fun MainScreen(app: AppState, screen: Screen, active: Boolean) {
    when (screen) {
        Screen.Downloads -> DownloadsScreen(app)
        Screen.Vault -> VaultScreen(app)
        Screen.MenuEditor -> MenuEditorScreen(app)
        Screen.ReaderSettings -> ReaderSettings(app)
        is Screen.Settings -> SettingsScreen(app, screen.page, active)
        else -> Unit
    }
}
