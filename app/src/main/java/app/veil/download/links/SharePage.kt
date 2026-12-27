package app.veil.download.links

import app.veil.core.Engine
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import org.mozilla.geckoview.GeckoResult

/** One-shot extraction in the selected session, or an isolated temporary session. */
object SharePage {
    private val gate=Mutex()
    private suspend fun <T> GeckoResult<T>.value():T?=suspendCancellableCoroutine{continuation->
        accept({if(continuation.isActive)continuation.resume(it)},{if(continuation.isActive)continuation.resumeWithException(it?:IllegalStateException())})
    }
    suspend fun douyin(address:String,private:Boolean,existing:GeckoSession?=null):List<LinkMedia> = gate.withLock {
        withContext(Dispatchers.Main){
            val id=ShareMedia.douyinId(address)
            val contextId="veil-parser-${java.util.UUID.randomUUID()}"
            val controller=Engine.runtime.webExtensionController
            val installed=checkNotNull(controller.installBuiltIn("resource://android/assets/extensions/share-parser/").value())
            val extension=if(installed.metaData.allowedInPrivateBrowsing)installed else checkNotNull(controller.setAllowedInPrivateBrowsing(installed,true).value())
            val session=existing?:GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).contextId(contextId).build())
            val received=CompletableDeferred<Unit>()
            val variants=linkedMapOf<String,LinkMedia>()
            val parsing=CoroutineScope(currentCoroutineContext())
            var reading=0
            var challenge=false
            try{
                session.webExtensionController.setMessageDelegate(extension,object:WebExtension.MessageDelegate{
                    override fun onConnect(port:WebExtension.Port){
                        port.setDelegate(object:WebExtension.PortDelegate{
                            override fun onPortMessage(message:Any,port:WebExtension.Port){
                                val data=message as? JSONObject?:return
                                if(data.has("stage")){
                                    if(app.veil.BuildConfig.DEBUG)android.util.Log.d("VeilShare",data.optString("stage").take(64))
                                    return
                                }
                                if(data.optBoolean("ready")){port.postMessage(JSONObject().put("parse",true));return}
                                val url=data.optString("url",address)
                                val html=data.optString("html")
                                challenge=challenge||Regex("captcha|verify-center|verify_wrap|passport-login",RegexOption.IGNORE_CASE).containsMatchIn(html)
                                if(reading>=3||html.length>8*1024*1024||DownloadLink.platform(url)!=SharePlatform.DOUYIN)return
                                if(id!=null && ShareMedia.douyinId(url)!=id)return
                                reading++
                                parsing.launch{
                                    try{
                                        val items=withContext(Dispatchers.Default){
                                            val roots=ShareMedia.array(data.optJSONArray("roots"))+ShareMedia.documents(html)
                                            roots.flatMap{ShareMedia.douyin(it,url,private)}
                                        }
                                        for(item in items)if(variants.size<24)variants.putIfAbsent(item.resource.url,item)
                                        if(variants.isNotEmpty())received.complete(Unit)
                                    }finally{reading--}
                                }
                            }
                        })
                    }
                },"veilShareParser")
                if(existing==null)session.navigationDelegate=object:GeckoSession.NavigationDelegate{
                    override fun onLoadRequest(session:GeckoSession,request:GeckoSession.NavigationDelegate.LoadRequest):GeckoResult<org.mozilla.geckoview.AllowOrDeny>{
                        val platform=DownloadLink.platform(request.uri)
                        return if(platform==SharePlatform.DOUYIN)GeckoResult.allow() else GeckoResult.deny()
                    }
                }
                if(existing==null){
                    session.open(Engine.runtime);session.setActive(true)
                    session.settings.userAgentOverride=ShareResolver.MOBILE_UA
                    session.loadUri(if(java.net.URI(address).host.orEmpty().endsWith("iesdouyin.com"))address else if(id!=null)"https://www.iesdouyin.com/share/video/$id/" else address)
                }else{
                    extension.setMessageDelegate(object:WebExtension.MessageDelegate{
                        override fun onConnect(port:WebExtension.Port){
                            port.setDelegate(object:WebExtension.PortDelegate{
                                override fun onPortMessage(message:Any,port:WebExtension.Port){
                                    if((message as? JSONObject)?.optBoolean("ready")==true)port.postMessage(JSONObject().put("url",address))
                                }
                            })
                        }
                    },"veilShareControl")
                }
                withTimeoutOrNull(30000){received.await()}?:throw LinkFailure(if(challenge)LinkError.LOGIN else LinkError.NO_MEDIA)
                // Hydration data and the detail response can arrive in either order.
                if(variants.size==1)delay(550)
                variants.values.toList()
            }finally{
                withContext(NonCancellable){
                    if(existing==null){
                        session.setActive(false);if(session.isOpen)session.close()
                        Engine.runtime.storageController.clearDataForSessionContext(contextId)
                    }
                    controller.uninstall(extension).value()
                }
            }
        }
    }
}
