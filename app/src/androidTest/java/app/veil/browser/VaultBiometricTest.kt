package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.vault.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

/** Run on an emulator enrolled with fingerprint 1; the host supplies fingerprint touches. */
class VaultBiometricTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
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
            withContext(Dispatchers.Main) { VaultBiometric.enable(context,dek,"Biometric fixture","Cancel") { enabled.complete(it) } }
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
