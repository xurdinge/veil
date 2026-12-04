package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class PrivacyModesTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: JSONObject
    private lateinit var bookmarks: List<Bookmark>
    private var createdVault = false
    private val code = "privacy mode private fixture 123"
    @Before fun setup() = runBlocking<Unit> {
        check(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state; server = FixtureServer(instrument.context.assets)
        server.addPage("page/consent","""<!doctype html><title>Consent fixture</title><script>
          const p=new URL(location.href).searchParams;
          if(p.has('seed')) { document.cookie='veil_consent='+p.get('seed')+'; Path=/; Max-Age=3600';localStorage.setItem('consent',p.get('seed')); }
          if(p.has('delete')) document.cookie='veil_consent=; Path=/; Max-Age=0';
          if(p.has('report')) document.title='CONSENT:'+JSON.stringify({cookie:document.cookie,local:localStorage.getItem('consent')});
        </script>Consent fixture""")
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); bookmarks = app.bookmarks.items.toList()
            app.prefs.extremePrivacy = false; app.prefs.autoClear = false; app.prefs.clearOnScreenOff = false
            app.prefs.clearUnretainedOnLeave = false; app.prefs.clearSearchCookies = false
            app.nav.clear(); app.browser.closeAll(); app.prefs.cookieMode = CookieMode.ALL
            LoginSites.write(app.prefs,emptyList()); Engine.clearLeftovers(true,false); Engine.awaitSiteClearing()
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.prefs.extremePrivacy = false; app.prefs.autoClear = false
            app.nav.clear(); app.browser.requests.clear(); app.browser.closeAll(); app.lockVault()
            if (createdVault) app.vault.destroy(0)
            app.bookmarks.restore(bookmarks); app.prefs.restoreSettings(saved); app.menu.reload(); Engine.updateLoginSites(app.prefs); activity.finish()
        }; server.close()
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(25000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private suspend fun shortcut(): android.view.accessibility.AccessibilityNodeInfo = withTimeout(10000) {
        while (true) {
            instrument.uiAutomation.clearCache()
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null || !n.isVisibleToUser) return null
                if (n.contentDescription?.toString() == tr(R.string.privacy_extreme)) {
                    var control: android.view.accessibility.AccessibilityNodeInfo = n
                    while (!control.isClickable && control.parent != null) control = control.parent!!
                    return control
                }
                return (0 until n.childCount).firstNotNullOfOrNull { walk(n.getChild(it)) }
            }
            walk(instrument.uiAutomation.rootInActiveWindow)?.let { return@withTimeout it }
            delay(50)
        }
        @Suppress("UNREACHABLE_CODE") error("Privacy shortcut missing")
    }
    private suspend fun tapShortcut(enabled: Boolean) {
        var n = shortcut()
        assertEquals(tr(if (enabled) R.string.ui_on else R.string.ui_off),n.stateDescription?.toString())
        while (!n.isClickable) n = checkNotNull(n.parent)
        assertTrue(n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        ready { app.prefs.extremePrivacy != enabled && !app.menuOpen }
    }
    private suspend fun open(seed: String,vault: Boolean = false): Tab {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab(server.base+"/page/consent?seed=$seed",vault = vault) }
        ready { tab.title == "Consent fixture" && !tab.loading && !tab.covering }; return tab
    }
    private suspend fun report(tab: Tab): JSONObject {
        withContext(Dispatchers.Main) { app.browser.select(tab); tab.session.loadUri(server.base+"/page/consent?report=1") }
        ready { tab.title.startsWith("CONSENT:") }
        return JSONObject(withContext(Dispatchers.Main) { tab.title.removePrefix("CONSENT:") })
    }
    @Test fun askKeepsUnapprovedDataInMemoryAndOnlyPromotesAcceptedOrdinaryCookies() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.cookieMode = CookieMode.ASK; Engine.updateLoginSites(app.prefs) }
        val tab = open("memory")
        assertTrue(tab.session.settings.usePrivateMode)
        ready { app.browser.requests.any { it is UiRequest.Message && it.title == tr(R.string.cookies_save_title) } }
        withContext(Dispatchers.Main) {
            assertEquals(0,Engine.siteData().diskCookies["127.0.0.1"] ?: 0)
            val prompt = app.browser.requests.filterIsInstance<UiRequest.Message>().first { it.title == tr(R.string.cookies_save_title) }
            app.browser.requests.remove(prompt); prompt.onResult(true)
            Engine.awaitSiteClearing()
            assertEquals(listOf("127.0.0.1"),LoginSites.read(app.prefs.loginSites))
        }
        ready { !app.browser.requests.any { it is UiRequest.Message } }
        withContext(Dispatchers.Main) { assertTrue((Engine.siteData().diskCookies["127.0.0.1"] ?: 0) > 0) }
        assertTrue(report(tab).getString("cookie").contains("veil_consent=memory"))
        withContext(Dispatchers.Default) { assertFalse(app.vault.exists()); assertTrue(app.vault.setCode("",code)); createdVault = true; assertTrue(app.vault.unlock(code)) }
        val private = open("vault-secret",true)
        assertTrue(report(private).getString("cookie").contains("veil_consent=vault-secret"))
        withContext(Dispatchers.Main) {
            assertTrue(Engine.backupCookies(true).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.none { it.optString("value") == "vault-secret" } })
            app.browser.closeAll()
            assertTrue("Closing memory sessions must keep the saved login",(Engine.siteData().diskCookies["127.0.0.1"] ?: 0) > 0)
        }
        val resumed = withContext(Dispatchers.Main) { app.browser.newTab(server.base+"/page/consent?report=1") }
        ready { resumed.title.startsWith("CONSENT:") }
        assertTrue(JSONObject(withContext(Dispatchers.Main) { resumed.title.removePrefix("CONSENT:") }).getString("cookie").contains("veil_consent=memory"))
        withContext(Dispatchers.Main) { resumed.session.loadUri(server.base+"/page/consent?delete=1") }
        ready { resumed.title == "Consent fixture" && !resumed.loading }
        withContext(Dispatchers.Main) {
            // FixtureServer also sets a separate response cookie; logout deletes this login only.
            val savedCookies = Engine.backupCookies(true)
            assertFalse((0 until savedCookies.length()).any { savedCookies.getJSONObject(it).optString("name") == "veil_consent" })
        }
        val updated = open("retained-again")
        assertTrue(report(updated).getString("cookie").contains("veil_consent=retained-again"))
        withContext(Dispatchers.Main) {
            assertTrue((Engine.siteData().diskCookies["127.0.0.1"] ?: 0) > 0)
            LoginSites.set(app.prefs,"127.0.0.1",false); Engine.awaitSiteClearing()
            assertEquals(0,Engine.siteData().diskCookies["127.0.0.1"] ?: 0)
        }
    }
    @Test fun decliningCookieStorageKeepsItOnlyInTheCurrentMemorySession() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.cookieMode = CookieMode.ASK; Engine.updateLoginSites(app.prefs) }
        val tab = open("declined")
        ready { app.browser.requests.filterIsInstance<UiRequest.Message>().any { it.title == tr(R.string.cookies_save_title) } }
        withContext(Dispatchers.Main) {
            val prompt = app.browser.requests.filterIsInstance<UiRequest.Message>().first { it.title == tr(R.string.cookies_save_title) }
            app.browser.requests.remove(prompt); prompt.onResult(false)
            assertTrue(LoginSites.read(app.prefs.loginSites).isEmpty())
            assertEquals(0,Engine.siteData().diskCookies["127.0.0.1"] ?: 0)
        }
        assertTrue(report(tab).getString("cookie").contains("veil_consent=declined"))
    }
    @Test fun maximumPrivacyOverridesPoliciesAndClearsBrowsingButKeepsSavedItems() = runBlocking<Unit> {
        val existing = open("persistent")
        val file = withContext(Dispatchers.Main) {
            app.bookmarks.restore(listOf(Bookmark("Saved bookmark","https://saved.example/")))
            app.downloads.saveGeneratedImage(ByteArray(8) { 1 },false)
        }
        withContext(Dispatchers.Default) { assertFalse(app.vault.exists()); check(app.vault.setCode("",code)); createdVault = true; check(app.vault.unlock(code)); app.vault.add("Saved private","https://private.example/") }
        withContext(Dispatchers.Main) {
            app.prefs.cookieMode = CookieMode.ALL; app.prefs.pipEnabled = true; app.prefs.backgroundAudio = true
            app.menu.change(app.menu.layout.place("extreme_privacy",MenuSlot(0,4))); app.menuOpen = true
        }
        tapShortcut(false)
        withContext(Dispatchers.Main) {
            app.clearExtremeSession().join()
            assertEquals(CookieMode.NONE,app.prefs.cookieMode); assertTrue(app.prefs.autoClear); assertEquals(0,app.prefs.autoClearDelay)
            val backup = app.prefs.backupSettings(true)
            assertEquals(CookieMode.ALL.ordinal,backup.getInt("cookie_mode")); app.prefs.restoreSettings(backup)
            assertEquals(CookieMode.NONE,app.prefs.cookieMode)
            assertFalse(app.prefs.pipEnabled); assertFalse(app.prefs.backgroundAudio); assertTrue(app.prefs.noScreenshots)
            assertFalse(existing in app.browser.tabs); assertTrue(Engine.siteData().diskCookies.isEmpty())
            assertEquals("Saved bookmark",app.bookmarks.items.single().title)
            assertTrue(app.downloads.store.blob(file.parts.single().id).exists()); assertTrue(app.vault.exists())
        }
        val ephemeral = open("temporary")
        assertTrue(ephemeral.session.settings.usePrivateMode)
        assertTrue(instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        ready { app.browser.tabs.isEmpty() && app.vault.opened == null }
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        withContext(Dispatchers.Main) {
            app.clearExtremeSession().join(); assertTrue(Engine.siteData().diskCookies.isEmpty())
            val fresh = app.browser.newTab(server.base+"/page/consent?report=1")
            ready { fresh.title.startsWith("CONSENT:") }
            assertFalse(report(fresh).getString("cookie").contains("veil_consent=temporary"))
            app.menuOpen = true
        }
        tapShortcut(true)
        withContext(Dispatchers.Main) {
            assertEquals(CookieMode.ALL,app.prefs.cookieMode)
            assertTrue(app.prefs.pipEnabled); assertTrue(app.prefs.backgroundAudio)
            app.downloads.delete(file)
        }
        withContext(Dispatchers.Default) { assertTrue(app.vault.unlock(code)); assertEquals("Saved private",app.vault.opened!!.items.single().title) }
    }

    @Test fun newPrivacyLabelsFollowSixLocalesWithoutReplacingSessions() = runBlocking<Unit> {
        val language = AppLanguage.tag
        val normal = withContext(Dispatchers.Main) { app.browser.newTab("about:blank") }
        val private = withContext(Dispatchers.Main) { app.browser.newTab("about:blank",vault = true) }
        fun find(label: String): android.view.accessibility.AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null || !n.isVisibleToUser) return null
                if (n.text?.toString() == label || n.contentDescription?.toString() == label) return n
                return (0 until n.childCount).firstNotNullOfOrNull { walk(n.getChild(it)) }
            }
            return walk(instrument.uiAutomation.rootInActiveWindow)
        }
        try {
            for ((index,tag) in listOf("zh-Hans","zh-Hant","en","ja","ru","ko").withIndex()) {
                withContext(Dispatchers.Main) {
                    AppLanguage.select(activity,tag); app.prefs.cookieMode = CookieMode.ASK
                    app.prefs.interfaceStyle = if (index%3 == 1) 1 else 0; app.prefs.eink = index%3 == 2
                    app.prefs.theme = if (index%2 == 0) 1 else 2; app.applyAppearance()
                    app.nav.clear(); app.openSettings(SettingsPage.DATA)
                }
                withTimeout(10000) { while (find(tr(R.string.privacy_extreme)) == null || find(tr(R.string.cookies_ask_to_save)) == null) delay(50) }
                withContext(Dispatchers.Main) {
                    assertSame(normal.session,app.browser.tabs.first { it === normal }.session)
                    assertSame(private.session,app.browser.tabs.first { it === private }.session)
                    assertEquals(CookieMode.ASK,Prefs(activity).cookieMode)
                    if ("extreme_privacy" !in app.menu.layout.used) app.menu.change(app.menu.layout.place("extreme_privacy",MenuSlot(0,4)))
                    app.nav.clear(); app.prefs.menuLabels = index%2 == 0; app.menuOpen = true
                }
                assertEquals(tr(R.string.ui_off),shortcut().stateDescription?.toString())
                withContext(Dispatchers.Main) {
                    assertSame(normal.session,app.browser.tabs.first { it === normal }.session)
                    assertSame(private.session,app.browser.tabs.first { it === private }.session)
                    assertTrue("extreme_privacy" in MenuLayout.read(Prefs(activity).menuLayout).used)
                    app.menuOpen = false
                }
            }
        } finally { withContext(Dispatchers.Main) { AppLanguage.select(activity,language) } }
    }
}
