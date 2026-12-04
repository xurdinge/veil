package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.adblock.*
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*

/** Run after clearing app data on the dedicated emulator, without downloading any list. */
class FreshAdblockTest {
    @Test fun bundledListsArePresentOnAnOfflineFreshProfile() = runBlocking<Unit> {
        check(android.os.Build.MODEL.contains("sdk",true))
        val instrument = InstrumentationRegistry.getInstrumentation()
        val activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        val app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) { app.prefs.autoClear = false }
        val started=android.os.SystemClock.elapsedRealtime()
        try {
            withTimeout(60000) { while (!withContext(Dispatchers.Main) { UboBridge.connected }) delay(50) }
            val data = UboSettings.read(UboBridge.command("snapshot"))
            assertTrue("Only ${data.lists.map { it.key }} were available after resetting app data",data.lists.size > 10)
            assertTrue("Bundled filters were not compiled",data.lists.any { it.key == "ublock-filters" && it.enabled && it.count > 0 })
            assertTrue("Default malware protection must be bundled and compiled",data.lists.any { it.key == "urlhaus-1" && it.enabled && it.count > 0 })
            println("Fresh bundled filters ready in ${android.os.SystemClock.elapsedRealtime()-started} ms")
        } finally { withContext(Dispatchers.Main) { app.browser.closeAll(); activity.finish() } }
    }
}
