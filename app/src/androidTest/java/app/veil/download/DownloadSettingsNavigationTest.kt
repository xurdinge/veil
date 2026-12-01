package app.veil.download

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.tr
import app.veil.ui.SettingsPage
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DownloadSettingsNavigationTest {
    @Test fun toolbarAndSystemBackReturnFromSettingsToDownloads() = runBlocking<Unit> {
        val instrument = InstrumentationRegistry.getInstrumentation()
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        val activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app = (activity.application as VeilApp).state
        fun node(label: String): AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.isVisibleToUser && (node.contentDescription?.toString() == label || node.text?.toString() == label)) return node
                return (0 until node.childCount).firstNotNullOfOrNull { visit(node.getChild(it)) }
            }
            return visit(instrument.uiAutomation.rootInActiveWindow)
        }
        suspend fun tap(label: String) = withTimeout(10000) {
            while (true) {
                var target = node(label)
                while (target != null && !target.isClickable) target = target.parent
                if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) break
                delay(50)
            }
            delay(300)
        }
        try {
            withContext(Dispatchers.Main) { app.settingsOpen = false; app.menuOpen = false; app.openDownloads() }
            for (systemBack in listOf(false,true)) {
                tap(tr(R.string.ui_download_settings))
                assertTrue(app.downloadSettingsOpen)
                tap(tr(R.string.ui_sniffer))
                assertEquals(SettingsPage.SNIFF,app.settingsPage)
                if (systemBack) instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK) else tap(tr(R.string.ui_back))
                delay(300); assertEquals(SettingsPage.DOWNLOAD,app.settingsPage)
                if (systemBack) instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK) else tap(tr(R.string.ui_back))
                delay(300)
                assertFalse("Returning from the download shortcut must close settings",app.settingsOpen)
                assertTrue(app.downloadsOpen)
            }
            withContext(Dispatchers.Main) { app.downloadsOpen = false; app.closeSettings(); app.openSettings() }
            instrument.waitForIdleSync()
            tap(SettingsPage.DOWNLOAD.title)
            assertEquals(SettingsPage.DOWNLOAD,app.settingsPage)
            tap(tr(R.string.ui_back))
            assertTrue("Settings opened normally must return to its root",app.settingsOpen); assertNull(app.settingsPage)
        } finally {
            withContext(Dispatchers.Main) { app.downloadSettingsOpen = false; app.downloadsOpen = false; activity.finish() }
        }
    }
}
