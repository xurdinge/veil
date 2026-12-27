package app.veil.update

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.R
import app.veil.core.*
import app.veil.ui.UpdateMirrorSettings
import app.veil.ui.theme.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

class UpdateMirrorUiTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var prefs: Prefs
    private lateinit var model: AppUpdater
    private lateinit var scope: CoroutineScope
    private var previousLanguage = ""; private var previousMirror = ""; private var previousCustom = ""
    private val network = object : UpdateTransport {
        override suspend fun text(url: String,mirror: UpdateMirror): String = error("No network request is needed to open mirror settings")
        override suspend fun probe(release: UpdateRelease,mirror: UpdateMirror): MirrorMeasurement { delay(40); return MirrorMeasurement(123,2_000_000) }
        override suspend fun download(release: UpdateRelease,target: File,mirror: UpdateMirror,progress: suspend (Long) -> Unit) = error("No download expected")
    }
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        prefs = Prefs(instrument.targetContext); previousLanguage = AppLanguage.tag
        previousMirror = prefs.updateMirror; previousCustom = prefs.updateMirrorCustom
        scope = CoroutineScope(SupervisorJob()+Dispatchers.Main)
        model = AppUpdater(instrument.targetContext,scope,GitHubUpdateSource(prefs,network))
        model.mirrors!!.lastRelease = UpdateRelease(99,"1.0.99","https://github.com/xurdinge/veil/releases/download/v1.0.99/veil.apk","a".repeat(64),10485760,26)
        withContext(Dispatchers.Main) { prefs.updateMirrorCustom = ""; model.mirrors!!.select(UpdateMirror.DEFAULTS.last().id) }
        delay(500)
        if (InstrumentationRegistry.getArguments().getString("test_rotation") == "1") withContext(Dispatchers.Main) {
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        scope.cancel()
        withContext(Dispatchers.Main) {
            prefs.updateMirror = previousMirror; prefs.updateMirrorCustom = previousCustom
            AppLanguage.select(activity,previousLanguage); activity.finish()
        }
    }
    private fun find(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) return node
            for (index in 0 until node.childCount) visit(node.getChild(index))?.let { return it }
            return null
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun tap(label: String) = withTimeout(10000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) { found = find(label); if (found == null) { scroll(true); delay(100) } }
        while (found != null && !found.isClickable) found = found.parent
        assertTrue(found?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }
    private fun scroll(forward: Boolean): Boolean {
        fun visit(node: AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            if (node.isScrollable && node.isVisibleToUser && node.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return true
            return (0 until node.childCount).any { visit(node.getChild(it)) }
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    @Test fun sixLanguagesKeepSelectionAndShowMeasuredRatesInAllStyles() = runBlocking<Unit> {
        val dark = InstrumentationRegistry.getArguments().getString("test_dark") == "true"
        for (language in listOf("en","zh-Hans","zh-Hant","ja","ru","ko")) for (kind in 0..2) {
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,language)
                activity.setContent { VeilTheme(dark,if (kind == 1) 1 else 0,kind == 2) {
                    NativeStylePage { Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState())) { UpdateMirrorSettings(model) } }
                } }
            }
            delay(400)
            tap(tr(R.string.update_mirror_test))
            val mirrors = model.mirrors!!
            withTimeout(5000) { while (model.testingMirrors || mirrors.testing || mirrors.measurements.isEmpty()) delay(20) }
            assertEquals(mirrors.entries.map { it.id }.toSet(),mirrors.measurements.keys)
            assertTrue(mirrors.measurements.values.all { it?.bytesPerSecond == 2_000_000L })
            assertEquals(UpdateMirror.DEFAULTS.last().id,mirrors.selectedId)
            assertEquals(mirrors.selectedId,Prefs(instrument.targetContext).updateMirror)
            withTimeout(5000) { while (find(tr(R.string.update_mirror_auto)) == null) { scroll(false); delay(100) } }
            assertNotNull(find(tr(R.string.update_mirror_auto)))
            if (InstrumentationRegistry.getArguments().getString("capture_updates") == "true") {
                val folder = File(activity.getExternalFilesDir(null),"mirror-ui").apply { mkdirs() }
                instrument.uiAutomation.takeScreenshot()?.let { image ->
                    File(folder,"$language-$kind.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }; image.recycle()
                }
            }
        }
    }
    @Test fun customSelectionPersistsAndCanBeClearedWithoutResettingOtherPreferences() = runBlocking<Unit> {
        val oldTheme = prefs.theme
        withContext(Dispatchers.Main) { model.mirrors!!.setCustom("https://mirror.example/download") }
        val loaded = Prefs(instrument.targetContext)
        assertEquals("custom",loaded.updateMirror); assertEquals("https://mirror.example/download/",loaded.updateMirrorCustom)
        withContext(Dispatchers.Main) { model.mirrors!!.setCustom("") }
        assertEquals(UpdateMirror.AUTO,model.mirrors!!.selectedId); assertEquals(oldTheme,Prefs(instrument.targetContext).theme)
    }
}
