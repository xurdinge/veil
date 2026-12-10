package app.veil.download.bt

import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import app.veil.download.DownloadStore
import app.veil.download.DownloadTask
import app.veil.download.Fetcher
import app.veil.download.links.*
import bt.Bt
import bt.data.Storage
import bt.data.StorageUnit
import bt.metainfo.MetadataService
import bt.metainfo.Torrent
import bt.metainfo.TorrentFile
import bt.runtime.BtRuntime
import bt.runtime.BtClient
import bt.runtime.Config
import bt.torrent.fileselector.FilePriority
import bt.dht.DHTConfig
import bt.magnet.MagnetUriParser
import bt.peer.IPeerRegistry
import bt.tracker.AnnounceKey
import kotlinx.coroutines.*
import android.util.Base64
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

/** Runtimes exist only during an explicit torrent operation and stop on completion/cancellation. */
object TorrentEngine {
    private const val PREFIX="veil-torrent-v1:"
    fun matches(resource:Resource)=resource.inlineManifest.startsWith(PREFIX)
    private fun port()=ServerSocket(0).use{it.localPort}
    internal fun runtime(dht:Boolean,bootstrap:Boolean=true,connections:Int=4):BtRuntime {
        val config=Config().apply{
            acceptorPort=port();numOfHashingThreads=2;maxPeerConnections=connections.coerceIn(1,8);maxPeerConnectionsPerTorrent=connections.coerceIn(1,8)
            maxConcurrentlyActivePeerConnectionsPerTorrent=connections.coerceIn(1,8);metadataExchangeMaxSize=4*1024*1024
        }
        val builder=BtRuntime.builder().config(config).disableLocalServiceDiscovery().module(AndroidTrackerModule())
        if(dht)builder.module(EphemeralDhtModule(DHTConfig().apply{listeningPort=port();setShouldUseRouterBootstrap(bootstrap)}))
        return builder.build()
    }
    suspend fun inspect(fetcher:Fetcher,owner:String,address:String,private:Boolean,supplied:ByteArray?=null):LinkResult=withContext(Dispatchers.IO){
        val torrent:Torrent
        if(supplied==null&&address.startsWith("magnet:",true)){
            torrent=fetchMetadata(address)
        }else{
            val bytes=supplied?:fetcher.bytes(owner,address,emptyMap(),4*1024*1024)
            torrent=try{TorrentInput.parse(bytes)}finally{bytes.fill(0)}
        }
        val bytes=torrent.source.metadata.orElseGet{torrent.source.exchangedMetadata}
        if(bytes.size>4*1024*1024||torrent.files.size>5000||torrent.chunkSize>32L*1024*1024)throw LinkFailure(LinkError.TOO_LARGE)
        val encoded=PREFIX+Base64.encodeToString(bytes,Base64.NO_WRAP)
        val items=torrent.files.mapIndexedNotNull{index,file->
            if(file.size<=0)return@mapIndexedNotNull null
            if(file.size>Long.MAX_VALUE/4)throw LinkFailure(LinkError.TOO_LARGE)
            val filename=file.pathElements.lastOrNull().orEmpty().ifBlank{"file-${index+1}"}
            val mime=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(filename.substringAfterLast('.').lowercase())
                ?:java.net.URLConnection.guessContentTypeFromName(filename)?:"application/octet-stream"
            val kind=when{mime.startsWith("video/")->ResourceKind.VIDEO;mime.startsWith("audio/")->ResourceKind.AUDIO;mime.startsWith("image/")->ResourceKind.IMAGE;else->ResourceKind.OTHER}
            LinkMedia(Resource(address.substringBefore('#')+"#veil-bt-file=$index",mime,file.size,kind,emptyMap(),address,file.pathElements.joinToString("/"),private,
                inlineManifest=encoded),filename,app.veil.ui.fileSize(file.size))
        }
        if(items.isEmpty())throw LinkFailure(LinkError.NO_MEDIA)
        LinkResult(address,torrent.name,items)
    }
    internal suspend fun fetchMetadata(address:String,lookupRuntime:BtRuntime=runtime(true)):Torrent=withContext(Dispatchers.IO){
        val received=CompletableDeferred<Torrent>()
        val storage=object:Storage{
            override fun getUnit(t:Torrent,f:TorrentFile):StorageUnit=error("Metadata-only operation must not create file storage")
            override fun flush(){}
        }
        var client:BtClient?=null
        try{
            client=MetadataOnlyClientBuilder(lookupRuntime).storage(storage).magnet(address)
                .afterTorrentFetched{received.complete(it)}.build()
            val finished=client.startAsync({},500)
            finished.whenComplete{_,error->if(error!=null)received.completeExceptionally(error)}
            withTimeout(120000){received.await()}
        }finally{withContext(NonCancellable){try{client?.stop()}finally{lookupRuntime.shutdown()}}}
    }
    internal suspend fun transfer(task:DownloadTask,store:DownloadStore,beforeWrite:suspend(Int)->Unit,
        progress:(Long)->Unit,copy:suspend(java.io.InputStream,Long)->Unit)=withContext(Dispatchers.IO){
        val encoded=task.resource.inlineManifest.removePrefix(PREFIX)
        val bytes=Base64.decode(encoded,Base64.NO_WRAP)
        val torrent=try{TorrentInput.parse(bytes)}finally{bytes.fill(0)}
        val fileIndex=task.resource.url.substringAfterLast("#veil-bt-file=","").toIntOrNull()?:throw LinkFailure(LinkError.INVALID)
        val selected=torrent.files.getOrNull(fileIndex)?:throw LinkFailure(LinkError.INVALID)
        val context=currentCoroutineContext()
        val units=ConcurrentHashMap<Int,EncryptedTorrentUnit>()
        val storage=object:Storage{
            override fun getUnit(t:Torrent,file:TorrentFile):StorageUnit {
                val index=t.files.indexOf(file);require(index>=0)
                return units.computeIfAbsent(index){EncryptedTorrentUnit(part(store,task,index),task.key,index,file.size){count->
                    context.ensureActive();check(task.authorized)
                    runBlocking(context){beforeWrite(count)}
                }}
            }
            override fun flush(){units.values.forEach{it.flush()}}
        }
        // BEP-9 metadata contains only the info dictionary. Keep the original
        // magnet's trackers and explicit peers available after metadata inspection.
        val magnet=task.resource.page.takeIf{it.startsWith("magnet:",true)}?.let{MagnetUriParser.lenientParser().parse(it)}
        if(magnet!=null)require(magnet.torrentId==torrent.torrentId)
        val runtime=runtime(!torrent.isPrivate,connections=task.transferLease?.connections?:4)
        val complete=CompletableDeferred<Unit>()
        var client:BtClient?=null
        try{
        if(magnet!=null)runtime.service(bt.event.EventSource::class.java).onTorrentStarted(torrent.torrentId){
            val peers=runtime.service(IPeerRegistry::class.java)
            magnet.peerAddresses.forEach{peers.addPeer(torrent.torrentId,bt.net.InetPeer.build(java.net.InetAddress.getByName(it.hostname),it.port))}
        }
        client=Bt.client(runtime).torrent{torrent}.storage(storage)
            .afterTorrentFetched{
                if(magnet!=null){
                    val peers=runtime.service(IPeerRegistry::class.java)
                    magnet.trackerUrls.filter{java.net.URI(it).scheme in listOf("http","https","udp")}.forEach{peers.addPeerSource(torrent.torrentId,AnnounceKey(it))}
                }
            }
            .fileSelector{if(it==selected)FilePriority.NORMAL_PRIORITY else FilePriority.SKIP}
            .afterDownloaded{complete.complete(Unit)}.stopWhenDownloaded().build()
            val finished=client.startAsync({state->
                val done=state.piecesComplete.toLong()*torrent.chunkSize
                progress(done.coerceIn(0,selected.size))
            },500)
            finished.whenComplete{_,error->if(error!=null)complete.completeExceptionally(error)
                else if(!complete.isCompleted)complete.completeExceptionally(IllegalStateException("Incomplete torrent"))}
            complete.await()
        }finally{
            withContext(NonCancellable){
                try{client?.stop()}finally{try{runtime.shutdown()}finally{units.values.forEach{runCatching{it.close()}}}}
            }
        }
        context.ensureActive();check(task.authorized)
        // Reopen after the engine has closed its units, then import only the verified selected file.
        EncryptedTorrentUnit(part(store,task,fileIndex),task.key,fileIndex,selected.size).use{unit->
            copy(unit.input(),selected.size)
        }
        removeParts(store,task.id)
    }
    private fun part(store:DownloadStore,task:DownloadTask,index:Int)=File(store.directory,"${task.id}-$index.btpart")
    fun removeParts(store:DownloadStore,id:String){
        require(id.matches(Regex("[a-fA-F0-9-]{36}")))
        store.directory.listFiles()?.filter{it.name.startsWith("$id-")&&it.name.endsWith(".btpart")}?.forEach{it.delete()}
    }
}
