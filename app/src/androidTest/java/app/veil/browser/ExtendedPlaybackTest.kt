package app.veil.browser

import android.content.Intent
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.download.FixtureServer
import app.veil.download.ResourcePreview
import app.veil.core.tr
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*

class ExtendedPlaybackTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private var saved = listOf(false,false,false,false)
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        instrument.uiAutomation.serviceInfo = instrument.uiAutomation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        server = FixtureServer(instrument.context.assets)
        server.add("long.m3u8",("#EXTM3U\n#EXT-X-TARGETDURATION:1\n"+(0 until 120).joinToString("") {
            (if (it > 0 && it%4 == 0) "#EXT-X-DISCONTINUITY\n" else "")+"#EXTINF:1.0,\n/ts/segment${(it%4).toString().padStart(3,'0')}.ts\n"
        }+"#EXT-X-ENDLIST\n").toByteArray())
        withContext(Dispatchers.Main) {
            saved = listOf(app.prefs.autoClear,app.prefs.pipEnabled,app.prefs.backgroundAudio,app.prefs.clearOnScreenOff)
            app.prefs.autoClear = false; app.prefs.pipEnabled = false; app.prefs.backgroundAudio = false; app.prefs.clearOnScreenOff = false
            app.closePreview(); app.closeScan(); app.settingsOpen = false; app.downloadsOpen = false; app.editing = false; app.menuOpen = false
        }
        await("initial resume") { activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && !app.shield }
    }
    @After fun cleanup() = runBlocking<Unit> {
        try { foreground() } finally { withContext(Dispatchers.Main) {
            app.closePreview(); app.playback.pause(); app.playback.syncService(false)
            app.browser.current?.session?.exitFullScreen(); app.browser.closeAll()
            app.prefs.autoClear = saved[0]; app.prefs.pipEnabled = saved[1]; app.prefs.backgroundAudio = saved[2]; app.prefs.clearOnScreenOff = saved[3]
            activity.finish()
        }
        withTimeout(5000) { while (!activity.isDestroyed) delay(50) }; server.close() }
    }
    private suspend fun await(stage: String = "playback",check: () -> Boolean) {
        try { withTimeout(15000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) } }
        catch (e: TimeoutCancellationException) {
            val state = withContext(Dispatchers.Main) { "$stage: systemPip=${activity.isInPictureInPictureMode} pip=${app.inPip} background=${app.playback.inBackground} shield=${app.shield} playing=${app.playback.playing}" }
            throw AssertionError(state,e)
        }
    }
    private suspend fun foreground() {
        if (app.inPip) {
            // Exercise the user's system Expand action; self-launching an already visible
            // pinned singleTask Activity does not consistently expand it on Android 16.
            delay(800)
            suspend fun revealMenu() {
                val window = instrument.uiAutomation.windows.firstOrNull { it.isInPictureInPictureMode } ?: return
                val bounds = android.graphics.Rect().also(window::getBoundsInScreen)
                val began = android.os.SystemClock.uptimeMillis()
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                    android.view.MotionEvent.obtain(began,android.os.SystemClock.uptimeMillis(),action,bounds.exactCenterX(),bounds.exactCenterY(),0).also {
                        it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try { assertTrue(instrument.uiAutomation.injectInputEvent(it,true)) } finally { it.recycle() }
                    }
                }
            }
            fun expand(): android.view.accessibility.AccessibilityNodeInfo? {
                instrument.uiAutomation.clearCache()
                fun visit(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                    if (n == null) return null
                    if (n.viewIdResourceName?.endsWith("/expand_button") == true || n.contentDescription?.toString() in listOf("Expand","Full screen")) return n
                    return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
                }
                return instrument.uiAutomation.windows.firstNotNullOfOrNull { visit(it.root) }
            }
            withTimeout(10000) {
                while (withContext(Dispatchers.Main) { app.inPip || activity.isInPictureInPictureMode }) {
                    // Web fullscreen returns from landscape while the system moves the PiP
                    // window. Reveal its menu at the latest bounds after that transition.
                    if (expand()?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) != true) revealMenu()
                    delay(400)
                }
            }
        } else instrument.targetContext.startActivity(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        await("foreground") { !app.playback.inBackground && !app.shield && !app.inPip }
    }
    private suspend fun video(private: Boolean = false) {
        val resource = Resource("${server.base}/long.m3u8","application/vnd.apple.mpegurl",-1,ResourceKind.VIDEO,
            mapOf("Cookie" to "fixture=source"),"${server.base}/page","Fixture",private)
        withContext(Dispatchers.Main) { app.previewResource = ResourcePreview(resource) }
        await { app.playback.nativePlayer?.isPlaying == true }
    }
    @Test fun dismissingSystemPipStopsPlaybackWhenBackgroundAudioIsOff() = runBlocking<Unit> {
        video(); val player = withContext(Dispatchers.Main) { app.playback.nativePlayer!! }
        withContext(Dispatchers.Main) { assertTrue(app.enterPictureInPicture!!.invoke()) }
        await { app.inPip }; delay(800)
        val window = instrument.uiAutomation.windows.first { it.isInPictureInPictureMode }
        val bounds = android.graphics.Rect().also(window::getBoundsInScreen)
        val began = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
            android.view.MotionEvent.obtain(began,android.os.SystemClock.uptimeMillis(),action,bounds.exactCenterX(),bounds.exactCenterY(),0).also {
                it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrument.uiAutomation.injectInputEvent(it,true)) } finally { it.recycle() }
            }
        }
        fun close(): android.view.accessibility.AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.viewIdResourceName?.let { it.endsWith("/dismiss_button") || it.endsWith("/dismiss") } == true ||
                    n.contentDescription?.toString() in listOf("Close","Dismiss","Close picture-in-picture")) return n
                return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
            }
            return instrument.uiAutomation.windows.firstNotNullOfOrNull { visit(it.root) }
        }
        withTimeout(5000) { while (close() == null) delay(50) }
        assertTrue(close()!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        await("dismiss PiP") { !app.inPip && !player.playWhenReady }
    }
    @Test fun nativeVideoEntersRealPipAndPreservesItsSecurePlayer() = runBlocking<Unit> {
        video(); val player = withContext(Dispatchers.Main) { app.playback.nativePlayer!! }
        // Disabling automatic PiP must still allow the explicit system-PiP menu action.
        withContext(Dispatchers.Main) { app.prefs.pipEnabled = false }
        fun pipButton(): android.view.accessibility.AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.contentDescription?.toString() == tr(R.string.ui_picture_in_picture)) return n
                return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
            }
            var action = visit(instrument.uiAutomation.rootInActiveWindow) ?: return null
            while (!action.isClickable) action = action.parent ?: return null
            return action.takeIf { it.isEnabled }
        }
        withTimeout(5000) { while (pipButton() == null) delay(50) }
        var button = pipButton()!!
        while (!button.isClickable) button = button.parent!!
        val bounds = android.graphics.Rect().also(button::getBoundsInScreen)
        assertTrue(bounds.width() >= 48*activity.resources.displayMetrics.density-1)
        assertTrue(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        tap(tr(R.string.ui_system_pip))
        await("enter PiP") { activity.isInPictureInPictureMode && app.inPip }
        assertFalse(app.shield); assertSame(player,app.playback.nativePlayer)
        assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        val before = withContext(Dispatchers.Main) { player.currentPosition }; delay(800)
        assertTrue(withContext(Dispatchers.Main) { player.currentPosition > before })
        foreground(); assertSame(player,app.playback.nativePlayer)
        delay(500)
        assertTrue("Expanding system PiP paused playback with background audio disabled",withContext(Dispatchers.Main) { player.playWhenReady })
        val expandedPosition = withContext(Dispatchers.Main) { player.currentPosition }; delay(700)
        assertTrue("Expanded player stopped advancing",withContext(Dispatchers.Main) { player.currentPosition > expandedPosition })
        withContext(Dispatchers.Main) { assertTrue(app.enterPictureInPicture!!.invoke()) }
        await { app.inPip }
        withContext(Dispatchers.Main) { player.pause() }
        foreground(); delay(300)
        assertFalse("Expanding PiP resumed a video paused by the user",withContext(Dispatchers.Main) { player.playWhenReady })
    }
    private suspend fun tap(label: String) {
        fun find(): android.view.accessibility.AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.isVisibleToUser && (n.text?.toString() == label || n.contentDescription?.toString() == label)) return n
                return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
            }
            return instrument.uiAutomation.windows.firstNotNullOfOrNull { visit(it.root) } ?: visit(instrument.uiAutomation.rootInActiveWindow)
        }
        withTimeout(5000) { while (find() == null) delay(50) }
        var action = find()!!; while (!action.isClickable) action = action.parent!!
        assertTrue(action.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
    }
    @Test fun inAppMiniPlayerKeepsPlaybackWhileBrowsingAndDoesNotEnterSystemPip() = runBlocking<Unit> {
        video(); val player = withContext(Dispatchers.Main) { app.playback.nativePlayer!! }
        tap(tr(R.string.ui_picture_in_picture)); tap(tr(R.string.ui_in_app_pip))
        await { app.previewMini }; assertFalse(activity.isInPictureInPictureMode)
        withContext(Dispatchers.Main) { app.browser.newTab(); app.menuOpen = true }
        await { app.menuOpen }; assertSame(player,app.playback.nativePlayer)
        withContext(Dispatchers.Main) { app.menuOpen = false }
        val before = withContext(Dispatchers.Main) { player.currentPosition }; delay(800)
        assertTrue(withContext(Dispatchers.Main) { player.currentPosition > before })
        tap(tr(R.string.ui_expand_player)); await { !app.previewMini }; assertSame(player,app.playback.nativePlayer)
        tap(tr(R.string.ui_picture_in_picture)); tap(tr(R.string.ui_in_app_pip)); await { app.previewMini }
        withContext(Dispatchers.Main) { app.prefs.pipEnabled = true }
        instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        await { app.shield }; assertFalse(app.inPip); assertFalse(activity.isInPictureInPictureMode)
    }
    @Test fun backNavigatesUnderlyingScreensWithoutClosingMiniPlayer() = runBlocking<Unit> {
        video(); val player = withContext(Dispatchers.Main) { app.playback.nativePlayer!! }
        tap(tr(R.string.ui_picture_in_picture)); tap(tr(R.string.ui_in_app_pip)); await { app.previewMini }
        suspend fun back(stage: String,check: () -> Boolean) {
            instrument.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
            await(stage,check)
            assertTrue("Back closed mini-player in $stage",app.previewMini)
            assertSame(player,app.playback.nativePlayer)
            assertTrue(withContext(Dispatchers.Main) { player.playWhenReady })
        }
        withContext(Dispatchers.Main) { app.settingsPage = SettingsPage.APPEARANCE; app.settingsOpen = true }
        delay(400)
        back("settings category") { app.settingsOpen && app.settingsPage == null }
        back("settings home") { !app.settingsOpen }
        withContext(Dispatchers.Main) { app.openDownloads() }; delay(300)
        back("downloads") { !app.downloadsOpen }
        withContext(Dispatchers.Main) { app.browser.newTab(); app.browser.newTab() }; delay(300)
        val count = app.browser.tabs.size
        back("browser tabs") { app.browser.tabs.size == count-1 }
        withContext(Dispatchers.Main) { app.closePreview() }; await { app.playback.nativePlayer == null }
    }
    @Test fun miniPlayerUsesVideoAspectAndHidesOverlayControlsUntilTapped() = runBlocking<Unit> {
        video(); val player = withContext(Dispatchers.Main) { app.playback.nativePlayer!! }
        tap(tr(R.string.ui_picture_in_picture)); tap(tr(R.string.ui_in_app_pip)); await { app.previewMini }
        fun node(label: String): android.view.accessibility.AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null || !n.isVisibleToUser) return null
                if (n.contentDescription?.toString() == label) return n
                return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
            }
            return visit(instrument.uiAutomation.rootInActiveWindow)
        }
        await("mini visible") { node(tr(R.string.ui_in_app_pip)) != null }
        val bounds = android.graphics.Rect().also(node(tr(R.string.ui_in_app_pip))!!::getBoundsInScreen)
        val size = withContext(Dispatchers.Main) { player.videoSize }
        val ratio = size.width*size.pixelWidthHeightRatio/size.height
        assertEquals("Mini controls reserve space outside the video",ratio,bounds.width().toFloat()/bounds.height(),.04f)
        delay(4500)
        assertNull("Mini controls never hide",node(tr(R.string.ui_expand_player)))
        var began = android.os.SystemClock.uptimeMillis()
        fun touch(action: Int,x: Float,y: Float) {
            if (action == android.view.MotionEvent.ACTION_DOWN) began = android.os.SystemClock.uptimeMillis()
            android.view.MotionEvent.obtain(began,android.os.SystemClock.uptimeMillis(),action,x,y,0).also {
                it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrument.uiAutomation.injectInputEvent(it,true)) } finally { it.recycle() }
            }
        }
        touch(android.view.MotionEvent.ACTION_DOWN,bounds.exactCenterX(),bounds.exactCenterY())
        touch(android.view.MotionEvent.ACTION_UP,bounds.exactCenterX(),bounds.exactCenterY())
        tap(tr(R.string.ui_pause)); delay(3500)
        assertNotNull("Paused controls must remain visible",node(tr(R.string.ui_expand_player)))
        val distance = 64*activity.resources.displayMetrics.density
        touch(android.view.MotionEvent.ACTION_DOWN,bounds.exactCenterX(),bounds.exactCenterY())
        repeat(8) { delay(25); touch(android.view.MotionEvent.ACTION_MOVE,bounds.exactCenterX()-(it+1)*distance/8,bounds.exactCenterY()) }
        touch(android.view.MotionEvent.ACTION_UP,bounds.exactCenterX()-distance,bounds.exactCenterY())
        delay(300)
        val moved = android.graphics.Rect().also(node(tr(R.string.ui_in_app_pip))!!::getBoundsInScreen)
        assertTrue("Mini does not follow the drag: $bounds -> $moved",moved.left < bounds.left-distance*.65f)
        tap(tr(R.string.ui_play)); tap(tr(R.string.ui_expand_player)); await { !app.previewMini }
        assertSame(player,app.playback.nativePlayer)
    }
    @Test fun backgroundAudioContinuesOnlyWhenExplicitlyEnabled() = runBlocking<Unit> {
        video(); val player = withContext(Dispatchers.Main) { app.playback.nativePlayer!! }
        instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        await { app.shield && !player.playWhenReady }; assertFalse(activity.isInPictureInPictureMode)
        foreground(); withContext(Dispatchers.Main) { app.prefs.backgroundAudio = true; player.play() }; await { player.isPlaying }
        instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        await { app.shield && app.playback.inBackground }
        val before = withContext(Dispatchers.Main) { player.currentPosition }; delay(800)
        assertTrue(withContext(Dispatchers.Main) { player.currentPosition > before && player.playWhenReady })
    }
    @Test fun privateAndAutomaticClearSessionsCannotContinuePlayback() = runBlocking<Unit> {
        video(true)
        withContext(Dispatchers.Main) { app.prefs.backgroundAudio = true; app.prefs.pipEnabled = true }
        assertFalse(app.playback.eligible); assertFalse(app.playback.canPip); assertFalse(app.playback.canContinueAudio)
        withContext(Dispatchers.Main) { app.closePreview() }; await { app.playback.nativePlayer == null }
        video(); withContext(Dispatchers.Main) { app.prefs.autoClear = true }
        assertFalse(app.playback.eligible); assertFalse(app.playback.canPip); assertFalse(app.playback.canContinueAudio)
        withContext(Dispatchers.Main) { app.prefs.autoClear = false }
    }
    @Test fun webFullscreenPlaybackUsesTheSameSessionInPip() = runBlocking<Unit> {
        val video = java.io.ByteArrayOutputStream()
        for (path in listOf("separate/v-init.mp4","separate/video0.m4s","separate/video1.m4s","separate/video2.m4s","separate/video3.m4s")) {
            instrument.context.assets.open("download/$path").use { video.write(it.readBytes()) }
        }
        server.add("web.mp4",video.toByteArray()); server.type("web.mp4","video/mp4")
        server.addPage("page/web-video","""<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>#start{position:fixed;inset:0;z-index:9;font-size:20px}</style>
            <script>document.cookie='fixture=source;path=/'</script><video id="movie" src="/web.mp4" loop muted controls
                onloadeddata="document.title='Video ready';document.getElementById('start').disabled=false"></video>
            <button id="start" disabled onclick="this.style.display='none';document.title='Clicked';movie.play().catch(e=>document.title='Play '+e.name);movie.requestFullscreen().catch(e=>document.title='Fullscreen '+e.name)">Play web fixture</button>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/web-video"); app.browser.current!! }
        await { !tab.loading && !tab.covering }
        await("web video ready") { tab.title == "Video ready" }
        fun button(): android.view.accessibility.AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.text?.toString() == "Play web fixture") return n
                return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
            }
            return visit(instrument.uiAutomation.rootInActiveWindow)
        }
        withTimeout(5000) { while (button() == null) delay(50) }
        // Gecko fullscreen requires a trusted touch; accessibility click does not
        // consistently grant the document transient user activation.
        val buttonBounds = android.graphics.Rect().also(button()!!::getBoundsInScreen)
        val touchedAt = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
            android.view.MotionEvent.obtain(touchedAt,android.os.SystemClock.uptimeMillis(),action,buttonBounds.exactCenterX(),buttonBounds.exactCenterY(),0).also {
                it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrument.uiAutomation.injectInputEvent(it,true)) } finally { it.recycle() }
            }
        }
        try { await("web fullscreen") { app.browser.fullscreen && tab.mediaPlaying } }
        catch (e: AssertionError) { throw AssertionError("Web fixture: ${tab.title}",e) }
        withContext(Dispatchers.Main) { app.prefs.pipEnabled = true }
        assertTrue(instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        await("web PiP") { app.inPip && activity.isInPictureInPictureMode }
        assertSame(tab.session,app.browser.current!!.session); assertFalse(app.shield)
        foreground()
        await("expanded web PiP keeps playing") { tab.mediaPlaying }
        withContext(Dispatchers.Main) { tab.session.exitFullScreen(); tab.mediaControls?.pause(); app.browser.close(tab) }
    }
}
