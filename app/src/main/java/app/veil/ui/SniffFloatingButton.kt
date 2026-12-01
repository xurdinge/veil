package app.veil.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.R
import app.veil.core.tr
import app.veil.ui.theme.*

/** App-local affordance for the current tab; no overlay permission or extra discovery. */
@Composable internal fun SniffFloatingButton(app: AppState,keyboardVisible: Boolean) {
    val tab = app.browser.current ?: return
    var offset by remember { mutableStateOf<Offset?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val available = tab.sniffer.resources.any { it.defaultVisible }
    if (!app.prefs.sniffFloatingButton || !tab.sniffer.enabled || !available || tab.home || tab.covering ||
        app.browser.fullscreen || app.inPip || app.previewing || app.shield || app.finding || app.editing || keyboardVisible || app.unlocking ||
        app.settingsOpen || app.downloadsOpen || app.sniffOpen || app.menuOpen || app.tabsOpen || app.vaultOpen ||
        app.vaultSetupOpen || app.menuEditorOpen || app.identitySettings || app.identityTab != null ||
        app.siteInfoOpen || app.zoomOpen || app.readerSettingsOpen || app.scan != null || app.translations.tab != null ||
        app.browser.popup != null || app.browser.requests.isNotEmpty()) return
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(start = D.s3,end = D.s3,top = D.s3,bottom = D.bar+D.s6)) {
        val density = LocalDensity.current
        val limitX = with(density) { (maxWidth-D.touch).toPx().coerceAtLeast(0f) }
        val limitY = with(density) { (maxHeight-D.touch).toPx().coerceAtLeast(0f) }
        val current = offset ?: Offset(limitX,limitY*.6f)
        Box(Modifier.align(Alignment.TopStart).offset { IntOffset(current.x.coerceIn(0f,limitX).toInt(),current.y.coerceIn(0f,limitY).toInt()) }
            .size(D.touch).styleSurface(C.c.surface,CircleShape,elevation = 2.dp)
            .onGloballyPositioned { origin = it.positionOnScreen() }
            .clickable(role = Role.Button,onClick = { app.openSniffer() })
            .pointerInput(limitX,limitY) {
                var beganAt = Offset.Zero
                var initialOffset = Offset.Zero
                detectDragGestures(onDragStart = { beganAt = origin+it; initialOffset = (offset ?: Offset(limitX,limitY*.6f)).let { Offset(it.x.coerceIn(0f,limitX),it.y.coerceIn(0f,limitY)) } }) { change,_ ->
                    change.consume()
                    val delta = origin+change.position-beganAt
                    offset = Offset((initialOffset.x+delta.x).coerceIn(0f,limitX),(initialOffset.y+delta.y).coerceIn(0f,limitY))
                }
            }.semantics { contentDescription = tr(R.string.sniff_floating_open) },contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Radar,null,tint = C.c.accent,modifier = Modifier.size(D.icon))
        }
    }
}
