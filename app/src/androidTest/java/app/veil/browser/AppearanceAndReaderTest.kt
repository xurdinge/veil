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
        if (InstrumentationRegistry.getArguments().getString("capture_web_pixels") == "true") {
            val rendered = CompletableDeferred<Bitmap?>()
            withContext(Dispatchers.Main) {
                app.browser.capture()?.accept({ rendered.complete(it) },{ rendered.completeExceptionally(it ?: IllegalStateException("Capture failed")) })
                    ?: rendered.complete(null)
            }
            withTimeout(5000) { rendered.await() }?.let { bitmap ->
                File(folder,"$name-content.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
            }
        }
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
                val structure = evaluate(tab,"""({paragraphs:[...document.querySelectorAll('p')].slice(0,32).map(n=>({length:n.textContent.trim().length,
                    parent:n.parentElement?.tagName,group:n.parentElement?.className,grandparent:n.parentElement?.parentElement?.className,
                    opacity:getComputedStyle(n).opacity,display:getComputedStyle(n).display})),
                    chapters:[...document.querySelectorAll('.readerChapterContent,.preRenderContainer,.renderTargetContent,article,main')].map(n=>({tag:n.tagName,
                    group:n.className,length:n.textContent.length,paragraphs:n.querySelectorAll('p').length,canvas:n.querySelectorAll('canvas').length}))})""")
                android.util.Log.e("VeilReaderProbe","Live document structure: $structure")
                screenshot("live-failed-$index"); throw e
            }
            withContext(Dispatchers.Main) { tab.reader.toggle() }
            await { tab.reader.active }
            val chunks = CompletableDeferred<List<String>>()
            withContext(Dispatchers.Main) { tab.reader.requestText { text,_ -> chunks.complete(text) } }
            assertTrue("Live reader has no visible article: $url",withTimeout(3000) { chunks.await() }.joinToString("\n").length >= 200)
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

    @Test fun shortNovelParagraphsAndRenderedChapterTextCanEnterWithoutCopyingNavigation() = runBlocking<Unit> {
        val paragraph = "钟声在山谷间回荡，窗外的风掠过树梢，新的故事从这里开始。"
        val short = (1..32).joinToString("") { "<p>$paragraph</p>" }
        val rendered = (1..28).joinToString("") { "<div class='reader-line'><span>$paragraph</span></div>" }
        val cases = listOf(
            "novel" to "<h1>短段落章节</h1><div id='chaptercontent' class='Readarea ReadAjax_content'>$short</div><a href='/page/novel-next' rel='next'>下一页</a>",
            "rendered" to "<div class='readerChapterContent'><h1>动态排版章节</h1><div class='renderTargetContent'>$rendered</div></div>",
            "canvas" to "<div class='readerChapterContent'><div class='preRenderContainer' style='opacity:0'><div class='preRenderContent' style='opacity:0'>$short</div></div><div class='renderTargetContainer'><canvas width='300' height='400'></canvas></div></div>",
            "transient-canvas" to """<div class='readerChapterContent'><div class='preRenderContainer' style='opacity:0'></div><div class='renderTargetContainer'><canvas width='300' height='400'></canvas></div></div>
                <script>setTimeout(() => { const source=document.querySelector('.preRenderContainer'); source.innerHTML=${JSONObject.quote("<div class='preRenderContent' style='opacity:0'>$short</div>")};
                setTimeout(() => { source.remove(); },80); },300);</script>""",
        )
        for ((name,content) in cases) {
            server.addPage("page/compat-$name","""<!doctype html><html lang='zh'><meta charset='utf-8'><title>Reader compatibility</title>
                <style>.reader-line{margin:8px 0}aside{display:none}</style><nav><a href='/page/catalog'>不应复制的目录</a></nav>
                $content<aside>${"隐藏内容不应读取。".repeat(100)}</aside></html>""")
            val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/compat-$name") }
            await { !tab.loading }
            assertTrue("Reader did not recognize $name",withTimeoutOrNull(4000) { while (!withContext(Dispatchers.Main) { tab.reader.available }) delay(50); true } == true)
            withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
            val chunks = CompletableDeferred<List<String>>()
            withContext(Dispatchers.Main) { tab.reader.requestText { text,_ -> chunks.complete(text) } }
            val text = withTimeout(3000) { chunks.await() }.joinToString("\n")
            assertTrue(text.contains(paragraph)); assertFalse(text.contains("隐藏内容")); assertFalse(text.contains("不应复制的目录"))
            withContext(Dispatchers.Main) { tab.reader.exit() }; await { !tab.reader.active }
            withContext(Dispatchers.Main) { app.browser.close(tab) }
        }
    }

    @Test fun canvasTextIsNotReusedForAnotherChapterAndHiddenCatalogsStayUnavailable() = runBlocking<Unit> {
        val short = (1..24).joinToString("") { "<p>窗外的风掠过树梢，故事从这里开始，也将随着章节继续展开。</p>" }
        server.addPage("page/canvas-current","""<!doctype html><meta charset='utf-8'><title>Current chapter</title>
            <div class='readerChapterContent'><div class='preRenderContainer' style='opacity:0'>$short</div>
            <div class='renderTargetContainer'><canvas width='300' height='400'></canvas></div></div>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/canvas-current") }
        await { !tab.loading && tab.reader.available }
        evaluate(tab,"({changed:(document.querySelector('.preRenderContainer').textContent='',history.replaceState({},'', '/page/empty-chapter'),true)})")
        await { !tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; delay(500)
        assertFalse(tab.reader.active)
        val catalog = (1..32).joinToString("") { "<p><a href='/page/chapter-$it'>第 $it 章：故事继续，目录中只有链接，不应当提取成阅读正文。</a></p>" }
        val feed = (1..20).joinToString("") { "<article><h2><a href='/page/story-$it'>Story $it</a></h2><p>A short summary belongs to a list of separate stories. This page is a feed, rather than a complete article.</p><a href='/page/story-$it'>Read more</a></article>" }
        for ((name,content) in listOf("hidden" to "<aside style='display:none'><article>$short</article></aside>",
            "catalog" to "<div id='content'>$catalog</div>","editor" to "<div contenteditable='true'>$short</div>","feed" to feed,
            "canvas-only" to "<div class='readerChapterContent'><canvas width='300' height='400'></canvas></div>")) {
            server.addPage("page/no-reader-$name","<!doctype html><meta charset='utf-8'><title>Not an article</title>$content")
            withContext(Dispatchers.Main) { tab.session.loadUri("${server.base}/page/no-reader-$name") }
            await { !tab.loading && tab.url.endsWith("no-reader-$name") }; delay(1200)
            assertFalse("Misidentified $name as article text",tab.reader.available)
        }
    }

    @Test fun readerRecognizesUnbrandedLayoutsAcrossLanguages() = runBlocking<Unit> {
        val languages = listOf(
            "zh-Hans" to "清晨的风吹过街道，远处的钟声响起。这段故事会在下一行继续。",
            "zh-Hant" to "清晨的風吹過街道，遠處的鐘聲響起。這段故事會在下一行繼續。",
            "en" to "A quiet morning begins. The story continues in the next paragraph, beyond the old bridge.",
            "ja" to "朝の風が通りを吹き抜け、遠くで鐘が鳴りました。物語は次の段落へと続きます。",
            "ru" to "Утро начинается тихо. История продолжается в следующем абзаце, за старым мостом.",
            "ko" to "아침 바람이 거리를 지나가고 멀리서 종소리가 들렸습니다. 이야기는 다음 문단에서도 이어집니다.",
        )
        val failures = mutableListOf<String>()
        for ((language,paragraph) in languages) {
            val lines = (1..24).joinToString("") { "<div><span>$paragraph</span></div>" }
            server.addPage("page/unbranded-$language","""<!doctype html><html lang='$language'><meta charset='utf-8'>
                <title>Independent article</title><body><nav>${"<a href='/page/index'>Navigation</a>".repeat(10)}</nav>
                <div class='a9f20'><h1>Independent article</h1><div class='x71bc'>$lines</div></div>
                <aside aria-label='Related'>${"<p>Unrelated recommendations must not enter the reader.</p>".repeat(20)}</aside></body></html>""")
            val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/unbranded-$language") }
            await { !tab.loading }
            if (withTimeoutOrNull(3000) { while (!withContext(Dispatchers.Main) { tab.reader.available }) delay(50); true } != true) failures += language
            else {
                withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
                val chunks = CompletableDeferred<List<String>>()
                withContext(Dispatchers.Main) { tab.reader.requestText { text,_ -> chunks.complete(text) } }
                val text = withTimeout(3000) { chunks.await() }.joinToString("\n")
                assertTrue(language,text.contains(paragraph)); assertFalse(language,text.contains("Unrelated recommendations"))
            }
            withContext(Dispatchers.Main) { app.browser.close(tab) }
        }
        assertTrue("Unrecognized layouts: $failures",failures.isEmpty())
    }

    @Test fun readerHandlesLoadedFramesShadowContentAndDelayedTextWithoutNewRequests() = runBlocking<Unit> {
        val paragraph = "A chapter can use unfamiliar markup. Readers should find its prose without depending on the website name or stylesheet."
        val lines = (1..12).joinToString("") { "<div>$paragraph</div>" }
        server.addPage("page/embedded-article","<!doctype html><meta charset='utf-8'><title>Embedded chapter</title><div>$lines</div>")
        val cases = listOf(
            "breaks" to "<section>${(1..16).joinToString("<br><br>") { paragraph }}</section>",
            "delayed" to "<div id='root'></div><script>setTimeout(()=>{document.querySelector('#root').innerHTML=${JSONObject.quote(lines)}},350)</script>",
            "shadow" to "<story-view></story-view><script>document.querySelector('story-view').attachShadow({mode:'open'}).innerHTML=${JSONObject.quote("<div>$lines</div>")}</script>",
            "shadow-late" to "<story-view></story-view><script>setTimeout(()=>{document.querySelector('story-view').attachShadow({mode:'open'}).innerHTML=${JSONObject.quote("<div>$lines</div>")}},1300)</script>",
            "frame" to "<iframe title='Chapter' src='/page/embedded-article' style='width:100%;height:900px;border:0'></iframe>",
        )
        val failures = mutableListOf<String>()
        for ((name,content) in cases) {
            server.addPage("page/general-$name","<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>Independent reader</title><body>$content</body>")
            val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/general-$name") }
            await { !tab.loading }
            if (withTimeoutOrNull(4000) { while (!withContext(Dispatchers.Main) { tab.reader.available }) delay(50); true } != true) failures += name
            else {
                val before = server.requests.size
                withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
                val chunks = CompletableDeferred<List<String>>()
                withContext(Dispatchers.Main) { tab.reader.requestText { text,_ -> chunks.complete(text) } }
                assertTrue(name,withTimeout(3000) { chunks.await() }.joinToString("\n").contains(paragraph))
                assertEquals("Reader fetched extra resources for $name",before,server.requests.size)
                withContext(Dispatchers.Main) { tab.reader.exit() }; await { !tab.reader.active }
                assertFalse(evaluate(tab,"({inert:document.body.inert})").getBoolean("inert"))
            }
            withContext(Dispatchers.Main) { app.browser.close(tab) }
        }
        assertTrue("Unrecognized content sources: $failures",failures.isEmpty())
    }

    @Test fun readerKeepsTheArticleWhenTheDiscussionIsLonger() = runBlocking<Unit> {
        val paragraph = "The main article describes a quiet morning and the journey that follows. Its paragraphs belong together, even when the discussion below is longer."
        val article = (1..12).joinToString("") { "<p>$paragraph</p>" }
        val comments = (1..80).joinToString("") { "<p>Discussion marker. Comments below the story should not replace the main article just because there are more of them.</p>" }
        server.addPage("page/article-with-discussion","<!doctype html><title>Main article</title><article><h1>Main article</h1>$article</article><div class='comments'>$comments</div>")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/article-with-discussion") }
        await { !tab.loading && tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
        val chunks = CompletableDeferred<List<String>>()
        withContext(Dispatchers.Main) { tab.reader.requestText { text,_ -> chunks.complete(text) } }
        val text = withTimeout(3000) { chunks.await() }.joinToString("\n")
        assertTrue(text.contains(paragraph)); assertFalse(text.contains("Discussion marker"))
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

    @Test fun nextChapterDoesNotLeaveReadingModeWhileItsTextLoads() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        withContext(Dispatchers.Main) {
            app.prefs.interfaceStyle = arguments.getString("reader_transition_style")?.toIntOrNull() ?: 0
            app.prefs.theme = arguments.getString("reader_transition_theme")?.toIntOrNull() ?: 1
            app.prefs.eink = arguments.getString("reader_transition_eink") == "true"
            app.applyAppearance()
        }
        val prose = "下一页的正文应延续当前阅读样式，加载期间不能露出原站点的配色或首页。".repeat(25)
        server.addPage("page/steady-reader-one","""<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>
            <title>Chapter one</title><article><p>$prose</p></article><a href='/page/steady-reader-hop' rel='next'>下一章</a>""")
        server.redirect("page/steady-reader-hop","${server.base}/page/steady-reader-two")
        server.addPage("page/steady-reader-two","""<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>
            <title>Chapter two</title><style>body{background:#ff0000;color:#00ff00}</style><div id='story'></div>
            <script>setTimeout(()=>{document.querySelector('#story').innerHTML=${JSONObject.quote("<article><p>$prose</p></article>")}},1100)</script>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/steady-reader-one") }
        await { !tab.loading && tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
        repeat(18) { withContext(Dispatchers.Main) { tab.reader.page(1) }; delay(30) }
        val link = withTimeout(5000) { var found: AccessibilityNodeInfo? = null; while (found == null) { found=find("下一章"); if (found == null) delay(50) }; found }
        assertTrue(link.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { tab.url.endsWith("steady-reader-two") }
        // Cancelling the previous connection during a retry can report a failed page-stop late.
        withContext(Dispatchers.Main) { tab.session.progressDelegate!!.onPageStop(tab.session,false) }
        assertTrue("A cancelled connection must not end the next chapter's reading handoff",tab.reader.active)
        assertEquals("Reader navigation lost the document referrer", "${server.base}/page/steady-reader-one",
            server.requests.first { it.path == "/page/steady-reader-hop" }.headers["referer"])
        assertTrue("The previous reading frame was not kept for the handoff",withContext(Dispatchers.Main) { tab.reader.transitionFrame != null })
        if (arguments.getString("reader_transition_background") == "true") {
            val other = withContext(Dispatchers.Main) { app.browser.newTab() }
            assertNull(tab.reader.transitionFrame)
            // Gecko may throttle document timers while the tab is inactive.
            delay(1400)
            withContext(Dispatchers.Main) { app.browser.close(other); app.browser.select(tab) }
        } else {
            repeat(6) {
                assertTrue("Reading chrome disappeared while the next chapter was loading",withContext(Dispatchers.Main) { tab.reader.active })
                delay(100)
            }
            val image = requireNotNull(instrument.uiAutomation.takeScreenshot())
            val colors = (1..4).flatMap { y -> (1..4).map { x -> image.getPixel(image.width*x/5,image.height*y/5) } }
            image.recycle()
            assertFalse("The original site's red background leaked during chapter loading",colors.any { android.graphics.Color.red(it)>180 && android.graphics.Color.green(it)<80 && android.graphics.Color.blue(it)<80 })
        }
        await { tab.reader.active && tab.reader.available && !tab.reader.transitioning }
        assertNull(tab.reader.transitionFrame)
        val chunks = CompletableDeferred<List<String>>()
        withContext(Dispatchers.Main) { tab.reader.requestText { text,_ -> chunks.complete(text) } }
        assertTrue(withTimeout(3000) { chunks.await() }.joinToString("\n").contains("下一页的正文应延续"))
    }

    @Test fun unreadableNextPageReleasesTheHandoffAndCanBeUsedNormally() = runBlocking<Unit> {
        val prose = "阅读模式只用于正文，跳到没有正文的页面时应当恢复原网页，并释放临时显示帧。".repeat(25)
        server.addPage("page/reader-to-form","<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>Chapter</title><article><p>$prose</p></article><a href='/page/reader-form' rel='next'>下一章</a>")
        server.addPage("page/reader-form","<!doctype html><meta charset='utf-8'><title>Login</title><form><input aria-label='Name'><button>Continue</button></form>")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/reader-to-form") }
        await { !tab.loading && tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
        repeat(18) { withContext(Dispatchers.Main) { tab.reader.page(1) }; delay(30) }
        val link = withTimeout(5000) { var found: AccessibilityNodeInfo? = null; while (found == null) { found=find("下一章"); if (found == null) delay(50) }; found }
        assertTrue(link.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { tab.url.endsWith("reader-form") && tab.reader.transitioning }
        withContext(Dispatchers.Main) { tab.reader.dropTransitionFrame() }
        assertNull(tab.reader.transitionFrame)
        await { !tab.loading && !tab.reader.active && !tab.reader.transitioning }
        assertNull(tab.reader.transitionFrame)
        assertFalse(evaluate(tab,"({inert:document.body.inert})").getBoolean("inert"))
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
