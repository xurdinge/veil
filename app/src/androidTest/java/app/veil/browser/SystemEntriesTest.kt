package app.veil.browser

import android.Manifest
import android.app.ActivityManager
import android.app.LocaleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.entry.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.util.Locale

class SystemEntriesTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: JSONObject
    private var language = ""
    private var cameraAsked = false
    private val actions = mapOf("veil-new-tab" to SystemIntents.NEW_TAB,"veil-scan" to SystemIntents.SCAN,"veil-search" to SystemIntents.SEARCH)
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        language = AppLanguage.tag
        activity = TestLanguage.startActivity(instrument,Intent(context,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state; server = FixtureServer(instrument.context.assets)
        server.addPage("page/entry","<!doctype html><title>Entry fixture</title>Entry fixture")
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); cameraAsked = app.prefs.scanCameraAsked
            app.prefs.autoClear = false; app.prefs.noScreenshots = false; app.nav.clear(); app.closePreview(); app.browser.closeAll()
            app.prefs.cookieMode = CookieMode.ALL
            app.prefs.customEngines = JSONArray().put(JSONObject().put("id","system-fixture").put("name","Fixture")
                .put("template",server.base+"/page/search?q=%s")).toString(); app.prefs.engineId = "system-fixture"
        }
        app.icons.restore()
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.closeScan(); app.editing = false; app.nav.clear(); app.browser.closeAll(); app.prefs.restoreSettings(saved)
            app.prefs.scanCameraAsked = cameraAsked; app.applyAppearance(); AppLanguage.select(activity,language)
        }
        app.icons.select(app.icons.current)
        withContext(Dispatchers.Main) { activity.finish() }
        // Do not let an old onStop deactivate the next test's session or lock its private tab.
        ready("Activity cleanup") { activity.isDestroyed }
        server.close()
    }
    private suspend fun ready(what: String = "System entry",check: () -> Boolean) {
        try { withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("$what was not ready",e) }
    }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
    private fun send(intent: Intent) { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    private suspend fun open(private: Boolean = false): Tab {
        val url = server.base+"/page/entry"
        val tab = withContext(Dispatchers.Main) { app.browser.newTab(url,vault = private) }
        try { ready("Fixture page") { tab.url == url && tab.title == "Entry fixture" && !tab.loading && !tab.covering } }
        catch (e: AssertionError) {
            throw AssertionError(withContext(Dispatchers.Main) { "Fixture ${tab.id}: url=${tab.url}, title=${tab.title}, loading=${tab.loading}, covering=${tab.covering}, open=${tab.session.isOpen}, current=${app.browser.current?.id}" },e)
        }
        return tab
    }
    private fun manifestShortcuts() = context.getSystemService(ShortcutManager::class.java).manifestShortcuts
    @Test fun allIconAliasesOwnTheSameThreeStaticShortcuts() = runBlocking<Unit> {
        // Icon ownership does not depend on a network navigation. The locale test uses loaded pages.
        val ordinary = withContext(Dispatchers.Main) { app.browser.newTab() }
        val private = withContext(Dispatchers.Main) { app.browser.newTab(vault = true) }
        for (preset in AppIconPreset.entries) {
            app.icons.select(preset)
            ready("Shortcuts for ${preset.id}") { manifestShortcuts().let { shortcuts -> shortcuts.size == 3 && shortcuts.all { it.activity == preset.component(context) && it.isEnabled } } }
            val shortcuts = manifestShortcuts()
            assertEquals(actions.keys,shortcuts.map { it.id }.toSet())
            for (shortcut in shortcuts) {
                assertTrue(shortcut.isDeclaredInManifest)
                assertEquals(actions.getValue(shortcut.id),shortcut.intent!!.action)
                assertEquals(ComponentName(context,MainActivity::class.java),shortcut.intent!!.component)
            }
            assertEquals(preset.id,Prefs(context).appIcon)
            withContext(Dispatchers.Main) {
                assertSame(ordinary.session,app.browser.tabs.first { it.id == ordinary.id }.session)
                assertSame(private.session,app.browser.tabs.first { it.id == private.id }.session)
                assertTrue(ordinary.session.isOpen); assertTrue(private.session.isOpen)
            }
        }
    }
    @Test fun shortcutLabelsFollowSixSystemLanguagesWithoutReplacingSessions() = runBlocking<Unit> {
        val manager = context.getSystemService(LocaleManager::class.java)
        val system = manager.systemLocales
        Assume.assumeTrue("This emulator test preserves a single configured system locale",system.size() == 1)
        val ordinary = open(); val private = open(true)
        val labels = listOf(
            "zh-Hans-CN" to listOf("新标签页","扫一扫","搜索"),"zh-Hant-TW" to listOf("新分頁","掃一掃","搜尋"),
            "en-US" to listOf("New tab","Scan","Search"),"ja-JP" to listOf("新しいタブ","スキャン","検索"),
            "ru-RU" to listOf("Новая вкладка","Сканировать","Поиск"),"ko-KR" to listOf("새 탭","스캔","검색"))
        try {
            withContext(Dispatchers.Main) { AppLanguage.select(activity,"") }
            for ((tag,expected) in labels) {
                assertEquals("",shell("cmd locale set-device-locale $tag").trim())
                ready("System locale $tag") { manager.systemLocales[0] == Locale.forLanguageTag(tag) }
                val ids = listOf("veil-new-tab","veil-scan","veil-search")
                ready("Shortcut labels for $tag") { manifestShortcuts().associate { it.id to it.shortLabel.toString() }.let { actual -> ids.map(actual::get) == expected } }
                withContext(Dispatchers.Main) {
                    assertSame(ordinary.session,app.browser.tabs.first { it.id == ordinary.id }.session)
                    assertSame(private.session,app.browser.tabs.first { it.id == private.id }.session)
                }
            }
        } finally { shell("cmd locale set-device-locale ${system[0].toLanguageTag()}") }
    }
    @Test fun selectionAndShareResolveToStableTextHandlers() {
        val pm = context.packageManager
        val process = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage(context.packageName)
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(context.packageName)
        assertEquals(context.packageName+".ProcessText",pm.resolveActivity(process,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name)
        assertEquals("app.veil.entry.TextEntryActivity",pm.resolveActivity(share,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name)
        assertTrue(pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("image/png").setPackage(context.packageName),PackageManager.MATCH_DEFAULT_ONLY).isEmpty())
        val launchers = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName),0)
        assertTrue(launchers.none { it.activityInfo.name.contains("ProcessText") || it.activityInfo.name.contains("TextEntry") })
        val text = Intent(process).putExtra(Intent.EXTRA_PROCESS_TEXT,"one-time fixture").apply { clipData = android.content.ClipData.newPlainText("","fixture") }
        assertEquals("one-time fixture",SystemIntents.takeText(text)?.value)
        assertNull(text.extras); assertNull(text.clipData); assertNull(SystemIntents.takeText(text))
        assertNull(SystemIntents.takeText(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_TEXT,"ignored")))
    }
    @Test fun selectedTextAndSharedLinksAlwaysOpenOrdinaryNewTabs() = runBlocking<Unit> {
        val ordinary = open(); val private = open(true)
        withContext(Dispatchers.Main) { app.vaultOpen = true }
        val before = app.browser.tabs.size
        send(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage(context.packageName)
            .putExtra(Intent.EXTRA_PROCESS_TEXT,"b one-time selection").putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY,true))
        ready { app.browser.tabs.size > before && app.browser.current?.url?.contains("q=b+one-time+selection") == true }
        val selected = app.browser.current!!
        assertFalse(selected.vault); assertFalse(selected.session.settings.usePrivateMode); assertFalse(app.vaultOpen)
        assertSame(ordinary.session,app.browser.tabs.first { it.id == ordinary.id }.session)
        assertTrue("Private content was selected by an external action",app.browser.current !== private)
        val count = app.browser.tabs.size
        val url = server.base+"/page/shared"
        send(Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(context.packageName).putExtra(Intent.EXTRA_TEXT,url))
        ready { app.browser.tabs.size > count && app.browser.current?.url == url }
        assertFalse(app.browser.current!!.vault)
        withContext(Dispatchers.Main) {
            assertEquals(Intent.ACTION_MAIN,activity.intent.action); assertNull(activity.intent.extras); assertNull(activity.intent.clipData)
        }
        // The no-history relay task can disappear between the list and getTaskInfo calls.
        val tasks = context.getSystemService(ActivityManager::class.java).appTasks.mapNotNull {
            try { it.taskInfo } catch (_: IllegalArgumentException) { null }
        }
        assertTrue(tasks.any { it.id == activity.taskId })
        assertTrue(tasks.none { it.baseIntent.toUri(0).contains("one-time selection") })
    }
    private fun addressField(): EditText? {
        fun walk(view: View): EditText? {
            if (!view.isShown) return null
            if (view is EditText) return view
            return (view as? ViewGroup)?.let { parent ->
                (0 until parent.childCount).firstNotNullOfOrNull { walk(parent.getChildAt(it)) }
            }
        }
        return walk(activity.window.decorView)
    }
    @Test fun backgroundWebLinksImmediatelyReplaceTheVisibleScreen() = runBlocking<Unit> {
        val ordinary = withContext(Dispatchers.Main) { app.browser.newTab() }
        val screens: List<Pair<String,() -> Unit>> = listOf(
            "download settings stack" to {
                app.openDownloads(); app.openSettings(SettingsPage.DOWNLOAD)
                app.openSettings(SettingsPage.DOWNLOAD_RULES)
            },
            "identity sheet" to { app.identitySettings = true },
            "address editor" to { app.editing = true },
        )
        for ((index,screen) in screens.withIndex()) {
            val (name,show) = screen
            val url = server.base+"/page/external-$index"
            server.addPage("page/external-$index","<!doctype html><title>External entry</title>External entry")
            withContext(Dispatchers.Main) { show() }
            instrument.waitForIdleSync()
            withContext(Dispatchers.Main) { assertTrue(activity.moveTaskToBack(true)) }
            ready("Background from $name") { !activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && app.shield }
            val count = withContext(Dispatchers.Main) { app.browser.tabs.size }
            send(Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName))
            ready("Incoming link from $name") {
                activity.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED && app.browser.current?.url == url && !app.shield
            }
            withContext(Dispatchers.Main) {
                assertTrue("External link is still behind $name: ${app.nav.snapshot()}",app.pageVisible)
                assertTrue("The old navigation stack requires Back before showing the link",app.nav.isEmpty)
                assertEquals(count+1,app.browser.tabs.size)
                assertFalse(app.browser.current!!.vault)
                assertSame(ordinary.session,app.browser.tabs.first { it.id == ordinary.id }.session)
                assertFalse("Returning from an external link must not reopen an old screen",app.returnFromTab())
                assertNull(activity.intent.data); assertNull(activity.intent.extras)
            }
        }
    }
    @Test fun launcherActionsCreateAnOrdinaryTabAndFocusTheEmptyAddressBar() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.browser.newTab(vault = true) }
        send(Intent(context,MainActivity::class.java).setAction(SystemIntents.NEW_TAB))
        ready { app.browser.current?.let { it.home && !it.vault } == true }
        assertFalse(app.editing)
        withContext(Dispatchers.Main) { app.editing = true }
        ready("Old address field") { addressField() != null }
        withContext(Dispatchers.Main) { addressField()!!.setText("discard old input") }
        val prior = app.browser.current!!.id
        send(Intent(context,MainActivity::class.java).setAction(SystemIntents.SEARCH))
        ready("Empty focused search field with keyboard") {
            app.browser.current?.id != prior && app.editing && addressField()?.let { it.text.isNullOrBlank() && it.isFocused } == true &&
                androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        }
        assertFalse(app.browser.current!!.vault)
        val granted = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!granted) instrument.uiAutomation.grantRuntimePermission(context.packageName,Manifest.permission.CAMERA)
        try {
            send(Intent(context,MainActivity::class.java).setAction(SystemIntents.SCAN))
            ready { app.scan != null }
            assertFalse(app.scan!!.vault); assertFalse(app.browser.current!!.vault); assertFalse(app.editing)
        } finally {
            withContext(Dispatchers.Main) { app.closeScan() }
            // Restore grants from the host after instrumentation: revoking here kills the runner.
        }
    }
    @Test fun oneShotActionsAreNotReplayedByHistoryIntentsOrRecreation() = runBlocking<Unit> {
        val count = app.browser.tabs.size
        send(Intent(context,MainActivity::class.java).setAction(SystemIntents.NEW_TAB).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        delay(500); assertEquals(count,app.browser.tabs.size)
        send(Intent(context,MainActivity::class.java).setAction(SystemIntents.NEW_TAB))
        ready { app.browser.tabs.size == count+1 }
        val monitor = instrument.addMonitor(MainActivity::class.java.name,null,false)
        try {
            withContext(Dispatchers.Main) { activity.recreate() }
            val replacement = instrument.waitForMonitorWithTimeout(monitor,15000) as MainActivity?
            assertNotNull(replacement); activity = replacement!!
            assertEquals(count+1,app.browser.tabs.size)
            assertNull(activity.intent.extras)
        } finally { instrument.removeMonitor(monitor) }
    }
}
