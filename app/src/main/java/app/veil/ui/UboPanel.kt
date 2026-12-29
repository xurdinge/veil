package app.veil.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.veil.AppState
import app.veil.browser.VeilGeckoView
import app.veil.ui.theme.*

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
