package app.veil.browser

import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

class ReportedUiRegressionTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: List<Any>
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        server = FixtureServer(instrument.context.assets)
        server.addPage("page/regression","<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>Fixture</title><article><h1>Reading fixture</h1>"+(1..40).joinToString("") { "<p>needle $it. "+"A local readable article for UI testing. ".repeat(20)+"</p>" }+"</article>")
        withContext(Dispatchers.Main) {
            saved = listOf(app.prefs.theme,app.prefs.interfaceStyle,app.prefs.eink,app.prefs.noScreenshots,app.prefs.autoClear)
            app.prefs.theme = 1; app.prefs.interfaceStyle = 1; app.prefs.eink = false; app.prefs.noScreenshots = false; app.prefs.autoClear = false
            app.closeFind(); app.closePreview(); app.closeScan(); app.settingsOpen = false; app.menuOpen = false; app.tabsOpen = false
            app.readerSettingsOpen = false; app.identityTab = null; app.identitySettings = false; app.editing = false
            app.browser.newTab("${server.base}/page/regression")
        }
        await("reader document") { app.browser.current?.reader?.available == true }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.closeFind(); app.readerSettingsOpen = false; app.identityTab = null; app.identitySettings = false; app.menuOpen = false
            app.prefs.theme = saved[0] as Int; app.prefs.interfaceStyle = saved[1] as Int; app.prefs.eink = saved[2] as Boolean
            app.prefs.noScreenshots = saved[3] as Boolean; app.prefs.autoClear = saved[4] as Boolean
            app.browser.closeAll(); activity.finish()
        }; server.close()
    }
    private suspend fun await(stage: String = "UI",check: () -> Boolean) {
        try { withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("$stage: settings=${app.settingsOpen}, shield=${app.shield}, page=${app.browser.current?.url}, loading=${app.browser.current?.loading}",e) }
    }
    private fun node(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isVisibleToUser && (n.text?.toString()?.contains(label) == true || n.contentDescription?.toString() == label)) return n
            return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    private fun field(view: View): EditText? = when (view) {
        is EditText -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { field(view.getChildAt(it)) }
        else -> null
    }
    @Test fun webPanelsDoNotCompositeThePageBehindTheirControls() = runBlocking<Unit> {
        val tab = app.browser.current!!
        for (identity in listOf(true,false)) {
            val samples = mutableListOf<Int>()
            for ((index,color) in listOf("black","white").withIndex()) {
                val ticket = "PANEL_$identity$index"
                withContext(Dispatchers.Main) { tab.session.loadUri("javascript:void(document.documentElement.style.background='$color',document.body.style.background='$color',document.title='$ticket')") }
                await { tab.title == ticket }
                withContext(Dispatchers.Main) { if (identity) app.identityTab = tab else app.siteInfoOpen = true }
                val label = if (identity) tr(R.string.ui_user_agent) else tab.host
                withTimeout(5000) { while (node(label) == null) delay(50) }; delay(700)
                val bounds = Rect().also(node(label)!!::getBoundsInScreen)
                val image = instrument.uiAutomation.takeScreenshot()!!
                try {
                    val x = image.width-(40*activity.resources.displayMetrics.density).toInt()
                    samples += image.getPixel(x,bounds.centerY())
                } finally { image.recycle() }
                withContext(Dispatchers.Main) { app.identityTab = null; app.siteInfoOpen = false }; delay(250)
            }
            val delta = kotlin.math.abs(android.graphics.Color.red(samples[0])-android.graphics.Color.red(samples[1]))
            assertTrue("Web content changes native panel fill (identity=$identity, delta=$delta)",delta <= 2)
        }
    }
    @Test fun findReplacesNavigationWithASingleCompactToolbar() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.startFind() }
        await { field(activity.window.decorView)?.hasFocus() == true }; delay(1000)
        assertNull("Navigation was packed into the find surface",node(tr(R.string.ui_menu)))
        assertNotNull(node(tr(R.string.ui_find_next)))
    }
    @Test fun findKeepsOneInputAndKeyboardWhileTyping() = runBlocking<Unit> {
        for (style in listOf(0,1)) {
        withContext(Dispatchers.Main) { app.closeFind(); app.prefs.interfaceStyle = style }; delay(300)
        withContext(Dispatchers.Main) { app.startFind() }
        await { field(activity.window.decorView)?.hasFocus() == true }
        val original = withContext(Dispatchers.Main) { field(activity.window.decorView)!! }
        delay(1200)
        repeat(16) {
            delay(100)
            withContext(Dispatchers.Main) { assertSame("Find input was destroyed while the keyboard was opening",original,field(activity.window.decorView)) }
        }
        withContext(Dispatchers.Main) { original.setText("needle") }
        await { app.findTotal == 40 }
        withContext(Dispatchers.Main) {
            val location = IntArray(2).also(original::getLocationOnScreen)
            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)!!
            assertTrue("Find field is under the keyboard in style $style",location[1]+original.height <= activity.window.decorView.height-insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom+2)
        }
        }
    }
    @Test fun darkMenuUsesDarkSurfaceAfterThemeToggle() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.menuOpen = true }; delay(600)
        var action = requireNotNull(node(tr(R.string.ui_dark_mode)))
        while (!action.isClickable) action = requireNotNull(action.parent)
        assertTrue(action.performAction(AccessibilityNodeInfo.ACTION_CLICK)); delay(700)
        assertEquals(2,app.prefs.theme)
        withContext(Dispatchers.Main) { assertFalse(activity.window.decorView.isForceDarkAllowed) }
        val bounds = Rect().also(requireNotNull(node(tr(R.string.ui_settings)))::getBoundsInScreen)
        val bitmap = instrument.uiAutomation.takeScreenshot()!!
        try {
            val file = File(activity.getExternalFilesDir(null),"reported-dark-menu.png")
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            val x = (bounds.left-12*activity.resources.displayMetrics.density).toInt().coerceAtLeast(0)
            val pixel = bitmap.getPixel(x,bounds.centerY())
            assertTrue("Dark menu retained a light surface: ${Integer.toHexString(pixel)}",android.graphics.Color.red(pixel)<110)
        } finally { bitmap.recycle() }
    }
    @Test fun readerPanelDoesNotAlternateWidthAfterOpening() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.browser.current!!.reader.toggle() }; await { app.browser.current!!.reader.active }
        withContext(Dispatchers.Main) { app.readerSettingsOpen = true }; delay(1000)
        val widths = mutableListOf<Int>()
        repeat(25) {
            node(tr(R.string.reader_format))?.let { widths += Rect().also(it::getBoundsInScreen).left }
            delay(80)
        }
        assertTrue("Reader panel oscillated: $widths",widths.maxOrNull()!!-widths.minOrNull()!! < 4)
    }
    @Test fun glassIdentityPanelChangesPaletteAndPresetsWithoutReplacingTheTab() = runBlocking<Unit> {
        val tab = app.browser.current!!; val session = tab.session
        withContext(Dispatchers.Main) { app.identityTab = tab }
        for (theme in listOf(1,2)) {
            withContext(Dispatchers.Main) { app.prefs.theme = theme }
            withTimeout(5000) { while (node("Chrome 安卓") == null) delay(50) }; delay(500)
            val row = Rect().also(node("Chrome 安卓")!!::getBoundsInScreen)
            val bitmap = instrument.uiAutomation.takeScreenshot()!!
            try {
                File(activity.getExternalFilesDir(null),"repaired-glass-identity-$theme.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
                val pixel = bitmap.getPixel((row.left-8*activity.resources.displayMetrics.density).toInt().coerceAtLeast(0),row.centerY())
                if (theme == 2) assertTrue("Identity retained light cards",android.graphics.Color.red(pixel)<110)
                else assertTrue("Identity retained dark cards",android.graphics.Color.red(pixel)>180)
            } finally { bitmap.recycle() }
        }
        var choice = node("Chrome 安卓")!!; while (!choice.isClickable) choice = choice.parent!!
        assertTrue(choice.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { app.identityTab == null && tab.identity.id == "chrome_android" }
        assertSame(session,tab.session)
    }
    @Test fun defaultBrowserEntryOpensTheSystemChoiceAndCancelReturnsToSettings() = runBlocking<Unit> {
        val wasSelected = DefaultBrowser.selected(activity)
        withContext(Dispatchers.Main) { app.settingsOpen = true; app.settingsPage = SettingsPage.WEB }
        try { withTimeout(5000) { while (node(tr(R.string.ui_default_browser)) == null) delay(50) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("Default browser row is missing",e) }
        var action = requireNotNull(node(tr(R.string.ui_default_browser)))
        while (!action.isClickable) action = requireNotNull(action.parent)
        assertTrue(action.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        try { withTimeout(5000) { while (instrument.uiAutomation.rootInActiveWindow?.packageName?.toString() == "app.veil") delay(50) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("Default browser action did not open system choice",e) }
        // Wait for the actual chooser controls; Back during its launch animation can be lost.
        withTimeout(5000) { while (node("Cancel") == null && node("取消") == null) delay(50) }
        var cancel = node("Cancel") ?: node("取消")!!
        while (!cancel.isClickable) cancel = cancel.parent!!
        assertTrue(cancel.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await("return from default browser") { !app.shield && app.settingsOpen }
        assertEquals(wasSelected,DefaultBrowser.selected(activity)); assertFalse(activity.isFinishing)
    }
}
