package app.veil.browser

import app.veil.TestLanguage
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.AppState
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.core.*
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MenuCustomizationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrument.uiAutomation
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var oldLayout: String
    private var oldSeen = 0; private var oldLabels = true; private var oldTheme = 0; private var oldClear = false; private var oldSecure = false

    @Before fun setup() = runBlocking<Unit> {
        server = FixtureServer(instrument.context.assets)
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        withContext(Dispatchers.Main) {
            oldLayout = app.prefs.menuLayout; oldSeen = app.prefs.menuSeenVersion; oldLabels = app.prefs.menuLabels
            oldTheme = app.prefs.theme; oldClear = app.prefs.autoClear; oldSecure = app.prefs.noScreenshots
            if (app.menuEditorOpen) app.closeMenuEditor(false)
            app.closePreview(); app.menuOpen = false; app.settingsOpen = false; app.editing = false; app.prefs.autoClear = true
            app.prefs.menuLabels = true; app.prefs.menuSeenVersion = 0; app.prefs.noScreenshots = false
            app.menu.change(MenuLayout.defaults().remove(MenuSlot(1,4))!!.remove(MenuSlot(1,5))); app.menu.finish()
            app.browser.newTab("${server.base}/page/menu")
        }
        await { app.browser.current?.covering == false && app.browser.current?.loading == false }
    }
    @After fun cleanup() = runBlocking {
        withContext(Dispatchers.Main) {
            if (app.menuEditorOpen) app.closeMenuEditor(false)
            app.menuOpen = false; app.settingsOpen = false; app.editing = false; app.browser.closeAll()
            app.menu.change(MenuLayout.read(oldLayout)); app.menu.finish()
            app.prefs.menuSeenVersion = oldSeen; app.prefs.menuLabels = oldLabels; app.prefs.theme = oldTheme
            app.prefs.autoClear = oldClear; app.prefs.noScreenshots = oldSecure; activity.finish()
        }
        server.close()
    }
    private fun find(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) automation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (test(node)) return node
            for (i in 0 until node.childCount) visit(node.getChild(i))?.let { return it }
            return null
        }
        return (listOfNotNull(automation.rootInActiveWindow) + automation.windows.mapNotNull { it.root }).firstNotNullOfOrNull { visit(it) }
    }
    private fun matches(node: AccessibilityNodeInfo,label: String) = node.contentDescription?.toString() == label || node.text?.toString() == label
    private suspend fun node(label: String, visible: Boolean = true): AccessibilityNodeInfo = try { withTimeout(15000) {
        var forward = true
        var previous: String? = null
        fun signature(item: AccessibilityNodeInfo): String = "${item.text}${item.contentDescription}${bounds(item)}" +
            (0 until item.childCount).joinToString { item.getChild(it)?.let { child -> signature(child) }.orEmpty() }
        while (true) {
            val found = find { matches(it,label) }
            var revealed = false
            var clipped = false
            found?.let {
                var parent = it.parent
                while (parent != null) {
                    if (parent.className?.toString() == "android.widget.ScrollView") {
                        val area = bounds(parent); val item = bounds(it)
                        clipped = !area.contains(item)
                        if (clipped) forward = item.bottom > area.bottom
                        break
                    }
                    parent = parent.parent
                }
                if (!visible) return@withTimeout it
                if (it.isVisibleToUser && !bounds(it).isEmpty && !clipped) {
                    val before = bounds(it)
                    delay(120)
                    val settled = find { item -> matches(item,label) }
                    if (settled != null && settled.isVisibleToUser && bounds(settled) == before) return@withTimeout settled
                    return@let
                }
                var ancestor: AccessibilityNodeInfo? = it
                while (ancestor != null) {
                    if (!clipped && ancestor.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)) { revealed = true; break }
                    ancestor = ancestor.parent
                }
            }
            if (app.menuEditorOpen && !revealed && (found == null || !found.isVisibleToUser || bounds(found).isEmpty || clipped)) {
                val scroller = find { it.isScrollable && it.isVisibleToUser && it.className?.toString() == "android.widget.ScrollView" }
                if (scroller != null) {
                    val current = signature(scroller)
                    if (current == previous) forward = !forward
                    previous = current
                    scroller.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                    delay(350)
                }
            }
            delay(if (revealed) 600 else 100)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    } } catch (e: TimeoutCancellationException) { dumpFailure(label); throw AssertionError("Missing '$label': editor=${app.menuEditorOpen} menu=${app.menuOpen} labels=${app.prefs.menuLabels}",e) }
    private fun dumpFailure(label: String = "await") {
        val folder = java.io.File(activity.getExternalFilesDir(null),"menu-validation").apply { mkdirs() }
        val dump = StringBuilder()
        fun visit(item: AccessibilityNodeInfo?,depth: Int) {
            if (item == null) return
            dump.appendLine("${" ".repeat(depth)}${item.className} text=${item.text} desc=${item.contentDescription} visible=${item.isVisibleToUser} scroll=${item.isScrollable} ${bounds(item)}")
            for (i in 0 until item.childCount) visit(item.getChild(i),depth+1)
        }
        visit(automation.rootInActiveWindow,0)
        val name = if (label.startsWith("固定行")) "settings" else if (label == "await") "await" else "node"
        java.io.File(folder,"failure-$name.txt").writeText(dump.toString())
        automation.takeScreenshot()?.let { bitmap -> java.io.File(folder,"failure-$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle() }
    }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also { node.getBoundsInScreen(it) }
    private fun touch(action: Int,began: Long,x: Float,y: Float) {
        val event = MotionEvent.obtain(began,SystemClock.uptimeMillis(),action,x,y,0)
        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        try { check(automation.injectInputEvent(event,true)) } finally { event.recycle() }
    }
    private suspend fun tap(label: String) {
        val item = node(label)
        var clickable: AccessibilityNodeInfo? = item
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) != true) {
            val b = bounds(item); val at = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN,at,b.exactCenterX(),b.exactCenterY()); touch(MotionEvent.ACTION_UP,at,b.exactCenterX(),b.exactCenterY())
        }
        delay(200)
    }
    private suspend fun await(test: () -> Boolean) { try { withTimeout(10000) { while (!withContext(Dispatchers.Main) { test() }) delay(50) } } catch (e: TimeoutCancellationException) { dumpFailure(); throw e } }
    private suspend fun drag(from: Rect,to: Rect) {
        val began = SystemClock.uptimeMillis(); val x = from.exactCenterX(); val y = from.exactCenterY()
        touch(MotionEvent.ACTION_DOWN,began,x,y); delay(420)
        for (i in 1..16) { touch(MotionEvent.ACTION_MOVE,began,x + (to.exactCenterX()-x)*i/16,y + (to.exactCenterY()-y)*i/16); delay(16) }
        if (InstrumentationRegistry.getArguments().getString("capture_menu") == "true") capture("dragging-icon")
        touch(MotionEvent.ACTION_UP,began,to.exactCenterX(),to.exactCenterY()); delay(300)
    }
    private suspend fun dragToPool(label: String) {
        val from = bounds(node(label)); val root = bounds(automation.rootInActiveWindow!!)
        val nav = withContext(Dispatchers.Main) { activity.window.decorView.rootWindowInsets.systemWindowInsetBottom }
        val edge = root.bottom - nav - 12 * activity.resources.displayMetrics.density
        val began = SystemClock.uptimeMillis(); val x = from.exactCenterX(); val y = from.exactCenterY()
        touch(MotionEvent.ACTION_DOWN,began,x,y); delay(420)
        for (i in 1..16) { touch(MotionEvent.ACTION_MOVE,began,x,y+(edge-y)*i/16); delay(16) }
        delay(1800)
        val pool = try { withTimeout(5000) {
            while (true) {
                find { it.contentDescription?.toString() == "可添加：前进" && it.isVisibleToUser && bounds(it).let { area ->
                    area.top >= root.top && area.bottom < edge && area.left >= root.left && area.right <= root.right
                } }?.let { return@withTimeout it }
                delay(100)
            }
            @Suppress("UNREACHABLE_CODE") error("pool")
        } } catch (e: TimeoutCancellationException) {
            touch(MotionEvent.ACTION_CANCEL,began,x,edge); dumpFailure("pool"); throw e
        }
        val destination = bounds(pool)
        if (InstrumentationRegistry.getArguments().getString("capture_menu") == "true") {
            val folder = java.io.File(activity.getExternalFilesDir(null),"menu-validation").apply { mkdirs() }
            java.io.File(folder,"drag-coordinates.txt").appendText("$label from=$from root=$root edge=$edge pool=$destination\n")
            capture("drag-pool-before-drop")
        }
        for (i in 1..12) { touch(MotionEvent.ACTION_MOVE,began,x+(destination.exactCenterX()-x)*i/12,edge+(destination.exactCenterY()-edge)*i/12); delay(16) }
        touch(MotionEvent.ACTION_UP,began,destination.exactCenterX(),destination.exactCenterY())
    }
    private fun cell(slot: MenuSlot,id: String): String {
        val labels = mapOf("refresh" to "刷新","copy_link" to "复制链接","share" to "分享","sniff" to "嗅探","settings" to "设置")
        return "${slot.label}：${labels[id] ?: id}"
    }
    private fun capture(name: String) {
        val folder = java.io.File(activity.getExternalFilesDir(null),"menu-validation").apply { mkdirs() }
        automation.takeScreenshot()?.let { image ->
            java.io.File(folder,"$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            image.recycle()
        }
    }

    @Test fun theMenuCardIsMigratedOnceWithoutResettingCustomizedSlots() {
        val name = "menu_migration_test"
        val isolated = object : android.content.ContextWrapper(instrument.targetContext) {
            override fun getSharedPreferences(ignored: String,mode: Int) = baseContext.getSharedPreferences(name,mode)
        }
        isolated.getSharedPreferences("veil",0).edit().clear().commit()
        val before = MenuLayout.defaults().remove(MenuSlot(1,6))!!.swap(MenuSlot(0,1),MenuSlot(0,2))!!
        val prefs = Prefs(isolated).apply { menuLayout = before.json() }
        val store = MenuLayoutStore(prefs)
        assertEquals(before.pages[0],store.layout.pages[0])
        assertEquals("menu_edit",store.layout[MenuSlot(1,6)])
        assertEquals(MenuCatalog.VERSION,prefs.menuCatalogVersion)
        store.change(store.layout.remove(MenuSlot(1,6))); store.finish()
        assertFalse(MenuLayoutStore(Prefs(isolated)).layout.used.contains("menu_edit"))
        isolated.getSharedPreferences("veil",0).edit().clear().commit()
    }

    @Test fun einkShortcutMigrationPreservesLayoutAndDoesNotRestoreUserRemovals() {
        val isolated = object : android.content.ContextWrapper(instrument.targetContext) {
            override fun getSharedPreferences(ignored: String,mode: Int) = baseContext.getSharedPreferences("eink_menu_migration_test",mode)
        }
        val shared = isolated.getSharedPreferences("veil",0)
        shared.edit().clear().commit()
        try {
            val before = MenuLayout.defaults().remove(MenuSlot(1,7))!!.swap(MenuSlot(0,1),MenuSlot(0,2))!!
            val prefs = Prefs(isolated).apply { menuLayout = before.json(); menuCatalogVersion = 6 }
            val store = MenuLayoutStore(prefs)
            assertEquals(before.pages[0],store.layout.pages[0])
            assertEquals(before.fixed,store.layout.fixed)
            assertEquals("eink",store.layout[MenuSlot(1,7)])
            assertEquals(MenuCatalog.VERSION,prefs.menuCatalogVersion)
            store.change(store.layout.remove(MenuSlot(1,7))); store.finish()
            assertEquals(before,MenuLayoutStore(Prefs(isolated)).layout)
        } finally { shared.edit().clear().commit() }
    }

    @Test fun tapEditingPersistsImmediatelyAndUndoKeepsHolesAndTheSettingsEntry() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.menuOpen = true }
        tap("第 2 页，共 2 页"); tap("自定义菜单"); await { app.menuEditorOpen }
        tap(cell(MenuSlot(0,1),"copy_link")); tap("移除")
        await { app.menu.layout[MenuSlot(0,1)] == null }
        assertEquals("share",app.menu.layout[MenuSlot(0,2)])
        assertNull(MenuLayout.read(Prefs(instrument.targetContext).menuLayout)[MenuSlot(0,1)])
        tap("可添加：前进"); tap("添加到第 1 页"); await { app.menu.layout[MenuSlot(0,1)] == "forward" }
        tap("撤销"); await { app.menu.layout[MenuSlot(0,1)] == null }
        tap("撤销"); await { app.menu.layout[MenuSlot(0,1)] == "copy_link" }
        assertNull(find { it.text?.toString() in listOf("已移除","已移动","已撤销") })
        assertNull(find { it.contentDescription?.toString() == "移除设置" })
        tap("返回"); await { !app.menuEditorOpen && !app.menuOpen }
        assertEquals(MenuCatalog.VERSION,app.prefs.menuSeenVersion)
    }

    @Test fun tapMovesCrossThePageBoundaryAndPanicPreservesCustomization() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.openMenuEditor() }
        tap(cell(MenuSlot(0,7),"sniff")); tap("右移")
        await { app.menu.layout[MenuSlot(1,0)] == "sniff" }
        assertEquals("bookmark",app.menu.layout[MenuSlot(0,7)])
        val expected = app.menu.layout
        withContext(Dispatchers.Main) { app.panic() }
        assertEquals(expected,MenuLayout.read(app.prefs.menuLayout))
    }

    @Test fun realDraggingSwapsCellsAndLongPressOnTheMenuOpensTheFocusedEditor() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.menuOpen = true }
        val b = bounds(node("复制链接")); val began = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN,began,b.exactCenterX(),b.exactCenterY()); delay(700)
        touch(MotionEvent.ACTION_UP,began,b.exactCenterX(),b.exactCenterY())
        await { app.menuEditorOpen }
        assertEquals(MenuSlot(0,1),app.menuEditorFocus)
        delay(1100)
        drag(bounds(node(cell(MenuSlot(0,1),"copy_link"))),bounds(node(cell(MenuSlot(0,2),"share"))))
        await { app.menu.layout[MenuSlot(0,1)] == "share" }
        assertEquals("copy_link",app.menu.layout[MenuSlot(0,2)])
    }

    @Test fun draggingAutoScrollsToThePoolAndSettingsBounceInsteadOfBeingRemoved() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.menu.change(MenuLayout.defaults().remove(MenuSlot(1,4))!!.remove(MenuSlot(1,5))!!.addPage()); app.openMenuEditor() }
        dragToPool(cell(MenuSlot(-1,1),"settings"))
        delay(400)
        assertEquals("settings",app.menu.layout[MenuSlot(-1,1)])
        node("设置需要保留在菜单中")
        dragToPool(cell(MenuSlot(0,0),"refresh"))
        await { app.menu.layout[MenuSlot(0,0)] == null }
        assertTrue(app.menu.layout.available.any { it.id == "refresh" })
    }

    @Test fun onePageHidesDotsAndAnEmptyFixedRowWhileSnifferAlertsFollowTheirPage() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.menu.change(MenuLayout(listOf(listOf("refresh",null,null,null,null,null,null,null)),listOf("settings",null,null,null)))
            app.menuOpen = true
        }
        node("设置")
        assertNull(find { it.contentDescription?.toString()?.contains("页，共") == true })
        assertNull(find { it.contentDescription?.toString() == "自动清除" })
        server.add("menu-alert.mp4",server.bytes("fmp4/init.mp4")); server.type("menu-alert.mp4","video/mp4")
        server.addPage("page/menu-alert","""<!doctype html><script>
            document.cookie='fixture=source; path=/'; fetch('/menu-alert.mp4').then(response=>response.arrayBuffer());
            </script>""")
        withContext(Dispatchers.Main) {
            app.menuOpen = false
            app.menu.change(MenuLayout.defaults().swap(MenuSlot(0,7),MenuSlot(1,7)))
            app.browser.current!!.session.loadUri("${server.base}/page/menu-alert")
        }
        await { app.browser.current?.sniffer?.resources?.any { it.url.endsWith("/menu-alert.mp4") } == true }
        withContext(Dispatchers.Main) { app.menuOpen = true }
        var second: AccessibilityNodeInfo? = node("第 2 页，共 2 页")
        var hint: String? = null
        while (second != null && hint == null) { hint = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(second).stateDescription?.toString(); second = second.parent }
        assertNotEquals("Page indicators must not show sniff alerts","有嗅探结果",hint)
        tap("第 2 页，共 2 页"); node("嗅探")
    }

    @Test fun codecRepairUndoLimitAndCompactionAreAppliedToPersistedSettings() = runBlocking<Unit> {
        for (bad in listOf("garbage","{\"v\":9,\"pages\":[],\"fixed\":[]}")) assertEquals(MenuLayout.defaults(),MenuLayout.read(bad))
        val repair = MenuLayout.read("""{"v":1,"pages":[["refresh","refresh","vault"],[],[],["share"]],"fixed":["panic","collapse","theme","autoclear"]}""")
        assertEquals(3,repair.pages.size); assertEquals("settings",repair.fixed[3]); assertNull(repair.pages[0][2])
        withContext(Dispatchers.Main) {
            app.menu.begin()
            repeat(25) { app.menu.change(app.menu.layout.swap(MenuSlot(0,1),MenuSlot(0,2))) }
            assertEquals(20,app.menu.undoCount)
            repeat(20) { assertTrue(app.menu.undo()) }
            assertFalse(app.menu.undo())
            app.menu.change(app.menu.layout.addPage()); app.menu.finish()
            assertEquals(2,app.menu.layout.pages.size); assertEquals(0,app.menu.undoCount)
        }
        assertEquals(app.menu.layout,MenuLayout.read(Prefs(instrument.targetContext).menuLayout))
    }

    @Test fun captureAndMeasureSharedCellsWithLabelsAndThemes() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("capture_menu") != "true") return@runBlocking
        val folder = java.io.File(activity.getExternalFilesDir(null),"menu-validation").apply { mkdirs() }
        for (labels in listOf(true,false)) for (theme in listOf(1,2)) {
            withContext(Dispatchers.Main) { app.prefs.menuLabels = labels; app.prefs.theme = theme; app.menuOpen = true }
            delay(700)
            val actual = bounds(node("复制链接"))
            capture("menu-first-$labels-$theme")
            tap("第 2 页，共 2 页"); node("自定义菜单"); delay(500); capture("menu-second-$labels-$theme"); tap("自定义菜单")
            delay(500)
            val edited = bounds(node(cell(MenuSlot(0,1),"copy_link")))
            assertEquals("Cell widths differ",actual.width(),edited.width())
            assertEquals("Cell heights differ",actual.height(),edited.height())
            delay(400)
            val image = automation.takeScreenshot()!!
            java.io.File(folder,"editor-$labels-$theme.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; image.recycle()
            withContext(Dispatchers.Main) { app.closeMenuEditor(false); app.menuOpen = false }
            delay(250)
        }
    }
}
