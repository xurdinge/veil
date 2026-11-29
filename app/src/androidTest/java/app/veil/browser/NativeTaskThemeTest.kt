package app.veil.browser

import android.content.Intent
import android.content.res.Configuration
import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.AppState
import app.veil.MainActivity
import app.veil.VeilApp
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.FileInputStream
import java.io.File

/** Reproduces system-dark/app-light rather than inspecting TaskDescription alone. */
class NativeTaskThemeTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: AppState
    private var activity: MainActivity? = null
    private var previousNight = ""
    private lateinit var saved: Map<String,*>
    private fun shell(command: String) = instrument.uiAutomation.executeShellCommand(command).use { descriptor ->
        FileInputStream(descriptor.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8).trim() }
    }
    private suspend fun await(description: String = "condition",check: () -> Boolean) {
        val ready = withTimeoutOrNull(15000) {
            while (!withContext(Dispatchers.Main) { check() }) delay(50)
            true
        }
        assertTrue("Timed out waiting for $description",ready == true)
    }
    private fun launch() = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    private suspend fun systemDark(dark: Boolean) {
        shell("cmd uimode night ${if (dark) "yes" else "no"}")
        await { instrument.targetContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO }
    }
    private val modes = listOf(Mode("classic",0,false),Mode("glass",1,false),Mode("ink",0,true))
    private suspend fun assertAppearance(mode: Mode,dark: Boolean) {
        val host = requireNotNull(activity)
        val expected = if (dark) { if (mode.style == 1 || mode.ink) 0xff000000.toInt() else 0xff0e0f11.toInt() }
            else when { mode.ink -> 0xffffffff.toInt(); mode.style == 1 -> 0xfff2f2f7.toInt(); else -> 0xfff7f7f8.toInt() }
        val manager = host.getSystemService(ActivityManager::class.java)
        fun task() = manager.appTasks.mapNotNull { it.taskInfo }.firstOrNull { it.taskId == host.taskId }?.taskDescription
        await("${mode.name} task background, dark=$dark") { task()?.backgroundColor == expected }
        withContext(Dispatchers.Main) {
            val attributes = host.obtainStyledAttributes(intArrayOf(android.R.attr.colorBackground,android.R.attr.windowBackground,
                android.R.attr.windowLightStatusBar,android.R.attr.windowLightNavigationBar,android.R.attr.forceDarkAllowed))
            try {
                val label = "${mode.name}, dark=$dark"
                assertEquals("$label native background",expected,attributes.getColor(0,0))
                assertEquals("$label native window",expected,(attributes.getDrawable(1) as ColorDrawable).color)
                assertEquals("$label status icons",!dark,attributes.getBoolean(2,dark))
                assertEquals("$label navigation icons",!dark,attributes.getBoolean(3,dark))
                assertFalse("$label must not use system forced dark",attributes.getBoolean(4,true))
                assertEquals("$label rendered window",expected,(host.window.decorView.background as ColorDrawable).color)
                val description = requireNotNull(task())
                assertEquals(expected,description.primaryColor); assertEquals(expected,description.statusBarColor)
                assertEquals(expected,description.navigationBarColor)
            } finally { attributes.recycle() }
        }
    }
    private suspend fun captureRecents(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture_native_recents") != "true") return
        instrument.waitForIdleSync()
        // Overview may keep the obscured activity resumed. Home reliably exercises onPause first.
        assertTrue(instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        await("privacy cover after Home") { app.shield }
        delay(750) // Let the launcher's Home transition finish before requesting Overview.
        assertTrue(instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS))
        delay(1250)
        val folder = File(requireNotNull(activity).getExternalFilesDir(null),"native-theme-validation").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(folder,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
        }
        instrument.targetContext.startActivity(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        await("foreground after recents capture") { !app.shield }
    }
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        previousNight = shell("cmd uimode night").substringAfter(": ").trim()
        app = (instrument.targetContext.applicationContext as VeilApp).state
        saved = instrument.targetContext.getSharedPreferences("veil",0).all
        withContext(Dispatchers.Main) { app.prefs.theme = 1; app.prefs.interfaceStyle = 0; app.prefs.eink = false; app.prefs.autoClear = false }
        systemDark(true)
        activity = launch()
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.prefs.theme = saved["theme"] as? Int ?: 0
            app.prefs.interfaceStyle = saved["interface_style"] as? Int ?: 0
            app.prefs.eink = saved["eink"] as? Boolean ?: false
            app.prefs.autoClear = saved["auto_clear"] as? Boolean ?: false
            app.applyAppearance(); activity?.finish()
        }
        if (previousNight in listOf("yes","no","auto","custom")) shell("cmd uimode night $previousNight")
    }
    @Test fun nativePrivacyColorsFollowAppLightWhileSystemIsDark() = runBlocking<Unit> {
        for (mode in modes) {
            withContext(Dispatchers.Main) { app.prefs.interfaceStyle = mode.style; app.prefs.eink = mode.ink; app.applyAppearance() }
            assertAppearance(mode,false)
            captureRecents("system-dark-app-light-${mode.name}")
        }
    }
    @Test fun explicitDarkThemeIgnoresLightSystemAndSurvivesRelaunch() = runBlocking<Unit> {
        systemDark(false)
        for (mode in modes) {
            val previous = requireNotNull(activity)
            withContext(Dispatchers.Main) {
                previous.finish()
                app.prefs.theme = 2; app.prefs.interfaceStyle = mode.style; app.prefs.eink = mode.ink
            }
            await { previous.isDestroyed }
            activity = launch()
            assertAppearance(mode,true)
        }
    }
    @Test fun followSystemUpdatesNativeColorsWithoutReplacingTheTab() = runBlocking<Unit> {
        val tab = withContext(Dispatchers.Main) { app.browser.ensureTab(); requireNotNull(app.browser.current) }
        for (mode in modes) {
            withContext(Dispatchers.Main) {
                app.prefs.theme = 0; app.prefs.interfaceStyle = mode.style; app.prefs.eink = mode.ink; app.applyAppearance()
            }
            for (dark in listOf(false,true)) {
                systemDark(dark)
                assertAppearance(mode,dark)
                withContext(Dispatchers.Main) { assertSame(tab,app.browser.current); assertTrue(tab.session.isOpen) }
            }
        }
    }
    private data class Mode(val name: String,val style: Int,val ink: Boolean)
}
