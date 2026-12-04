package app.veil.backup

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.ui.SettingsPage
import app.veil.vault.Vault
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

class BackupUiTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var saved: org.json.JSONObject
    private lateinit var savedBookmarks: List<Bookmark>
    private var language = ""
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        language = AppLanguage.tag
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); savedBookmarks = app.bookmarks.items.toList()
            app.prefs.autoClear = false; app.prefs.noScreenshots = false
            app.nav.clear(); app.editing = false; app.openSettings(SettingsPage.DATA)
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.pickingFiles = false; app.nav.clear(); app.browser.closeAll()
            app.bookmarks.restore(savedBookmarks)
            app.prefs.restoreSettings(saved); app.applyAppearance(); AppLanguage.select(activity,language); activity.finish()
        }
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
    private suspend fun node(label: String): AccessibilityNodeInfo = try { withTimeout(15000) {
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
    } } catch (e: TimeoutCancellationException) {
        val folder = File(activity.getExternalFilesDir(null),"backup-validation").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { b ->
            File(folder,"failure.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; b.recycle()
        }
        throw AssertionError("Missing backup UI label: $label",e)
    }
    private suspend fun tap(label: String) {
        // Navigation may briefly expose the previous page's non-clickable heading.
        withTimeout(15000) {
            while (true) {
                var n: AccessibilityNodeInfo? = node(label)
                while (n != null && !n.isClickable) n = n.parent
                if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) break
                delay(50)
            }
        }
        delay(200)
    }
    private suspend fun type(label: String,value: String) {
        val n = node(label)
        assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value)
        })); delay(150)
    }
    private fun documentFilter(action: String) = android.content.IntentFilter(action).apply {
        addCategory(Intent.CATEGORY_OPENABLE); addDataType("*/*")
    }
    @Test fun sixLanguagesAndStylesPreserveSettingsAndTabSessions() = runBlocking<Unit> {
        val normal = withContext(Dispatchers.Main) { app.browser.newTab("about:blank") }
        val private = withContext(Dispatchers.Main) { app.browser.newTab("about:blank",vault = true) }
        for (tag in listOf("zh-Hans","zh-Hant","en","ja","ru","ko")) {
            withContext(Dispatchers.Main) { AppLanguage.select(activity,tag) }
            for (style in 0..2) {
                withContext(Dispatchers.Main) {
                    app.prefs.interfaceStyle = if (style == 1) 1 else 0; app.prefs.eink = style == 2
                    app.prefs.theme = if (style == 1) 2 else 1; app.applyAppearance()
                    app.nav.clear(); app.openSettings(SettingsPage.DATA)
                }
                tap(tr(R.string.backup_title))
                node(tr(R.string.backup_credentials)); node(tr(R.string.backup_password))
                node(tr(R.string.backup_password_hint))
                if (tag == "zh-Hans") {
                    val folder = File(activity.getExternalFilesDir(null),"backup-validation").apply { mkdirs() }
                    instrument.uiAutomation.takeScreenshot()?.let { b ->
                        File(folder,"style-$style.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; b.recycle()
                    }
                }
                withContext(Dispatchers.Main) {
                    assertSame(normal.session,app.browser.tabs.first { it.id == normal.id }.session)
                    assertSame(private.session,app.browser.tabs.first { it.id == private.id }.session)
                    assertTrue(private.session.settings.usePrivateMode)
                    assertEquals(app.prefs.interfaceStyle,Prefs(activity).interfaceStyle)
                    app.back(); assertEquals(Screen.Settings(SettingsPage.DATA),app.nav.top)
                }
            }
        }
    }
    @Test fun choosingAFileDoesNotRunAutoClearOrClosePrivateTabs() = runBlocking<Unit> {
        val private = withContext(Dispatchers.Main) {
            app.prefs.autoClear = true; app.prefs.autoClearDelay = 0
            app.browser.newTab("about:blank",vault = true).also { app.openSettings(SettingsPage.BACKUP) }
        }
        tap(tr(R.string.backup_choose_file))
        withTimeout(5000) { while (!withContext(Dispatchers.Main) { app.pickingFiles }) delay(50) }
        delay(600)
        withContext(Dispatchers.Main) {
            assertTrue(app.browser.tabs.any { it === private })
            assertEquals(Screen.Settings(SettingsPage.BACKUP),app.nav.top)
        }
        withTimeout(15000) {
            while (true) {
                instrument.uiAutomation.clearCache()
                if (instrument.uiAutomation.rootInActiveWindow?.packageName?.toString()?.endsWith(".documentsui") == true) break
                delay(50)
            }
        }
        instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        withTimeout(10000) { while (withContext(Dispatchers.Main) { app.pickingFiles }) delay(50) }
        node(tr(R.string.backup_password))
        withContext(Dispatchers.Main) { assertTrue(app.browser.tabs.any { it === private }); app.prefs.autoClear = false }
    }

    @Test fun systemDocumentContractsCreatePreviewAndReplace() = runBlocking<Unit> {
        val uri = android.provider.DocumentsContract.buildDocumentUri("app.veil.test.documents",java.util.UUID.randomUUID().toString())
        withContext(Dispatchers.Main) {
            app.bookmarks.restore(listOf(Bookmark("Round trip","https://example.com/backup","Backup group")))
            app.prefs.interfaceStyle = 0; app.prefs.eink = false; app.prefs.theme = 1
            app.openSettings(SettingsPage.BACKUP)
        }
        try {
            val result = android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK,Intent().setData(uri))
            val create = instrument.addMonitor(documentFilter(Intent.ACTION_CREATE_DOCUMENT),result,true)
            try {
                type(tr(R.string.backup_password),"UI backup password 123")
                type(tr(R.string.backup_confirm_password),"UI backup password 123")
                tap(tr(R.string.backup_create)); node(tr(R.string.backup_created))
                assertTrue(create.hits > 0)
            } finally { instrument.removeMonitor(create) }
            val bytes = instrument.context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            try { BackupCodec.decode(bytes,"UI backup password 123".toCharArray()).use { assertNull(it.privateJson) } }
            finally { bytes.fill(0) }
            withContext(Dispatchers.Main) { app.bookmarks.restore(listOf(Bookmark("To replace","https://example.com/old"))) }
            val open = instrument.addMonitor(documentFilter(Intent.ACTION_OPEN_DOCUMENT),result,true)
            try {
                tap(tr(R.string.backup_choose_file)); node(tr(R.string.backup_restore))
                assertTrue(open.hits > 0)
            } finally { instrument.removeMonitor(open) }
            type(tr(R.string.backup_password),"UI backup password 123")
            tap(tr(R.string.backup_preview)); node(tr(R.string.backup_merge))
            assertEquals("To replace",withContext(Dispatchers.Main) { app.bookmarks.items.single().title })
            tap(tr(R.string.backup_replace)); node(tr(R.string.backup_restored))
            assertEquals("Backup group",withContext(Dispatchers.Main) { app.bookmarks.items.single().folder })
        } finally { android.provider.DocumentsContract.deleteDocument(instrument.context.contentResolver,uri) }
    }

    @Test fun landscapeAndLargeTextKeepActionsReachableInBothThemes() = runBlocking<Unit> {
        val previous = android.provider.Settings.System.getString(instrument.targetContext.contentResolver,"font_scale") ?: "1.0"
        fun font(value: String) { instrument.uiAutomation.executeShellCommand("settings put system font_scale $value").close() }
        try {
            font("1.3")
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,"ru")
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            delay(1200)
            for (style in 0..2) for (theme in 1..2) {
                withContext(Dispatchers.Main) {
                    app.prefs.interfaceStyle = if (style == 1) 1 else 0; app.prefs.eink = style == 2; app.prefs.theme = theme
                    app.applyAppearance(); app.nav.clear(); app.openSettings(SettingsPage.BACKUP)
                }
                node(tr(R.string.backup_credentials)); node(tr(R.string.backup_password)); node(tr(R.string.backup_choose_file))
                val rect = android.graphics.Rect().also { node(tr(R.string.backup_choose_file)).getBoundsInScreen(it) }
                assertTrue(rect.width() > 0 && rect.height() > 0)
            }
        } finally {
            font(previous)
            withContext(Dispatchers.Main) { activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }

    @Test fun encryptedPrivateBackupCanCreateANewSpaceAfterReset() = runBlocking<Unit> {
        assertFalse(app.vault.exists())
        val password = "private portable backup 123"
        val manager = BackupManager(app)
        val original = withContext(Dispatchers.Main) { manager.create(BackupManager.Options(),password.toCharArray()) }
        val privateJson = "{\"bookmarks\":[{\"t\":\"Private imported\",\"u\":\"https://example.com/private-import\",\"a\":123}]}".toByteArray()
        val bytes = try { BackupCodec.decode(original,password.toCharArray()).use {
            BackupCodec.encode(it.publicJson,privateJson,password.toCharArray())
        } } finally { original.fill(0); privateJson.fill(0) }
        val uri = android.provider.DocumentsContract.buildDocumentUri("app.veil.test.documents",java.util.UUID.randomUUID().toString())
        try {
            instrument.context.contentResolver.openOutputStream(uri,"wt")!!.use { it.write(bytes) }; bytes.fill(0)
            withContext(Dispatchers.Main) {
                app.prefs.interfaceStyle = 0; app.prefs.eink = false; app.openSettings(SettingsPage.BACKUP)
            }
            val monitor = instrument.addMonitor(documentFilter(Intent.ACTION_OPEN_DOCUMENT),
                android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK,Intent().setData(uri)),true)
            try { tap(tr(R.string.backup_choose_file)); node(tr(R.string.backup_restore)) }
            finally { instrument.removeMonitor(monitor) }
            type(tr(R.string.backup_password),password)
            tap(tr(R.string.backup_preview))
            node(tr(R.string.backup_private))
            tap(tr(R.string.backup_merge))
            type(tr(R.string.ui_new_passphrase_at_least_characters,Vault.MIN_LEN.toString()),"new private code 123")
            type(tr(R.string.ui_enter_new_passphrase_again),"new private code 123")
            tap(tr(R.string.ui_save)); node(tr(R.string.backup_restored))
            withContext(Dispatchers.Main) {
                assertTrue(app.vault.exists()); assertFalse(app.vaultSetupOpen)
                assertEquals("https://example.com/private-import",app.vault.opened!!.items.single().url)
            }
        } finally {
            bytes.fill(0); android.provider.DocumentsContract.deleteDocument(instrument.context.contentResolver,uri)
            withContext(Dispatchers.Main) { app.vault.destroy() }
        }
    }
}
