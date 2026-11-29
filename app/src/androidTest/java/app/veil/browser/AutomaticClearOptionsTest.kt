package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*

class AutomaticClearOptionsTest {
    @Test fun immediateClearingClosesSessionsAndKeepsPreferences() = runBlocking<Unit> {
        val instrument = InstrumentationRegistry.getInstrumentation()
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        val activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app = (activity.application as VeilApp).state
        val previous = app.prefs.autoClear to app.prefs.autoClearDelay
        val personalization = app.prefs.theme to app.prefs.menuLabels
        val server = FixtureServer(instrument.context.assets)
        server.addPage("page/clear","<!doctype html><title>Clear fixture</title>")
        try {
            val tab = withContext(Dispatchers.Main) {
                app.prefs.autoClear = false; app.closePreview(); app.closeScan(); app.settingsOpen = false; app.menuOpen = false
                app.browser.newTab("${server.base}/page/clear")
            }
            withTimeout(15000) { while (withContext(Dispatchers.Main) { tab.loading || tab.covering }) delay(50) }
            withContext(Dispatchers.Main) { app.prefs.autoClearDelay = 0; app.prefs.autoClear = true }
            assertTrue(instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
            withTimeout(15000) { while (!withContext(Dispatchers.Main) { activity.isFinishing && app.browser.tabs.isEmpty() }) delay(50) }
            assertNull(app.vault.opened)
            assertEquals(personalization,app.prefs.theme to app.prefs.menuLabels)
        } finally {
            withContext(Dispatchers.Main) { app.prefs.autoClear = previous.first; app.prefs.autoClearDelay = previous.second; if (!activity.isFinishing) activity.finish() }
            server.close()
        }
    }
}
