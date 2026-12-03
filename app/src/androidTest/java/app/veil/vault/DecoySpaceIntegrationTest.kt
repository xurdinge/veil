package app.veil.vault

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.backup.*
import app.veil.browser.Browser
import app.veil.core.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File

class DecoySpaceIntegrationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var saved: JSONObject
    private lateinit var bookmarks: List<Bookmark>
    private var language = ""
    private val real = "real integration fixture 123"
    private val decoy = "cover integration fixture 456"
    @Before fun setup() = runBlocking<Unit> {
        check(android.os.Build.MODEL.contains("sdk",true))
        language = AppLanguage.tag
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); bookmarks = app.bookmarks.items.toList()
            app.prefs.autoClear = false; app.prefs.noScreenshots = false; app.prefs.autoExport = false
            app.nav.clear(); app.editing = false; app.lockVault(); app.browser.closeAll(); app.browser.newTab()
            assertFalse("An empty emulator private space is required",app.vault.exists())
        }
        withContext(Dispatchers.Default) { assertTrue(app.vault.setCode("",real)); assertTrue(app.vault.unlock(real)) }
        withContext(Dispatchers.Main) { app.downloads.privateOpened(); app.downloads.awaitPrivateReady() }
    }
    @After fun cleanup() = runBlocking<Unit> {
        if (!::app.isInitialized) return@runBlocking
        withContext(Dispatchers.Main) {
            app.nav.clear(); app.lockVault(); app.vault.destroy(0); app.downloads.reapRevokedPrivate()
            app.browser.closeAll(); app.bookmarks.restore(bookmarks); app.prefs.restoreSettings(saved); app.applyAppearance()
            AppLanguage.select(activity,language); activity.finish()
        }
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private suspend fun configure() = withContext(Dispatchers.Main) {
        assertTrue(app.configureDecoy(real,decoy,Vault.DecoyMode.SPACE)); app.vaultSetupOpen = false
    }
    private suspend fun open(code: String) {
        withContext(Dispatchers.Main) { app.vaultOpen = false; app.submit(code) }
        await { !app.unlocking && app.vaultOpen }
        withContext(Dispatchers.Main) { app.downloads.awaitPrivateReady() }
    }

    @Test fun switchingCodesClosesOldConsumersAndKeepsBothDownloadCatalogues() = runBlocking<Unit> {
        configure()
        val normal = withContext(Dispatchers.Main) { app.browser.newTab("about:blank") }
        val private = withContext(Dispatchers.Main) { app.browser.newTab("about:blank",vault = true) }
        assertEquals(Browser.VAULT_CONTEXT,private.session.settings.contextId)
        val oldKey = app.vault.opened!!.dek
        val secret = withContext(Dispatchers.Main) {
            app.vault.add("Real marker","https://real.example/")
            app.downloads.saveGeneratedImage(ByteArray(8) { 1 },true)
        }
        val grant = app.downloads.openings.grant(secret)
        open(decoy)
        withContext(Dispatchers.Main) {
            assertTrue(app.vault.inDecoy); assertTrue(app.vault.opened!!.items.isEmpty())
            assertSame(normal,app.browser.tabs.first { it === normal }); assertFalse(private in app.browser.tabs)
            assertTrue(oldKey.all { it == 0.toByte() }); assertFalse(secret.authorized)
            assertFalse(app.downloads.tasks.any { it.id == secret.id })
            try { app.downloads.openings.task(grant); fail("Old private file grant survived switching") } catch (_: java.io.FileNotFoundException) { }
        }
        val coverTab = withContext(Dispatchers.Main) { app.browser.newTab("about:blank",vault = true) }
        assertEquals("veil-v-cover",coverTab.session.settings.contextId)
        val coverFile = withContext(Dispatchers.Main) {
            app.vault.add("Cover marker","https://cover.example/")
            app.downloads.saveGeneratedImage(ByteArray(8) { 2 },true)
        }
        open(real)
        withContext(Dispatchers.Main) {
            assertFalse(app.vault.inDecoy); assertEquals("Real marker",app.vault.opened!!.items.single().title)
            assertTrue(app.downloads.tasks.any { it.id == secret.id }); assertFalse(app.downloads.tasks.any { it.id == coverFile.id })
            assertTrue(app.downloads.store.blob(coverFile.parts.single().id).exists())
            assertFalse(coverTab in app.browser.tabs)
        }
        open(decoy)
        withContext(Dispatchers.Main) {
            assertEquals("Cover marker",app.vault.opened!!.items.single().title)
            assertEquals(coverFile.id,app.downloads.tasks.single { it.vault }.id)
        }
    }

    @Test fun decoyBackupContainsNoOrdinarySettingsCredentialsOrRealBookmarks() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.bookmarks.restore(listOf(Bookmark("ordinary secret marker","https://ordinary.example/")))
            app.vault.add("real secret marker","https://real.example/")
            LoginSites.write(app.prefs,listOf("ordinary.example"))
        }
        configure(); open(decoy)
        val before = withContext(Dispatchers.Main) { app.prefs.backupSettings(true).toString() }
        withContext(Dispatchers.Main) { app.vault.add("Cover only","https://cover.example/") }
        val manager = BackupManager(app)
        val bytes = withContext(Dispatchers.Main) { manager.create(BackupManager.Options(true,true,true),"portable cover password".toCharArray()) }
        try {
            BackupCodec.decode(bytes,"portable cover password".toCharArray()).use { decoded ->
                assertEquals(setOf("v","scope"),JSONObject(String(decoded.publicJson)).keys().asSequence().toSet())
                assertFalse(String(decoded.publicJson).contains("ordinary")); assertFalse(String(decoded.privateJson!!).contains("real secret"))
            }
            val doc = manager.read(bytes,"portable cover password".toCharArray())
            doc.use {
                assertTrue(doc.privateOnly); assertTrue(doc.bookmarks.isEmpty()); assertTrue(doc.credentialSites.isEmpty())
                assertEquals("Cover only",doc.privateBookmarks!!.single().title)
                withContext(Dispatchers.Main) {
                    app.vault.add("Extra cover","https://cover.example/extra")
                    manager.restore(doc,false) { true }
                    assertEquals(1,app.vault.opened!!.items.size)
                    assertEquals(before,app.prefs.backupSettings(true).toString())
                    assertEquals("ordinary secret marker",app.bookmarks.items.single().title)
                }
                open(real)
                withContext(Dispatchers.Main) {
                    assertEquals("real secret marker",app.vault.opened!!.items.single().title)
                    manager.restore(doc,true) { true }
                    assertEquals(2,app.vault.opened!!.items.size)
                    assertEquals(before,app.prefs.backupSettings(true).toString())
                }
            }
        } finally { bytes.fill(0) }
    }

    private fun find(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (n.text?.toString() == label || n.contentDescription?.toString() == label || n.hintText?.toString() == label) return n
            return (0 until n.childCount).firstNotNullOfOrNull { walk(n.getChild(it)) }
        }
        return walk(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun node(label: String): AccessibilityNodeInfo = withTimeout(15000) {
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
        var n = node(label); while (!n.isClickable) n = checkNotNull(n.parent)
        assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK)); delay(200)
    }

    private suspend fun type(label: String,value: String) {
        node(label)
        fun field(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (n.className?.toString() == "android.widget.EditText" && n.hintText?.toString() == label) return n
            return (0 until n.childCount).firstNotNullOfOrNull { field(n.getChild(it)) }
        }
        val edit = checkNotNull(field(instrument.uiAutomation.rootInActiveWindow))
        assertTrue(edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value)
        }))
    }

    @Test fun destructiveModeRequiresConfirmationAndOnlyDestroysOnLaterCodeEntry() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.vault.add("Keep until entry","https://keep.example/"); app.vaultSetupOpen = true }
        type(tr(R.string.ui_current_passphrase_leave_empty_for_first_setup),real)
        tap(tr(R.string.vault_decoy_passphrase)); tap(tr(R.string.vault_decoy_destroy_mode))
        type(tr(R.string.vault_decoy_passphrase),decoy); type(tr(R.string.vault_decoy_confirm),decoy)
        node(tr(R.string.vault_decoy_remove))
        fun buttons(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
            if (n == null || !n.isVisibleToUser) return emptyList()
            return (if (n.text?.toString() == tr(R.string.ui_save)) listOf(n) else emptyList())+(0 until n.childCount).flatMap { buttons(n.getChild(it)) }
        }
        var save = buttons(instrument.uiAutomation.rootInActiveWindow).last()
        while (!save.isClickable) save = checkNotNull(save.parent)
        assertTrue(save.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        node(tr(R.string.vault_decoy_destroy_confirmation))
        assertFalse(app.vault.matches(decoy)); assertEquals("Keep until entry",app.vault.opened!!.items.single().title)
        tap(tr(R.string.ui_ok)); node(tr(R.string.ui_saved))
        withContext(Dispatchers.Main) { assertEquals("Keep until entry",app.vault.opened!!.items.single().title); app.vaultSetupOpen = false }
        open(decoy)
        assertTrue(app.vault.inDecoy); assertTrue(app.vault.opened!!.items.isEmpty()); assertFalse(app.vault.matches(real))
    }

    @Test fun sixLanguagesAndStylesKeepHiddenSetupReachableAndSessionsAlive() = runBlocking<Unit> {
        val normal = withContext(Dispatchers.Main) { app.browser.newTab("about:blank") }
        val private = withContext(Dispatchers.Main) { app.browser.newTab("about:blank",vault = true) }
        for (tag in listOf("zh-Hans","zh-Hant","en","ja","ru","ko")) for (style in 0..2) {
            withContext(Dispatchers.Main) {
                app.vaultSetupOpen = false; AppLanguage.select(activity,tag)
                app.prefs.interfaceStyle = if (style == 1) 1 else 0; app.prefs.eink = style == 2
                app.prefs.theme = if (style == 1) 2 else 1; app.applyAppearance()
            }
            delay(200)
            withContext(Dispatchers.Main) { app.vaultSetupOpen = true }
            tap(tr(R.string.vault_decoy_passphrase))
            node(tr(R.string.vault_decoy_space_mode)); node(tr(R.string.vault_decoy_destroy_mode))
            node(tr(R.string.vault_decoy_limit)); node(tr(R.string.vault_decoy_remove))
            if (tag == "zh-Hans") capture("style-$style")
            withContext(Dispatchers.Main) {
                assertSame(normal.session,app.browser.tabs.first { it === normal }.session)
                assertSame(private.session,app.browser.tabs.first { it === private }.session)
                assertEquals(app.prefs.theme,Prefs(activity).theme)
            }
        }
    }
    private fun capture(name: String) {
        val folder = File(activity.getExternalFilesDir(null),"decoy-validation").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { b ->
            File(folder,"$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; b.recycle()
        }
    }
    @Test fun landscapeLargeTextAndBothThemesKeepDecoyActionsReachable() = runBlocking<Unit> {
        val font = android.provider.Settings.System.getString(instrument.targetContext.contentResolver,"font_scale") ?: "1.0"
        fun scale(value: String) { instrument.uiAutomation.executeShellCommand("settings put system font_scale $value").close() }
        try {
            scale("1.3")
            withContext(Dispatchers.Main) { AppLanguage.select(activity,"ru"); activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            delay(1200)
            for (style in 0..2) for (theme in 1..2) {
                withContext(Dispatchers.Main) {
                    app.vaultSetupOpen = false
                    app.prefs.interfaceStyle = if (style == 1) 1 else 0; app.prefs.eink = style == 2; app.prefs.theme = theme; app.applyAppearance()
                }
                delay(200)
                withContext(Dispatchers.Main) { app.vaultSetupOpen = true }
                tap(tr(R.string.vault_decoy_passphrase)); node(tr(R.string.vault_decoy_destroy_mode)); node(tr(R.string.vault_decoy_remove))
                capture("landscape-$style-$theme")
            }
        } finally {
            scale(font)
            withContext(Dispatchers.Main) { app.vaultSetupOpen = false; activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }
}
