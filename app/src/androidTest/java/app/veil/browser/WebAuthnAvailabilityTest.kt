package app.veil.browser

import android.app.NotificationManager
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.TestLanguage
import app.veil.VeilApp
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** A secure loopback origin only checks platform support. It never requests a credential. */
class WebAuthnAvailabilityTest {
    @Test fun checkingPlatformSupportDoesNotRequestPlayServices() = runBlocking<Unit> {
        val instrument = InstrumentationRegistry.getInstrumentation()
        check(android.os.Build.MODEL.contains("sdk", true))
        val notifications = instrument.targetContext.getSystemService(NotificationManager::class.java)
        val channel = "com.google.android.gms.availability"
        notifications.cancel(10436)
        val activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        val app = (activity.application as VeilApp).state
        val server = FixtureServer(instrument.context.assets)
        server.addPage("page/platform","""<!doctype html><title>loading</title><script>
            (async () => {
              if (!isSecureContext) { document.title = 'probe:insecure'; return; }
              if (!window.PublicKeyCredential) { document.title = 'probe:unavailable'; return; }
              try {
                const result = await PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable();
                document.title = 'probe:' + result;
              } catch (_) { document.title = 'probe:rejected'; }
            })();
        </script>""")
        try {
            val tab = withContext(Dispatchers.Main) { app.browser.newTab(server.base+"/page/platform") }
            withTimeout(25000) {
                while (!withContext(Dispatchers.Main) { tab.title.startsWith("probe:") }) {
                    assertFalse("Play services notification while waiting for the web API",
                        notifications.activeNotifications.any { it.id == 10436 || it.notification.channelId == channel })
                    delay(150)
                }
            }
            val result = withContext(Dispatchers.Main) { tab.title }
            android.util.Log.i("VeilPlatformTest",result)
            assertNotEquals("probe:insecure",result)
            delay(1200)
            assertFalse("Play services notification after $result",notifications.activeNotifications.any {
                it.id == 10436 || it.notification.channelId == channel
            })
            when (InstrumentationRegistry.getArguments().getString("play_services")) {
                "disabled" -> assertTrue(result,result in setOf("probe:unavailable","probe:false"))
                "enabled" -> assertNotEquals("probe:unavailable",result)
            }
        } finally {
            withContext(Dispatchers.Main) { app.browser.closeAll(); activity.finish() }
            server.close()
        }
    }
}
