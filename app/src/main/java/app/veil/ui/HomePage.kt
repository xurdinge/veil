package app.veil.ui

import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.veil.core.Bookmark
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.veil.AppState
import app.veil.ui.theme.C
import app.veil.ui.theme.styleBorder
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.T
import app.veil.ui.theme.*
import androidx.compose.foundation.shape.CircleShape
import app.veil.ui.theme.VeilTextButton as TextButton

/** The Veil mark: a "V" under a soft arch. Same geometry as the launcher icon (units of 108). */
@Composable
fun VeilMark(modifier: Modifier = Modifier) {
    val c = C.c
    Canvas(modifier) {
        // Art spans x 34..74 and y 33..72 (stroke included); fit and centre that box.
        val s = size.minDimension / 46f
        val ox = size.width / 2f - 54f * s
        val oy = size.height / 2f - 52.5f * s
        fun p(x: Float, y: Float) = Offset(ox + x * s, oy + y * s)
        val v = Path().apply {
            p(38f, 46f).let { moveTo(it.x, it.y) }
            p(54f, 72f).let { lineTo(it.x, it.y) }
            p(70f, 46f).let { lineTo(it.x, it.y) }
        }
        drawPath(v, c.text, style = Stroke(width = 6f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val arch = Path().apply {
            p(34f, 40f).let { moveTo(it.x, it.y) }
            val ctl = p(54f, 26f)
            val end = p(74f, 40f)
            quadraticTo(ctl.x, ctl.y, end.x, end.y)
        }
        drawPath(arch, c.accent, style = Stroke(width = 6f * s, cap = StrokeCap.Round))
    }
}

private val HOME_MARK = 64.dp
private val HOME_GAP = 32.dp
private val HOME_CELL = 64.dp

/**
 * Mark and search box stay at the same place whether or not you have bookmarks (a little above
 * centre); bookmarks are listed below them. Tile columns line up with the search box edges.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomePage(app: AppState) {
    val c = C.c
    val items = app.bookmarks.items
    val folders = app.bookmarks.folders
    var selectedFolder by remember { mutableStateOf("") }
    if (selectedFolder.isNotEmpty() && selectedFolder !in folders) selectedFolder = ""
    val visible = if (selectedFolder.isEmpty()) items else items.filter { it.folder == selectedFolder }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    NativeStylePage {
    BoxWithConstraints(Modifier.fillMaxSize().background(if (S.current.material.glass) androidx.compose.ui.graphics.Color.Transparent else c.bg)) {
        val header = HOME_MARK + HOME_GAP + D.touch
        // Same spot as BiasAlignment(0, -0.3) would give for the header alone.
        val top = ((maxHeight - header) * 0.35f).coerceAtLeast(D.s6)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = D.s6),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(top))
            VeilMark(Modifier.size(HOME_MARK))
            Spacer(Modifier.height(HOME_GAP))
            HomeSearchBox(app)
            if (items.isNotEmpty()) {
                Spacer(Modifier.height(HOME_GAP))
                if (folders.isNotEmpty()) {
                    LazyRow(
                        Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(bottom = D.s3),
                        horizontalArrangement = Arrangement.spacedBy(D.s2),
                    ) {
                        item { DownloadFilter(tr(R.string.ui_all),selectedFolder.isEmpty()) { selectedFolder = "" } }
                        items(folders) { folder ->
                            DownloadFilter(folder,selectedFolder == folder) { selectedFolder = if (selectedFolder == folder) "" else folder }
                        }
                    }
                }
                visible.chunked(4).forEach { row ->
                    Row(
                        Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(bottom = D.s4),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        row.forEach { bm ->
                            Column(
                                Modifier
                                    .width(HOME_CELL)
                                    .clip(RoundedCornerShape(S.card))
                                    .combinedClickable(
                                        onClick = { app.browser.open(bm.url, vault = app.browser.current?.vault == true) },
                                        onLongClick = { editing = bm },
                                    )
                                    .padding(vertical = D.s2),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                LetterTile(bm.title)
                                Spacer(Modifier.height(D.s2))
                                Text(
                                    bm.title,
                                    style = T.caption,
                                    color = c.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        // Keep the columns of a short last row in place.
                        repeat(4 - row.size) { Spacer(Modifier.width(HOME_CELL)) }
                    }
                }
            }
            Spacer(Modifier.height(D.s6))
        }
        if (S.current.material.glass) GlassSurface(Modifier.align(Alignment.TopEnd).padding(D.s2).size(D.touch),shape = CircleShape,outline = false,elevation = 2.dp) {
            IconBtn(VeilIcons.Scan,tr(R.string.ui_scan),{ app.startScan() })
        } else IconBtn(VeilIcons.Scan, tr(R.string.ui_scan), onClick = { app.startScan() },
            modifier = Modifier.align(Alignment.TopEnd).padding(D.s2))
        if (app.einkDevice && !app.prefs.einkPromptSeen) GlassSurface(Modifier.align(Alignment.BottomCenter).padding(D.s4).fillMaxWidth()) {
            Column(Modifier.padding(D.s4)) {
                Text(tr(R.string.eink_prompt),style = T.body,color = c.text)
                Row {
                    TextButton(onClick = { app.prefs.eink = true; app.prefs.einkPromptSeen = true; app.applyAppearance() }) { Text(tr(R.string.eink_enable)) }
                    TextButton(onClick = { app.prefs.einkPromptSeen = true }) { Text(tr(R.string.eink_dismiss)) }
                }
            }
        }
    }
    }
    editing?.let { bm ->
        EditLinkDialog(
            bm.title, bm.url,
            onDismiss = { editing = null },
            onDelete = {
                app.bookmarks.remove(bm)
                editing = null
            },
            onSave = { t, u ->
                app.bookmarks.update(bm, t, u)
                editing = null
            },
            folder = bm.folder,
            onSaveWithFolder = { t, u, f ->
                app.bookmarks.update(bm, t, u, f)
                editing = null
            },
        )
    }
}

/** A plain pill under the mark; tapping it opens the address editor. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeSearchBox(app: AppState) {
    val c = C.c
    val context = androidx.compose.ui.platform.LocalContext.current
    val control = Modifier.widthIn(max = 480.dp).fillMaxWidth().height(D.touch)
        .semantics { contentDescription = tr(R.string.ui_search_or_enter_address) }
        .combinedClickable(onClick = { app.editing = true },onLongClick = { app.openVaultBiometric(context) })
    if (S.current.material.glass) {
        GlassSurface(control,shape = RoundedCornerShape(100.dp)) {}
        return
    }
    Box(
        control
            .styleSurface(c.pill,RoundedCornerShape(S.control),outline = S.current.eink)
    )
}
