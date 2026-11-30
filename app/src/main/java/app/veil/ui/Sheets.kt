package app.veil.ui

import app.veil.R
import app.veil.core.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoDelete
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.SecureFlagPolicy
import app.veil.AppState
import app.veil.browser.Tab
import app.veil.core.Engine
import app.veil.ui.theme.C
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.T
import app.veil.ui.theme.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import org.mozilla.geckoview.GeckoView
import app.veil.browser.VeilGeckoView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VeilSheet(
    onDismiss: () -> Unit,
    skipPartial: Boolean = true,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    maxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = C.c
    if (S.current.eink) {
        val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        Dialog(onDismissRequest = onDismiss,properties = DialogProperties(securePolicy = securePolicy,usePlatformDefaultWidth = false,decorFitsSystemWindows = false)) {
            StyleDialogWindow()
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect { window?.setDimAmount(0f); window?.setWindowAnimations(0) }
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() },indication = null,onClick = onDismiss))
                Column(Modifier.align(Alignment.BottomCenter).widthIn(max = maxWidth).fillMaxWidth().heightIn(max = height-D.touch)
                    .background(c.surface).border(1.5.dp,c.text).clickable(interactionSource = remember { MutableInteractionSource() },indication = null) {}
                    .navigationBarsPadding().padding(bottom = D.s2)) { content() }
            }
        }
        return
    }
    if (S.current.material.glass) {
        GlassSheet(onDismiss,skipPartial,securePolicy,maxWidth,content)
        return
    }
    val compact = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 480.dp }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        properties = ModalBottomSheetProperties(securePolicy = securePolicy),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartial),
        containerColor = c.surface,
        sheetMaxWidth = maxWidth,
        contentColor = c.text,
        scrimColor = Color.Black.copy(alpha = if (c.isDark) 0.6f else 0.32f),
        shape = RoundedCornerShape(topStart = S.control, topEnd = S.control),
        dragHandle = {
            if (compact) Box(Modifier.fillMaxWidth().height(D.s6), contentAlignment = Alignment.Center) {
                Box(Modifier.width(32.dp).height(D.s1).clip(CircleShape).background(c.textDim))
            } else BottomSheetDefaults.DragHandle()
        },
    ) {
        BinaryWindow()
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = D.s2)) { content() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun GlassSheet(onDismiss: () -> Unit,skipPartial: Boolean,securePolicy: SecureFlagPolicy,maxWidth: Dp,content: @Composable ColumnScope.() -> Unit) {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    // A sheet's measured height must never change its own width. Wrapping reader controls
    // otherwise oscillates between narrow/tall and wide/short layouts on each measure.
    val shape = RoundedCornerShape(S.panel)
    ModalBottomSheet(onDismissRequest = onDismiss,sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartial),
        modifier = Modifier.padding(bottom = D.s2),
        properties = ModalBottomSheetProperties(securePolicy = securePolicy),containerColor = Color.Transparent,
        contentColor = C.c.text,sheetMaxWidth = minOf(maxWidth,width-D.s4),dragHandle = null,
        shape = shape,scrimColor = Color.Black.copy(alpha = if (C.c.isDark) .45f else .18f)) {
        BinaryWindow()
        androidx.compose.runtime.CompositionLocalProvider(LocalVeilBackdrop provides null,LocalNativeSheet provides true) {
            Column(Modifier.fillMaxWidth().clip(shape).background(nativePageBrush()).navigationBarsPadding().padding(bottom = D.s2)) {
                BottomSheetDefaults.DragHandle(modifier = Modifier.align(Alignment.CenterHorizontally))
                content()
            }
        }
    }
}

// ---- tabs ----------------------------------------------------------------------------------

