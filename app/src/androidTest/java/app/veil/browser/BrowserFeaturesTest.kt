package app.veil.browser

import app.veil.TestLanguage
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.AppState
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.core.Engine
import app.veil.core.Search
import app.veil.core.SniffDepth
import app.veil.core.Prefs
import app.veil.core.MenuLayout
import app.veil.core.AppIconPreset
import app.veil.core.AppIcons
import app.veil.download.*
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class BrowserFeaturesTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: AppState
    private lateinit var activity: MainActivity
    private lateinit var server: FixtureServer
    private var oldClear = false
    private var oldTheme = 0; private var oldSecure = false
    @androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
    @Before fun setup() = runBlocking<Unit> {
        val rotation = InstrumentationRegistry.getArguments().getString("validation_rotation")?.toIntOrNull()
        server = FixtureServer(instrument.context.assets)
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            org.mozilla.geckoview.GeckoPreferenceController.clearGeckoUserPref("browser.translations.logLevel").awaitValue()
            oldClear = app.prefs.autoClear; app.prefs.autoClear = true
            oldTheme = app.prefs.theme; oldSecure = app.prefs.noScreenshots; app.prefs.noScreenshots = false
            app.closePreview(); app.menuOpen = false; app.settingsOpen = false; app.settingsPage = null
            app.translations.tab = null; app.browser.closeAll(); app.downloads.wipe()
        }
        await { !app.downloads.loading }
        rotation?.let { expected ->
            withContext(Dispatchers.Main) {
                activity.requestedOrientation = if (expected % 2 == 0) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            await { activity.resources.configuration.orientation == if (expected % 2 == 0)
                android.content.res.Configuration.ORIENTATION_PORTRAIT else android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.settingsOpen = false; app.settingsPage = null; app.translations.tab = null; app.sniffOpen = false
            app.closePreview(); app.browser.closeAll(); app.downloads.wipe(); app.prefs.autoClear = oldClear
            app.prefs.theme = oldTheme; app.prefs.noScreenshots = oldSecure; activity.finish()
        }
        server.close()
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private fun find(label: String): AccessibilityNodeInfo? = find { it.text?.toString() == label || it.contentDescription?.toString() == label }
    private fun find(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrument.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (matches(node)) return node
            for (i in 0 until node.childCount) visit(node.getChild(i))?.let { return it }
            return null
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun node(label: String, horizontal: Boolean = false): AccessibilityNodeInfo = try { withTimeout(15000) {
        var forward = true
        var previous = ""
        fun signature(item: AccessibilityNodeInfo): String = "${item.text}${item.contentDescription}" +
            android.graphics.Rect().also { item.getBoundsInScreen(it) }.toString() +
            (0 until item.childCount).joinToString { item.getChild(it)?.let { child -> signature(child) }.orEmpty() }
        while (true) {
            find(label)?.let { if (it.isVisibleToUser) return@withTimeout it }
            val scroller = find { item -> item.isVisibleToUser && item.isScrollable && if (horizontal) {
                item.className?.toString() == "android.widget.HorizontalScrollView" || item.actionList.any {
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id ||
                        it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
                }
            } else {
                item.className?.toString() == "android.widget.ScrollView" || item.actionList.any {
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id ||
                        it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
                }
            } }
            if (scroller != null) {
                val current = signature(scroller)
                if (current == previous) forward = !forward
                previous = current
                scroller.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                delay(350)
            } else delay(50)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    } } catch (e: TimeoutCancellationException) { throw AssertionError("Missing '$label' on settings page ${app.settingsPage}",e) }
    private suspend fun tap(label: String, horizontal: Boolean = false) {
        val node = node(label,horizontal)
        var item: AccessibilityNodeInfo? = node
        while (item != null && !item.isClickable) item = item.parent
        assertTrue("Cannot click $label",item?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true); delay(150)
    }
    private suspend fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture_features") != "true") return
        delay(1000)
        val folder = File(activity.getExternalFilesDir(null),"feature-validation").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { image -> File(folder,"$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; image.recycle() }
    }
    @Test fun settingsHaveTwoLevelsAndTheAboutEntryKeepsItsHiddenGesture() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.settingsOpen = true }
        capture("settings-root")
        tap("搜索"); await { app.settingsPage == SettingsPage.SEARCH }; node("快捷搜索")
        tap("返回"); await { app.settingsPage == null && app.settingsOpen }
        tap("个性化"); node("菜单显示文字"); node("自定义菜单")
        capture("settings-appearance")
        tap("返回"); tap("关于"); repeat(7) { tap("版本") }; await { app.vaultSetupOpen }
        withContext(Dispatchers.Main) { app.vaultSetupOpen = false }
        withContext(Dispatchers.Main) { app.settingsPage = null; app.prefs.theme = 2 }; capture("settings-root-dark")
    }
    @Test fun browserIdentityPresetsApplyOnTheFirstTap() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/identity-action") }
        await { !tab.loading && !tab.covering }
        withContext(Dispatchers.Main) { app.identityTab = tab }
        node("默认（Firefox 安卓）"); assertNull(find("应用"))
        capture("identity-default")
        tap("Chrome 安卓")
        await { app.identityTab == null && tab.identity.id == "chrome_android" }
        assertFalse(tab.desktop)
        withContext(Dispatchers.Main) { app.identityTab = tab }
        tap("Firefox Windows")
        await { app.identityTab == null && tab.identity.id == "firefox_windows" && tab.desktop }
        withContext(Dispatchers.Main) { app.identityTab = tab }
        tap("默认（Firefox 安卓）")
        await { app.identityTab == null && tab.identity.id == "default" && !tab.desktop }
    }
    @Test fun appIconPresetsKeepTheLauncherAndBrowserLinksAvailable() = runBlocking<Unit> {
        val previous = app.icons.current
        try {
            withContext(Dispatchers.Main) { app.settingsOpen = true; app.settingsPage = null }
            tap("个性化"); tap("软件图标"); node("自定义桌面图标")
            capture("app-icons")
            val pm = activity.packageManager
            for (preset in listOf(AppIconPreset.WHITE,AppIconPreset.INDIGO,AppIconPreset.MIST,AppIconPreset.BLACK)) {
                tap(preset.label); await { app.icons.current == preset }
                assertEquals(preset.id,Prefs(activity).appIcon)
                val launches = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(activity.packageName),0)
                assertEquals(1,launches.size)
                assertEquals(preset.component(activity).className,launches.single().activityInfo.name)
                assertEquals("app.veil.BrowserActivity",launches.single().activityInfo.targetActivity)
                val link = pm.resolveActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://example.test/"))
                    .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(activity.packageName),android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                assertEquals("app.veil.BrowserActivity",link?.activityInfo?.name)
                assertFalse(activity.isFinishing)
            }
            tap("返回"); assertEquals(SettingsPage.APPEARANCE,app.settingsPage)
        } finally { withContext(Dispatchers.Main) { app.icons.select(previous) } }
    }
    @Test fun customIconUsesABoundedCropAndAShortcutWithoutBrowsingData() = runBlocking<Unit> {
        val saved = File(activity.noBackupFilesDir,"launcher-icon.png")
        val previous = saved.takeIf { it.isFile }?.readBytes()
        val source = File(activity.cacheDir,"icon-source-test.png")
        val bitmap = android.graphics.Bitmap.createBitmap(1600,800,android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).apply {
            drawColor(android.graphics.Color.RED)
            drawRect(400f,0f,1200f,800f,android.graphics.Paint().apply { color = android.graphics.Color.GREEN })
        }
        try {
            source.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
            val imported = withContext(Dispatchers.IO) { app.icons.importCustom(android.net.Uri.fromFile(source)) }
            try {
                assertEquals(512,imported.width); assertEquals(512,imported.height)
                assertEquals(android.graphics.Color.GREEN,imported.getPixel(256,256))
                val shortcut = app.icons.shortcut(imported)
                assertEquals(AppIcons.CUSTOM_ID,shortcut.id)
                assertEquals(app.icons.current.component(activity),shortcut.activity)
                assertEquals("app.veil.BrowserActivity",shortcut.intent?.component?.className)
                assertNull(shortcut.intent?.data); assertNull(shortcut.intent?.extras)
            } finally { imported.recycle() }
            assertTrue(saved.length() in 1..2_097_152)
            withContext(Dispatchers.Main) { app.settingsOpen = true; app.settingsPage = SettingsPage.ICONS }
            node("自定义图标"); node("添加到桌面"); capture("app-icons-custom")
            tap("更换图片"); await { app.pickingAppIcon }
            withTimeout(15000) {
                while (instrument.uiAutomation.rootInActiveWindow?.packageName?.toString()?.let {
                        it.contains("providers.media") || it.contains("documentsui")
                    } != true) delay(100)
            }
            delay(500)
            val down = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.KeyEvent.ACTION_DOWN,android.view.KeyEvent.ACTION_UP)) {
                val event = android.view.KeyEvent(down,android.os.SystemClock.uptimeMillis(),action,android.view.KeyEvent.KEYCODE_BACK,0)
                instrument.uiAutomation.injectInputEvent(event,true)
            }
            await { !app.pickingAppIcon }
            assertFalse(activity.isFinishing)
            if (InstrumentationRegistry.getArguments().getString("launcher_pin") == "true") {
                val manager = activity.getSystemService(android.content.pm.ShortcutManager::class.java)
                assertTrue(manager.isRequestPinShortcutSupported)
                tap("添加到桌面")
                node("Add to home screen"); tap("Add to home screen")
                await { manager.pinnedShortcuts.any { it.id == AppIcons.CUSTOM_ID } }
                val preset = app.icons.current
                try {
                    withContext(Dispatchers.Main) { app.icons.select(AppIconPreset.WHITE) }
                    assertEquals(AppIconPreset.WHITE.component(activity),manager.pinnedShortcuts.first { it.id == AppIcons.CUSTOM_ID }.activity)
                } finally { withContext(Dispatchers.Main) { app.icons.select(preset) } }
            }
        } finally {
            source.delete()
            if (previous == null) saved.delete() else saved.writeBytes(previous)
        }
    }
    @Test fun shortcutPrefixShowsItsEngineAndSendsNothingBeforeGo() = runBlocking<Unit> {
        val old = listOf(app.prefs.engineId,app.prefs.customEngines,app.prefs.searchShortcuts)
        try {
            withContext(Dispatchers.Main) {
                app.prefs.customEngines = org.json.JSONArray().put(org.json.JSONObject().put("id","shortcut-fixture").put("name","Fixture").put("template","${server.base}/page/shortcut?q=%s")).toString()
                app.prefs.searchShortcuts = "{}"; app.prefs.engineId = "bing"
                val engine = Search.all(app.prefs).first { it.id == "shortcut-fixture" }
                assertNull(Search.setShortcut(app.prefs,engine,"fx"))
                assertNotNull(Search.setShortcut(app.prefs,engine,"g"))
                app.browser.newTab(); app.editing = true
            }
            val field = withTimeout(10000) { while (true) { find { it.className?.toString() == "android.widget.EditText" }?.let { return@withTimeout it }; delay(50) }; error("field") }
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"fx example.com words")
            }))
            node("Fixture"); capture("shortcut-search")
            assertTrue(server.requests.none { it.path.startsWith("/page/shortcut") })
            assertEquals("bing",app.prefs.engineId)
            tap("前往")
            await { server.requests.any { it.path == "/page/shortcut?q=example.com+words" } }
            assertEquals("bing",app.prefs.engineId)
        } finally { withContext(Dispatchers.Main) {
            app.editing = false; app.prefs.engineId=old[0];app.prefs.customEngines=old[1];app.prefs.searchShortcuts=old[2]
        } }
    }
    @Test fun languageModelsCanBeInstalledWithNativeProgress() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("translation_model_install") != "true") return@runBlocking
        withContext(Dispatchers.Main) { app.translations.load() }
        assertNull(app.translations.error)
        val code = app.prefs.translationTarget
        assertTrue(app.translations.models.any { it.language.code == code })
        withContext(Dispatchers.Main) { app.translations.deleteModel(code); app.settingsOpen = true; app.settingsPage = SettingsPage.TRANSLATION }
        await { !app.translations.busy }
        node("可安装"); capture("translation-packages")
        val transfer = withContext(Dispatchers.Main) { app.scope.launch { app.translations.installModel(code) } }
        await { app.translations.download != null || transfer.isCompleted }
        capture("translation-downloading")
        withTimeout(300000) { transfer.join() }
        assertNull(app.translations.downloadErrors[code])
        assertTrue(app.translations.models.any { it.language.code == code && it.isDownloaded })
        capture("translation-installed")
    }
    @Test fun deepDecodingIsOptInAndInlineManifestsUseTheDocumentBaseWithoutRequests() = runBlocking<Unit> {
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\n../ts/segment000.ts\n#EXT-X-ENDLIST\n"
        val encoded = org.json.JSONObject.quote(manifest)
        server.addPage("page/deep","""<!doctype html><html lang="en"><title>Deep fixture</title><script>
            setTimeout(() => { JSON.parse(JSON.stringify({media:$encoded})); },1000);
            </script><main><img src="/small.png" width="400" height="400"></main>""")
        val image = instrument.context.assets.open("scan/single.png").use { it.readBytes() }; server.add("small.png",image); server.type("small.png","image/png")
        val normal = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/deep") }
        await { !normal.loading && !normal.covering }; delay(1500)
        assertFalse(normal.sniffer.resources.any { it.inlineManifest.isNotEmpty() })
        withContext(Dispatchers.Main) { normal.sniffer.setDeep(true,normal.url); normal.session.reload() }
        await { normal.sniffer.resources.any { it.inlineManifest.isNotEmpty() } }
        val resource = normal.sniffer.resources.single { it.inlineManifest.isNotEmpty() }
        val count = server.requests.size
        val plan = withContext(Dispatchers.IO) { app.downloads.planner.inspect("inline",resource) }
        assertEquals("${server.base}/ts/segment000.ts",plan.choose("").tracks.single().segments.single().url)
        assertEquals(count,server.requests.size)
        withContext(Dispatchers.Main) { normal.sniffer.setDeep(false,normal.url); normal.session.reload() }
        await { !normal.loading }; delay(1500)
        assertFalse(normal.sniffer.resources.any { it.inlineManifest.isNotEmpty() })
    }
    @Test fun sniffDepthLevelsChangeDetectionAndPersist() = runBlocking<Unit> {
        val old = app.prefs.sniffDepth
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\n../ts/segment000.ts\n#EXT-X-ENDLIST\n"
        server.add("depth-stream",manifest.toByteArray()); server.type("depth-stream","application/octet-stream")
        val parsed = org.json.JSONObject.quote(org.json.JSONObject().put("media",manifest).toString())
        server.addPage("page/depth","""<!doctype html><title>Depth fixture</title><h1>Media page</h1><script>
            document.cookie='fixture=source; path=/';
            fetch('/depth-stream').then(r=>r.text());
            setInterval(()=>JSON.parse($parsed),250);
            </script>""")
        try {
            for (level in SniffDepth.entries) {
                withContext(Dispatchers.Main) { app.setSniffDepth(level) }
                assertEquals(level.ordinal,Prefs(activity).sniffDepth)
                for (private in listOf(false,true)) {
                    val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/depth",vault = private) }
                    await { !tab.loading && !tab.covering }
                    assertEquals(level,tab.sniffer.depth)
                    if (level != SniffDepth.BASIC) await { tab.sniffer.resources.any { it.url.endsWith("/depth-stream") } }
                    if (level == SniffDepth.DEEP) await { tab.sniffer.resources.any { it.inlineManifest.isNotEmpty() } }
                    delay(750)
                    assertEquals(level == SniffDepth.DEEP,tab.sniffer.resources.any { it.inlineManifest.isNotEmpty() })
                    if (level == SniffDepth.BASIC) assertTrue(tab.sniffer.resources.isEmpty())
                    assertTrue(tab.sniffer.resources.all { it.vault == private })
                    withContext(Dispatchers.Main) { app.browser.close(tab) }
                }
            }
        } finally { withContext(Dispatchers.Main) { app.setSniffDepth(SniffDepth.from(old)) } }
    }
    @Test fun sniffDepthSliderAndPrivacyHelpUseNativeSettings() = runBlocking<Unit> {
        val old = app.prefs.sniffDepth
        val oldEnabled = app.prefs.sniffEnabled
        try {
            withContext(Dispatchers.Main) { app.setSniffEnabled(true); app.settingsOpen = true; app.settingsPage = null }
            tap("下载"); tap("嗅探"); node("标准"); capture("sniff-depth-standard")
            tap("默认开启嗅探"); await { !app.prefs.sniffEnabled }
            tap("默认开启嗅探"); await { app.prefs.sniffEnabled }
            tap("基础"); await { app.prefs.sniffDepth == 0 }
            val slider = withTimeout(10000) {
                while (true) {
                    find { it.rangeInfo != null }?.let { return@withTimeout it }
                    delay(50)
                }
                @Suppress("UNREACHABLE_CODE") error("Missing depth slider")
            }
            assertEquals(0f,slider.rangeInfo!!.min); assertEquals(2f,slider.rangeInfo!!.max)
            assertTrue(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,android.os.Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,2f)
            }))
            await { app.prefs.sniffDepth == 2 }; node("深入"); capture("sniff-depth-deep")
            tap("标准"); await { app.prefs.sniffDepth == 1 }
            delay(150)
            val bounds = android.graphics.Rect().also { find { it.rangeInfo != null }!!.getBoundsInScreen(it) }
            val down = android.os.SystemClock.uptimeMillis()
            for (index in 0..8) {
                val action = when (index) { 0 -> android.view.MotionEvent.ACTION_DOWN; 8 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }
                val x = bounds.exactCenterX()+(bounds.left+8-bounds.exactCenterX())*(index/8f)
                val event = android.view.MotionEvent.obtain(down,android.os.SystemClock.uptimeMillis(),action,x,bounds.exactCenterY(),0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrument.uiAutomation.injectInputEvent(event,true)) } finally { event.recycle() }
                delay(30)
            }
            await { app.prefs.sniffDepth == 0 }
            tap("返回"); assertEquals(SettingsPage.DOWNLOAD,app.settingsPage)
            tap("返回"); tap("隐私与安全")
            assertNull(find { it.text?.toString()?.contains("服务商仍能看到") == true })
            tap("使用说明")
            node("加密 DNS"); capture("privacy-help-expanded")
            node("选择服务商后加密查询域名，服务商仍能看到查询内容。当前模式在查询失败时可能回退系统 DNS，也不会隐藏你的 IP 地址。")
            tap("使用说明")
            assertNull(find { it.text?.toString()?.contains("服务商仍能看到") == true })
            capture("privacy-help-collapsed")
        } finally { withContext(Dispatchers.Main) { app.setSniffDepth(SniffDepth.from(old)); app.setSniffEnabled(oldEnabled) } }
    }
    @Test fun disabledSniffingStartsFromTheMenuForOnePageOnly() = runBlocking<Unit> {
        val oldEnabled = app.prefs.sniffEnabled; val oldDepth = app.prefs.sniffDepth
        val oldMenu = app.menu.layout
        val manifest = org.json.JSONObject.quote(org.json.JSONObject().put("media","#EXTM3U\n#EXT-X-ENDLIST\n").toString())
        val html = """<!doctype html><title>Manual sniff fixture</title><h1>Page content</h1><script>
            document.cookie='fixture=source; path=/'; fetch('/manual-video.mp4').then(r=>r.arrayBuffer());
            setInterval(()=>JSON.parse($manifest),250);
            </script>"""
        server.addPage("page/manual",html); server.addPage("page/manual-next",html)
        server.add("manual-video.mp4",server.bytes("fmp4/init.mp4")); server.type("manual-video.mp4","video/mp4")
        try {
            withContext(Dispatchers.Main) { app.setSniffEnabled(false); app.setSniffDepth(SniffDepth.DEEP); app.menu.change(MenuLayout.defaults()) }
            val normal = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/manual") }
            val private = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/manual",vault = true) }
            await { !normal.loading && !private.loading }; delay(750)
            assertTrue(normal.sniffer.resources.isEmpty()); assertTrue(private.sniffer.resources.isEmpty())
            assertFalse(normal.sniffer.enabled); assertFalse(private.sniffer.enabled)
            assertFalse(Prefs(activity).sniffEnabled)
            withContext(Dispatchers.Main) { app.browser.select(normal); app.menuOpen = true }
            tap("嗅探")
            await { normal.sniffer.resources.any { it.url.endsWith("/manual-video.mp4") } && normal.sniffer.resources.any { it.inlineManifest.isNotEmpty() } }
            assertTrue(app.sniffOpen); assertFalse(app.prefs.sniffEnabled)
            assertTrue(normal.sniffer.enabled); assertFalse(private.sniffer.enabled); assertTrue(private.sniffer.resources.isEmpty())
            withContext(Dispatchers.Main) { app.sniffOpen = false; normal.session.loadUri("${server.base}/page/manual-next") }
            await { normal.url.endsWith("/page/manual-next") && !normal.loading }; delay(750)
            assertFalse(normal.sniffer.enabled); assertTrue(normal.sniffer.resources.isEmpty())
            withContext(Dispatchers.Main) { app.setSniffEnabled(true) }
            await { normal.sniffer.resources.any { it.url.endsWith("/manual-video.mp4") } }
            withContext(Dispatchers.Main) { app.setSniffEnabled(false) }
            assertTrue(normal.sniffer.resources.isEmpty()); assertFalse(normal.sniffer.enabled)
        } finally { withContext(Dispatchers.Main) {
            app.menu.change(oldMenu); app.setSniffDepth(SniffDepth.from(oldDepth)); app.setSniffEnabled(oldEnabled)
        } }
    }
    @Test fun sniffDepthChangesInsideTheOpenPanelAndLabelsAlignWithTheScale() = runBlocking<Unit> {
        val old = app.prefs.sniffDepth
        val oldEnabled = app.prefs.sniffEnabled
        try {
            withContext(Dispatchers.Main) { app.setSniffEnabled(true); app.setSniffDepth(SniffDepth.STANDARD) }
            server.addPage("page/inline-depth","<!doctype html><title>Inline depth fixture</title><h1>Media</h1>")
            val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/inline-depth") }
            await { !tab.loading && !tab.covering }
            withContext(Dispatchers.Main) { app.openSniffer() }
            node("标准"); assertNull(find("深入")); assertNull(find("基础"))
            capture("inline-sniff-depth-standard")
            val firstSlider = find { it.rangeInfo != null }!!
            assertTrue(firstSlider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,android.os.Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,2f)
            }))
            await { app.prefs.sniffDepth == 2 && tab.sniffer.depth == SniffDepth.DEEP }
            assertTrue(app.sniffOpen); assertFalse(app.settingsOpen)
            capture("inline-sniff-depth")
            val slider = find { it.rangeInfo != null }!!
            assertTrue(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,android.os.Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,0f)
            }))
            await { app.prefs.sniffDepth == 0 && tab.sniffer.depth == SniffDepth.BASIC }
            assertTrue(app.sniffOpen); assertFalse(app.settingsOpen)
            val title = android.graphics.Rect().also { node("嗅探深度").getBoundsInScreen(it) }
            val track = android.graphics.Rect().also { find { it.rangeInfo != null }!!.getBoundsInScreen(it) }
            assertTrue(kotlin.math.abs(title.centerY()-track.centerY()) <= 2)
            assertTrue("Inline scale must keep a compact touch area",track.height() <= activity.resources.displayMetrics.density*56)
        } finally { withContext(Dispatchers.Main) { app.sniffOpen = false; app.setSniffDepth(SniffDepth.from(old)); app.setSniffEnabled(oldEnabled) } }
    }
    @Test fun downloadsFilterTypesAndClearSelectionAcrossCategories() = runBlocking<Unit> {
        val fixtures = ResourceKind.entries.map { kind ->
            DownloadTask("type-${kind.name}",false,CryptoFile.key(),System.currentTimeMillis(),Resource("${server.base}/${kind.name.lowercase()}",
                when(kind) { ResourceKind.VIDEO -> "video/mp4"; ResourceKind.AUDIO -> "audio/mpeg"; ResourceKind.IMAGE -> "image/png"; else -> "application/zip" },
                100,kind,emptyMap(),server.base,"",false)).apply { name = "${kind.name}-fixture"; state = DownloadState.COMPLETE }
        }
        val ongoing = DownloadTask("type-pending",false,CryptoFile.key(),System.currentTimeMillis(),fixtures[0].resource).apply {
            name = "Pending-video-fixture"; state = DownloadState.PAUSED
        }
        val private = DownloadTask("private-video",true,CryptoFile.key(),System.currentTimeMillis(),fixtures[0].resource.copy(vault = true)).apply {
            name = "Private-video-fixture"; state = DownloadState.COMPLETE
        }
        val document = DownloadTask("type-document",false,CryptoFile.key(),System.currentTimeMillis(),Resource("${server.base}/document",
            "application/pdf",100,ResourceKind.OTHER,emptyMap(),server.base,"",false)).apply {
            name = "DOCUMENT-fixture"; state = DownloadState.COMPLETE
        }
        val privateDocument = DownloadTask("private-document",true,CryptoFile.key(),System.currentTimeMillis(),document.resource.copy(vault = true)).apply {
            name = "Private-document-fixture"; state = DownloadState.COMPLETE
        }
        val tasks = fixtures+ongoing+private+document+privateDocument
        try {
            withContext(Dispatchers.Main) { app.downloads.tasks.addAll(tasks); app.openDownloads() }
            node("VIDEO-fixture"); node("AUDIO-fixture"); assertNull(find("Private-video-fixture"))
            tap("视频",horizontal = true); node("VIDEO-fixture"); node("Pending-video-fixture"); node("进行中"); node("已完成")
            assertNull(find("AUDIO-fixture")); capture("downloads-video-category")
            tap("选择"); tap("VIDEO-fixture"); node("已选 1")
            tap("图片",horizontal = true); node("已选 0"); node("IMAGE-fixture"); assertNull(find("VIDEO-fixture"))
            tap("返回"); tap("音频",horizontal = true); node("AUDIO-fixture"); assertNull(find("IMAGE-fixture"))
            tap("文档",horizontal = true); node("DOCUMENT-fixture"); assertNull(find("OTHER-fixture")); assertNull(find("Private-document-fixture"))
            capture("downloads-document-category")
            tap("其他",horizontal = true); node("OTHER-fixture"); assertNull(find("AUDIO-fixture")); assertNull(find("DOCUMENT-fixture"))
            tap("全部",horizontal = true); node("VIDEO-fixture"); node("AUDIO-fixture"); capture("downloads-all-categories")
            withContext(Dispatchers.Main) { app.downloadsPrivate = true }
            node("Private-video-fixture"); assertNull(find("VIDEO-fixture")); assertNull(find("AUDIO-fixture"))
            tap("文档",horizontal = true); node("Private-document-fixture"); assertNull(find("DOCUMENT-fixture")); assertNull(find("Private-video-fixture"))
        } finally { withContext(Dispatchers.Main) {
            app.downloadsOpen = false; app.downloadsPrivate = false; app.downloads.tasks.removeAll(tasks.toSet())
            tasks.forEach { it.key.fill(0) }
        } }
    }
    @Test fun defaultMenuPowerButtonClosesTheBrowserAndPausesTransfers() = runBlocking<Unit> {
        val oldLayout = app.menu.layout
        val oldCookies = app.prefs.keepCookies
        server.throttle = true; server.throttleMs = 60
        val resource = Resource("${server.base}/bytes/67108864/exit.bin","application/octet-stream",67108864,ResourceKind.OTHER,
            mapOf("Cookie" to "fixture=source"),server.base,"Exit fixture",false)
        try {
            withContext(Dispatchers.Main) {
                app.prefs.autoClear = false; app.prefs.keepCookies = true
                app.menu.change(MenuLayout.defaults()); app.menu.finish()
            }
            val task = withContext(Dispatchers.Main) { app.downloads.enqueue(resource) }
            try { await { task.received > 65536 && task.active } }
            catch (e: Exception) { throw AssertionError("Exit fixture state=${task.state} bytes=${task.received} error=${task.error}",e) }
            val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/exit") }
            val private = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/exit-private",vault = true) }
            withContext(Dispatchers.Main) { app.browser.select(tab); app.menuOpen = true }
            node("翻译"); node("退出"); capture("new-default-menu")
            tap("退出")
            await { activity.isFinishing }
            withContext(Dispatchers.Main) {
                assertTrue(app.browser.tabs.isEmpty()); assertFalse(tab.session.isOpen); assertFalse(private.session.isOpen)
            }
            assertEquals(DownloadState.PAUSED,task.state); assertFalse(app.downloads.working)
            assertTrue(task.received > 65536); assertFalse(app.menuOpen); assertNull(app.vault.opened)
            val saved = withContext(Dispatchers.IO) { app.downloads.store.initialize() }
            assertEquals(DownloadState.PAUSED,saved.single { it.id == task.id }.state)
            saved.forEach { it.key.fill(0) }
            activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            await { app.browser.current?.home == true && app.browser.host === activity }
            withContext(Dispatchers.Main) { app.prefs.autoClear = true; app.menuOpen = true }
            tap("退出"); await { activity.isFinishing }
            assertTrue(app.browser.tabs.isEmpty()); assertTrue(app.downloads.tasks.none { it.state != DownloadState.COMPLETE })
        } finally { withContext(Dispatchers.Main) { app.menu.change(oldLayout); app.prefs.keepCookies = oldCookies } }
    }
    @Test fun sameDocumentNavigationDropsParentResourcesAndBadgesExcludeIcons() = runBlocking<Unit> {
        await { Engine.helper != null }
        val image = instrument.context.assets.open("scan/single.png").use { it.readBytes() }
        for (name in listOf("parent-cover.png","current-cover.png","current-icon.png")) { server.add(name,image); server.type(name,"image/png") }
        server.addPage("page/scope","""<!doctype html><title>Parent fixture</title><script>document.cookie='fixture=source; path=/';</script><main id="content">
          <img src="/parent-cover.png" width="240" height="240"></main><script>
          document.cookie='fixture=source; path=/';
          window.addEventListener('veil-next',()=>{
            history.pushState({},'', '/page/current'); document.title='Current fixture';
            content.innerHTML='<img src="/current-cover.png" width="240" height="240"><img src="/current-icon.png" width="32" height="32">';
          });
          setTimeout(()=>window.dispatchEvent(new Event('veil-next')),2500);
          </script>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/scope") }
        await { tab.sniffer.resources.any { it.url.endsWith("/parent-cover.png") } }
        await { tab.url.endsWith("/page/current") && tab.sniffer.resources.any { it.url.endsWith("/current-cover.png") && it.defaultVisible } &&
            tab.sniffer.resources.any { it.url.endsWith("/current-icon.png") && !it.defaultVisible } }
        assertFalse(tab.sniffer.resources.any { it.url.endsWith("/parent-cover.png") })
        assertEquals(1,tab.sniffer.defaultCount)
        withContext(Dispatchers.Main) { app.openSniffer() }
        node("嗅探 1"); node("图片 1"); node("显示小图和图标（1）")
        capture("sniff-current-page")
        tap("显示小图和图标（1）"); node("嗅探 2"); node("图片 2")
        assertEquals("Expanded small images must not affect the menu badge",1,tab.sniffer.defaultCount)
        withContext(Dispatchers.Main) { app.sniffOpen = false; app.menuOpen = true }
        var item: AccessibilityNodeInfo? = node("嗅探")
        var state: String? = null
        while (item != null && state == null) { state = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(item).stateDescription?.toString(); item = item.parent }
        assertEquals("1 项",state)
        withContext(Dispatchers.Main) { app.menuOpen = false }
    }
    private suspend fun openCapture(private: Boolean = false, finishEvent: String = "ended"): Pair<Tab,List<String>> {
        val parts = listOf("fmp4/init.mp4")+(0..3).map { "fmp4/index$it.m4s" }
        server.addPage("page/mse","""<!doctype html><title>MSE fixture</title><video id="v" muted></video><script>
          document.cookie='fixture=source; path=/'; const source=new MediaSource(); v.src=URL.createObjectURL(source);
          source.addEventListener('sourceopen',async()=>{ try {
            const buffer=source.addSourceBuffer('video/mp4; codecs="avc1.42c00b,mp4a.40.2"');
            for(const path of ${org.json.JSONArray(parts)}) {
              const bytes=await (await fetch('/'+path)).arrayBuffer();
              await new Promise((resolve,reject)=>{ buffer.addEventListener('updateend',resolve,{once:true}); buffer.addEventListener('error',reject,{once:true}); buffer.appendBuffer(bytes); });
            }
            source.endOfStream(); setTimeout(()=>document.dispatchEvent(new Event('$finishEvent')),4000);
          } catch(error) { document.title='MSE ERROR '+error; } });
          </script>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab(vault = private).also { it.home = false; it.sniffer.requestRecording(true); it.session.loadUri("${server.base}/page/mse") } }
        return tab to parts
    }
    @Test fun pageMseCaptureIsEncryptedAndExportsBothTracks() = runBlocking<Unit> {
        val (tab,parts) = openCapture()
        try { await { app.downloads.tasks.any { it.state == DownloadState.COMPLETE && it.resource.url.contains("#veil-capture-") } } }
        catch (e: Exception) { throw AssertionError("Capture title=${tab.title}, recording=${tab.sniffer.recording}, tasks=${app.downloads.tasks.map { it.state to it.error }}, requests=${server.requests.map { it.path }}",e) }
        val task = app.downloads.tasks.single(); assertTrue(task.received > 10000)
        val clear = parts.flatMap { server.bytes(it).asIterable() }.toByteArray()
        val stored = task.allParts.flatMap { app.downloads.store.blob(it.id).readBytes().asIterable() }.toByteArray()
        assertFalse(stored.contentEquals(clear))
        val output = File(activity.cacheDir,"capture-check.mp4")
        try {
            withContext(Dispatchers.IO) { Exporter(activity,app.downloads.store).export(task,android.net.Uri.fromFile(output)) }
            val extractor = android.media.MediaExtractor()
            try { extractor.setDataSource(output.absolutePath); assertEquals(2,extractor.trackCount) } finally { extractor.release() }
        } finally { output.delete() }
    }
    @Test fun captureStopsFromDownloadsAndDrmErasesCapturedData() = runBlocking<Unit> {
        val (tab,_) = openCapture(finishEvent = "unused")
        await { app.downloads.tasks.any { it.state == DownloadState.RECORDING && it.received > 10000 } }
        val task = app.downloads.tasks.single()
        withContext(Dispatchers.Main) { app.downloads.stopRecording(task) }
        await { task.state == DownloadState.COMPLETE }; assertFalse(tab.sniffer.recording)
        withContext(Dispatchers.Main) { app.browser.closeAll(); app.downloads.delete(task) }
        val (drmTab,_) = openCapture(finishEvent = "encrypted")
        await { app.downloads.tasks.any { it.state == DownloadState.RECORDING && it.received > 10000 } }
        val blocked = app.downloads.tasks.single(); val blobs = blocked.allParts.map { app.downloads.store.blob(it.id) }
        await { !drmTab.sniffer.recording && app.downloads.tasks.none { it.id == blocked.id } &&
            blocked.key.all { it == 0.toByte() } && blobs.all { !it.exists() } }
    }
    @Test fun lockingPrivateSpaceDestroysAnUnfinishedMseCapture() = runBlocking<Unit> {
        withContext(Dispatchers.Default) { app.vault.destroy(); check(app.vault.setCode("","capture-fixture-private")); check(app.vault.unlock("capture-fixture-private")) }
        withContext(Dispatchers.Main) { app.downloads.privateOpened() }
        try {
            openCapture(private = true,finishEvent = "unused")
            await { app.downloads.tasks.any { it.vault && it.state == DownloadState.RECORDING && it.received > 10000 } }
            val task = app.downloads.tasks.single(); val files = task.allParts.map { app.downloads.store.blob(it.id) }
            withContext(Dispatchers.Main) { app.lockVault() }
            await { app.downloads.tasks.none { it.vault } && task.key.all { it == 0.toByte() } && files.all { !it.exists() } }
        } finally { withContext(Dispatchers.Main) { app.lockVault(); app.vault.destroy() } }
    }
    @Test fun translationRuntimeMetadataAndDownloadSizeAreAvailableOnExplicitRequest() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("translation_metadata") != "true") return@runBlocking
        withContext(Dispatchers.Main) { app.translations.load() }
        assertNull(app.translations.error); assertTrue(app.translations.languages.isNotEmpty()); assertTrue(app.translations.targets.any { it.code == "zh-Hans" })
        val size = withContext(Dispatchers.Main) { app.translations.downloadSize("en") }
        assertTrue(size >= 0)
    }
    @Test fun translationLanguagePickersStayInThePanel() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("translation_metadata") != "true") return@runBlocking
        val previous = app.prefs.translationTarget
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/language-pickers") }
        await { !tab.loading && !tab.covering }
        try {
            withContext(Dispatchers.Main) { app.translations.tab = tab }
            await { !app.translations.busy && app.translations.targets.any { it.code == "fr" } }
            tap("目标语言"); node("法语"); capture("translation-target-picker"); tap("法语")
            await { app.prefs.translationTarget == "fr" }
            assertFalse(app.settingsOpen); assertSame(tab,app.translations.tab)
            node("网页翻译")
            tap("源语言"); node("日语"); tap("日语")
            assertSame(tab,app.translations.tab); assertFalse(app.settingsOpen)
            node("日语"); node("法语"); capture("translation-languages-selected")
        } finally { withContext(Dispatchers.Main) { app.prefs.translationTarget = previous; app.translations.tab = null } }
    }
    @Test fun completeM4sTracksAreSniffedAndExportAsOnePlayableMp4() = runBlocking<Unit> {
        val video = server.bytes("separate/v-init.mp4")+(0..3).flatMap { server.bytes("separate/video$it.m4s").asIterable() }.toByteArray()
        val audio = server.bytes("separate/a-init.mp4")+(0..4).flatMap { server.bytes("separate/audio$it.m4s").asIterable() }.toByteArray()
        server.add("complete-video.m4s",video); server.type("complete-video.m4s","video/mp4")
        server.add("complete-audio.m4s",audio); server.type("complete-audio.m4s","audio/mp4")
        server.addPage("page/complete","""<!doctype html><title>Complete media fixture</title><script>
            document.cookie='fixture=source; path=/'; fetch('/complete-video.m4s').then(r=>r.arrayBuffer()); fetch('/complete-audio.m4s').then(r=>r.arrayBuffer());
            </script>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/complete") }
        try { await { tab.sniffer.resources.count { it.name.endsWith(".m4s") } == 2 } }
        catch (e: Exception) { throw AssertionError("Complete files resources=${tab.sniffer.resources.map { it.name to it.kind }}, requests=${server.requests.map { it.path }}",e) }
        val item = tab.sniffer.resources.single { it.kind == ResourceKind.VIDEO }.copy(audioUrl = tab.sniffer.resources.single { it.kind == ResourceKind.AUDIO }.url)
        assertEquals("Complete audio/video tracks form one default item",1,tab.sniffer.defaultCount)
        val task = withContext(Dispatchers.Main) { app.downloads.enqueue(item) }
        await { task.state == DownloadState.COMPLETE || task.state == DownloadState.FAILED }; assertEquals(task.error,DownloadState.COMPLETE,task.state)
        assertEquals(2,task.tracks.size)
        val output = File(activity.cacheDir,"paired-check.mp4")
        try {
            withContext(Dispatchers.IO) { Exporter(activity,app.downloads.store).export(task,android.net.Uri.fromFile(output)) }
            val extractor = android.media.MediaExtractor()
            try { extractor.setDataSource(output.absolutePath); assertEquals(2,extractor.trackCount); assertTrue(extractor.getTrackFormat(0).getLong(android.media.MediaFormat.KEY_DURATION) > 3_000_000) }
            finally { extractor.release() }
        } finally { output.delete() }
    }
    @Test fun translationChangesThePageAndContinuesWithNewContent() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("translation_full") != "true") return@runBlocking
        server.addPage("page/translation","""<!doctype html><html lang="en"><title>Translation fixture</title><body>
          <h1>Welcome to the library</h1><p>This is a local test page. The library is open every day. You can read books and enjoy the quiet garden.</p>
          <script>let added=false; setInterval(()=>{
            if(/[\u4e00-\u9fff]/.test(document.body.innerText)) {
              if(!added){ added=true; const p=document.createElement('p'); p.id='later'; p.textContent='Fresh bread and warm milk are on the kitchen table.'; document.body.appendChild(p); }
              fetch('/page/translated?later='+(/[\u4e00-\u9fff]/.test(document.getElementById('later')?.textContent||'')));
            }
          },1000);</script></body></html>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/translation") }
        await { !tab.loading && !tab.covering }
        withContext(Dispatchers.Main) { app.translations.tab = tab }
        await { !app.translations.busy && app.translations.languages.isNotEmpty() && tab.translation.source.isNotBlank() }
        capture("translation-action")
        // Hold the document-readiness signal to cover a page still loading when its panel closes.
        withContext(Dispatchers.Main) { tab.loading = true }
        try {
            tap("翻译")
            await { app.translations.tab == null || find("下载并翻译") != null }
            if (find("下载并翻译") != null) tap("下载并翻译")
            await { app.translations.tab == null }
            delay(500)
            assertTrue("Translation must keep waiting after its panel closes",withContext(Dispatchers.Main) { tab.translation.busy })
        } finally { withContext(Dispatchers.Main) { tab.loading = false } }
        withTimeout(240000) { while (!withContext(Dispatchers.Main) { tab.translation.translated || tab.translation.error != null }) delay(200) }
        assertNull(tab.translation.error); assertTrue(tab.translation.translated)
        withTimeout(30000) { while (server.requests.none { it.path == "/page/translated?later=true" }) delay(200) }
        withContext(Dispatchers.Main) { app.translations.restore(tab) }; assertFalse(tab.translation.translated)
    }
}
