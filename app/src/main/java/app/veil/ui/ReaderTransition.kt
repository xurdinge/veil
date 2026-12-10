package app.veil.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.veil.AppState
import app.veil.browser.PageTools
import app.veil.ui.theme.isDark

/** Only a foreground display buffer, released at the next reader paint or on leaving this view. */
@Composable internal fun ReaderTransition(app: AppState,reader: PageTools) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val orientation = LocalConfiguration.current.orientation
    LaunchedEffect(reader) {
        withFrameNanos { }; withFrameNanos { }
        reader.transitionShown()
    }
    DisposableEffect(reader,lifecycle,orientation) {
        val observer = LifecycleEventObserver { _,event ->
            if (event == Lifecycle.Event.ON_PAUSE) reader.dropTransitionFrame()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); reader.dropTransitionFrame() }
    }
    val palette = app.prefs.readerPalette
    val dark = palette == 3 || (palette == 0 || palette == 4) && isDark(app.prefs.theme)
    val ink = app.prefs.eink || palette == 4
    val background = when {
        ink -> if (dark) Color.Black else Color.White
        palette == 2 -> Color(0xFFF5EFDF)
        dark -> Color(0xFF101114)
        else -> Color(0xFFFAFAFA)
    }
    Box(Modifier.fillMaxSize().background(background).pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
    }) {
        reader.transitionFrame?.let { frame ->
            val image = remember(frame) { frame.asImageBitmap() }
            Image(image,null,Modifier.fillMaxSize(),contentScale = ContentScale.FillBounds)
        }
    }
}