@Composable
fun TabsSheet(app: AppState) {
    val c = C.c
    val b = app.browser
    val private = b.current?.vault == true
    val pool = b.tabs.filter { it.vault == private }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    val filtered by remember(query,private) { derivedStateOf {
        val q = query.trim()
        if (q.isEmpty()) b.tabs.filter { it.vault == private }
        else b.tabs.filter { it.vault == private && (it.label.contains(q,ignoreCase = true) || it.url.contains(q,ignoreCase = true)) }
    } }
    VeilSheet({ app.tabsOpen = false }) {
        Row(
            Modifier.fillMaxWidth().height(D.bar).padding(start = D.s4, end = D.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr(R.string.ui_tabs), style = T.title, color = c.text)
            Spacer(Modifier.width(D.s2))
            Text(pool.size.toString(), style = T.body, color = c.textDim)
            Spacer(Modifier.weight(1f))
            if (pool.size > 1) {
                IconBtn(Icons.Rounded.Search, tr(R.string.ui_search), onClick = {
                    searching = !searching
                    if (!searching) query = ""
                })
                Box {
                    IconBtn(Icons.Rounded.MoreVert, tr(R.string.ui_more_actions), onClick = { menuOpen = true })
                    DropdownMenu(expanded = menuOpen,onDismissRequest = { menuOpen = false },containerColor = c.surface,shape = RoundedCornerShape(S.card)) {
                        BinaryWindow()
                        b.current?.let { cur ->
                            DropdownMenuItem(
                                text = { Text(tr(R.string.ui_close_other_tabs), style = T.body, color = c.text) },
                                onClick = { menuOpen = false; b.closeOthers(cur) },
                            )
                            val curIdx = pool.indexOf(cur)
                            if (curIdx in 0 until pool.lastIndex) {
                                DropdownMenuItem(
                                    text = { Text(tr(R.string.ui_close_tabs_to_right), style = T.body, color = c.text) },
                                    onClick = { menuOpen = false; b.closeToRight(cur) },
                                )
                            }
                        }
                        DropdownMenuItem(
                            text = { Text(tr(R.string.ui_close_all), style = T.bodyStrong, color = c.danger) },
                            onClick = { menuOpen = false; b.closeGroup(private); app.tabsOpen = false },
                        )
                    }
                }
            } else if (pool.isNotEmpty()) {
                VeilTextButton(onClick = {
                        b.closeGroup(private)
                        app.tabsOpen = false
                    },modifier = Modifier.heightIn(min = D.touch)) { Text(tr(R.string.ui_close_all),style = T.bodyStrong,color = c.danger) }
            }
            IconBtn(Icons.Rounded.Add, tr(R.string.ui_new_tab), onClick = {
                app.tabsOpen = false
                b.newTab(vault = private)
                app.editing = true
            })
        }
        if (searching) {
            FieldBox(Modifier.padding(horizontal = D.s4, vertical = D.s1)) {
                PrivateField(query, { query = it }, hint = tr(R.string.ui_filter_tabs))
            }
        }
        if (filtered.isEmpty()) {
            Text(
                tr(R.string.ui_no_open_tabs), style = T.body, color = c.textDim, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = D.s6 * 2),
            )
        } else {
            val maxH = (LocalConfiguration.current.screenHeightDp * 0.7f).dp
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(horizontal = D.s4, vertical = D.s2),
                horizontalArrangement = Arrangement.spacedBy(D.s3),
                verticalArrangement = Arrangement.spacedBy(D.s3),
                modifier = Modifier.fillMaxWidth().weight(1f,false).heightIn(max = maxH.coerceAtMost(((filtered.size + 1) / 2 * 100 + 16).dp)),
            ) {
                items(filtered, key = { it.id }) { t -> TabCard(t, t.id == b.currentId, {
                    b.select(t)
                    app.tabsOpen = false
                }, { b.close(t) }) }
            }
        }
    }
}

@Composable
private fun TabCard(tab: Tab, selected: Boolean, onClick: () -> Unit, onClose: () -> Unit) {
    val c = C.c
    Column(
        Modifier
            .fillMaxWidth()
            .height(88.dp)
            .styleSurface(c.pill,outline = S.current.eink)
            .then(if (selected) Modifier.border(2.dp, c.accent, RoundedCornerShape(S.card)) else Modifier)
            .clickable(onClick = onClick)
            .padding(start = D.s3, top = D.s1, bottom = D.s3),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                tab.label, style = T.bodyStrong, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(top = D.s2),
            )
            IconBtn(Icons.Rounded.Close, tr(R.string.ui_close), onClick = onClose, tint = c.textDim)
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = D.s3)) {
            if (tab.vault) {
                Icon(Icons.Rounded.Shield, null, tint = c.accent, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(D.s1))
            }
            if (!tab.home) Text(tab.host, style = T.caption, color = c.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---- menu -------------------------------------------------------------------------------

@Composable
fun MenuSheet(app: AppState) = CustomMenuSheet(app)

/** Copies text and marks it sensitive so Android 13+ hides it from the clipboard preview. */
fun copySensitive(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText("", text)
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    }
    cm.setPrimaryClip(clip)
}

// ---- uBO panel -----------------------------------------------------------------------------

/** uBlock Origin's own popup (per-site switch, element picker, stats), hosted in a sheet. */
@Composable
fun UboPanel(app: AppState) {
    val b = app.browser
    val session = b.popup ?: return
    val bg = C.c.surface.toArgb()
    val binary = S.current.binary
    val contrast = app.prefs.eink && app.prefs.einkContrast
    val h = (LocalConfiguration.current.screenHeightDp * 0.62f).dp
    VeilSheet({ b.closePopup() }) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(h),
            factory = { ctx ->
                VeilGeckoView(ctx).apply {
                    setInkDisplay(contrast,binary)
                    setAutofillEnabled(false)
                    coverUntilFirstPaint(bg)
                    setSession(session)
                }
            },
            update = { it.setInkDisplay(contrast,binary) },
            onRelease = { it.releaseSession() },
        )
    }
}
