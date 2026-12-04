package app.veil.backup

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.adblock.*
import app.veil.core.*
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

/** Real extension, real portable encryption, no remote subscriptions required. */
class UboBackupTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var manager: BackupManager
    private lateinit var saved: JSONObject
    private lateinit var original: JSONObject
    private lateinit var server: FixtureServer
    private val password = "ubo portable password 123"
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state; manager = BackupManager(app)
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); app.prefs.autoClear = false; app.nav.clear()
        }
        original = UboConfig.capture(app.prefs)
        server = FixtureServer(instrument.context.assets)
        server.addPage("page/backup-list.txt","! Title: Backup fixture\n||portable-filter.example^\n")
        server.type("page/backup-list.txt","text/plain")
    }
    @After fun cleanup() = runBlocking<Unit> {
        if (!::app.isInitialized) return@runBlocking
        if (::original.isInitialized) UboConfig.restore(app.prefs,original,false)
        withContext(Dispatchers.Main) {
            app.prefs.restoreSettings(saved); Engine.setAdblock(app.prefs.adblock)
            app.nav.clear(); app.browser.closeAll(); activity.finish()
        }
        if (::server.isInitialized) server.close()
    }
    private fun fixture(): JSONObject = JSONObject(original.toString()).apply {
        put("importedLists",JSONArray().put(server.base+"/page/backup-list.txt"))
        put("selectedFilterLists",JSONArray().put("user-filters").put(server.base+"/page/backup-list.txt"))
        put("userFilters","||portable-rule.example^\nportable.example##.ad")
        put("whitelist",JSONArray().put("portable-trust.example"))
        put("permanentRules",JSONArray().put("* portable-dynamic.example * block"))
        getJSONObject("userSettings").put("autoUpdate",false)
        put("hiddenSettings",JSONObject().put("autoUpdatePeriod",24))
    }
    private suspend fun capture() = UboConfig.capture(app.prefs)
    private suspend fun create(options: BackupManager.Options = BackupManager.Options()) = withContext(Dispatchers.Main) {
        manager.create(options,password.toCharArray())
    }
    private suspend fun read(bytes: ByteArray) = manager.read(bytes,password.toCharArray())
    private fun lines(o: JSONObject,key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map(a::getString).toSet() }

    @Test fun encryptedConfigurationRoundTripsWhileDisabledAndSupportsMergeReplaceAndRollback() = runBlocking<Unit> {
        UboConfig.restore(app.prefs,fixture(),false)
        withContext(Dispatchers.Main) { app.prefs.adblock = false; Engine.setAdblock(false) }
        val bytes = create()
        read(bytes).use { document ->
            assertNotNull(document.ubo); assertFalse(document.settings.getBoolean("adblock"))
            assertFalse(withContext(Dispatchers.Main) { app.prefs.adblock })
            val config = document.ubo!!
            assertEquals(24,config.getJSONObject("hiddenSettings").getInt("autoUpdatePeriod"))
            assertEquals(setOf(server.base+"/page/backup-list.txt"),lines(config,"importedLists"))
            assertEquals(setOf("* portable-dynamic.example * block"),lines(config,"permanentRules"))
            assertTrue(config.getString("userFilters").contains("portable.example##.ad"))
            assertFalse(config.has("blocked")); assertFalse(config.has("cache")); assertFalse(config.has("timeStamp"))
            val extra = fixture().put("userFilters","||local-only.example^").put("whitelist",JSONArray().put("local-trust.example"))
            UboConfig.restore(app.prefs,extra,false)
            withContext(Dispatchers.Main) { manager.restore(document,true) { true } }
            val merged = capture()
            assertTrue(merged.getString("userFilters").contains("local-only.example"))
            assertTrue(merged.getString("userFilters").contains("portable-rule.example"))
            assertTrue(lines(merged,"whitelist").containsAll(listOf("local-trust.example","portable-trust.example")))
            withContext(Dispatchers.Main) { manager.restore(document,false) { true } }
            val replaced = capture()
            assertFalse(replaced.getString("userFilters").contains("local-only.example"))
            assertEquals(setOf("portable-trust.example"),lines(replaced,"whitelist"))
            assertFalse(withContext(Dispatchers.Main) { app.prefs.adblock })

            UboConfig.restore(app.prefs,extra,false)
            val before = capture()
            var checks = 0
            try {
                withContext(Dispatchers.Main) { manager.restore(document,false) { ++checks < 2 } }
                fail("Cancelled restore accepted")
            } catch (_: IllegalStateException) { }
            val after = capture()
            assertEquals(before.getString("userFilters"),after.getString("userFilters"))
            assertEquals(lines(before,"whitelist"),lines(after,"whitelist"))
        }
        bytes.fill(0)
    }

    @Test fun oldBackupsAndInvalidConfigurationDoNotOverwriteUbo() = runBlocking<Unit> {
        UboConfig.restore(app.prefs,fixture(),false)
        val bytes = create()
        read(bytes).use { document ->
            assertNotNull(document.ubo)
            document.root.remove("ubo") // Existing v1 backups lack this section.
            assertNull(document.ubo)
            val before = capture()
            withContext(Dispatchers.Main) { manager.restore(document,false) { true } }
            val after = capture()
            assertEquals(before.getString("userFilters"),after.getString("userFilters"))
            document.root.put("ubo",fixture().put("importedLists",JSONArray().put("file:///secret")))
            try { withContext(Dispatchers.Main) { manager.restore(document,false) { true } }; fail("Unsafe subscription accepted") }
            catch (_: IllegalArgumentException) { }
            assertEquals(after.getString("userFilters"),capture().getString("userFilters"))
        }
        bytes.fill(0)
    }
}
