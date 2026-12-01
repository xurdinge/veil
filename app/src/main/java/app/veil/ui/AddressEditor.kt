package app.veil.ui

import app.veil.R
import app.veil.core.tr
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import app.veil.AppState
import app.veil.core.Search
import app.veil.vault.VaultBiometric
import app.veil.ui.theme.C
import app.veil.ui.theme.styleBorder
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.T
import app.veil.ui.theme.GlassSurface
import app.veil.ui.theme.*

/**
 * Full-screen address input. Suggestions come only from your own bookmarks on the device;
 * nothing you type is sent anywhere until you press Go.
 */
@Composable
fun AddressEditor(app: AppState) {
    val c = C.c
    val tab = app.browser.current
    val initial = if (tab != null && !tab.home) tab.url else ""
    var text by remember { mutableStateOf(initial) }
    var quickEngine by remember { mutableStateOf<app.veil.core.ShortcutSearch?>(null) }
    val q = text.trim()
    val matches = if (q.isEmpty() || q == initial) emptyList() else app.bookmarks.items.filter {
        it.title.contains(q, ignoreCase = true) || it.url.contains(q, ignoreCase = true)
    }.take(8)
    val engine = quickEngine?.engine ?: Search.current(app.prefs)
    fun input() = quickEngine?.let { it.prefix+text } ?: text
    val view = LocalView.current
    val close = {
        hideKeyboard(view)
        app.editing = false
    }
    val go = {
        hideKeyboard(view)
        val t = input()
        text = ""
        app.submit(t)
    }

    NativeStylePage { Column(
        Modifier
            .fillMaxSize()
            .background(if (S.current.material.glass) androidx.compose.ui.graphics.Color.Transparent else c.bg)
            .statusBarsPadding()
            .imePadding()
            .navigationBarsPadding(),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth().clickable(indication = null, interactionSource = null) { close() }) {
            LazyColumn(Modifier.fillMaxWidth().align(Alignment.BottomStart), reverseLayout = true) {
                if (q.isNotEmpty() && q != initial) {
                    item {
                        ListRow(
                            title = q,
                            caption = tr(R.string.ui_search_with_or_go_to_address ,(engine.name).toString()),
                            leading = { Icon(Icons.Rounded.Search, null, tint = c.textDim, modifier = Modifier.size(D.icon)) },
                            onClick = { app.submit(input()) },
                        )
                    }
                }
                items(matches, key = { it.url }) { bm ->
                    ListRow(
                        title = bm.title,
                        caption = Search.host(bm.url),
                        leading = { LetterTile(bm.title, size = 40.dp) },
                        onClick = {
                            app.editing = false
                            app.browser.open(bm.url, vault = app.browser.current?.vault == true)
                        },
                    )
                }
            }
        }
        Hairline()
        Row(
            Modifier.fillMaxWidth().height(D.bar).styleSurface(c.surface,androidx.compose.ui.graphics.RectangleShape,outline = false).padding(horizontal = D.s2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(D.s1),
        ) {
            AddressInputSurface(Modifier.weight(1f)) {
                val biometricContext = androidx.compose.ui.platform.LocalContext.current
                Box(Modifier.size(D.touch).combinedClickable(onClick = {},onLongClick = {
                    if (text.isEmpty() && quickEngine == null && VaultBiometric.isEnrolled(biometricContext)) {
                        hideKeyboard(view); app.openVaultBiometric(biometricContext)
                    }
                }),contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Search,tr(R.string.ui_search),tint = c.textDim,modifier = Modifier.size(16.dp)) }
                Spacer(Modifier.width(D.s2))
                if (quickEngine != null) Text(engine.name,style = T.caption,color = selectionTextColor(true),maxLines = 1,overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 100.dp).styleSurface(c.accent.copy(alpha = 0.12f),RoundedCornerShape(D.s1),selected = true,outline = false)
                        .clickable(onClickLabel = tr(R.string.ui_cancel_quick_search)) { quickEngine = null }.padding(horizontal = D.s2,vertical = D.s1))
                if (quickEngine != null) Spacer(Modifier.width(D.s2))
                PrivateField(
                    value = text,
                    onChange = { value ->
                        val shortcut = if (quickEngine == null) Search.shortcut(value,app.prefs) else null
                        if (shortcut != null) { quickEngine = shortcut; text = shortcut.query } else text = value
                    },
                    hint = if (quickEngine != null) tr(R.string.ui_search) else tr(R.string.ui_search_or_enter_address),
                    kind = FieldKind.Url,
                    imeAction = EditorInfo.IME_ACTION_GO,
                    onAction = go,
                    autoFocus = true,
                    selectAll = true,
                    modifier = Modifier.weight(1f),
                )
                if (text.isNotEmpty() || quickEngine != null) {
                    IconBtn(Icons.Rounded.Cancel, tr(R.string.ui_clear), onClick = { text = ""; quickEngine = null }, size = D.pill, tint = c.textDim)
                } else {
                    IconBtn(VeilIcons.Scan, tr(R.string.ui_scan), onClick = {
                        hideKeyboard(view)
                        app.startScan()
                    }, size = D.pill, tint = c.textDim)
                }
            }
            // Fixed-width slot so the pill does not change size when Cancel turns into Go.
            Box(Modifier.width(56.dp).height(D.touch), contentAlignment = Alignment.Center) {
                if (q.isEmpty()) {
                    Text(
                        tr(R.string.ui_cancel),
                        style = T.bodyStrong,
                        color = c.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(S.card))
                            .clickable { close() }
                            .padding(horizontal = D.s2, vertical = D.s3),
                    )
                } else {
                    Box(
                        Modifier
                            .size(D.pill)
                            .clip(CircleShape)
                            .background(c.accent)
                            .clickable(onClickLabel = tr(R.string.ui_go), onClick = go),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, tr(R.string.ui_go), tint = c.onAccent, modifier = Modifier.size(D.icon))
                    }
                }
            }
        }
    } }
}

@Composable private fun AddressInputSurface(modifier: Modifier,content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(S.control)
    if (S.current.material.glass) GlassSurface(modifier.height(D.pill),shape = shape) {
        Row(Modifier.padding(start = D.s3),verticalAlignment = Alignment.CenterVertically,content = content)
    } else Row(modifier.height(D.pill).clip(shape).styleBorder(shape).background(C.c.pill).padding(start = D.s3),
        verticalAlignment = Alignment.CenterVertically,content = content)
}
