package app.veil.browser

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

class FeaturePanelsTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    @Test fun newPanelsKeepSessionsAndControlsAcrossSixLanguagesAndAllStyles() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        val activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app = (activity.application as VeilApp).state
        val previous = listOf(app.prefs.theme,app.prefs.interfaceStyle)
        val flags = listOf(app.prefs.autoClear,app.prefs.noScreenshots,app.prefs.eink)
        val language = AppLanguage.tag
        val server = FixtureServer(instrument.context.assets)
        server.addPage("page/panels","<!doctype html><title>Panel fixture</title><body>Local fixture</body>")
        suspend fun await(test: () -> Boolean) = withTimeout(15000) { while (!withContext(Dispatchers.Main) { test() }) delay(40) }
        fun node(label: String): AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.isVisibleToUser && (n.text?.toString() == label || n.contentDescription?.toString() == label)) return n
                return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
            }
            return visit(instrument.uiAutomation.rootInActiveWindow)
        }
        suspend fun visible(label: String) {
            val found = withTimeout(5000) { var n = node(label); while (n == null) { delay(50); n = node(label) }; n }
            val bounds = Rect().also(found::getBoundsInScreen)
            assertTrue("Text outside window: $label $bounds",bounds.left >= 0 && bounds.right <= activity.resources.displayMetrics.widthPixels)
        }
        suspend fun capture(name: String) {
            if (InstrumentationRegistry.getArguments().getString("capture_feature_panels") != "true") return
            delay(200)
            val folder = File(activity.getExternalFilesDir(null),"feature-panels").apply { mkdirs() }
            instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(folder,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
            }
        }
        try {
            withContext(Dispatchers.Main) {
                app.prefs.autoClear = false; app.prefs.noScreenshots = false; app.closePreview(); app.closeScan(); app.settingsOpen = false; app.menuOpen = false
            }
            val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/panels") }
            await { !tab.loading && !tab.covering }; val session = tab.session
            for ((index,tag) in listOf("en","zh-Hans","zh-Hant","ja","ru","ko").withIndex()) {
                withContext(Dispatchers.Main) {
                    AppLanguage.select(activity,tag); app.prefs.theme = if (index%2 == 0) 1 else 2
                    app.prefs.interfaceStyle = if (index%3 == 1) 1 else 0; app.prefs.eink = index%3 == 2
                    app.siteInfoOpen = true
                }
                visible(tr(R.string.ui_javascript)); capture("$tag-site")
                withContext(Dispatchers.Main) { app.siteInfoOpen = false; app.zoomOpen = true }
                visible(tr(R.string.ui_set_as_default)); capture("$tag-zoom")
                withContext(Dispatchers.Main) { app.zoomOpen = false; app.readerSettingsOpen = true }
                visible(tr(R.string.ui_read_aloud))
                var action = requireNotNull(node(tr(R.string.ui_read_aloud)))
                while (!action.isClickable) action = requireNotNull(action.parent)
                val bounds = Rect().also(action::getBoundsInScreen)
                assertTrue("Speech target too small: $bounds",bounds.width() >= 48*activity.resources.displayMetrics.density-1 && bounds.height() >= 48*activity.resources.displayMetrics.density-1)
                capture("$tag-reader")
                withContext(Dispatchers.Main) { app.readerSettingsOpen = false }
                withContext(Dispatchers.Main) { assertSame(session,tab.session); assertSame(tab,app.browser.current); assertTrue(session.isOpen) }
            }
        } finally {
            withContext(Dispatchers.Main) {
                app.siteInfoOpen = false; app.zoomOpen = false; app.readerSettingsOpen = false
                app.prefs.theme = previous[0]; app.prefs.interfaceStyle = previous[1]
                app.prefs.autoClear = flags[0]; app.prefs.noScreenshots = flags[1]; app.prefs.eink = flags[2]
                AppLanguage.select(activity,language); app.browser.closeAll(); activity.finish()
            }; server.close()
        }
    }
}
