package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.core.Engine
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Verifies that the performance observer itself preserves the measured document. */
class NetworkPolicyProbeTest {
    @Test fun observingARealPageDoesNotChangeItsTitleOrRepeatNavigation() = runBlocking<Unit> {
        val instrument=InstrumentationRegistry.getInstrumentation()
        check(android.os.Build.MODEL.contains("sdk",true))
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app=(activity.application as VeilApp).state
        val previous=app.prefs.autoClear
        val server=FixtureServer(instrument.context.assets)
        server.addPage("page/passive-observer","""<!doctype html><meta name="viewport" content="width=device-width"><title>Untouched page</title>
            <p>Visible content</p><img width="48" height="48" src="data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='48' height='48'%3E%3Crect width='48' height='48' fill='black'/%3E%3C/svg%3E">
            <script>addEventListener('load',()=>setTimeout(()=>fetch('/page/title?'+encodeURIComponent(document.title)),1200))</script>""")
        var probe:NetworkPolicyProbe?=null
        var sample:JSONObject?=null
        try {
            withContext(Dispatchers.Main){app.prefs.autoClear=false;app.browser.closeAll();app.settingsOpen=false;app.editing=false}
            probe=NetworkPolicyProbe.install(Engine.runtime,null)
            val tab=withContext(Dispatchers.Main){app.browser.newTab().also{probe.observe(it.session){value->sample=value}}}
            withContext(Dispatchers.Main){app.browser.open(server.base+"/page/passive-observer")}
            withTimeout(15000){while(sample?.optString("ready")!="complete"||server.requests.none{it.path.startsWith("/page/title?")})delay(20)}
            assertEquals("Untouched page",withContext(Dispatchers.Main){tab.title})
            assertEquals(1,server.requests.count{it.path=="/page/passive-observer"})
            assertTrue(server.requests.any{it.path=="/page/title?Untouched%20page"})
            assertEquals(1,sample!!.getJSONObject("imageCounts").getInt("visibleLoaded"))
        } finally {
            withContext(Dispatchers.Main){app.browser.closeAll();probe?.close();app.prefs.autoClear=previous;activity.finish()}
            server.close()
        }
    }
}
