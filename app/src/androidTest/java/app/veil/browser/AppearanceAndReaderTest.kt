package app.veil.browser

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.R
import app.veil.ui.HomePage
import app.veil.ui.theme.VeilTheme
import app.veil.ui.theme.Light
import app.veil.ui.theme.Dark
import androidx.compose.ui.graphics.toArgb
import app.veil.core.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppearanceAndReaderTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: Map<String,*>
    private var oldLanguage = ""
    private var serial = 0
    private val capture get() = InstrumentationRegistry.getArguments().getString("capture_appearance") == "true"

    @Before fun setup() = runBlocking<Unit> {
        assertTrue("UI automation belongs on an emulator",android.os.Build.MODEL.contains("sdk",true))
        server = FixtureServer(instrument.context.assets)
        saved = instrument.targetContext.getSharedPreferences("veil",0).all
        oldLanguage = AppLanguage.tag
        activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            AppLanguage.select(activity,"zh-Hans")
            app.prefs.autoClear = false; app.prefs.noScreenshots = false
            app.prefs.interfaceStyle = 0; app.prefs.eink = false; app.prefs.theme = 1
            app.settingsOpen = false; app.menuOpen = false; app.sniffOpen = false; app.downloadsOpen = false; app.editing = false
            app.closePreview(); app.closeScan(); app.browser.closeAll(); app.applyAppearance()
        }
        await { Engine.helper != null }
        if (InstrumentationRegistry.getArguments().getString("test_rotation") == "1") withContext(Dispatchers.Main) {
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        val paragraphs = (1..45).joinToString("") { "<p>第 $it 段："+"阅读应当安静而清晰。正文提取在本机完成，图片使用已加载的内容，退出时仍能回到原来的位置。".repeat(5)+"</p>" }
        server.add("reader-image.png",instrument.context.assets.open("scan/single.png").use { it.readBytes() }); server.type("reader-image.png","image/png")
        server.addPage("page/reader","""<!doctype html><html lang="zh"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>安静阅读 · Veil</title><meta property="og:site_name" content="Veil 演示"><script>document.cookie='fixture=source;path=/';window.guard=0;</script>
            <style>body{margin:24px;font:18px/1.8 sans-serif}img{width:180px}</style></head><body style="overflow:auto"><nav>导航</nav><article><h1>安静阅读，从这里开始</h1>
            <p rel="author">Veil 示例作者</p><img src="/reader-image.png" onload="window.guard++"><a href="javascript:window.guard+=1000" onclick="window.guard+=100">不安全链接</a>
            $paragraphs<script>window.guard+=10;</script><iframe srcdoc="unsafe"></iframe><form><input value="private"></form></article></body></html>""")
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.readerSettingsOpen = false; app.settingsOpen = false; app.menuOpen = false; app.editing = false; app.browser.closeAll()
            app.prefs.interfaceStyle = saved["interface_style"] as? Int ?: 0
            app.prefs.glassTint = saved["glass_tint"] as? Int ?: 75
            app.prefs.eink = saved["eink"] as? Boolean ?: false
            app.prefs.einkContrast = saved["eink_contrast"] as? Boolean ?: true
            app.prefs.einkReducedMotion = saved["eink_reduced_motion"] as? Boolean ?: true
            app.prefs.theme = saved["theme"] as? Int ?: 0
            app.prefs.autoClear = saved["auto_clear"] as? Boolean ?: false
            app.prefs.noScreenshots = saved["no_screenshots"] as? Boolean ?: false
            app.prefs.readerPaging = saved["reader_paging"] as? Int ?: -1
            app.prefs.readerImages = saved["reader_images"] as? Boolean ?: true
            AppLanguage.select(activity,oldLanguage); app.applyAppearance(); activity.finish()
        }
        server.close()
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private suspend fun evaluate(tab: Tab,expression: String): JSONObject {
        val prefix = "VEIL_READER_${++serial}:"
        val title = withContext(Dispatchers.Main) { tab.title }
        withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.title="+JSONObject.quote(prefix)+"+JSON.stringify($expression))") }
        await { tab.title.startsWith(prefix) }
        val result = withContext(Dispatchers.Main) { JSONObject(tab.title.removePrefix(prefix)) }
        withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.title="+JSONObject.quote(title)+")") }
        await { tab.title == title }
        return result
    }
    private suspend fun screenshot(name: String) {
        if (!capture) return
        delay(600)
        val folder = File(activity.getExternalFilesDir(null),"appearance-validation").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(folder,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
        }
    }
    private fun find(label: String,textOnly: Boolean = false,maxHeight: Int = Int.MAX_VALUE): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && (node.text?.toString() == label || !textOnly && node.contentDescription?.toString() == label)) {
                val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                if (bounds.height() in 1..maxHeight) return node
            }
            for (i in 0 until node.childCount) visit(node.getChild(i))?.let { return it }
            return null
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }

    @Test fun homeSearchRemainsVisibleAndOpensEditorInAllStyles() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { activity.setContent {
            VeilTheme(app.prefs.theme == 2,app.prefs.interfaceStyle,app.prefs.eink) {
                HomePage(app)
            }
        } }
        for (variant in 0..1) for (ink in listOf(false,true)) for (dark in listOf(false,true)) {
            withContext(Dispatchers.Main) { app.prefs.interfaceStyle = variant; app.prefs.eink = ink; app.prefs.theme = if (dark) 2 else 1; app.editing = false }
            delay(700); instrument.waitForIdleSync()
            screenshot("home-search-$ink-$dark")
            var target = find(tr(R.string.ui_search_or_enter_address))
            assertNotNull("The empty home search control must remain accessible in ink=$ink dark=$dark",target)
            assertNull("The home search control should have no visible prompt",find(tr(R.string.ui_search_or_enter_address),textOnly = true))
            while (target != null && !target.isClickable) target = target.parent
            assertTrue("The home search control must be actionable",target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
            await { app.editing }
        }
    }

    @Test fun recentsCoverAndWindowBackgroundFollowAppearanceWithoutPageSnapshots() = runBlocking<Unit> {
        Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 33)
        val manager = activity.getSystemService(android.app.ActivityManager::class.java)
        fun color() = manager.appTasks.mapNotNull { it.taskInfo }.firstOrNull { it.taskId == activity.taskId }?.taskDescription?.backgroundColor
        for (style in 0..1) for (ink in listOf(false,true)) for (dark in listOf(false,true)) {
            val expected = when {
                ink -> if (dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                style == 1 -> if (dark) android.graphics.Color.BLACK else 0xfff2f2f7.toInt()
                dark -> Dark.bg.toArgb()
                else -> Light.bg.toArgb()
            }
            withContext(Dispatchers.Main) { app.prefs.interfaceStyle = style; app.prefs.eink = ink; app.prefs.theme = if (dark) 2 else 1 }
            await { color() == expected }
            withContext(Dispatchers.Main) {
                assertEquals(expected,(activity.window.decorView.background as android.graphics.drawable.ColorDrawable).color)
            }
        }
        assertTrue(instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        await { app.shield }
        assertEquals(android.graphics.Color.BLACK,color())
        instrument.targetContext.startActivity(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        await { !app.shield }
    }

    @Test fun readerRoundTripDoesNotReloadOrExecuteCopiedContent() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("probe_builtin_reader") == "true") {
            val probe = withContext(Dispatchers.Main) { app.browser.newTab("about:reader?url=${java.net.URLEncoder.encode(server.base+"/page/reader","UTF-8")}") }
            delay(5000)
            android.util.Log.i("VeilReaderProbe","url=${probe.url}, title=${probe.title}, available=${probe.reader.available}")
            screenshot("builtin-reader-probe")
            withContext(Dispatchers.Main) { app.browser.close(probe) }
        }
        server.addPage("page/reader-prime","<!doctype html><script>document.cookie='fixture=source;path=/'</script>")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader-prime") }
        await { !tab.loading && tab.url.endsWith("reader-prime") }
        withContext(Dispatchers.Main) { tab.session.loadUri("${server.base}/page/reader") }
        await { !tab.loading && tab.reader.available }
        evaluate(tab,"({y:(window.scrollTo(0,620),window.scrollY)})")
        delay(500)
        val original = evaluate(tab,"({y:scrollY,guard:window.guard,overflow:document.body.style.overflow})")
        assertEquals("The authenticated source image must finish loading",11,original.getInt("guard"))
        val requests = server.requests.size
        withContext(Dispatchers.Main) { tab.reader.toggle() }
        await { tab.reader.active }
        val reading = evaluate(tab,"({y:scrollY,guard:window.guard,inert:document.body.inert})")
        assertTrue(reading.getBoolean("inert")); assertEquals(original.getInt("guard"),reading.getInt("guard"))
        var image: AccessibilityNodeInfo? = null
        withTimeout(5000) { while (image == null) { image = find(tr(R.string.reader_image)); if (image == null) delay(100) } }
        screenshot("reader-light")
        assertTrue(image!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { tab.reader.imageOpen }; screenshot("reader-image")
        withContext(Dispatchers.Main) { assertTrue(app.browser.back()) }
        await { !tab.reader.imageOpen }; assertTrue(tab.reader.active)
        withContext(Dispatchers.Main) { app.readerSettingsOpen = true }; screenshot("reader-layout"); withContext(Dispatchers.Main) { app.readerSettingsOpen = false }
        withContext(Dispatchers.Main) { tab.reader.page(1) }; await { tab.reader.progress > 0 }
        assertEquals(requests,server.requests.size)
        withContext(Dispatchers.Main) { tab.reader.exit() }; await { !tab.reader.active }
        val restored = evaluate(tab,"({y:scrollY,guard:window.guard,inert:document.body.inert,overflow:document.body.style.overflow})")
        assertEquals(original.getInt("y"),restored.getInt("y")); assertEquals(original.getString("overflow"),restored.getString("overflow"))
        assertEquals(original.getInt("guard"),restored.getInt("guard")); assertFalse(restored.getBoolean("inert"))
        assertEquals(requests,server.requests.size)
    }

    @Test fun einkPageTurnsOverlapAndPreferencesReachTheDocument() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.eink = true; app.prefs.einkReducedMotion = true; app.applyAppearance() }
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader") }
        await { !tab.loading && tab.reader.available }
        val before = evaluate(tab,"({y:scrollY,height:innerHeight,reduced:matchMedia('(prefers-reduced-motion: reduce)').matches,forced:matchMedia('(forced-colors: active)').matches})")
        assertTrue(before.getBoolean("reduced")); assertFalse("E-ink must preserve the site's own layout",before.getBoolean("forced"))
        instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
        delay(300)
        val after = evaluate(tab,"({y:scrollY})")
        assertEquals(before.getDouble("height")*.9,after.getDouble("y")-before.getDouble("y"),2.0)
        withContext(Dispatchers.Main) { app.prefs.eink = false; app.applyAppearance() }
        delay(300)
        assertFalse(evaluate(tab,"({forced:matchMedia('(forced-colors: active)').matches})").getBoolean("forced"))
    }

    @Test fun glassChromeFollowsScrollDirectionWithoutReplacingTheSession() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.interfaceStyle = 1 }
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader") }
        await { !tab.loading && tab.reader.available }
        evaluate(tab,"({y:(window.scrollTo(0,1200),scrollY)})")
        await { tab.reader.collapsed }; screenshot("glass-chrome-collapsed")
        evaluate(tab,"({y:(window.scrollTo(0,900),scrollY)})")
        await { !tab.reader.collapsed }; screenshot("glass-chrome-expanded")
        withContext(Dispatchers.Main) { assertTrue(tab.session.isOpen) }
    }

    @Test fun liveArticleSmokeWhenExplicitlyRequested() = runBlocking<Unit> {
        val urls = InstrumentationRegistry.getArguments().getString("reader_live_urls")
        Assume.assumeTrue("Live network checks are opt-in",!urls.isNullOrBlank())
        urls!!.split(',').forEachIndexed { index,url ->
            val tab = withContext(Dispatchers.Main) { app.browser.newTab(url) }
            try { await { tab.reader.available } }
            catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                android.util.Log.e("VeilReaderProbe","Live failure: url=${tab.url}, title=${tab.title}, available=${tab.reader.available}, loading=${tab.loading}")
                screenshot("live-failed-$index"); throw e
            }
            withContext(Dispatchers.Main) { tab.reader.toggle() }
            await { tab.reader.active }
            screenshot("live-reader-$index")
            withContext(Dispatchers.Main) { tab.reader.exit() }
            await { !tab.reader.active }
            android.util.Log.i("VeilReaderProbe","Live reader passed: $url")
            withContext(Dispatchers.Main) { app.browser.close(tab) }
        }
    }

    @Test fun aSingleParagraphAndStrictCspStillProduceAStyledReader() = runBlocking<Unit> {
        val text = "旧式博客可能把整篇文章放在一个段落里。阅读模式应当处理这种内容，并且使用独立、安全的样式。<br><br>".repeat(45)
        server.addPage("page/strict-reader","""<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'none'; script-src 'none'"><title>CSP fixture</title></head>
            <body><h1>严格样式隔离</h1><p>$text</p></body></html>""")
        val tab = withContext(Dispatchers.Main) { app.prefs.theme = 2; app.applyAppearance(); app.browser.newTab("${server.base}/page/strict-reader") }
        await { !tab.loading && tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }
        await { tab.reader.active }; delay(600)
        screenshot("reader-strict-csp")
        var heading: AccessibilityNodeInfo? = null
        withTimeout(5000) { while (heading == null) {
            heading = find("CSP fixture",textOnly = true,maxHeight = (200*activity.resources.displayMetrics.density).toInt())
            if (heading == null) delay(100)
        } }
        val bounds = android.graphics.Rect().also(heading!!::getBoundsInScreen)
        assertTrue("Reader was not positioned over the page: $bounds",bounds.top < activity.resources.displayMetrics.heightPixels/2)
    }

    @Test fun legacyTableAndFontMarkupCanEnterReader() = runBlocking<Unit> {
        val content = "Old blogs can use font and line breaks instead of semantic paragraphs. The reader should preserve the article and present it at a comfortable size.<br><br>".repeat(30)
        server.addPage("page/legacy-reader","<!doctype html><title>Legacy blog</title><table><tr><td><font>$content</font></td></tr></table>")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/legacy-reader") }
        await { !tab.loading }
        withTimeout(5000) { while (!withContext(Dispatchers.Main) { tab.reader.available }) delay(50) }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
        screenshot("reader-legacy-layout")
    }

    @Test fun chineseNewsWithShortParagraphsCanEnterReader() = runBlocking<Unit> {
        val paragraph = "中文新闻经常使用较短的段落。每个段落不需要达到英文文章的字符数，正文仍然应该被识别，并使用清晰的版式显示。".repeat(2)
        val content = (1..8).joinToString("") { "<p>$paragraph</p>" }
        server.addPage("page/chinese-reader","<!doctype html><html lang='zh'><meta charset='utf-8'><title>中文新闻</title><div id='content'>$content</div></html>")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/chinese-reader") }
        await { !tab.loading }
        withTimeout(5000) { while (!withContext(Dispatchers.Main) { tab.reader.available }) delay(50) }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
    }

    @Test fun readerDoesNotWaitForDeferredNetworkResources() = runBlocking<Unit> {
        server.throttle = true; server.throttleMs = 25
        server.type("bytes/16777216/slow.js","application/javascript")
        val content = "An article can be readable while a deferred script is still downloading. Reading should not need that third party request to finish. ".repeat(25)
        // Prime authentication before navigation: speculative script fetching can precede inline cookie writes.
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader") }
        await { !tab.loading && tab.reader.available }
        server.addPage("page/deferred-reader","<!doctype html><title>Early reader</title><article><p>$content</p></article><script defer src='/bytes/16777216/slow.js'></script>")
        withContext(Dispatchers.Main) { tab.session.loadUri("${server.base}/page/deferred-reader") }
        await { tab.url.endsWith("deferred-reader") }
        withTimeout(5000) { while (!withContext(Dispatchers.Main) { tab.reader.available }) delay(50) }
        assertEquals("interactive",evaluate(tab,"({state:document.readyState})").getString("state"))
        withContext(Dispatchers.Main) { assertTrue(tab.loading); tab.reader.toggle() }
        await { tab.reader.active }
    }

    @Test fun readerReconnectsWhenReturningThroughPageHistory() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader") }
        await { tab.reader.available }
        withContext(Dispatchers.Main) { tab.session.loadUri("${server.base}/page/reader?next=1") }
        await { tab.url.endsWith("next=1") && tab.reader.available }
        withContext(Dispatchers.Main) { tab.session.goBack() }
        await { !tab.url.contains("next=1") && tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
    }

    @Test fun allTwelveAppearanceCombinationsKeepBothTabSessions() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader") }
        val private = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader",vault = true) }
        await { !tab.loading && !private.loading }
        withContext(Dispatchers.Main) { app.browser.select(tab) }
        for (theme in 0..2) for (style in 0..1) for (ink in listOf(false,true)) {
            withContext(Dispatchers.Main) {
                app.prefs.theme = theme; app.prefs.interfaceStyle = style; app.prefs.eink = ink; app.applyAppearance()
                app.settingsOpen = true; app.settingsPage = SettingsPage.APPEARANCE
            }
            screenshot("$theme-$style-$ink-settings")
            withContext(Dispatchers.Main) { app.settingsOpen = false; app.menuOpen = true }
            screenshot("$theme-$style-$ink-menu")
            withContext(Dispatchers.Main) {
                app.menuOpen = false
                assertTrue(tab.session.isOpen); assertTrue(private.session.isOpen); assertSame(tab,app.browser.current)
            }
            val persisted = Prefs(instrument.targetContext)
            assertEquals(theme,persisted.theme); assertEquals(style,persisted.interfaceStyle); assertEquals(ink,persisted.eink)
        }
    }
}
