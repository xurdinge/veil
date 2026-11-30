package app.veil.download

import app.veil.TestLanguage
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.AppState
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Drives the secure player through accessibility and real touch input on fixture videos. */
@RunWith(AndroidJUnit4::class)
class PreviewPlayerTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrument.uiAutomation
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private var previousClear = false
    private lateinit var audio: android.media.AudioManager
    private var previousVolume = 0
    private var previousAppVolume = 100
    private var previousInk = false
    private var previousBinary = false
    private var previousPip = true
    private var previousBackgroundAudio = false
    private var previousGestures = emptyList<Boolean>()

    @Before fun setup() = runBlocking {
        server = FixtureServer(instrument.context.assets)
        val playlist = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n" +
            (0 until 120).joinToString("") { index ->
                (if (index > 0 && index % 4 == 0) "#EXT-X-DISCONTINUITY\n" else "") + "#EXTINF:1.0,\n/ts/segment${(index % 4).toString().padStart(3, '0')}.ts\n"
            } + "#EXT-X-ENDLIST\n").toByteArray()
        server.add("low.m3u8", playlist); server.add("high.m3u8", playlist)
        server.add("portrait.m3u8", ("#EXTM3U\n#EXT-X-TARGETDURATION:2\n" + (0 until 60).joinToString("") {
            (if (it > 0) "#EXT-X-DISCONTINUITY\n" else "") + "#EXTINF:2.0,\nportrait.ts\n"
        } + "#EXT-X-ENDLIST\n").toByteArray())
        server.add("player.m3u8", ("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200000,RESOLUTION=160x90\nlow.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=320x180\nhigh.m3u8\n").toByteArray())
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        audio = activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        previousVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        withContext(Dispatchers.Main) {
            previousClear = app.prefs.autoClear; app.prefs.autoClear = true
            previousAppVolume = app.prefs.previewVolume; app.prefs.previewVolume = 50
            previousInk = app.prefs.eink; previousBinary = app.prefs.einkBinary
            previousPip = app.prefs.pipEnabled; previousBackgroundAudio = app.prefs.backgroundAudio
            previousGestures = listOf(app.prefs.playerGestures,app.prefs.playerSwipeSeek,app.prefs.playerHoldSpeed,app.prefs.playerSwipeVolume,app.prefs.playerSwipeBrightness)
            app.prefs.playerGestures = true; app.prefs.playerSwipeSeek = true; app.prefs.playerHoldSpeed = true
            app.prefs.playerSwipeVolume = true; app.prefs.playerSwipeBrightness = true
            app.prefs.pipEnabled = false; app.prefs.backgroundAudio = false
            if (InstrumentationRegistry.getArguments().getString("test_eink") == "true") {
                app.prefs.eink = true; app.prefs.einkBinary = false
            }
            app.closePreview(); app.downloads.wipe()
        }
        withTimeout(15_000) { while (app.downloads.loading) delay(25) }
    }

    @After fun cleanup() = runBlocking {
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC,previousVolume,0)
        withContext(Dispatchers.Main) {
            app.closePreview(); app.downloads.wipe(); app.prefs.autoClear = previousClear
            app.prefs.previewVolume = previousAppVolume
            app.prefs.eink = previousInk; app.prefs.einkBinary = previousBinary
            app.prefs.pipEnabled = previousPip; app.prefs.backgroundAudio = previousBackgroundAudio
            app.prefs.playerGestures = previousGestures[0]; app.prefs.playerSwipeSeek = previousGestures[1]
            app.prefs.playerHoldSpeed = previousGestures[2]; app.prefs.playerSwipeVolume = previousGestures[3]; app.prefs.playerSwipeBrightness = previousGestures[4]
            activity.finish()
        }
        server.close()
    }

    private fun resource() = Resource("${server.base}/player.m3u8", "application/vnd.apple.mpegurl", -1, ResourceKind.VIDEO,
        mapOf("Cookie" to "fixture=source", "User-Agent" to "VeilPlayerFixture"), "${server.base}/page", "示例视频", false)

    private fun find(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (test(node)) return node
            for (index in 0 until node.childCount) visit(node.getChild(index))?.let { return it }
            return null
        }
        return (listOfNotNull(automation.rootInActiveWindow) + automation.windows.mapNotNull { it.root }).firstNotNullOfOrNull { visit(it) }
    }
    private fun description(label: String) = find { it.contentDescription?.toString() == label }
    private suspend fun node(label: String): AccessibilityNodeInfo = withTimeout(15_000) {
        while (true) {
            description(label)?.let { return@withTimeout it }
            if (label != "播放画面" && description("倍速") == null) description("播放画面")?.let { surface ->
                val box = bounds(surface); val now = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, now, box.exactCenterX(), box.exactCenterY())
                touch(MotionEvent.ACTION_UP, now, box.exactCenterX(), box.exactCenterY())
                delay(250)
            }
            delay(50)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also { node.getBoundsInScreen(it) }
    private suspend fun click(label: String) {
        val target = node(label)
        if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val box = bounds(target); val now = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN, now, box.exactCenterX(), box.exactCenterY())
            touch(MotionEvent.ACTION_UP, now, box.exactCenterX(), box.exactCenterY())
        }
    }
    private fun touch(action: Int, began: Long, x: Float, y: Float) {
        MotionEvent.obtain(began, SystemClock.uptimeMillis(), action, x, y, 0).also { event ->
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }
    private suspend fun awaitRate(value: String) {
        try { withTimeout(5000) {
            while (AccessibilityNodeInfoCompat.wrap(node("播放画面")).stateDescription?.toString() != value) delay(25)
        } } catch (e: TimeoutCancellationException) {
            val actual = description("播放画面")?.let { AccessibilityNodeInfoCompat.wrap(it).stateDescription }
            throw AssertionError("Playback rate expected=$value actual=$actual playing=${description("暂停") != null}", e)
        }
    }
    private suspend fun selectRate(value: String) {
        click("倍速")
        val item = withTimeout(5000) {
            while (true) {
                find { it.text?.toString() == value && it.isVisibleToUser }?.let { return@withTimeout it }
                find { it.isScrollable && it.isVisibleToUser }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                delay(100)
            }
            @Suppress("UNREACHABLE_CODE") error(value)
        }
        delay(250)
        var action: AccessibilityNodeInfo? = item
        while (action != null && !action.isClickable) action = action.parent
        if (action?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) {
            val box = bounds(item); val now = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN, now, box.exactCenterX(), box.exactCenterY())
            touch(MotionEvent.ACTION_UP, now, box.exactCenterX(), box.exactCenterY())
        }
        awaitRate(value)
    }
    private suspend fun hold(end: Int, heldRate: String, restoredRate: String) {
        val box = bounds(node("播放画面")); val now = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, now, box.exactCenterX(), box.exactCenterY())
        try {
            delay(ViewConfiguration.getLongPressTimeout() + 200L)
            awaitRate(heldRate)
        } finally { touch(end, now, box.exactCenterX(), box.exactCenterY()) }
        awaitRate(restoredRate)
    }

    private suspend fun openOnline() {
        withContext(Dispatchers.Main) { app.previewResource = ResourcePreview(resource(), 90) }
        node("暂停")
        try { withTimeout(10000) {
            while (true) {
                // Controls may auto-hide while accessibility caches the initial zero progress.
                // Keep the setup timeline visible; the hide test starts after this precondition.
                val progress = node("播放进度")
                progress.refresh()
                if ((progress.rangeInfo?.current ?: 0f) > 0.001f) break
                delay(50)
            }
        } }
        catch (e: TimeoutCancellationException) {
            throw AssertionError("Playback did not advance: pause=${description("暂停") != null} play=${description("播放") != null} " +
                "timeline=${description("播放进度")?.rangeInfo?.current} shield=${app.shield} requests=${server.requests.size}", e)
        }
    }

    @Test fun playbackControlsHideAndATapBringsThemBack() = runBlocking<Unit> {
        openOnline()
        try { withTimeout(8000) { while (description("暂停") != null) delay(50) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("Playback controls stayed visible", e) }
        val box = bounds(node("播放画面")); val now = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, now, box.exactCenterX(), box.exactCenterY())
        touch(MotionEvent.ACTION_UP, now, box.exactCenterX(), box.exactCenterY())
        node("暂停"); click("暂停"); delay(4500)
        node("播放")
    }
    @Test fun gestureSwitchesGateActionsWithoutDisablingPlaybackControls() = runBlocking<Unit> {
        openOnline()
        val brightness = withContext(Dispatchers.Main) { activity.window.attributes.screenBrightness }
        val volume = app.prefs.previewVolume
        for (master in listOf(false,true)) {
            withContext(Dispatchers.Main) {
                app.prefs.playerGestures = master; app.prefs.playerHoldSpeed = !master
                app.prefs.playerSwipeVolume = !master; app.prefs.playerSwipeBrightness = !master
            }; delay(200)
            swipeVolume(right = true,up = true); swipeVolume(right = false,up = true)
            assertEquals(volume,app.prefs.previewVolume)
            assertEquals(brightness,withContext(Dispatchers.Main) { activity.window.attributes.screenBrightness },.001f)
            hold(MotionEvent.ACTION_UP,"1×","1×")
        }
        withContext(Dispatchers.Main) { app.prefs.playerSwipeVolume = true }; delay(150)
        swipeVolume(right = true,up = true)
        assertTrue(app.prefs.previewVolume > volume)
        assertEquals(brightness,withContext(Dispatchers.Main) { activity.window.attributes.screenBrightness },.001f)
        withContext(Dispatchers.Main) { app.prefs.playerSwipeBrightness = true; app.prefs.playerSwipeVolume = false }; delay(150)
        val heldVolume = app.prefs.previewVolume
        swipeVolume(right = false,up = true)
        assertNotEquals(brightness,withContext(Dispatchers.Main) { activity.window.attributes.screenBrightness })
        assertEquals(heldVolume,app.prefs.previewVolume)
        withContext(Dispatchers.Main) { app.prefs.playerHoldSpeed = true }; delay(150)
        hold(MotionEvent.ACTION_UP,"2×","1×")
        click("暂停"); node("播放")
    }
    private suspend fun swipeSeek(forward: Boolean) {
        val box = bounds(node("播放画面")); val now = SystemClock.uptimeMillis()
        val start = box.left+box.width()*(if (forward) .32f else .68f)
        val end = box.left+box.width()*(if (forward) .68f else .32f)
        touch(MotionEvent.ACTION_DOWN,now,start,box.exactCenterY())
        for (step in 1..12) { delay(15); touch(MotionEvent.ACTION_MOVE,now,start+(end-start)*step/12,box.exactCenterY()) }
        touch(MotionEvent.ACTION_UP,now,end,box.exactCenterY()); delay(400)
    }
    @Test fun horizontalSeekingHonorsItsSwitchAndLeavesTheTimelineUsable() = runBlocking<Unit> {
        openOnline(); val player = withContext(Dispatchers.Main) { app.playback.nativePlayer!! }
        withContext(Dispatchers.Main) { player.pause(); player.seekTo(40000) }; delay(500)
        val start = withContext(Dispatchers.Main) { player.currentPosition }
        withContext(Dispatchers.Main) { app.prefs.playerSwipeSeek = false }; delay(150)
        swipeSeek(true)
        assertEquals(start,withContext(Dispatchers.Main) { player.currentPosition })
        withContext(Dispatchers.Main) { app.prefs.playerSwipeSeek = true }; delay(150)
        swipeSeek(true)
        val advanced = withContext(Dispatchers.Main) { player.currentPosition }
        assertTrue("Enabled swipe did not seek forward",advanced > start+20000)
        swipeSeek(false)
        assertTrue("Enabled swipe did not seek backward",withContext(Dispatchers.Main) { player.currentPosition < advanced-20000 })
        withContext(Dispatchers.Main) { app.prefs.playerGestures = false }; delay(150)
        val before = withContext(Dispatchers.Main) { player.currentPosition }; swipeSeek(true)
        assertEquals(before,withContext(Dispatchers.Main) { player.currentPosition })
        val progress = node("播放进度")
        assertTrue(progress.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,android.os.Bundle().apply {
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,(progress.rangeInfo?.max ?: 1f)*.25f)
        })); delay(300)
        assertTrue(kotlin.math.abs(withContext(Dispatchers.Main) { player.currentPosition }-30000)<2000)
        assertFalse(withContext(Dispatchers.Main) { player.playWhenReady })
    }

    private suspend fun swipeVolume(right: Boolean, up: Boolean) {
        val box = bounds(node("播放画面"))
        val x = box.left + box.width() * if (right) 0.78f else 0.22f
        val first = box.top + box.height() * if (up) 0.68f else 0.32f
        val last = box.top + box.height() * if (up) 0.32f else 0.68f
        val now = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN,now,x,first)
        for (step in 1..12) { delay(12); touch(MotionEvent.ACTION_MOVE,now,x,first + (last - first) * step / 12) }
        touch(MotionEvent.ACTION_UP,now,x,last)
        delay(150)
    }

    @Test fun rightSideSwipesAdjustVolumeAndStillAllowHeldAcceleration() = runBlocking<Unit> {
        val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC,max / 2,0)
        openOnline()
        val start = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        swipeVolume(right = true,up = true)
        assertTrue("Right swipe did not raise preview volume",app.prefs.previewVolume > 50)
        assertEquals(start,audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
        node("音量反馈"); awaitRate("1×")
        swipeVolume(right = true,up = false)
        val lowered = app.prefs.previewVolume
        assertTrue("Down swipe did not lower preview volume",lowered < 100)
        swipeVolume(right = false,up = true)
        assertEquals("Left gestures changed the volume",lowered,app.prefs.previewVolume)
        assertEquals(start,audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
        val box = bounds(node("播放画面")); val now = SystemClock.uptimeMillis(); val x = box.left + box.width() * 0.78f
        touch(MotionEvent.ACTION_DOWN,now,x,box.exactCenterY())
        try { delay(ViewConfiguration.getLongPressTimeout() + 200L); awaitRate("2×") }
        finally { touch(MotionEvent.ACTION_UP,now,x,box.exactCenterY()) }
        awaitRate("1×")
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun leftSwipesAdjustOnlyPreviewBrightnessAndRestoreItInBackgroundAndOnClose() = runBlocking<Unit> {
        val resolver = activity.contentResolver
        val systemBrightness = android.provider.Settings.System.getInt(resolver,android.provider.Settings.System.SCREEN_BRIGHTNESS,-1)
        val systemMode = android.provider.Settings.System.getInt(resolver,android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,-1)
        val activityBrightness = withContext(Dispatchers.Main) { activity.window.attributes.screenBrightness }
        openOnline()
        // Video now belongs to the Activity so the same surface can enter system PiP.
        val window = activity.window
        val original = withContext(Dispatchers.Main) { window.attributes.screenBrightness }
        val originalVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        swipeVolume(right = false,up = true)
        val raised = withContext(Dispatchers.Main) { window.attributes.screenBrightness }
        assertTrue("Left swipe did not set window brightness",raised in 0.6f..1f)
        node("亮度反馈"); awaitRate("1×")
        swipeVolume(right = false,up = false)
        val lowered = withContext(Dispatchers.Main) { window.attributes.screenBrightness }
        assertTrue("Down swipe did not lower brightness",lowered in 0.02f..1f && lowered < raised)
        assertEquals(originalVolume,audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
        assertNull("Brightness must have no toolbar button",description("亮度"))
        withContext(Dispatchers.Main) { app.prefs.autoClear = false }
        assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        withTimeout(5000) { while (!app.shield) delay(25) }
        assertEquals(original,withContext(Dispatchers.Main) { window.attributes.screenBrightness },0.001f)
        instrument.targetContext.startActivity(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeout(5000) { while (app.shield) delay(25) }
        withTimeout(5000) { while (withContext(Dispatchers.Main) { window.attributes.screenBrightness != lowered }) delay(25) }
        withContext(Dispatchers.Main) { app.closePreview() }
        withTimeout(5000) { while (withContext(Dispatchers.Main) { window.attributes.screenBrightness != original }) delay(25) }
        assertEquals(activityBrightness,withContext(Dispatchers.Main) { activity.window.attributes.screenBrightness },0.001f)
        assertEquals(systemBrightness,android.provider.Settings.System.getInt(resolver,android.provider.Settings.System.SCREEN_BRIGHTNESS,-1))
        assertEquals(systemMode,android.provider.Settings.System.getInt(resolver,android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,-1))
    }

    @Test fun volumeControlsChangeTheMediaStreamAndRestoreAfterMuting() = runBlocking<Unit> {
        openOnline(); click("音量")
        captureControls("player-volume-menu")
        val slider = node("音量进度")
        val args = android.os.Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,0.4f) }
        assertTrue(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,args))
        delay(200)
        assertEquals(40,app.prefs.previewVolume)
        assertEquals(previousVolume,audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
        click("静音"); assertEquals(0,app.prefs.previewVolume)
        click("恢复音量"); assertEquals(40,app.prefs.previewVolume)
        assertEquals(previousVolume,audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC))
        assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
        delay(300) // A global Back action finishes asynchronously in the popup's window.
        if (InstrumentationRegistry.getArguments().getString("capture_controls") == "true") {
            click("倍速"); captureControls("player-speed-menu")
            assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
            delay(300)
        }
        selectRate("1.5×")
        awaitRate("1.5×")
    }

    private suspend fun captureControls(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture_controls") != "true" || android.os.Build.VERSION.SDK_INT < 29) return
        delay(500)
        withContext(Dispatchers.Main) {
            val root = android.view.inspector.WindowInspector.getGlobalWindowViews().last { it.hasWindowFocus() && it.width > 0 }
            val bitmap = android.graphics.Bitmap.createBitmap(root.width,root.height,android.graphics.Bitmap.Config.ARGB_8888)
            try {
                // Render our fixture's own controls locally; FLAG_SECURE stays enabled.
                root.draw(android.graphics.Canvas(bitmap))
                java.io.File(activity.getExternalFilesDir(null),"$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            } finally { bitmap.recycle() }
        }
    }

    @Test fun seekingKeepsTheProgressBarVisibleAndEnabledWhileBuffering() = runBlocking<Unit> {
        openOnline()
        server.mediaLatencyMs = 1200
        fun progress() = description("播放进度") ?: find { it.rangeInfo != null && it.className?.toString() == "android.widget.SeekBar" }
        val bar = progress() ?: error("Missing seek bar")
        val before = bounds(bar)
        val args = android.os.Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0.9f) }
        assertTrue(bar.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
        for (step in 0..3) {
            delay(150)
            val during = progress()
            assertNotNull("Seek bar disappeared while buffering", during)
            assertTrue("Seek bar was disabled while buffering", during!!.isEnabled)
            assertEquals(before, bounds(during))
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun landscapeVideoUsesTheWholeWindowAndHidesSystemBars() = runBlocking<Unit> {
        openOnline()
        withContext(Dispatchers.Main) { activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
        withTimeout(10000) { while (activity.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) delay(50) }
        delay(1000)
        withContext(Dispatchers.Main) {
            fun texture(view: android.view.View): android.view.TextureView? {
                if (view is org.mozilla.geckoview.GeckoView) return null
                if (view is android.view.TextureView) return view
                if (view is android.view.ViewGroup) for (index in 0 until view.childCount) texture(view.getChildAt(index))?.let { return it }
                return null
            }
            // The browser can also use a TextureView; exclude its subtree above.
            val video = android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOf { texture(it) }
            val root = video.rootView
            val coverage = video.width.toDouble() * video.height / (root.width.toDouble() * root.height)
            assertTrue("Controls reserve video space: coverage=$coverage", coverage > 0.7)
            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(root)!!
            assertFalse("System bars remain visible", insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.systemBars()))
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun portraitVideoKeepsItsAspectAndUsesTheLandscapeHeight() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.previewResource = ResourcePreview(resource().copy(url = "${server.base}/portrait.m3u8"))
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        withTimeout(10000) { while (activity.resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) delay(50) }
        delay(2000)
        withContext(Dispatchers.Main) {
            fun texture(view: android.view.View): android.view.TextureView? {
                if (view is org.mozilla.geckoview.GeckoView) return null
                if (view is android.view.TextureView) return view
                if (view is android.view.ViewGroup) for (index in 0 until view.childCount) texture(view.getChildAt(index))?.let { return it }
                return null
            }
            val video = android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOf { texture(it) }
            assertEquals(90.0 / 160, video.width.toDouble() / video.height, 0.02)
            assertTrue("Portrait video loses landscape height", video.height >= video.rootView.height * 0.95)
        }
    }

    @Test fun onlinePlayerChangesRateRestoresHeldRateAndDownloadsThePlayingVariant() = runBlocking<Unit> {
        val request = ResourcePreview(resource(), 90)
        withContext(Dispatchers.Main) { app.previewResource = request }
        node("暂停"); delay(1500)
        selectRate("1.5×")
        hold(MotionEvent.ACTION_UP, "2×", "1.5×")
        hold(MotionEvent.ACTION_CANCEL, "2×", "1.5×")
        click("下载")
        withTimeout(15_000) { while (app.downloads.tasks.isEmpty()) delay(50) }
        val task = withContext(Dispatchers.Main) { app.downloads.tasks.single() }
        assertEquals("${server.base}/low.m3u8", task.selection)
        withTimeout(30_000) { while (task.state != DownloadState.COMPLETE) {
            assertNotEquals(task.error, DownloadState.FAILED, task.state); delay(50)
        } }
        node("已下载")
        assertSame(request, withContext(Dispatchers.Main) { app.previewResource })
        assertEquals(1, app.downloads.tasks.size)
        awaitRate("1.5×")
        assertTrue(server.requests.all { it.headers["cookie"] == "fixture=source" })
        withContext(Dispatchers.Main) { app.prefs.autoClear = false }
        val box = bounds(node("播放画面")); val began = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, began, box.exactCenterX(), box.exactCenterY())
        try {
            delay(ViewConfiguration.getLongPressTimeout() + 200L); awaitRate("2×")
            automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            withTimeout(5000) { while (!app.shield) delay(25) }
            // Playback pauses after the activity is stopped; a transient pause also occurs
            // while expanding system PiP and must not be mistaken for leaving the app.
            withTimeout(5000) { while (withContext(Dispatchers.Main) {
                activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) || app.playback.nativePlayer?.playWhenReady != false
            }) delay(25) }
        } finally { runCatching { touch(MotionEvent.ACTION_CANCEL, began, box.exactCenterX(), box.exactCenterY()) } }
        instrument.targetContext.startActivity(Intent(instrument.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeout(5000) { while (app.shield) delay(25) }
        awaitRate("1.5×"); node("播放")
    }

    @Test fun offlinePlayerSupportsRateSelectionAndHoldingDoesNotStartPausedPlayback() = runBlocking<Unit> {
        val task = withContext(Dispatchers.Main) { app.downloads.enqueue(resource(), "${server.base}/low.m3u8") }
        withTimeout(30_000) { while (task.state != DownloadState.COMPLETE) { assertNotEquals(task.error, DownloadState.FAILED, task.state); delay(50) } }
        withContext(Dispatchers.Main) { app.previewTask = task }
        node("暂停"); delay(1000)
        selectRate("1.25×")
        hold(MotionEvent.ACTION_UP, "2×", "1.25×")
        click("暂停"); node("播放")
        hold(MotionEvent.ACTION_UP, "1.25×", "1.25×")
        node("播放")
        selectRate("3×")
        click("播放"); node("暂停"); delay(300)
        hold(MotionEvent.ACTION_CANCEL, "3×", "3×")
        assertNull(description("下载"))
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun einkChangesPreserveProtectedDownloadPlaybackAndItsVideoSurface() = runBlocking<Unit> {
        val task = withContext(Dispatchers.Main) { app.downloads.enqueue(resource(),"${server.base}/low.m3u8") }
        withTimeout(30000) { while (task.state != DownloadState.COMPLETE) { assertNotEquals(task.error,DownloadState.FAILED,task.state); delay(50) } }
        withContext(Dispatchers.Main) { app.prefs.eink = true; app.prefs.einkBinary = false; app.previewTask = task }
        node("暂停"); delay(1000); selectRate("1.25×")
        fun texture(view: android.view.View): android.view.TextureView? {
            if (view is org.mozilla.geckoview.GeckoView) return null
            if (view is android.view.TextureView) return view
            return if (view is android.view.ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { texture(view.getChildAt(it)) } else null
        }
        fun video() = android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOf { texture(it) }
        val initial = withContext(Dispatchers.Main) { video() }
        for ((ink,binary) in listOf(true to true,false to true,true to false)) {
            withContext(Dispatchers.Main) { app.prefs.eink = ink; app.prefs.einkBinary = binary }
            delay(400); awaitRate("1.25×")
            withContext(Dispatchers.Main) {
                assertSame("Changing display mode must retain the playing texture",initial,video())
                val flags = (initial.rootView.layoutParams as android.view.WindowManager.LayoutParams).flags
                assertTrue("Media previews must retain FLAG_SECURE",flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            assertSame(task,app.previewTask)
        }
        click("暂停"); node("播放")
    }
}
