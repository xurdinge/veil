package app.veil.browser

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import org.mozilla.geckoview.GeckoSession
import java.util.concurrent.ConcurrentHashMap

/** Emulator-only differential control. No CA/DNS override is needed for a policy comparison. */
class NetworkPolicyProbe private constructor(private val runtime: GeckoRuntime,private val extension: WebExtension) {
    private var port: WebExtension.Port?=null
    private val replies=ConcurrentHashMap<Int,CompletableDeferred<JSONObject>>()
    private var serial=1
    fun observe(session:GeckoSession,sample:(JSONObject)->Unit){
        session.webExtensionController.setMessageDelegate(extension,object:WebExtension.MessageDelegate {
            override fun onConnect(port:WebExtension.Port){
                port.setDelegate(object:WebExtension.PortDelegate{
                    override fun onPortMessage(message:Any,source:WebExtension.Port){
                        val value=message as? JSONObject?:return
                        if(value.optBoolean("ready"))source.postMessage(JSONObject().put("capture",true)) else sample(value)
                    }
                })
            }
        },"veilNetworkPage")
    }
    suspend fun report(): JSONObject=withContext(Dispatchers.Main) {
        val id=++serial
        val result=CompletableDeferred<JSONObject>();replies[id]=result
        port!!.postMessage(JSONObject().put("id",id).put("report",true))
        withTimeout(5000){result.await()}
    }
    suspend fun close() = withContext(Dispatchers.Main) { runtime.webExtensionController.uninstall(extension).awaitValue();Unit }
    companion object {
        suspend fun install(runtime: GeckoRuntime,incremental: Boolean?,trace: Boolean=false): NetworkPolicyProbe = withContext(Dispatchers.Main) {
            check(android.os.Build.MODEL.contains("sdk",true))
            val controller=runtime.webExtensionController
            val installed=controller.installBuiltIn("resource://android/assets/extensions/network-fixture/").awaitValue()!!
            val extension=if(installed.metaData.allowedInPrivateBrowsing)installed else controller.setAllowedInPrivateBrowsing(installed,true).awaitValue()!!
            val ready=CompletableDeferred<Boolean>()
            val probe=NetworkPolicyProbe(runtime,extension)
            extension.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    probe.port=port
                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any,source: WebExtension.Port) {
                            val reply=message as? JSONObject ?: return
                            if(reply.optBoolean("ready"))source.postMessage(JSONObject().put("id",1).put("incremental",incremental).put("trace",trace))
                            if(reply.optInt("id")==1)ready.complete(reply.optBoolean("ok"))
                            probe.replies.remove(reply.optInt("id"))?.complete(reply)
                        }
                    })
                }
            },"veilNetworkFixture")
            try {
                // installBuiltIn may return an extension already running in this profile.
                // Restart the debug fixture after registering the delegate so its ready
                // handshake is observed on every independent instrumentation invocation.
                runtime.webExtensionController.disable(extension,WebExtensionController.EnableSource.APP).awaitValue()
                runtime.webExtensionController.enable(extension,WebExtensionController.EnableSource.APP).awaitValue()
                check(withTimeout(10000) { ready.await() })
                probe
            } catch(error: Exception) {
                runtime.webExtensionController.uninstall(extension).awaitValue()
                throw error
            }
        }
    }
}
