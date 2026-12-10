package app.veil.download.bt

import bt.metainfo.TorrentId
import bt.peer.IPeerRegistry
import bt.module.ServiceModule
import bt.service.IdentityService
import bt.torrent.TorrentRegistry
import bt.runtime.Config
import bt.tracker.Tracker
import bt.tracker.TrackerFactory
import bt.tracker.TrackerRequestBuilder
import bt.tracker.TrackerResponse
import com.google.inject.Inject
import com.google.inject.Binder
import com.google.inject.Module
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/** Android's TLS/HTTP implementation avoids the framework's incompatible Apache classes. */
internal class AndroidTrackerModule:Module {
    override fun configure(binder:Binder){ServiceModule.extend(binder).addTrackerFactory(AndroidTrackerFactory::class.java,"http","https")}
}

class AndroidTrackerFactory @Inject constructor(private val torrents:TorrentRegistry,private val identity:IdentityService,
    private val peers:IPeerRegistry,private val config:Config):TrackerFactory {
    override fun getTracker(address:String):Tracker=object:Tracker {
        private val connections=ConcurrentHashMap.newKeySet<HttpURLConnection>()
        @Volatile private var closed=false
        override fun request(id:TorrentId):TrackerRequestBuilder=object:TrackerRequestBuilder(id){
            override fun start()=announce(this,"started")
            override fun stop()=announce(this,"stopped")
            override fun complete()=announce(this,"completed")
            override fun query()=announce(this,null)
        }
        private fun announce(request:TrackerRequestBuilder,event:String?):TrackerResponse {
            if(closed)return TrackerResponse.exceptional(IllegalStateException("Closed tracker"))
            return try{
                val values=linkedMapOf("info_hash" to binary(request.torrentId.bytes),"peer_id" to binary(identity.localPeerId.bytes),
                    "port" to peers.localPeer.port.toString(),"compact" to "1","numwant" to (request.numWant?:config.numberOfPeersToRequestFromTracker).toString())
                torrents.getDescriptor(request.torrentId).flatMap{it.sessionState}.ifPresent{state->
                    values["uploaded"]=state.uploaded.toString();values["downloaded"]=state.downloaded.toString()
                    if(state.left>=0)values["left"]=state.left.toString()
                }
                if(event!=null)values["event"]=event
                val query=values.entries.joinToString("&"){"${it.key}=${it.value}"}
                val base=URI(address)
                require(base.scheme in listOf("http","https")&&base.userInfo==null)
                val target=URI(base.toASCIIString().substringBefore('#')+if(base.rawQuery==null)"?$query" else "&$query")
                val connection=target.toURL().openConnection() as HttpURLConnection
                connections.add(connection)
                try{
                    connection.connectTimeout=15000;connection.readTimeout=15000;connection.instanceFollowRedirects=false
                    connection.useCaches=false;connection.setRequestProperty("Connection","close")
                    if(connection.responseCode !in 200..299)return TrackerResponse.exceptional(java.io.IOException("Tracker HTTP ${connection.responseCode}"))
                    val bytes=connection.inputStream.use{stream->
                        val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                        while(true){val n=stream.read(buffer);if(n<0)break;require(out.size()+n<=1024*1024);out.write(buffer,0,n)}
                        out.toByteArray()
                    }
                    TrackerResponseParser().handleResponse(bytes,StandardCharsets.UTF_8)
                }finally{connections.remove(connection);connection.disconnect()}
            }catch(e:Exception){TrackerResponse.exceptional(e)}
        }
        override fun close(){closed=true;connections.forEach{it.disconnect()};connections.clear()}
        override fun toString()="Veil HTTP tracker"
    }
    private fun binary(bytes:ByteArray)=bytes.joinToString(""){b->"%%%02X".format(b.toInt()and 255)}
}
