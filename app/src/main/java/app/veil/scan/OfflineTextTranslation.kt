package app.veil.scan

import app.veil.core.Engine
import app.veil.browser.awaitValue
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension

/** Text only, on demand. This extension has no webpage or network permissions. */
class OfflineTextTranslation {
    private val gate=Mutex()
    private val token=java.util.UUID.randomUUID().toString()
    companion object {
        private var port:WebExtension.Port?=null
        private var connection=CompletableDeferred<WebExtension.Port>()
        private var nextId=0
        private var starting=false
        private val pending=mutableMapOf<Int,CompletableDeferred<JSONObject>>()
        private val lifetime=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    }
    private suspend fun connect():WebExtension.Port {
        port?.let{return it}
        if(!starting){
            starting=true
            lifetime.launch{
            try{
            val ext=checkNotNull(Engine.runtime.webExtensionController.ensureBuiltIn(
                "resource://android/assets/extensions/scan-translation/","scan-translation@veil.app").awaitValue())
            ext.setMessageDelegate(object:WebExtension.MessageDelegate{
                override fun onConnect(newPort:WebExtension.Port){
                    port=newPort
                    newPort.setDelegate(object:WebExtension.PortDelegate{
                        override fun onPortMessage(message:Any,p:WebExtension.Port){
                            val value=message as? JSONObject?:return
                            pending.remove(value.optInt("id"))?.complete(value)
                        }
                        override fun onDisconnect(p:WebExtension.Port){
                            if(port!==p)return
                            port=null
                            starting=false;connection=CompletableDeferred()
                            pending.values.forEach{it.completeExceptionally(IllegalStateException("Disconnected"))};pending.clear()
                        }
                    })
                    connection.complete(newPort)
                }
            },"veilScanTranslation")
            }catch(error:Exception){starting=false;connection.completeExceptionally(error);connection=CompletableDeferred()}
            }
        }
        return withTimeoutOrNull(15000){connection.await()}?:throw IllegalStateException("Connection timed out")
    }
    private suspend fun command(message:JSONObject):JSONObject=withContext(Dispatchers.Main){
        gate.withLock{
            val active=connect();val id=++nextId;val reply=CompletableDeferred<JSONObject>()
            pending[id]=reply
            try{active.postMessage(message.put("id",id).put("token",token));withTimeoutOrNull(120000){reply.await()}?:throw IllegalStateException("Translation timed out")}
            finally{pending.remove(id)}
        }
    }
    private var lastTarget=""
    suspend fun prepare(from:String,to:String,allowDownload:Boolean=false):JSONObject{
        lastTarget=to
        return command(JSONObject().put("cmd","prepare").put("from",from).put("to",to).put("allowDownload",allowDownload))
    }
    suspend fun translate(texts:List<String>):List<String> {
        // Keep the bridge's small request limits without dropping the rest of a
        // photographed document or cutting off a long paragraph.
        val chunks=buildList<Pair<Int,String>>{
            texts.forEachIndexed{index,text->
                var start=0
                while(start<text.length){
                    var end=minOf(start+1400,text.length)
                    if(end<text.length){
                        val boundary=text.lastIndexOfAny(charArrayOf('\n',' ','.','。','!','！','?','？'),end-1)
                        if(boundary>start+700)end=boundary+1
                    }
                    val chunk=text.substring(start,end).trim()
                    if(chunk.isNotEmpty())add(index to chunk)
                    start=end
                }
            }
        }
        val translated=List(texts.size){mutableListOf<String>()}
        var offset=0
        while(offset<chunks.size){
            currentCoroutineContext().ensureActive()
            val batch=mutableListOf<Pair<Int,String>>();var size=0
            while(offset<chunks.size&&batch.size<16&&size+chunks[offset].second.length<=6000){
                val chunk=chunks[offset++];batch+=chunk;size+=chunk.second.length
            }
            val reply=command(JSONObject().put("cmd","translate").put("texts",JSONArray(batch.map{it.second})))
            check(reply.optBoolean("ok"))
            val result=checkNotNull(reply.optJSONArray("texts"));check(result.length()==batch.size)
            batch.forEachIndexed{index,chunk->translated[chunk.first]+=result.getString(index)}
        }
        val joiner=if(lastTarget=="zh-Hans"||lastTarget=="zh-Hant"||lastTarget=="ja")"" else " "
        return translated.map{it.joinToString(joiner)}
    }
    suspend fun close()=withContext(NonCancellable+Dispatchers.Main){
        // Keep only the inert message bridge. Stop this scanner's worker without
        // racing a newly opened scanner or a language change against uninstall.
        port?.let{runCatching{it.postMessage(JSONObject().put("id",++nextId).put("cmd","close").put("token",token))}}
    }
}
