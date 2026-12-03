package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.vault.*
import app.veil.core.tr
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

/** Run on an emulator enrolled with fingerprint 1; the host supplies fingerprint touches. */
class VaultBiometricTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    @Test fun homeLongPressAuthenticatesWithoutOpeningTheAddressEditor() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        val activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        Assume.assumeTrue(VaultBiometric.isSupported(activity))
        val app = (activity.application as VeilApp).state
        val previous = app.prefs.autoClear
        suspend fun await(check: () -> Boolean) = withTimeout(20000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
        fun node(label: String): android.view.accessibility.AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun visit(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.text?.toString() == label || n.contentDescription?.toString() == label) return n
                return (0 until n.childCount).firstNotNullOfOrNull { visit(n.getChild(it)) }
            }
            return visit(instrument.uiAutomation.rootInActiveWindow)
        }
        suspend fun action(label: String,operation: Int = android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) {
            withTimeout(10000) { while (node(label) == null) delay(50) }
            var item = node(label)!!
            while (if (operation == android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK) !item.isLongClickable else !item.isClickable) item = item.parent!!
            assertTrue(item.performAction(operation))
        }
        try {
            withContext(Dispatchers.Main) {
                app.prefs.autoClear = false; app.lockVault(); app.vault.destroy(); app.browser.closeAll()
                app.settingsOpen = false; app.menuOpen = false; app.editing = false; app.closePreview(); app.closeScan()
            }
            withContext(Dispatchers.Default) { assertTrue(app.vault.setCode("","home-biometric-fixture")); assertTrue(app.vault.unlock("home-biometric-fixture")) }
            withContext(Dispatchers.Main) { app.vaultOpen = true }
            action(tr(R.string.ui_biometric_unlock))
            await { VaultBiometric.isEnrolled(activity) }
            withTimeout(5000) { while (node(tr(R.string.ui_biometric_help)) == null) delay(50) }
            action(tr(R.string.ui_ok))
            withContext(Dispatchers.Main) { app.lockVault(); app.browser.newTab() }
            action(tr(R.string.ui_search_or_enter_address),android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK)
            await { app.vaultOpen && app.vault.opened != null }; assertFalse(app.editing)
        } finally {
            withContext(Dispatchers.Main) { app.lockVault(); app.vault.destroy(); app.prefs.autoClear = previous; activity.finish() }
        }
    }
    @Test fun strongBiometricWrapUnlockCancelAndPassphraseRotation() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        val activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        Assume.assumeTrue("Enroll an emulator fingerprint before this test",VaultBiometric.isSupported(activity))
        val root = File(activity.noBackupFilesDir,"biometric-fixture").apply { mkdirs() }
        val context = object : android.content.ContextWrapper(activity) {
            override fun getNoBackupFilesDir() = root
            override fun getApplicationContext(): android.content.Context = this
        }
        val vault = Vault(context)
        val app = (activity.application as VeilApp).state
        val previous = app.prefs.autoClear
        try {
            withContext(Dispatchers.Main) { app.prefs.autoClear = false; app.settingsOpen = false; app.closePreview() }
            withContext(Dispatchers.Default) { assertTrue(vault.setCode("","fixture-code-123")); assertTrue(vault.unlock("fixture-code-123")) }
            val dek = vault.opened!!.dek.copyOf()
            val enabled = CompletableDeferred<Boolean>()
            withContext(Dispatchers.Main) { VaultBiometric.enable(context,vault.opened!!,"Biometric fixture","Cancel") { enabled.complete(it) } }
            assertTrue(withTimeout(20000) { enabled.await() }); dek.fill(0); vault.lock()
            assertTrue(VaultBiometric.isEnrolled(context))
            val opened = CompletableDeferred<ByteArray?>()
            withContext(Dispatchers.Main) { VaultBiometric.unlock(context,"Unlock fixture","Cancel") { opened.complete(it) } }
            val key = withTimeout(20000) { opened.await() }; assertNotNull(key)
            try { assertTrue(withContext(Dispatchers.Default) { vault.unlockWithDek(key!!) }) } finally { key?.fill(0) }
            vault.lock()
            val cancelled = CompletableDeferred<ByteArray?>()
            withContext(Dispatchers.Main) {
                VaultBiometric.unlock(context,"Cancel fixture","Cancel") { cancelled.complete(it) }
                VaultBiometric.cancel()
            }
            assertNull(withTimeout(5000) { cancelled.await() }); assertNull(vault.opened)
            withContext(Dispatchers.Default) { assertTrue(vault.setCode("fixture-code-123","fixture-code-456")) }
            assertFalse(VaultBiometric.isEnrolled(context)); assertFalse(vault.matches("fixture-code-123")); assertTrue(vault.matches("fixture-code-456"))
            val rejected = ByteArray(32)
            assertFalse(vault.unlockWithDek(rejected)); rejected.fill(0)
        } finally {
            vault.destroy(); root.listFiles().orEmpty().forEach { it.delete() }; root.delete()
            withContext(Dispatchers.Main) { app.prefs.autoClear = previous; activity.finish() }
        }
    }
}
