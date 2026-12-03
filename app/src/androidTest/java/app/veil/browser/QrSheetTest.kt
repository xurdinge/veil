package app.veil.browser

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.qr.QrImage
import app.veil.download.DownloadState
import app.veil.scan.ScanDecoder
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class QrSheetTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var saved: JSONObject
    private var language = ""
    private var createdVault = false
    private val owned = mutableSetOf<String>()
    private val code = "qr regression private 123"
    private val url = "https://example.com/路径?query=二维码&x=one%20two#part"
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        language = AppLanguage.tag
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); app.prefs.autoClear = false; app.prefs.noScreenshots = false
            app.nav.clear(); app.browser.closeAll(); app.browser.newTab()
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = .37f }
        }
        ready { !app.downloads.loading }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.nav.clear()
            app.downloads.tasks.filter { it.id in owned }.toList().forEach { app.downloads.delete(it) }
            if (createdVault) { app.lockVault(); app.vault.destroy() }
            app.browser.closeAll(); app.prefs.restoreSettings(saved); app.menu.reload(); app.applyAppearance()
            AppLanguage.select(activity,language); activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity.finish()
        }
        ready { activity.isDestroyed }
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private fun brightRoot(): View? = WindowInspector.getGlobalWindowViews().firstOrNull {
        (it.layoutParams as? WindowManager.LayoutParams)?.screenBrightness == 1f
    }
    private fun label(text: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || !node.isVisibleToUser) return null
            if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
            return (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
        }
        return find(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun tap(text: String) {
        ready {
            var candidate = label(text)
            while (candidate != null && !candidate.isClickable) candidate = candidate.parent
            candidate?.isEnabled == true
        }
        var node = label(text)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue("Cannot tap $text",node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }
    @Test fun largeFontLandscapeKeepsThePanelActionsReachable() = runBlocking<Unit> {
        val original = Settings.System.getFloat(activity.contentResolver,Settings.System.FONT_SCALE,1f)
        fun font(value: Float) {
            ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand("settings put system font_scale $value"))
                .bufferedReader().use { it.readText() }
        }
        try {
            font(1.4f)
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,"ru"); app.prefs.interfaceStyle = 1; app.prefs.theme = 2; app.prefs.eink = false
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; app.showQr(url,false)
            }
            ready { activity.resources.configuration.fontScale >= 1.4f && brightRoot() != null }
            fun scroll(node: AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.isScrollable && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
                return (0 until node.childCount).any { scroll(node.getChild(it)) }
            }
            ready { label(tr(R.string.qr_save_image)) != null || run { scroll(instrument.uiAutomation.rootInActiveWindow); false } }
            tap(tr(R.string.ui_copy_link))
            instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
                java.io.File(activity.getExternalFilesDir(null),"qr-layout.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
                bitmap.recycle()
            }
        } finally { font(original) }
    }
    @Test fun sheetsFollowStylesLanguagesSecurityAndRestoreWindowBrightness() = runBlocking<Unit> {
        val normal = app.browser.current!!
        val private = withContext(Dispatchers.Main) { app.browser.newTab(vault = true) }
        for ((index,tag) in listOf("en","zh-Hans","zh-Hant","ja","ru","ko").withIndex()) {
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,tag)
                app.prefs.theme = if (index%2 == 0) 1 else 2
                app.prefs.interfaceStyle = if (index in 2..3) 1 else 0
                app.prefs.eink = index >= 4; app.prefs.noScreenshots = index%2 != 0
                app.showQr(url,false)
            }
            ready { brightRoot() != null && label(tr(R.string.qr_save_image)) != null }
            val params = withContext(Dispatchers.Main) { brightRoot()!!.layoutParams as WindowManager.LayoutParams }
            assertEquals(app.prefs.noScreenshots,params.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertEquals(.37f,activity.window.attributes.screenBrightness,0f)
            assertSame(normal.session,app.browser.tabs.first { it.id == normal.id }.session)
            assertSame(private.session,app.browser.tabs.first { it.id == private.id }.session)
            assertEquals(app.prefs.theme,Prefs(activity).theme)
            withContext(Dispatchers.Main) { app.nav.close(Screen.Qr) }
            ready { brightRoot() == null }
        }
        withContext(Dispatchers.Main) { app.prefs.eink = false; app.showQr(url,false) }
        ready { brightRoot() != null }
        val root = withContext(Dispatchers.Main) { brightRoot()!! }
        withContext(Dispatchers.Main) { activity.moveTaskToBack(true) }
        ready { app.shield && (root.layoutParams as WindowManager.LayoutParams).screenBrightness != 1f }
        instrument.targetContext.startActivity(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        ready { !app.shield && brightRoot() != null }
        withContext(Dispatchers.Main) { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        ready { label(tr(R.string.qr_save_image)) != null }
        withContext(Dispatchers.Main) { app.nav.close(Screen.Qr) }
        ready { brightRoot() == null }
    }
    @Test fun shareAndLinkMenusSaveAnEncryptedPngThatTheScannerCanRead() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.showShare(url,false) }
        tap(tr(R.string.qr_code))
        ready { app.qr?.url == url && brightRoot() != null }
        tap(tr(R.string.qr_save_image))
        ready { app.downloads.tasks.any { it.resource.url.startsWith("veil-generated:qr/") } }
        val task = app.downloads.tasks.first { it.resource.url.startsWith("veil-generated:qr/") }.also { owned += it.id }
        assertEquals(DownloadState.COMPLETE,task.state); assertFalse(task.vault)
        val bytes = ByteArray(task.received.toInt())
        withContext(Dispatchers.IO) { app.downloads.store.reader(task,task.parts).use { reader ->
            var at = 0
            while (at < bytes.size) { val n = reader.read(at.toLong(),bytes,at,bytes.size-at); assertTrue(n > 0); at += n }
        } }
        val bitmap = BitmapFactory.decodeByteArray(bytes,0,bytes.size)
        assertEquals(url,ScanDecoder().read(bitmap).single().text); bitmap.recycle(); bytes.fill(0)
        assertFalse(app.downloads.store.blob(task.parts.single().id).readBytes().take(8) == byteArrayOf(137.toByte(),80,78,71,13,10,26,10).toList())
        withContext(Dispatchers.Main) {
            app.nav.clear()
            app.browser.requests += UiRequest.Context(app.browser.nextId(),app.browser.current!!,url,"Link",null,false)
        }
        tap(tr(R.string.qr_generate)); ready { app.qr?.url == url }
        withContext(Dispatchers.Main) { app.nav.clear() }
    }
    @Test fun privateImagesStayInThePrivateDownloadCatalogueAndCloseOnLock() = runBlocking<Unit> {
        assertFalse("Run this case on a dedicated emulator with no configured private space",app.vault.exists())
        withContext(Dispatchers.Default) { check(app.vault.setCode("",code)); createdVault = true; check(app.vault.unlock(code)) }
        withContext(Dispatchers.Main) { app.downloads.privateOpened(); app.showShare(url,true); app.showQr(url,true) }
        val png = withContext(Dispatchers.Default) { QrImage.png(url) }
        val task = withContext(Dispatchers.Main) { app.downloads.saveGeneratedImage(png,true) }; png.fill(0); owned += task.id
        assertTrue(task.vault); assertEquals(task.id,JSONObject("{\"items\":"+app.vault.downloadIndex()+"}").getJSONArray("items").getJSONObject(0).getString("id"))
        withContext(Dispatchers.Main) { app.lockVault() }
        ready { app.qr == null && app.share == null && brightRoot() == null }
        assertTrue(app.downloads.tasks.none { it.id == task.id })
        assertTrue(app.downloads.store.initialize().none { it.id == task.id })
        withContext(Dispatchers.Default) { check(app.vault.unlock(code)) }
        withContext(Dispatchers.Main) { app.downloads.privateOpened() }
        ready { app.downloads.tasks.any { it.id == task.id } }
        assertTrue(app.downloads.tasks.first { it.id == task.id }.vault)
    }
}
