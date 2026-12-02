package app.veil.browser

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File

class DecemberRegressionTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: Map<String,*>
    private var serial = 0
    private var language = ""
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state
        saved = instrument.targetContext.getSharedPreferences("veil",0).all
        language = AppLanguage.tag
        server = FixtureServer(instrument.context.assets)
        withContext(Dispatchers.Main) {
            app.nav.clear(); app.closePreview(); app.editing = false; app.closeFind()
            app.prefs.autoClear = false; app.prefs.noScreenshots = false
            app.prefs.eink = false; app.prefs.interfaceStyle = 0; app.prefs.theme = 1
            app.browser.closeAll()
        }
        ready { Engine.helper != null }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.nav.clear(); app.closeFind(); app.editing = false; app.browser.closeAll()
            app.prefs.autoClear = saved["auto_clear"] as? Boolean ?: false
            app.prefs.noScreenshots = saved["no_screenshots"] as? Boolean ?: false
            app.prefs.eink = saved["eink"] as? Boolean ?: false
            app.prefs.theme = saved["theme"] as? Int ?: 0
            app.prefs.interfaceStyle = saved["interface_style"] as? Int ?: 0
            AppLanguage.select(activity,language)
            activity.finish()
        }; server.close()
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(12000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private fun nodes(): List<AccessibilityNodeInfo> {
        instrument.uiAutomation.clearCache()
        fun walk(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null || !n.isVisibleToUser) emptyList()
            else listOf(n)+(0 until n.childCount).flatMap { walk(n.getChild(it)) }
        return walk(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun tap(label: String) = withTimeout(6000) {
        while (true) {
            var n = nodes().firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
            while (n != null && !n.isClickable) n = n.parent
            if (n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) break
            delay(50)
        }; delay(250)
    }
    private suspend fun evaluate(tab: Tab,expression: String): JSONObject {
        val prefix = "DEC_${++serial}:"; val title = tab.title
        withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.title="+JSONObject.quote(prefix)+"+JSON.stringify($expression))") }
        ready { tab.title.startsWith(prefix) }
        val result = JSONObject(tab.title.removePrefix(prefix))
        withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.title="+JSONObject.quote(title)+")") }
        ready { tab.title == title }; return result
    }
    @Test fun menuIsAnEntryAndDoesNotReappearAfterReturning() = runBlocking<Unit> {
        for (target in listOf(Screen.Settings(null),Screen.Downloads,Screen.Sniff,Screen.MenuEditor)) {
            withContext(Dispatchers.Main) { app.nav.clear(); app.menuOpen = true; app.nav.open(target) }
            assertFalse("Menu must be consumed when opening $target",app.menuOpen)
            withContext(Dispatchers.Main) { app.back() }
            assertTrue("Back must return to the browser from $target",app.nav.isEmpty)
        }
    }
    @Test fun emptySettingsSearchDoesNotRepeatCategoryAsItsSubtitle() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab() }
        val privateTab = withContext(Dispatchers.Main) { app.browser.newTab(vault = true) }
        val session = tab.session; val privateSession = privateTab.session
        for ((index,tag) in listOf("en","zh-Hans","zh-Hant","ja","ru","ko").withIndex()) {
            withContext(Dispatchers.Main) {
                app.nav.clear(); AppLanguage.select(activity,tag)
                app.prefs.theme = if (index%2 == 0) 1 else 2; app.prefs.interfaceStyle = if (index%3 == 0) 0 else 1
                app.prefs.eink = index >= 4; app.openSettings()
            }; delay(350)
            tap(tr(R.string.settings_search))
            val label = SettingsPage.SEARCH.title
            assertEquals("Empty search repeats the category title ($tag)",1,nodes().count { it.text?.toString() == label })
            withContext(Dispatchers.Main) {
                assertSame(session,tab.session); assertSame(privateSession,privateTab.session)
                assertTrue(session.isOpen && privateSession.isOpen)
            }
            if (InstrumentationRegistry.getArguments().getString("capture_december") == "true") {
                val folder = File(activity.getExternalFilesDir(null),"december").apply { mkdirs() }
                instrument.uiAutomation.takeScreenshot()?.let { image -> File(folder,"settings-$tag.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; image.recycle() }
            }
        }
    }
    @Test fun liveNovelKeepsReadingAcrossItsNextPageWhenRequested() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("novel_reader") != "true") return@runBlocking
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("https://www.bayiwxw.com/yd/5_5644/31274938.html") }
        ready { !tab.loading && tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; ready { tab.reader.active }
        repeat(60) { withContext(Dispatchers.Main) { tab.reader.page(1) }; delay(25) }
        tap("下一页")
        ready { tab.url.contains("31274938_2.html") && tab.reader.active }
        assertSame(tab,app.browser.current)
    }
    @Test fun readerKeepsWebsitePaginationAndEntersTheNextDocument() = runBlocking<Unit> {
        val paragraphs = (1..30).joinToString("") { "<p>第 $it 段。"+"小说正文应保持清晰，读完这一章还可以继续下一页。".repeat(8)+"</p>" }
        fun page(title: String,nav: String) = "<!doctype html><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>$title</title><article><h1>$title</h1>$paragraphs</article><div class='bottem1'>$nav</div>"
        server.addPage("page/chapter1",page("第一章","<a href='/page/chapter2'>下一页</a><a href='javascript:alert(1)'>下一章</a>"))
        server.addPage("page/chapter2",page("第二章","<a href='/page/chapter1'>上一页</a>"))
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/chapter1") }
        ready { !tab.loading && tab.reader.available }
        withContext(Dispatchers.Main) { tab.reader.toggle() }; ready { tab.reader.active }
        withContext(Dispatchers.Main) { tab.reader.page(1) }; ready { tab.reader.progress > .01f }
        repeat(45) { withContext(Dispatchers.Main) { tab.reader.page(1) }; delay(30) }
        tap("下一页")
        ready { tab.url.contains("chapter2") && tab.reader.active }
        assertSame(tab,app.browser.current)
        assertEquals(1,app.browser.tabs.count { !it.home })
        withContext(Dispatchers.Main) { tab.reader.exit() }; ready { !tab.reader.active }
        assertFalse(evaluate(tab,"({inert:document.body.inert})").getBoolean("inert"))
    }
    @Test fun stalledSearchOffersTheSitesForwardUrlAndDoesNotGuessNewRequests() = runBlocking<Unit> {
        val script = instrument.targetContext.assets.open("extensions/veil/search-paging.js").bufferedReader().use { it.readText() }
            .replace("location.hostname","'cn.bing.com'").replace("\"/search\"","\"/page/search\"")
            .replace("mode:\"closed\"","mode:\"open\"")
        server.addPage("page/search","""<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>Stalled search</title>
          <ul id='b_results'>${(1..10).joinToString("") { "<li class='b_algo' style='height:150px'><h2><a href='/page/item$it'>Result $it</a></h2></li>" }}</ul>
          <nav hidden><a href='?q=fixture&first=11'>下一页</a><a href='https://example.org/search?q=fixture&first=2'>Bad</a></nav><script>$script</script>""")
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/search?q=fixture") }
        ready { !tab.loading && !tab.covering }
        evaluate(tab,"({y:(scrollTo(0,999999),scrollY)})")
        delay(2600)
        evaluate(tab,"({y:(scrollTo(0,999999),scrollY)})")
        val offered = evaluate(tab,"({next:document.body.lastElementChild.shadowRoot?.querySelector('a')?.href || ''})")
        assertEquals("${server.base}/page/search?q=fixture&first=11",offered.getString("next"))
        withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.body.lastElementChild.shadowRoot.querySelector('a').click())") }
        ready { tab.url.contains("first=11") }
        assertEquals(1,server.requests.count { it.path.contains("first=11") })
    }
    @Test fun resultsContinueLoadingAfterReturningFromNativeScreens() = runBlocking<Unit> {
        server.addPage("page/results","""<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>Results</title>
          <style>body{margin:0}li{height:140px}</style><ul id='results'></ul><div id='more'>More</div><script>
          let batch=0;function add(){for(let i=0;i<12;i++){let e=document.createElement('li');e.textContent='Result '+(++batch);results.append(e)}}add();
          new IntersectionObserver(es=>{if(es.some(e=>e.isIntersecting))add()}).observe(more);</script>""")
        val live = InstrumentationRegistry.getArguments().getString("bing_scroll") == "true"
        val tab = withContext(Dispatchers.Main) { app.browser.newTab(if (live) "https://www.bing.com/search?q=android" else "${server.base}/page/results") }
        ready { !tab.loading && !tab.covering }
        repeat(3) {
            withContext(Dispatchers.Main) { app.menuOpen = true; app.openSettings(); app.openSettings(SettingsPage.SEARCH) }
            withContext(Dispatchers.Main) { app.back(); app.back(); app.menuOpen = false }; delay(250)
            val before = evaluate(tab,"({y:scrollY,h:document.documentElement.scrollHeight,count:document.querySelectorAll('li').length})")
            repeat(5) {
                val size = activity.resources.displayMetrics; val now = SystemClock.uptimeMillis()
                val x = size.widthPixels*.5f; val start = size.heightPixels*.72f; val end = size.heightPixels*.22f
                for (step in 0..12) {
                    val action = if (step == 0) MotionEvent.ACTION_DOWN else if (step == 12) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                    val event = MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,x,start+(end-start)*step/12,0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    instrument.uiAutomation.injectInputEvent(event,true); event.recycle(); delay(15)
                }; delay(300)
            }
            val after = evaluate(tab,"({y:scrollY,h:document.documentElement.scrollHeight,count:document.querySelectorAll('li').length,overflow:getComputedStyle(document.documentElement).overflow})")
            if (live) {
                val report = evaluate(tab,"({url:location.href,text:document.body.innerText.slice(-7000),links:[...document.querySelectorAll('a')].map(a=>({t:a.innerText,aria:a.getAttribute('aria-label'),u:a.getAttribute('href')})).filter(a=>a.t||a.aria).slice(-60),buttons:[...document.querySelectorAll('button')].map(b=>({t:b.innerText,aria:b.getAttribute('aria-label')}))})")
                val folder = File(activity.getExternalFilesDir(null),"december").apply { mkdirs() }
                File(folder,"bing-$it.json").writeText(report.toString(2))
                instrument.uiAutomation.takeScreenshot()?.let { image -> File(folder,"bing-$it.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; image.recycle() }
            }
            if (live && after.getDouble("y") <= before.getDouble("y") && after.getInt("count") <= before.getInt("count")) {
                val old = tab.url
                delay(2100); evaluate(tab,"({y:(scrollTo(0,999999),scrollY)})")
                tap("下一页"); ready { tab.url != old }; ready { !tab.loading }; return@runBlocking
            }
            assertTrue("Scroll stopped: $before -> $after",after.getDouble("y") > before.getDouble("y") || after.getInt("count") > before.getInt("count"))
        }
    }
}
