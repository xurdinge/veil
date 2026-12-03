package app.veil.browser

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.ui.SettingsPage
import app.veil.ui.settingsSearchCatalog
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*

class PrivacyEntryRegressionTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: AppState
    private lateinit var activity: MainActivity
    private lateinit var settings: org.json.JSONObject
    @Before fun setup() = runBlocking<Unit> {
        check(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            settings = app.prefs.backupSettings(true)
            app.prefs.autoClear = false; app.nav.clear(); app.lockVault()
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.nav.clear(); app.prefs.restoreSettings(settings); activity.finish() }
    }
    private fun find(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null || !n.isVisibleToUser) return null
            if (n.text?.toString() == label || n.hintText?.toString() == label) return n
            return (0 until n.childCount).firstNotNullOfOrNull { walk(n.getChild(it)) }
        }
        return walk(instrument.uiAutomation.rootInActiveWindow)
    }
    @Test fun lockedBackupPageDoesNotMentionPrivateSpace() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.openSettings(SettingsPage.BACKUP) }
        withTimeout(10000) { while (find(tr(R.string.backup_credentials)) == null) delay(50) }
        assertNull("The ordinary backup page reveals a hidden space",find(tr(R.string.backup_private)))
        assertNull("The ordinary backup page asks to unlock a hidden space",find(tr(R.string.backup_unlock_private)))
        assertFalse(settingsSearchCatalog().any { it.titleId == R.string.backup_private })
        assertTrue(settingsSearchCatalog(true).any { it.titleId == R.string.backup_private })
    }
    @Test fun resolvedLinkActionHasAnExplicitVeilIcon() {
        val intent = Intent(Intent.ACTION_VIEW,Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(activity.packageName)
        val resolved = activity.packageManager.queryIntentActivities(intent,PackageManager.GET_RESOLVED_FILTER or PackageManager.MATCH_DEFAULT_ONLY)
            .single { it.activityInfo.name == BrowserActivity::class.java.name }
        assertEquals("The link action must supply Veil's icon instead of a generic link",R.mipmap.ic_launcher,resolved.iconResource)
        assertEquals("Text classification reads the resolved filter's icon",R.mipmap.ic_launcher,resolved.icon)
    }
}
