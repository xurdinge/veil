package app.veil.browser

import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.AppState
import app.veil.MainActivity
import app.veil.R
import app.veil.VeilApp
import app.veil.core.AppLanguage
import app.veil.core.SniffDepth
import app.veil.core.tr
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LanguageSupportTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: AppState
    private lateinit var activity: MainActivity
    private lateinit var server: FixtureServer
    private var savedLanguage = ""
    private var savedAutoClear = false
    private var savedSecure = false
    private var savedTheme = 0
    @Before fun setup() = runBlocking<Unit> {
        savedLanguage = AppLanguage.tag
        server = FixtureServer(instrument.context.assets)
        activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            savedAutoClear = app.prefs.autoClear; savedSecure = app.prefs.noScreenshots; savedTheme = app.prefs.theme
            app.prefs.autoClear = false; app.prefs.noScreenshots = false
            app.settingsOpen = false; app.menuOpen = false; app.sniffOpen = false; app.closePreview()
            app.browser.closeAll()
        }
        await { !app.downloads.loading }
        withContext(Dispatchers.Main) { activity.requestedOrientation =
            if (InstrumentationRegistry.getArguments().getString("test_rotation") == "1") ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.settingsOpen = false; app.menuOpen = false; app.sniffOpen = false
            app.settingsPage = null; app.downloadsOpen = false; app.closePreview(); app.browser.closeAll()
            app.prefs.autoClear = savedAutoClear; app.prefs.noScreenshots = savedSecure; app.prefs.theme = savedTheme
            AppLanguage.select(activity,savedLanguage); activity.finish()
        }
        server.close()
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(30000) {
        while (!withContext(Dispatchers.Main) { check() }) delay(50)
    }
    private fun find(label: String): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrument.uiAutomation.clearCache()
        fun walk(item: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (item == null) return null
            if (item.isVisibleToUser && (item.text?.toString() == label || item.contentDescription?.toString() == label)) return item
            for (i in 0 until item.childCount) walk(item.getChild(i))?.let { return it }
            return null
        }
        return walk(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun node(label: String, horizontal: Boolean = false): AccessibilityNodeInfo = withTimeout(15000) {
        var forward = false
        while (true) {
            find(label)?.let { return@withTimeout it }
            fun scroll(item: AccessibilityNodeInfo?): Boolean {
                if (item == null) return false
                if (item.isScrollable && item.isVisibleToUser && item.actionList.any {
                    it.id == if (horizontal) {
                        if (forward) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
                    } else {
                        if (forward) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
                    } }) {
                    return item.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                }
                for (i in 0 until item.childCount) if (scroll(item.getChild(i))) return true
                return false
            }
            // Large landscape pages may leave the next target above the viewport.
            if (!scroll(instrument.uiAutomation.rootInActiveWindow)) forward = !forward
            delay(100)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    }
    private suspend fun tap(label: String) {
        var item: AccessibilityNodeInfo? = node(label)
        while (item != null && !item.isClickable) item = item.parent
        assertTrue("Cannot tap $label",item?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
        delay(200)
    }
    private suspend fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture_languages") != "true") return
        delay(500)
        val folder = File(activity.getExternalFilesDir(null),"language-validation").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(folder,"$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            bitmap.recycle()
        }
    }

    @Test fun allSixLanguagesSwitchFromThePickerWithoutReplacingTabs() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/locale") }
        val privateTab = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/private-locale",vault = true) }
        await { !tab.loading && !privateTab.loading }
        val engine = app.prefs.engineId; val identity = tab.identity; val target = app.prefs.translationTarget
        withContext(Dispatchers.Main) { app.browser.select(tab); app.settingsOpen = true; app.settingsPage = SettingsPage.APPEARANCE }
        val expected = mapOf("zh-Hans" to "个性化","zh-Hant" to "個人化","en" to "Personalization",
            "ja" to "カスタマイズ","ru" to "Персонализация","ko" to "개인화")
        for (option in AppLanguage.options.filter { it.tag.isNotEmpty() }) {
            tap(tr(R.string.ui_app_language)); tap(option.label)
            await { AppLanguage.tag == option.tag }
            node(expected.getValue(option.tag)); node(tr(R.string.ui_app_language)); node(tr(R.string.ui_app_icon))
            assertEquals(option.tag,android.os.LocaleList.forLanguageTags(AppLanguage.tag).toLanguageTags())
            withContext(Dispatchers.Main) {
                assertTrue(tab.session.isOpen); assertTrue(privateTab.session.isOpen)
                assertSame(tab,app.browser.current); assertEquals(identity,tab.identity)
            }
            assertEquals(engine,app.prefs.engineId); assertEquals(target,app.prefs.translationTarget)
            assertEquals(java.util.Locale.forLanguageTag("nl").getDisplayName(AppLanguage.locale),app.translations.label("nl"))
            capture("${option.tag}-personalization")
            withContext(Dispatchers.Main) { app.settingsOpen = false; app.menuOpen = true }
            node(tr(R.string.ui_settings))
            capture("${option.tag}-menu")
            withContext(Dispatchers.Main) { app.menuOpen = false; app.openSettings(); app.openSettings(SettingsPage.APPEARANCE) }
            val placeholders = Regex("%([0-9]+)"+Regex.escape("$")+"s")
            for (field in R.string::class.java.fields.filter { it.name.startsWith("ui_") }) {
                val id = field.getInt(null)
                val format = tr(id)
                val count = placeholders.findAll(format).map { it.groupValues[1].toInt() }.maxOrNull() ?: 0
                if (count > 0) assertFalse(field.name,placeholders.containsMatchIn(tr(id,*Array(count) { "1" })))
            }
        }
    }

    @Test fun appLocaleSurvivesReinitializationAndSystemSelection() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            AppLanguage.select(activity,"ja")
            AppLanguage.initialize(activity.applicationContext)
            app.settingsOpen = true; app.settingsPage = SettingsPage.APPEARANCE
        }
        await { AppLanguage.tag == "ja" }; node("カスタマイズ")
        assertEquals("ja",instrument.targetContext.getSharedPreferences("veil",0).getString("app_language",null))
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val manager = activity.getSystemService(android.app.LocaleManager::class.java)
            withContext(Dispatchers.Main) { manager.applicationLocales = android.os.LocaleList.forLanguageTags("ko") }
            await { AppLanguage.tag == "ko" }; node("개인화")
        }
        withContext(Dispatchers.Main) { AppLanguage.select(activity,"") }
        await { AppLanguage.tag.isEmpty() }
        assertEquals("",instrument.targetContext.getSharedPreferences("veil",0).getString("app_language",null))
        node(tr(R.string.ui_follow_system))
    }

    @Test fun aboutAndSystemAutofillFollowTheCurrentLanguage() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.newTab("about:blank") }
        for ((index,language) in listOf("zh-Hans","zh-Hant","en","ja","ru","ko").withIndex()) {
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,language)
                app.prefs.theme = if (index % 2 == 0) 1 else 2
                app.applyAppearance()
                app.nav.clear()
                app.openSettings(SettingsPage.ABOUT)
            }
            node(tr(R.string.about_contact))
            node(tr(R.string.about_github))
            capture("$language-about")
            withContext(Dispatchers.Main) {
                app.nav.clear()
                app.openSettings(SettingsPage.DATA)
            }
            node(tr(R.string.system_autofill))
            capture("$language-autofill")
            assertTrue(withContext(Dispatchers.Main) { tab.session.isOpen })
            assertEquals(language,instrument.targetContext.getSharedPreferences("veil",0).getString("app_language",null))
        }
    }

    @Test fun longLabelsFitSettingsMenusAndSniffControls() = runBlocking<Unit> {
        val language = InstrumentationRegistry.getArguments().getString("test_language") ?: "ru"
        withContext(Dispatchers.Main) {
            AppLanguage.select(activity,language); app.settingsOpen = true; app.settingsPage = SettingsPage.SNIFF
        }
        node(tr(R.string.ui_sniffing_depth))
        val bounds = SniffDepth.entries.map { depth -> android.graphics.Rect().also { node(depth.label).getBoundsInScreen(it) } }
        assertTrue(bounds.zipWithNext().all { (a,b) -> a.right <= b.left })
        capture("$language-depth-settings")
        withContext(Dispatchers.Main) { app.settingsOpen = false; app.menuOpen = true }
        node(tr(R.string.ui_settings)); capture("$language-long-menu")
        withContext(Dispatchers.Main) { app.menuOpen = false; app.openSniffer() }
        node(tr(R.string.ui_sniffing_depth)); capture("$language-depth-inline")
        withContext(Dispatchers.Main) { app.sniffOpen = false; app.openDownloads() }
        node(tr(R.string.ui_documents),horizontal = true); capture("$language-downloads")
    }
}
