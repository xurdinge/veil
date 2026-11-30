package app.veil.browser

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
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

class SettingsEnhancementsTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: List<Any>
    private var language = ""
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        language = AppLanguage.tag
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state; server = FixtureServer(instrument.context.assets)
        server.addPage("page/extras","<!doctype html><title>Local settings fixture</title>Local page")
        withContext(Dispatchers.Main) {
            saved = listOf(app.prefs.theme,app.prefs.interfaceStyle,app.prefs.eink,app.prefs.noScreenshots,app.prefs.autoClear,app.prefs.sniffFloatingButton,app.prefs.playerGestures)
            app.prefs.theme = 1; app.prefs.interfaceStyle = 1; app.prefs.eink = false; app.prefs.noScreenshots = false; app.prefs.autoClear = false
            app.closePreview(); app.closeFind(); app.menuOpen = false; app.sniffOpen = false; app.downloadsOpen = false; app.editing = false
            app.settingsFocus = null; app.settingsOpen = true; app.settingsPage = null
            if (InstrumentationRegistry.getArguments().getString("test_rotation") == "1")
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.settingsOpen = false; app.settingsPage = null; app.settingsFocus = null; app.sniffOpen = false; app.menuOpen = false
            app.prefs.theme = saved[0] as Int; app.prefs.interfaceStyle = saved[1] as Int; app.prefs.eink = saved[2] as Boolean
            app.prefs.noScreenshots = saved[3] as Boolean; app.prefs.autoClear = saved[4] as Boolean
            app.prefs.sniffFloatingButton = saved[5] as Boolean; app.prefs.playerGestures = saved[6] as Boolean
            AppLanguage.select(activity,language); app.browser.closeAll(); activity.finish()
        }; server.close()
    }
    private fun find(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (test(n)) return n
            return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    private fun label(value: String) = find { it.className?.toString() != "android.widget.EditText" && (it.text?.toString() == value || it.contentDescription?.toString() == value) }
    private suspend fun visible(value: String): AccessibilityNodeInfo = withTimeout(10000) {
        var forward = true
        while (true) {
            label(value)?.let { return@withTimeout it }
            fun scroll(n: AccessibilityNodeInfo?): Boolean {
                if (n == null) return false
                if (n.isScrollable && n.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return true
                return (0 until n.childCount).any { scroll(n.getChild(it)) }
            }
            if (!scroll(instrument.uiAutomation.rootInActiveWindow)) forward = !forward
            delay(80)
        }
        @Suppress("UNREACHABLE_CODE") error(value)
    }
    private suspend fun tap(value: String) {
        var action = visible(value); while (!action.isClickable) action = action.parent!!
        assertTrue(action.performAction(AccessibilityNodeInfo.ACTION_CLICK)); delay(250)
    }
    private suspend fun located(value: String): AccessibilityNodeInfo = withTimeout(3000) {
        while (true) { label(value)?.let { return@withTimeout it }; delay(50) }
        @Suppress("UNREACHABLE_CODE") error(value)
    }
    private suspend fun search(value: String) {
        tap(tr(R.string.settings_search))
        val field = withTimeout(5000) { while (true) {
            find { it.className?.toString() == "android.widget.EditText" }?.let { return@withTimeout it }; delay(50)
        }; @Suppress("UNREACHABLE_CODE") error("search field") }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value)
        })); delay(250)
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(15000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private suspend fun shot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture_settings_extras") != "true") return
        delay(300)
        val folder = File(activity.getExternalFilesDir(null),"settings-extras").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { image ->
            File(folder,"$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; image.recycle()
        }
    }
    @Test fun searchFindsLocalOptionsInSixLanguagesAndPreservesSessions() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/extras") }
        val privateTab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/extras",vault = true) }
        ready { !tab.loading && !privateTab.loading }
        val first = tab.session; val second = privateTab.session
        for ((index,tag) in listOf("en","zh-Hans","zh-Hant","ja","ru","ko").withIndex()) {
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,tag); app.prefs.theme = if (index%2 == 0) 1 else 2
                app.prefs.interfaceStyle = if (index%3 == 0) 0 else 1; app.prefs.eink = index >= 4
                app.settingsPage = null; app.prefs.playerGestures = true
            }
            search(tr(R.string.player_swipe_brightness)); shot("$tag-search")
            tap(tr(R.string.player_swipe_brightness)); ready { app.settingsPage == SettingsPage.PLAYER_GESTURES }
            val row = Rect().also(located(tr(R.string.player_swipe_brightness))::getBoundsInScreen)
            assertTrue("Search failed to reveal its result: $row",row.top >= 0 && row.bottom <= activity.resources.displayMetrics.heightPixels)
            shot("$tag-target")
            assertTrue(app.prefs.playerGestures)
            if (index == 0) {
                tap(tr(R.string.player_gestures_enabled))
                assertFalse(Prefs(activity).playerGestures)
                assertTrue(Prefs(activity).playerSwipeBrightness)
            }
            withContext(Dispatchers.Main) { assertSame(first,tab.session); assertSame(second,privateTab.session); assertTrue(first.isOpen && second.isOpen) }
        }
        search(tr(R.string.icon_orbit)); tap(tr(R.string.icon_orbit))
        ready { app.settingsPage == SettingsPage.ICONS }
        val icon = Rect().also(located(tr(R.string.icon_orbit))::getBoundsInScreen)
        assertTrue("Search did not scroll to the last icon: $icon",icon.height() > 0 && icon.top >= 0 && icon.bottom <= activity.resources.displayMetrics.heightPixels)
        shot("icons-search-target")
        search("unmatchable_settings_fixture_98765"); visible(tr(R.string.settings_search_empty))
        tap(tr(R.string.ui_back))
        assertEquals(SettingsPage.ICONS,app.settingsPage)
        tap(tr(R.string.settings_search)); delay(250)
        assertTrue(find { it.className?.toString() == "android.widget.EditText" }?.isShowingHintText == true)
        tap(tr(R.string.ui_back))
    }
    @Test fun legalDocumentsReadOfflineAndReturnToAbout() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/extras") }
        ready { !tab.loading }; val session = tab.session
        for (tag in listOf("en","zh-Hans","zh-Hant","ja","ru","ko")) {
            withContext(Dispatchers.Main) { AppLanguage.select(activity,tag); app.settingsPage = SettingsPage.ABOUT }
            tap(tr(R.string.legal_privacy)); assertEquals(SettingsPage.PRIVACY_POLICY,app.settingsPage)
            visible(tr(R.string.privacy_local_title)); visible(tr(R.string.privacy_choices_title)); shot("$tag-privacy")
            instrument.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }; delay(150)
            assertEquals(SettingsPage.ABOUT,app.settingsPage)
            tap(tr(R.string.legal_terms)); visible(tr(R.string.terms_scope_title)); visible(tr(R.string.terms_changes_title))
            assertEquals(SettingsPage.TERMS,app.settingsPage)
            withContext(Dispatchers.Main) { assertSame(session,tab.session); assertTrue(session.isOpen); assertEquals("${server.base}/page/extras",tab.url) }
        }
    }
    @Test fun floatingSniffButtonUsesOnlyCurrentTabAndHonorsItsSwitch() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) {
            app.settingsOpen = false; app.prefs.sniffFloatingButton = true
            app.browser.newTab("${server.base}/page/extras")
        }
        ready { !tab.loading && !tab.covering }
        val icon = Resource("${server.base}/icon.png","image/png",100,ResourceKind.IMAGE,emptyMap(),tab.url,"Fixture",false,score = 0)
        withContext(Dispatchers.Main) { tab.sniffer.resources.add(icon) }; delay(250)
        assertNull(label(tr(R.string.sniff_floating_open)))
        withContext(Dispatchers.Main) { tab.sniffer.resources.add(icon.copy(url="${server.base}/video.mp4",mime="video/mp4",kind=ResourceKind.VIDEO,score=1)) }
        val button = visible(tr(R.string.sniff_floating_open)); val bounds = Rect().also(button::getBoundsInScreen)
        assertTrue(bounds.width() >= 48*activity.resources.displayMetrics.density-1)
        shot("sniff-floating")
        tap(tr(R.string.sniff_floating_open)); assertTrue(app.sniffOpen)
        withContext(Dispatchers.Main) { app.sniffOpen = false; app.prefs.sniffFloatingButton = false }; delay(250)
        assertNull(label(tr(R.string.sniff_floating_open)))
        withContext(Dispatchers.Main) { app.prefs.sniffFloatingButton = true; app.browser.newTab("${server.base}/page/extras") }
        ready { app.browser.current?.loading == false && app.browser.current?.covering == false }; delay(250)
        assertNull("Parent tab resources leaked into floating button",label(tr(R.string.sniff_floating_open)))
    }
}
