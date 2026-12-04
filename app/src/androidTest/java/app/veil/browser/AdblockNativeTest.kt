package app.veil.browser

import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.adblock.*
import app.veil.core.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import app.veil.ui.SettingsFocus
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File

class AdblockNativeTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: JSONObject
    private lateinit var original: UboSettings
    private var language = ""
    private var addedList = ""
    private var addedSite = false
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state; server = FixtureServer(instrument.context.assets); language = AppLanguage.tag
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true)
            app.prefs.autoClear = false; app.prefs.noScreenshots = false; app.prefs.cookieMode = CookieMode.ALL
            app.prefs.adblock = true; Engine.setAdblock(true); app.nav.clear(); app.browser.closeAll()
        }
        ready { UboBridge.connected }
        original = UboSettings.read(UboBridge.command("snapshot"))
        UboBridge.command("automatic",JSONObject().put("enabled",false))
        server.addPage("page/native","<!doctype html><title>Native filters fixture</title><script src='/page/native-blocked.js'></script>")
        server.addPage("page/native-blocked.js","window.nativeFixture=true")
        server.type("page/native-blocked.js","application/javascript")
        server.addPage("page/native-list.txt","! Title: Veil Native Test\n! Expires: 1 day\n||native-list-block.example^\n")
        server.type("page/native-list.txt","text/plain")
    }
    @After fun cleanup() = runBlocking<Unit> {
        if (::original.isInitialized) {
            val current = UboSettings.read(UboBridge.command("snapshot"))
            if (current.rules.content != original.rules.content) UboBridge.command("saveRules",JSONObject().put("content",original.rules.content).put("expected",current.rules.revision))
            if (addedSite) UboBridge.command("trust",JSONObject().put("site","native-trust.example").put("remove",true))
            if (addedList.isNotEmpty()) UboBridge.command("removeList",JSONObject().put("key",addedList))
            var now = UboSettings.read(UboBridge.command("snapshot"))
            for (list in original.lists) {
                if (now.lists.firstOrNull { it.key == list.key }?.enabled != list.enabled) {
                    now = UboSettings.read(UboBridge.command("select",JSONObject().put("key",list.key).put("enabled",list.enabled)))
                }
            }
            if (now.interval != original.interval) UboBridge.command("interval",JSONObject().put("hours",original.interval))
            UboBridge.command("automatic",JSONObject().put("enabled",original.autoUpdate))
        }
        withContext(Dispatchers.Main) {
            app.browser.closeAll(); app.nav.clear(); app.prefs.restoreSettings(saved); Engine.setAdblock(app.prefs.adblock)
            AppLanguage.select(activity,language); app.applyAppearance(); activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; activity.finish()
        }; server.close()
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private suspend fun page(private: Boolean = false): Tab {
        val url = server.base+"/page/native"
        val tab = withContext(Dispatchers.Main) { app.browser.newTab(url,vault = private) }
        ready { tab.url == url && tab.title == "Native filters fixture" && !tab.loading && !tab.covering }
        return tab
    }
    @Test fun actualDashboardHandlersValidatePersistAndBlockInBothContainers() = runBlocking<Unit> {
        val before = UboSettings.read(UboBridge.command("snapshot"))
        val bad = UboBridge.command("saveRules",JSONObject().put("content","example.com##[").put("expected",before.rules.revision))
        assertEquals(1,bad.getJSONArray("validation").getInt(0))
        assertEquals(before.rules.content,UboSettings.read(UboBridge.command("snapshot")).rules.content)
        val text = before.rules.content+"\n! Veil native fixture\n127.0.0.1##.native-ad\n||127.0.0.1:"+server.base.substringAfterLast(':')+"/page/native-blocked.js\n"
        val changed = UboSettings.read(UboBridge.command("saveRules",JSONObject().put("content",text).put("expected",before.rules.revision)))
        assertEquals(text.trim(),changed.rules.content.trim())
        assertTrue(changed.rules.elements.any { it.rule == "127.0.0.1##.native-ad" })
        if (!changed.rules.enabled) UboBridge.command("select",JSONObject().put("key","user-filters").put("enabled",true))
        for (private in listOf(false,true)) {
            server.requests.clear(); page(private)
            assertFalse("Saved native rules were not applied in private=$private",server.requests.any { it.path == "/page/native-blocked.js" })
        }
        // uBO journals requests and aggregates the global count on its own timer.
        val now = withTimeout(15000) {
            var snapshot = UboSettings.read(UboBridge.command("snapshot"))
            while (snapshot.blocked < before.blocked+2) {
                delay(100)
                snapshot = UboSettings.read(UboBridge.command("snapshot"))
            }
            snapshot
        }
        assertTrue(now.blocked >= before.blocked+2)
        val element = now.rules.elements.first { it.rule == "127.0.0.1##.native-ad" }
        UboBridge.command("removeElement",JSONObject().put("line",element.line).put("rule",element.rule).put("expected",now.rules.revision))
        assertFalse(UboSettings.read(UboBridge.command("snapshot")).rules.content.contains("##.native-ad"))
        val trusted = UboSettings.read(UboBridge.command("trust",JSONObject().put("site","https://native-trust.example/path")))
        addedSite = true; assertTrue("native-trust.example" in trusted.trusted)
        val scheduled = UboSettings.read(UboBridge.command("interval",JSONObject().put("hours",24)))
        assertEquals(24,scheduled.interval)
        val normal = withContext(Dispatchers.Main) { app.browser.tabs.first { !it.vault && !it.home } }
        withContext(Dispatchers.Main) { app.browser.select(normal) }
        delay(150)
        withContext(Dispatchers.Main) { assertTrue(app.browser.openUboPanel()) }
        ready { app.browser.popup != null }
        withContext(Dispatchers.Main) { app.browser.closePopup() }
    }
    @Test fun localListImportsAndManualUpdateUseTheNativeProgressPort() = runBlocking<Unit> {
        addedList = server.base+"/page/native-list.txt"
        var updated = UboSettings.read(UboBridge.command("importList",JSONObject().put("url",addedList)))
        assertTrue(updated.lists.any { it.key == addedList && it.enabled && it.count >= 1 })
        val writes = updated.lists.first { it.key == addedList }.updated
        for (list in updated.lists.filter { it.enabled && it.key !in listOf("user-filters",addedList) }) {
            updated = UboSettings.read(UboBridge.command("select",JSONObject().put("key",list.key).put("enabled",false)))
        }
        val events = mutableListOf<FilterUpdate>()
        val job = launch { UboBridge.events.collect { if (it.optString("event") == "progress") events += FilterUpdate.read(it) } }
        delay(50)
        try {
            val initial = UboBridge.command("update")
            assertTrue(initial.getJSONObject("progress").getInt("total") >= 1)
            withTimeout(30000) { while (events.none { !it.updating && it.done > 0 }) delay(50) }
            val current = UboSettings.read(UboBridge.command("snapshot"))
            assertTrue(current.lists.first { it.key == addedList }.updated >= writes)
            assertTrue(events.any { it.updating })
        } finally { job.cancelAndJoin() }
    }
    private fun find(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (n.text?.toString() == label || n.contentDescription?.toString() == label) return n
            return (0 until n.childCount).firstNotNullOfOrNull { walk(n.getChild(it)) }
        }
        return walk(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun node(label: String): AccessibilityNodeInfo = withTimeout(12000) {
        var forward = true
        while (true) {
            find(label)?.let { return@withTimeout it }
            fun scroll(n: AccessibilityNodeInfo?): Boolean {
                if (n == null) return false
                if (n.isScrollable && n.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return true
                return (0 until n.childCount).any { scroll(n.getChild(it)) }
            }
            if (!scroll(instrument.uiAutomation.rootInActiveWindow)) forward = !forward
            delay(80)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    }
    private suspend fun tap(label: String) { var n = node(label); while (!n.isClickable) n = n.parent!!; assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK)); delay(180) }
    @Test fun listSwitchesRemainAvailableDuringReloadAndKeepTheLastTap() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.openSettings(SettingsPage.ADBLOCK) }
        node(tr(R.string.ubo_default_lists))
        tap(tr(R.string.ubo_group_builtin))
        val lists = original.lists.filter { it.group == "default" }.sortedBy { it.title }.take(2)
        assertEquals(2,lists.size)
        val labels = lists.map { tr(R.string.ubo_toggle_list,it.title) }
        var first = node(labels[0]); var second = node(labels[1])
        while (!first.isClickable) first = first.parent!!
        while (!second.isClickable) second = second.parent!!
        assertTrue(first.isEnabled); assertTrue(second.isEnabled)
        assertTrue(first.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        // No idle or filter-loading wait between the user's consecutive taps.
        instrument.waitForIdleSync()
        var next = node(labels[1])
        while (!next.isClickable) next = next.parent!!
        assertTrue("The next list was disabled by a previous reload",next.isEnabled)
        assertTrue(next.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        ready { UboBridge.listOverrides.isEmpty() && !UboBridge.compiling }
        delay(600)
        val selected = UboSettings.read(UboBridge.command("snapshot"))
        for (list in lists) assertEquals(!list.enabled,selected.lists.first { it.key == list.key }.enabled)
        tap(tr(R.string.ubo_default_lists))
        ready { UboBridge.listOverrides.isEmpty() }
        val recommended = UboSettings.read(UboBridge.command("snapshot"))
        assertTrue(recommended.lists.filter { it.key in recommended.defaults }.all { it.enabled })
        assertTrue(recommended.lists.filter { it.key !in recommended.defaults }.all { list ->
            original.lists.first { it.key == list.key }.enabled == list.enabled
        })
    }
    @Test fun settingsSearchFocusReachesAnUncomposedNativeSection() = runBlocking<Unit> {
        assertEquals(UboSettings.read(UboBridge.command("snapshot")).blocked,UboBridge.command("stats").getLong("blocked"))
        withContext(Dispatchers.Main) {
            app.prefs.eink = false; app.prefs.interfaceStyle = 0; app.prefs.theme = 1; app.applyAppearance()
            app.settingsFocus = SettingsFocus(SettingsPage.ADBLOCK,R.string.ubo_trusted_sites)
            app.openSettings(SettingsPage.ADBLOCK)
        }
        // Do not use the scrolling node() helper: the settings search must position the list.
        ready { find(tr(R.string.ubo_trusted_sites)) != null }
    }
    @Test fun nativePageAndRuleEditorAdaptToSixLanguagesAndKeepSessions() = runBlocking<Unit> {
        val normal = page(); val private = page(true)
        val font = android.provider.Settings.System.getString(activity.contentResolver,"font_scale") ?: "1.0"
        try {
            for ((i,tag) in listOf("zh-Hans","zh-Hant","en","ja","ru","ko").withIndex()) {
                if (i == 3) instrument.uiAutomation.executeShellCommand("settings put system font_scale 1.4").close()
                withContext(Dispatchers.Main) {
                    AppLanguage.select(activity,tag); app.prefs.interfaceStyle = if (i%3 == 1) 1 else 0; app.prefs.eink = i%3 == 2
                    app.prefs.theme = if (i%2 == 0) 1 else 2; app.applyAppearance(); app.nav.clear(); app.openSettings(SettingsPage.ADBLOCK)
                    activity.requestedOrientation = if (i%2 == 0) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                node(tr(R.string.ubo_overview)); node(tr(R.string.ubo_filter_lists)); node(tr(R.string.ubo_trusted_sites)); node(tr(R.string.ubo_automatic_updates))
                tap(tr(R.string.ubo_edit_rules)); node(tr(R.string.ui_save)); node(tr(R.string.ubo_reload_rules))
                val input = node(tr(R.string.ubo_edit_rules))
                val bounds = android.graphics.Rect().also(input::getBoundsInScreen)
                assertTrue("Rule editor collapsed into a single-line field",bounds.height() >= 80*activity.resources.displayMetrics.density)
                if (i == 0) {
                    assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"example.com##[")
                    }))
                    tap(tr(R.string.ui_save));node(tr(R.string.ubo_invalid_rules,"1"))
                    assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,original.rules.content+"\nexample.com##.native-ui-ad")
                    }))
                }
                if (i < 3) {
                    val folder = File(activity.getExternalFilesDir(null),"adblock-validation").apply { mkdirs() }
                    instrument.uiAutomation.takeScreenshot()?.let { bitmap -> File(folder,"editor-$i.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle() }
                }
                if (i == 0) {
                    tap(tr(R.string.ui_save))
                    ready { find(tr(R.string.ui_save)) == null }
                    assertTrue(UboSettings.read(UboBridge.command("snapshot")).rules.content.contains("##.native-ui-ad"))
                } else { instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); delay(200) }
                withContext(Dispatchers.Main) {
                    assertSame(normal.session,app.browser.tabs.first { it.id == normal.id }.session)
                    assertSame(private.session,app.browser.tabs.first { it.id == private.id }.session)
                }
            }
        } finally { instrument.uiAutomation.executeShellCommand("settings put system font_scale $font").close() }
    }
}
