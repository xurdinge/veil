package app.veil.browser

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.core.DnsPolicy
import app.veil.core.Engine
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoPreferenceController
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

/** Fault injection stays on emulator loopback; no system DNS, certificates or real domains change. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
class DnsPolicyTest {
    @Test fun unavailableEncryptedResolverDoesNotBlockFirstNavigation() = runBlocking<Unit> {
        val instrument=InstrumentationRegistry.getInstrumentation()
        assertTrue("Network fault tests belong on an emulator",android.os.Build.MODEL.contains("sdk",true))
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app=(activity.application as VeilApp).state
        val server=FixtureServer(instrument.context.assets)
        server.addPage("page/dns-ready","<!doctype html><title>DNS fallback ready</title><p>Local content is available.</p>")
        val blockedResolver=ServerSocket(0,16,java.net.InetAddress.getByName("127.0.0.1"))
        val connections=Collections.synchronizedList(mutableListOf<Socket>())
        val acceptor=thread(isDaemon=true,name="Unavailable test resolver") {
            while (!blockedResolver.isClosed) {
                val socket=runCatching { blockedResolver.accept() }.getOrNull() ?: break
                connections.add(socket) // Intentionally never completes the TLS handshake.
            }
        }
        val previousAutoClear=app.prefs.autoClear
        val flags=listOf("network.dns.native-is-localhost","dom.security.https_first","dom.security.https_first_pbm")
        try {
            withContext(Dispatchers.Main) { app.prefs.autoClear=false;app.browser.closeAll();app.settingsOpen=false;app.editing=false }
            withTimeout(15000) { while (Engine.helper == null) delay(20) }
            val tab=withContext(Dispatchers.Main) { app.browser.newTab() }
            delay(600)
            withContext(Dispatchers.Main) {
                // Official Gecko test hook changes only native GetAddrInfo, after the DoH path.
                for (name in flags) GeckoPreferenceController.setGeckoPref(name,name==flags.first(),GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                DnsPolicy.configure(Engine.runtime,"https://127.0.0.1:${blockedResolver.localPort}/dns-query").awaitValue()
            }
            repeat(4) { index ->
                val url=server.base.replace("127.0.0.1","fresh-$index-${System.nanoTime()}.fixture.test")+"/page/dns-ready"
                val before=server.requests.count { it.path=="/page/dns-ready" }
                val started=SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main) { app.browser.open(url) }
                val response=withTimeoutOrNull(1000) { while (server.requests.count { it.path=="/page/dns-ready" }==before) delay(5);true }
                val elapsed=SystemClock.elapsedRealtime()-started
                assertEquals("A broken DoH handshake blocked source $index for ${elapsed}ms",true,response)
                withTimeout(3000) { while (!withContext(Dispatchers.Main) { !tab.loading && tab.title=="DNS fallback ready" }) delay(10) }
                android.util.Log.i("VeilDnsTest","native fallback request $index: ${elapsed}ms")
            }
            assertEquals("DNS policy must not reload documents",4,server.requests.count { it.path=="/page/dns-ready" })
            withTimeout(2000) { while (connections.isEmpty()) delay(10) }
            assertEquals("The selected resolver must remain configured", "https://127.0.0.1:${blockedResolver.localPort}/dns-query",Engine.runtime.settings.trustedRecursiveResolverUri)
        } finally {
            withContext(Dispatchers.Main) {
                app.browser.closeAll()
                for (name in flags) GeckoPreferenceController.clearGeckoUserPref(name).awaitValue()
                Engine.applyDoh(app.prefs.doh);DnsPolicy.ready().awaitValue();app.prefs.autoClear=previousAutoClear;activity.finish()
            }
            blockedResolver.close();synchronized(connections) { connections.forEach { it.close() } };acceptor.join(1000);server.close()
        }
    }

    @Test fun rapidResolverChangesKeepTheLastChoiceAndDoNotWaitForConfirmation() = runBlocking<Unit> {
        val instrument=InstrumentationRegistry.getInstrumentation()
        assertTrue("Network fault tests belong on an emulator",android.os.Build.MODEL.contains("sdk",true))
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app=(activity.application as VeilApp).state
        val first=ServerSocket(0);val second=ServerSocket(0)
        val firstUri="https://127.0.0.1:${first.localPort}/dns-query"
        val secondUri="https://127.0.0.1:${second.localPort}/dns-query"
        try {
            withContext(Dispatchers.Main) {
                DnsPolicy.configure(Engine.runtime,firstUri)
                DnsPolicy.configure(Engine.runtime,secondUri)
                DnsPolicy.configure(Engine.runtime,"")
                withTimeout(2000) { DnsPolicy.ready().awaitValue() }
                assertEquals(org.mozilla.geckoview.GeckoRuntimeSettings.TRR_MODE_OFF,GeckoPreferenceController.getGeckoPref("network.trr.mode").awaitValue().value)
                assertEquals(secondUri,Engine.runtime.settings.trustedRecursiveResolverUri)
                DnsPolicy.configure(Engine.runtime,firstUri)
                withTimeout(2000) { DnsPolicy.ready().awaitValue() }
                assertEquals(firstUri,Engine.runtime.settings.trustedRecursiveResolverUri)
                assertEquals(org.mozilla.geckoview.GeckoRuntimeSettings.TRR_MODE_FIRST,GeckoPreferenceController.getGeckoPref("network.trr.mode").awaitValue().value)
                assertEquals("Use the bundled Firefox Android fallback budget",
                    GeckoPreferenceController.getGeckoPref("network.android_doh.rollout_request_timeout_ms").awaitValue().value,
                    GeckoPreferenceController.getGeckoPref("network.trr.request_timeout_ms").awaitValue().value)
            }
        } finally {
            withContext(Dispatchers.Main) { Engine.applyDoh(app.prefs.doh);DnsPolicy.ready().awaitValue();activity.finish() }
            first.close();second.close()
        }
    }
}
