package app.veil.browser

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File

class ExtendedBrowsingTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: Map<String,*>
    private var serial = 0
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        saved = instrument.targetContext.getSharedPreferences("veil",0).all
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        server = FixtureServer(instrument.context.assets)
        val paragraphs = (1..40).joinToString("") { "<p>Paragraph $it. "+"Offline reading stays in this document. ".repeat(20)+"</p>" }
        server.addPage("page/tools","""<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Tools fixture</title></head>
            <body><article><h1>Tools fixture</h1><p>needle needle needle</p>$paragraphs</article></body></html>""")
        server.addPage("page/zoom","<!doctype html><html style='zoom:50%'><body>Site zoom</body></html>")
        withContext(Dispatchers.Main) {
            app.closePreview(); app.closeFind(); app.closeScan(); app.lockVault(); app.browser.closeAll()
            app.settingsOpen = false; app.menuOpen = false; app.tabsOpen = false; app.editing = false
            app.prefs.autoClear = false; app.prefs.eink = false; app.prefs.pageZoom = 100; app.prefs.volumeKeyPaging = false
        }
        await { Engine.helper != null }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.closeFind(); app.zoomOpen = false; app.siteInfoOpen = false; app.tabsOpen = false; app.readerSettingsOpen = false
            app.tts.shutdown(); app.browser.closeAll(); app.prefs.pageZoom = saved["page_zoom"] as? Int ?: 100
            app.prefs.volumeKeyPaging = saved["volume_key_paging"] as? Boolean ?: false
            app.prefs.autoClear = saved["auto_clear"] as? Boolean ?: false; app.prefs.eink = saved["eink"] as? Boolean ?: false
            activity.finish()
        }
        server.close()
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private suspend fun page(path: String = "tools"): Tab {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/$path") }
        await { !tab.loading && !tab.covering && tab.url.endsWith(path) }; delay(500); return tab
    }
    private suspend fun evaluate(tab: Tab,expression: String): JSONObject {
        val prefix = "EXT_${++serial}:"; val title = withContext(Dispatchers.Main) { tab.title }
        withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.title="+JSONObject.quote(prefix)+"+JSON.stringify($expression))") }
        await { tab.title.startsWith(prefix) }
        val result = withContext(Dispatchers.Main) { JSONObject(tab.title.removePrefix(prefix)) }
        withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.title="+JSONObject.quote(title)+")") }
        await { tab.title == title }; return result
    }
    private fun node(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isVisibleToUser && (n.text?.toString() == label || n.contentDescription?.toString() == label || n.hintText?.toString() == label)) return n
            return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    @Test fun findCountsWrapAndResetOnNavigationAndTabSwitch() = runBlocking<Unit> {
        val tab = page(); await { tab.reader.available }
        withContext(Dispatchers.Main) { app.startFind(); app.updateFind("needle") }
        await { app.findTotal == 3 }; assertEquals(1,app.findCurrent)
        withContext(Dispatchers.Main) { app.stepFind(true) }; await { app.findCurrent == 3 }
        withContext(Dispatchers.Main) { app.stepFind(false) }; await { app.findCurrent == 1 }
        withContext(Dispatchers.Main) { app.updateFind("needle"); app.updateFind("missing") }; await { app.findTotal == 0 }
        withContext(Dispatchers.Main) { app.updateFind("needle"); tab.session.loadUri("${server.base}/page/zoom") }
        await { !app.finding }; assertEquals("",app.findQuery)
        await { !tab.loading }
        withContext(Dispatchers.Main) { app.startFind(); app.browser.goHome(tab) }
        await { !app.finding && app.browser.current?.home == true }
        val navigated = withContext(Dispatchers.Main) { app.browser.open("${server.base}/page/tools"); app.browser.current!! }
        await { !navigated.loading && !navigated.covering }
        withContext(Dispatchers.Main) { app.startFind(); app.browser.newTab() }
        await { !app.finding }
    }
    @Test fun zoomRestoresWebsiteStyleWithoutReloadAndDefaultsReachNewTabs() = runBlocking<Unit> {
        val tab = page("zoom"); val requests = server.requests.size
        withContext(Dispatchers.Main) { tab.reader.setZoom(150) }
        delay(200); assertEquals(.75,evaluate(tab,"({zoom:parseFloat(getComputedStyle(document.documentElement).zoom)})").getDouble("zoom"),.01)
        withContext(Dispatchers.Main) { tab.reader.setZoom(100) }
        delay(200); assertEquals(.5,evaluate(tab,"({zoom:parseFloat(getComputedStyle(document.documentElement).zoom)})").getDouble("zoom"),.01)
        assertEquals(requests,server.requests.size)
        withContext(Dispatchers.Main) { app.prefs.pageZoom = 130 }
        val next = page(); assertEquals(130,next.reader.zoomPercent)
        assertEquals(130,Prefs(activity).pageZoom)
    }
    @Test fun readerProvidesTextOnlyOnRequestAndVolumePagingUsesTheCurrentPage() = runBlocking<Unit> {
        val tab = page(); await { tab.reader.available }
        withContext(Dispatchers.Main) { app.prefs.volumeKeyPaging = true }
        instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_VOLUME_DOWN); delay(300)
        assertTrue(evaluate(tab,"({y:scrollY})").getDouble("y") > 100)
        withContext(Dispatchers.Main) { tab.reader.toggle() }; await { tab.reader.active }
        val result = CompletableDeferred<Pair<List<String>,String>>()
        withContext(Dispatchers.Main) { tab.reader.requestText { text,language -> result.complete(text to language) } }
        val (chunks,language) = withTimeout(5000) { result.await() }
        assertTrue(chunks.joinToString(" ").contains("Paragraph 40")); assertEquals("en",language)
        assertEquals(1,Regex("Paragraph 1\\.").findAll(chunks.joinToString(" ")).count())
        withContext(Dispatchers.Main) { tab.reader.exit() }; await { !tab.reader.active }
        var unexpected = false
        withContext(Dispatchers.Main) { tab.reader.requestText { _,_ -> unexpected = true } }; delay(300)
        assertFalse(unexpected)
    }
    @Test fun tabBulkActionsAndSwitchingStayInsideTheCurrentGroup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.browser.closeAll(false)
            val a = app.browser.newTab(); val p = app.browser.newTab(vault = true); val b = app.browser.newTab(); val c = app.browser.newTab()
            app.browser.select(b); assertTrue(app.browser.switchAdjacent(-1)); assertSame(a,app.browser.current)
            app.browser.closeToRight(b); assertFalse(c in app.browser.tabs); assertTrue(p in app.browser.tabs)
            app.browser.closeOthers(a); assertEquals(listOf(a,p),app.browser.tabs.toList())
            app.browser.closeGroup(false); assertTrue(p in app.browser.tabs); assertTrue(app.browser.tabs.all { it.vault })
            assertFalse(app.browser.switchAdjacent(1))
        }
    }
    @Test fun tabFilterUpdatesWhenALoadedTitleChanges() = runBlocking<Unit> {
        val first = page(); val second = page()
        withContext(Dispatchers.Main) { first.title = "Alpha tab"; second.title = "Beta tab"; app.tabsOpen = true }
        withTimeout(5000) { while (node(tr(R.string.ui_search)) == null) delay(50) }
        var search = node(tr(R.string.ui_search))!!
        while (!search.isClickable) search = search.parent!!
        assertTrue(search.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        withTimeout(5000) { while (node(tr(R.string.ui_filter_tabs)) == null) delay(50) }
        assertTrue(node(tr(R.string.ui_filter_tabs))!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"Alpha")
        }))
        delay(300); assertNotNull(node("Alpha tab")); assertNull(node("Beta tab"))
        withContext(Dispatchers.Main) { second.title = "Alpha loaded" }; delay(300)
        assertNotNull(node("Alpha loaded"))
    }
    @Test fun addressSwipeChangesTabsOnlyWhenEnabled() = runBlocking<Unit> {
        val first = page("zoom"); val second = page("zoom")
        val previous = app.prefs.tabSwipe
        fun swipe() {
            var target = requireNotNull(node(second.label))
            while (!target.isClickable) target = requireNotNull(target.parent)
            val bounds = android.graphics.Rect().also(target::getBoundsInScreen)
            val began = android.os.SystemClock.uptimeMillis()
            fun cancel() { android.view.MotionEvent.obtain(began,android.os.SystemClock.uptimeMillis(),android.view.MotionEvent.ACTION_CANCEL,bounds.exactCenterX(),bounds.exactCenterY(),0).also {
                it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { instrument.uiAutomation.injectInputEvent(it,true) } finally { it.recycle() }
            } }
            cancel()
            try { for (step in 0..12) {
                val action = if (step == 0) android.view.MotionEvent.ACTION_DOWN else if (step == 12) android.view.MotionEvent.ACTION_UP else android.view.MotionEvent.ACTION_MOVE
                val x = bounds.left+bounds.width()*(.1f+.8f*step/12)
                android.view.MotionEvent.obtain(began,android.os.SystemClock.uptimeMillis(),action,x,bounds.exactCenterY(),0).also {
                    it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(instrument.uiAutomation.injectInputEvent(it,true)) } finally { it.recycle() }
                }
                Thread.sleep(16)
            } } finally { cancel() }
        }
        try {
            withContext(Dispatchers.Main) { app.prefs.tabSwipe = false }; delay(200); swipe(); delay(300)
            assertSame(second,app.browser.current); assertFalse(app.editing)
            withContext(Dispatchers.Main) { app.prefs.tabSwipe = true }; delay(200); swipe(); await { app.browser.current === first }
        } finally { withContext(Dispatchers.Main) { app.prefs.tabSwipe = previous } }
    }
    @Test fun siteInfoTogglesOnlyTheChosenTabAndUsesTheExistingSheet() = runBlocking<Unit> {
        val first = page(); val second = page()
        withContext(Dispatchers.Main) { app.siteInfoOpen = true }
        withTimeout(5000) { while (node(tr(R.string.ui_javascript)) == null) delay(50) }
        withContext(Dispatchers.Main) { app.browser.toggleTabJs(second); app.browser.toggleTabAutoplay(second); app.siteInfoOpen = false }
        assertTrue(second.jsDisabled); assertTrue(second.allowAudibleAutoplay)
        assertFalse(first.jsDisabled); assertFalse(first.allowAudibleAutoplay)
        withContext(Dispatchers.Main) { app.browser.toggleTabJs(second) }; await { !second.loading }
        assertTrue(second.session.settings.allowJavascript)
    }
    @Test fun bookmarkGroupsReadLegacyDataAndPersistRenames() = runBlocking<Unit> {
        val root = File(activity.cacheDir,"bookmark-model-test").apply { mkdirs() }
        val context = object : android.content.ContextWrapper(activity) { override fun getFilesDir() = root }
        val file = File(root,"bookmarks.json")
        try {
            file.writeText("""[{"t":"Legacy","u":"https://legacy.test"}]""")
            val bookmarks = Bookmarks(context); assertEquals("",bookmarks.items.single().folder)
            bookmarks.update(bookmarks.items.single(),"Legacy","https://legacy.test"," Reading ")
            bookmarks.toggle("Second","https://second.test")
            val loaded = Bookmarks(context); assertEquals(listOf("Reading"),loaded.folders)
            assertEquals("Reading",loaded.items.single { it.title == "Legacy" }.folder)
            loaded.update(loaded.items.single { it.title == "Legacy" },"Renamed","https://legacy.test","")
            assertTrue(Bookmarks(context).folders.isEmpty())
        } finally { file.delete(); root.delete() }
    }
}
