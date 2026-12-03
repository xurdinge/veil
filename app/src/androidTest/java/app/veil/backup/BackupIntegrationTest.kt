package app.veil.backup

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class BackupIntegrationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var manager: BackupManager
    private lateinit var settings: JSONObject
    private lateinit var bookmarks: List<Bookmark>
    private lateinit var cookies: JSONArray
    private val code = "backup integration private 123"
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state; manager = BackupManager(app)
        withContext(Dispatchers.Main) {
            settings = app.prefs.backupSettings(true); bookmarks = app.bookmarks.items.toList()
            app.nav.clear(); app.prefs.autoClear = false
            assertFalse("Tests require an empty emulator private space",app.vault.exists())
            PublicSuffix.load(activity)
        }
        cookies = withContext(Dispatchers.Main) { Engine.backupCookies(true) }
    }
    @After fun cleanup() = runBlocking<Unit> {
        if (!::app.isInitialized) return@runBlocking
        withContext(Dispatchers.Main) {
            app.nav.clear(); app.browser.closeAll(); app.vault.destroy()
            app.bookmarks.restore(bookmarks); app.prefs.restoreSettings(settings); app.menu.reload(); app.applyAppearance()
            Engine.updateLoginSites(app.prefs)
            Engine.restoreCookies(cookies,LoginSites.read(app.prefs.loginSites),true)
            activity.finish()
        }
    }
    private suspend fun create(options: BackupManager.Options = BackupManager.Options()) = withContext(Dispatchers.Main) {
        manager.create(options,"backup password 123".toCharArray())
    }
    private suspend fun read(bytes: ByteArray) = withContext(Dispatchers.Main) { manager.read(bytes,"backup password 123".toCharArray()) }

    @Test fun mergeReplacePortableSecretsAndSessionPreservation() = runBlocking<Unit> {
        withContext(Dispatchers.Default) { check(app.vault.setCode("",code)); check(app.vault.unlock(code)) }
        val normal = withContext(Dispatchers.Main) { app.browser.newTab("about:blank") }
        val privateTab = withContext(Dispatchers.Main) { app.browser.newTab("about:blank",vault = true) }
        withContext(Dispatchers.Main) {
            app.bookmarks.restore(listOf(Bookmark("Backup","https://example.com/a","Reading")))
            app.prefs.customEngines = "[{\"id\":\"custom1\",\"name\":\"Engine\",\"template\":\"https://example.com/?q=%s\"}]"
            app.prefs.engineId = "custom1"; app.prefs.searchShortcuts = "{\"custom1\":\"xx\"}"
            app.prefs.identitySites = "{\"example.com\":{\"id\":\"chrome_android\"}}"
            LoginSites.write(app.prefs,listOf("example.com")); app.vault.add("Private","https://example.com/private")
            app.vault.saveDownloads("[]")
        }
        val without = create()
        read(without).use { d ->
            assertFalse(d.settings.has("identity_sites")); assertNull(d.privateBookmarks)
            assertTrue(d.credentialSites.isEmpty())
            assertFalse(d.settings.has("download_folder")); assertFalse(d.settings.has("last_update_check"))
        }
        val full = create(BackupManager.Options(identitySites = true,privateBookmarks = true))
        read(full).use { d ->
            withContext(Dispatchers.Main) {
                app.bookmarks.restore(listOf(Bookmark("Current","https://example.com/a","Keep"),Bookmark("Extra","https://example.com/b")))
                app.prefs.customEngines = "[{\"id\":\"custom1\",\"name\":\"Different\",\"template\":\"https://other.example/?q=%s\"}]"
                app.vault.add("Extra private","https://example.com/private-extra")
                manager.restore(d,true) { true }
                assertEquals(2,app.bookmarks.items.size)
                assertEquals("Current",app.bookmarks.items.first().title)
                assertEquals(2,Search.custom(app.prefs).size)
                assertEquals("https://example.com/?q=%s",Search.current(app.prefs).template)
                assertEquals("xx",Search.shortcuts(app.prefs)[app.prefs.engineId])
                assertEquals(2,app.vault.opened!!.items.size)
                manager.restore(d,false) { true }
                assertEquals(1,app.bookmarks.items.size); assertEquals("Reading",app.bookmarks.items.first().folder)
                assertEquals(1,app.vault.opened!!.items.size); assertEquals("[]",app.vault.downloadIndex())
                assertSame(normal,app.browser.tabs.first { it.id == normal.id }); assertSame(privateTab,app.browser.tabs.first { it.id == privateTab.id })
                assertTrue(privateTab.session.settings.usePrivateMode)
            }
        }
        withContext(Dispatchers.Main) { app.vault.lock() }
        read(full).use { doc ->
            val before = withContext(Dispatchers.Main) { app.bookmarks.items.toList() }
            var rejected = false
            try { withContext(Dispatchers.Main) { manager.restore(doc,false) { true } } } catch (_: IllegalStateException) { rejected = true }
            assertTrue(rejected); assertEquals(before,withContext(Dispatchers.Main) { app.bookmarks.items.toList() })
        }
        without.fill(0); full.fill(0)
    }

    @Test fun cookieSelectionIsOptInAndNeverUsesThePrivateJar() = runBlocking<Unit> {
        val credentials = JSONArray().put(JSONObject().put("domain","example.com").put("name","veil_login_fixture").put("value","ordinary-secret")
            .put("path","/").put("secure",true).put("httpOnly",true).put("hostOnly",true).put("session",false)
            .put("sameSite","lax").put("expirationDate",System.currentTimeMillis()/1000+3600))
        withContext(Dispatchers.Main) {
            LoginSites.write(app.prefs,listOf("example.com"))
            Engine.restoreCookies(credentials,listOf("example.com"),false)
            app.prefs.keepCookies = false
            Engine.clearLeftovers(true)
            val tab = app.browser.newTab("about:blank")
            assertFalse(tab.session.settings.usePrivateMode)
        }
        val standard = create()
        read(standard).use { doc -> assertFalse((0 until doc.cookies.length()).any { doc.cookies.getJSONObject(it).getString("name") == "veil_login_fixture" }); assertTrue(doc.credentialSites.isEmpty()) }
        val selected = create(BackupManager.Options(credentials = true))
        read(selected).use { doc ->
            assertEquals(listOf("example.com"),doc.credentialSites)
            assertEquals("ordinary-secret",(0 until doc.cookies.length()).map { doc.cookies.getJSONObject(it) }.first { it.getString("name") == "veil_login_fixture" }.getString("value"))
            withContext(Dispatchers.Main) {
                app.prefs.keepCookies = true
                Engine.restoreCookies(JSONArray(),listOf("example.com"),true)
                manager.restore(doc,false) { true }
                assertEquals("ordinary-secret",Engine.backupCookies(true).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.first { it.getString("name") == "veil_login_fixture" }.getString("value") })
                Engine.clearLeftovers(true,preserveLogin = false)
                assertFalse(Engine.backupCookies(true).let { a -> (0 until a.length()).any { a.getJSONObject(it).getString("name") == "veil_login_fixture" } })
            }
        }
        standard.fill(0); selected.fill(0)
    }

    @Test fun invalidDataAndWrongPasswordsCannotChangeSettings() = runBlocking<Unit> {
        val bytes = create()
        val before = withContext(Dispatchers.Main) { app.prefs.backupSettings(true).toString() }
        var rejected = false
        try { manager.read(bytes,"wrong password 456".toCharArray()) } catch (_: Exception) { rejected = true }
        assertTrue(rejected)
        read(bytes).use { doc ->
            doc.settings.put("identity_sites",JSONObject().put("co.jp",JSONObject()).toString())
            doc.settings.put("page_zoom",0)
            try { withContext(Dispatchers.Main) { manager.restore(doc,false) { true } }; fail("Invalid data accepted") } catch (_: IllegalArgumentException) { }
        }
        assertEquals(before,withContext(Dispatchers.Main) { app.prefs.backupSettings(true).toString() })
        assertNull(LoginSites.normalize("co.jp")); assertEquals("example.co.jp",LoginSites.normalize("https://www.example.co.jp/path"))
        assertNull(LoginSites.normalize("javascript:alert(1)")); assertNull(LoginSites.normalize("https://user:pass@example.com"))
        bytes.fill(0)
    }
}
