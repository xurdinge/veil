package app.veil.browser

import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

class SettingsOrganizationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: List<Any>
    private lateinit var language: String
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        language = AppLanguage.tag
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        server = FixtureServer(instrument.context.assets)
        server.addPage("page/settings","<!doctype html><title>Settings fixture</title>Local page")
        withContext(Dispatchers.Main) {
            saved = listOf(app.prefs.theme,app.prefs.interfaceStyle,app.prefs.eink,app.prefs.noScreenshots,app.prefs.autoClear)
            app.prefs.autoClear = false; app.prefs.noScreenshots = false; app.prefs.eink = false
            app.closeFind(); app.closePreview(); app.menuOpen = false; app.downloadsOpen = false; app.settingsOpen = true; app.settingsPage = null
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.settingsOpen = false; app.identitySettings = false; app.settingsPage = null
            app.prefs.theme = saved[0] as Int; app.prefs.interfaceStyle = saved[1] as Int; app.prefs.eink = saved[2] as Boolean
            app.prefs.noScreenshots = saved[3] as Boolean; app.prefs.autoClear = saved[4] as Boolean
            AppLanguage.select(activity,language); app.browser.closeAll(); activity.finish()
        }; server.close()
    }
    private fun find(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (n.text?.toString() == label || n.contentDescription?.toString() == label) return n
            return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun node(label: String): AccessibilityNodeInfo = withTimeout(8000) {
        var forward = true
        while (true) {
            find(label)?.let { return@withTimeout it }
            fun scroll(n: AccessibilityNodeInfo?): Boolean {
                if (n == null) return false
                if (n.isScrollable && n.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return true
                return (0 until n.childCount).any { scroll(n.getChild(it)) }
            }
            if (!scroll(instrument.uiAutomation.rootInActiveWindow)) forward = !forward
            delay(100)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    }
    private suspend fun tap(label: String) {
        var action = node(label)
        while (!action.isClickable) action = action.parent!!
        assertTrue(action.performAction(AccessibilityNodeInfo.ACTION_CLICK)); delay(250)
    }
    private suspend fun back() {
        instrument.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }; delay(250)
    }
    private suspend fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture_settings") != "true") return
        delay(300)
        val folder = File(activity.getExternalFilesDir(null),"settings-organization").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(folder,"$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
        }
    }
    @Test fun categoriesOwnTheirControlsAndNestedBackReturnsToTheirParent() = runBlocking<Unit> {
        val routes = listOf(
            SettingsPage.SEARCH to R.string.ui_search_engine,SettingsPage.APPEARANCE to R.string.ui_app_language,
            SettingsPage.WEB to R.string.ui_page_zoom,SettingsPage.INTERACTION to R.string.ui_edge_gestures,
            SettingsPage.READING to R.string.reader_font_size,SettingsPage.MEDIA to R.string.ui_background_audio,
            SettingsPage.PRIVACY to R.string.ui_https_only,SettingsPage.DATA to R.string.ui_clear_search_engine_cookies,
            SettingsPage.DOWNLOAD to R.string.ui_export_location,SettingsPage.ABOUT to R.string.ui_version)
        for ((page,label) in routes) {
            tap(page.title); assertEquals(page,app.settingsPage); node(tr(label)); capture(page.name)
            if (page == SettingsPage.WEB) { tap(tr(R.string.ui_page_translation)); assertEquals(SettingsPage.TRANSLATION,app.settingsPage); back(); assertEquals(page,app.settingsPage) }
            if (page == SettingsPage.PRIVACY) { tap(tr(R.string.ui_ad_blocking)); assertEquals(SettingsPage.ADBLOCK,app.settingsPage); back(); assertEquals(page,app.settingsPage) }
            if (page == SettingsPage.DOWNLOAD) { tap(tr(R.string.ui_sniffer)); assertEquals(SettingsPage.SNIFF,app.settingsPage); back(); assertEquals(page,app.settingsPage) }
            back(); assertNull(app.settingsPage); assertTrue(app.settingsOpen)
        }
    }
    @Test fun previewCardsSelectAndPersistAcrossLanguagesThemesWithoutReplacingSessions() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/settings") }
        val privateTab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/settings",vault = true) }
        withTimeout(15000) { while (tab.loading || privateTab.loading) delay(50) }
        val session = tab.session; val privateSession = privateTab.session
        for ((index,tag) in listOf("en","zh-Hans","zh-Hant","ja","ru","ko").withIndex()) {
            withContext(Dispatchers.Main) {
                app.browser.select(tab); AppLanguage.select(activity,tag); app.prefs.theme = if (index%2 == 0) 1 else 2
                app.prefs.eink = index >= 4; app.settingsPage = SettingsPage.APPEARANCE
            }
            for (style in listOf(1,0)) {
                val label = tr(if (style == 0) R.string.appearance_classic else R.string.appearance_glass)
                var card = node(label); while (!card.isClickable) card = requireNotNull(card.parent) { "Style preview has no selection action: $label" }
                card.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id); delay(350)
                card = node(label); while (!card.isClickable) card = card.parent!!
                val bounds = Rect().also(card::getBoundsInScreen)
                assertTrue("Style card is still a small option: $bounds",bounds.height() >= 144*activity.resources.displayMetrics.density)
                assertTrue("Card touch target is too narrow: $bounds",bounds.width() >= 48*activity.resources.displayMetrics.density-1)
                assertTrue("Card exceeds window width: $bounds",bounds.left >= 0 && bounds.right <= activity.resources.displayMetrics.widthPixels)
                assertTrue(card.performAction(AccessibilityNodeInfo.ACTION_CLICK)); delay(350)
                assertEquals(style,app.prefs.interfaceStyle); assertEquals(style,Prefs(activity).interfaceStyle)
                withContext(Dispatchers.Main) {
                    assertSame(session,tab.session); assertSame(privateSession,privateTab.session); assertTrue(session.isOpen && privateSession.isOpen)
                }
                capture("$tag-$style")
            }
        }
    }
}
