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

class SiteBackgroundPrivacyTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: AppState
    private lateinit var activity: MainActivity
    private lateinit var server: FixtureServer
    private lateinit var saved: JSONObject
    private var sequence = 0
    @Before fun setup() = runBlocking<Unit> {
        check(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state
        server = FixtureServer(instrument.context.assets)
        server.addPage("page/background","""<!doctype html><title>Background fixture</title><script>
            const p=new URL(location.href).searchParams;
            if(p.has('seed')) {localStorage.setItem('veil_background',p.get('seed'));sessionStorage.setItem('veil_background',p.get('seed'));
              document.cookie='veil_background='+p.get('seed')+'; Path=/; Max-Age=3600';}
            if(p.has('report'))document.title='BACKGROUND:'+p.get('report')+':'+JSON.stringify({local:localStorage.getItem('veil_background'),cookie:document.cookie});
            </script>Background fixture""")
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); app.prefs.cookieMode = CookieMode.ALL
            app.prefs.autoClear = false; app.prefs.backgroundAudio = true
            app.prefs.clearUnretainedOnLeave = false; app.prefs.clearSearchCookies = false
            app.prefs.noScreenshots = false; app.nav.clear(); app.browser.closeAll()
            LoginSites.write(app.prefs,listOf("127.0.0.1")); Engine.awaitSiteClearing()
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.prefs.clearUnretainedOnLeave = false; app.pickingFiles = false
            app.nav.clear(); app.browser.closeAll(); app.prefs.restoreSettings(saved); Engine.updateLoginSites(app.prefs); activity.finish()
        }; server.close()
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(20000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private fun url(host: String) = server.base.replace("127.0.0.1",host)+"/page/background"
    private suspend fun seed(host: String,value: String): Tab {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab(url(host)+"?seed=$value") }
        ready { tab.title == "Background fixture" && !tab.loading && !tab.covering }; return tab
    }
    private suspend fun report(tab: Tab,host: String): JSONObject {
        val prefix = "BACKGROUND:${++sequence}:"
        withContext(Dispatchers.Main) { app.browser.select(tab); tab.session.loadUri(url(host)+"?report=$sequence") }
        ready { tab.title.startsWith(prefix) }
        return JSONObject(withContext(Dispatchers.Main) { tab.title.removePrefix(prefix) })
    }
    private suspend fun leaveAndReturn() {
        assertTrue(instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        ready { activity.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED }
        withContext(Dispatchers.Main) { Engine.awaitSiteClearing() }
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
    }
    @Test fun keepAllOverridesLeaveCleanupAndSurvivesReopeningTheSite() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.prefs.cookieMode = CookieMode.SELECTED
            app.prefs.clearUnretainedOnLeave = true
            app.prefs.cookieMode = CookieMode.ALL
            assertFalse(Prefs(activity).clearUnretainedOnLeave)
        }
        val tab = seed("localhost","retained")
        leaveAndReturn()
        val reopened = withContext(Dispatchers.Main) {
            app.browser.close(tab)
            app.browser.newTab()
        }
        val after = report(reopened,"localhost")
        assertEquals("retained",after.getString("local"))
        assertTrue(after.getString("cookie").contains("veil_background=retained"))
        withContext(Dispatchers.Main) {
            app.prefs.cookieMode = CookieMode.SELECTED
            assertTrue(Prefs(activity).clearUnretainedOnLeave)
        }
    }
    @Test fun androidAutofillRequiresOptInAndIsDetachedOnPrivateTabs() = runBlocking<Unit> {
        val previous = app.prefs.systemAutofill
        try {
            val ordinary = seed("localhost","normal")
            withContext(Dispatchers.Main) {
                app.prefs.systemAutofill = false
                app.browser.syncAutofill()
                assertNull(ordinary.session.autofillDelegate)
                app.prefs.systemAutofill = true
                app.browser.syncAutofill()
                assertNotNull(ordinary.session.autofillDelegate)
                val privateTab = app.browser.newTab("about:blank",vault = true)
                assertNull(ordinary.session.autofillDelegate)
                assertNull(privateTab.session.autofillDelegate)
                app.browser.select(ordinary)
                assertNotNull(ordinary.session.autofillDelegate)
                app.prefs.extremePrivacy = true
                app.browser.syncAutofill()
                assertNull(ordinary.session.autofillDelegate)
            }
        } finally {
            withContext(Dispatchers.Main) {
                app.prefs.extremePrivacy = false
                app.prefs.systemAutofill = previous
                app.browser.syncAutofill()
            }
        }
    }
    @Test fun leavingClearsUnretainedDiskDataWithoutClosingTabsOrChangingTheList() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.cookieMode = CookieMode.SELECTED }
        val kept = seed("127.0.0.1","kept"); val cleared = seed("localhost","removed")
        withContext(Dispatchers.Main) { app.prefs.clearUnretainedOnLeave = true }
        leaveAndReturn()
        withContext(Dispatchers.Main) { assertFalse(Engine.storedSites().any { it.site == "localhost" }) }
        assertEquals("kept",report(kept,"127.0.0.1").getString("local"))
        val after = report(cleared,"localhost")
        assertTrue(after.toString(),after.isNull("local")); assertFalse(after.getString("cookie").contains("veil_background="))
        withContext(Dispatchers.Main) {
            assertTrue(kept in app.browser.tabs && cleared in app.browser.tabs)
            assertEquals(listOf("127.0.0.1"),LoginSites.read(app.prefs.loginSites))
            assertTrue(Prefs(activity).clearUnretainedOnLeave)
        }
    }
    @Test fun disabledCleanupAndTemporaryFilePickerLeaveUnretainedDataAlone() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.cookieMode = CookieMode.SELECTED }
        val unlisted = seed("localhost","unchanged")
        leaveAndReturn(); assertEquals("unchanged",report(unlisted,"localhost").getString("local"))
        withContext(Dispatchers.Main) { app.prefs.clearUnretainedOnLeave = true; app.pickingFiles = true }
        leaveAndReturn()
        withContext(Dispatchers.Main) { app.pickingFiles = false }
        assertEquals("unchanged",report(unlisted,"localhost").getString("local"))
    }
    @Test fun sixLanguageSettingAndOldBackupsKeepPreferencesAndSessions() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.cookieMode = CookieMode.SELECTED }
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("about:blank") }
        val private = withContext(Dispatchers.Main) { app.browser.newTab("about:blank",vault = true) }
        val language = AppLanguage.tag
        try {
            for ((index,tag) in listOf("zh-Hans","zh-Hant","en","ja","ru","ko").withIndex()) {
                withContext(Dispatchers.Main) {
                    AppLanguage.select(activity,tag); app.prefs.interfaceStyle = if (index%3 == 1) 1 else 0
                    app.prefs.eink = index%3 == 2; app.prefs.theme = if (index%2 == 0) 1 else 2
                    app.applyAppearance(); app.nav.clear(); app.openSettings(SettingsPage.SITE_DATA)
                }
                delay(300)
                fun visible(n: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                    if (n == null) return false
                    if (n.isVisibleToUser && (n.text?.toString() == tr(R.string.site_data_clear_on_leave) || n.contentDescription?.toString() == tr(R.string.site_data_clear_on_leave))) return true
                    return (0 until n.childCount).any { visible(n.getChild(it)) }
                }
                withTimeout(10000) { while (!visible(instrument.uiAutomation.rootInActiveWindow)) delay(50) }
                withContext(Dispatchers.Main) {
                    assertSame(tab.session,app.browser.tabs.first { it === tab }.session)
                    assertSame(private.session,app.browser.tabs.first { it === private }.session)
                    app.prefs.clearUnretainedOnLeave = true
                    val backup = app.prefs.backupSettings(true)
                    app.prefs.clearUnretainedOnLeave = false; app.prefs.restoreSettings(backup)
                    assertTrue(Prefs(activity).clearUnretainedOnLeave)
                    backup.remove("clear_unretained_on_leave"); app.prefs.restoreSettings(backup)
                }
            }
        } finally { withContext(Dispatchers.Main) { app.prefs.clearUnretainedOnLeave = false; AppLanguage.select(activity,language) } }
    }
}
