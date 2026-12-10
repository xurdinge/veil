package app.veil.browser

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.core.Engine
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.ConcurrentHashMap

/** Opt-in real HTTP/2 test, paired with tools/network_h2_fixture.py over emulator loopback. */
class ResourcePriorityTest {
    @Test fun aSmallFetchIsNotHeldBehindALargeFetchOnTheSameConnection() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val portNumber = args.getString("h2_port")?.toIntOrNull() ?: return@runBlocking
        val instrument = InstrumentationRegistry.getInstrumentation()
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        val activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app = (activity.application as VeilApp).state
        val previous = app.prefs.autoClear
        var port: WebExtension.Port? = null
        var extension: WebExtension? = null
        val replies = ConcurrentHashMap<Int,CompletableDeferred<JSONObject>>()
        var serial = 0
        suspend fun command(message: JSONObject) {
            val id = ++serial
            val result = CompletableDeferred<JSONObject>();replies[id]=result
            withContext(Dispatchers.Main) { port!!.postMessage(message.put("id",id)) }
            val reply = withTimeout(5000) { result.await() }
            assertTrue(reply.optString("error"),reply.optBoolean("ok"))
        }
        try {
            withContext(Dispatchers.Main) { app.prefs.autoClear=false;app.browser.closeAll();app.settingsOpen=false;app.editing=false }
            withTimeout(20000) { while(Engine.helper == null) delay(20) }
            withContext(Dispatchers.Main) {
                extension=Engine.runtime.webExtensionController.installBuiltIn("resource://android/assets/extensions/network-fixture/").awaitValue()
                extension!!.setMessageDelegate(object : WebExtension.MessageDelegate {
                    override fun onConnect(value: WebExtension.Port) {
                        port=value
                        value.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any,source: WebExtension.Port) {
                                val reply=message as? JSONObject ?: return
                                replies.remove(reply.optInt("id"))?.complete(reply)
                            }
                        })
                    }
                },"veilNetworkFixture")
            }
            withTimeout(5000) { while(port == null) delay(10) }
            val host="resources-${System.nanoTime()}.network-fixture.test"
            val ca=instrument.context.assets.open("network/ca.der").use { android.util.Base64.encodeToString(it.readBytes(),android.util.Base64.NO_WRAP) }
            command(JSONObject().put("ca",ca).put("host",host).put("addresses",JSONArray(listOf("127.0.0.1"))))
            for(vault in listOf(false,true)) {
                val tab=withContext(Dispatchers.Main) { app.browser.newTab("https://$host:$portNumber/warm",vault=vault) }
                withTimeout(15000) { while(withContext(Dispatchers.Main) { tab.title != "Warm" || tab.loading }) delay(10) }
                val started=SystemClock.elapsedRealtime()
                withContext(Dispatchers.Main) { app.browser.open("https://$host:$portNumber/",vault=vault) }
                val ready=withTimeoutOrNull(1600) { while(!withContext(Dispatchers.Main) { tab.title.startsWith("Small response ready|") }) delay(10);true }
                val elapsed=SystemClock.elapsedRealtime()-started
                assertEquals("The small critical response waited ${elapsed}ms behind a large background response",true,ready)
                val report=JSONObject(withContext(Dispatchers.Main) { tab.title.substringAfter('|') })
                assertTrue("The small response must finish on the same connection while the large stream is still active",report.getBoolean("largeActive"))
                val requests=report.getJSONArray("requests").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                fun priority(path:String)=requests.last { it.getString("path")==path }.getString("priority")
                assertTrue(priority("/ready").split(',').any { it.trim()=="i" })
                for(path in listOf("/style.css","/script.js","/explicit"))assertFalse("Caller/critical-resource priority changed: $path",priority(path).split(',').any { it.trim()=="i" })
                assertEquals("u=1",priority("/explicit"))
                assertEquals(1,requests.count { it.optString("path")=="/posted"&&it.optString("method")=="POST" })
                android.util.Log.i("VeilPriorityTest","Small response ready after ${elapsed}ms vault=$vault")
                withContext(Dispatchers.Main) { app.browser.close(tab) }
            }
        } finally {
            withContext(Dispatchers.Main) { app.browser.closeAll();app.prefs.autoClear=previous }
            if(port != null) command(JSONObject().put("clear",true))
            withContext(Dispatchers.Main) { extension?.let { Engine.runtime.webExtensionController.uninstall(it).awaitValue() };activity.finish() }
        }
    }
}
