package app.veil.download

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.download.bt.EncryptedTorrentUnit
import app.veil.download.bt.TorrentEngine
import app.veil.download.bt.MetadataOnlyClientBuilder
import bt.Bt
import bt.data.file.FileSystemStorage
import bt.metainfo.MetadataService
import bt.runtime.BtRuntime
import bt.runtime.Config
import app.veil.download.bt.AndroidTrackerModule
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.concurrent.thread

class TorrentDownloadTest {
    @Test fun untrustedTorrentNestingAndStringSizesAreBounded(){
        assertThrows(app.veil.download.links.LinkFailure::class.java){app.veil.download.bt.TorrentInput.parse(("l".repeat(1000)+"e".repeat(1000)).toByteArray())}
        assertThrows(app.veil.download.links.LinkFailure::class.java){app.veil.download.bt.TorrentInput.parse("9999999999999999999999999999999999999999:x".toByteArray())}
    }
    @Test fun dhtRuntimeDoesNotPersistAnIdentityOrRoutingTable(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(android.os.Build.MODEL.contains("sdk",true))
        val roots=listOf(context.cacheDir,context.filesDir,context.noBackupFilesDir)
        fun stateFiles()=roots.flatMap{root->root.walkTopDown().filter{it.isFile&&(it.name=="baseID.config"||it.name.endsWith("-table.cache")||it.name.startsWith("saveTable"))}.map{it.absolutePath}.toList()}.toSet()
        val before=stateFiles()
        val runtime=TorrentEngine.runtime(true,false)
        try{runtime.startup();Thread.sleep(500);assertTrue(runtime.isRunning)}finally{runtime.shutdown()}
        assertEquals(before,stateFiles())
    }
    @Test fun randomBlocksRemainEncryptedAcrossReopenAndRejectTampering(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File.createTempFile("bt-test-",".btpart",context.cacheDir)
        val key=CryptoFile.key();val plain=ByteArray(100000){(it*11%251).toByte()}
        try{
            EncryptedTorrentUnit(file,key,0,plain.size.toLong()).use{unit->
                unit.writeBlock(ByteBuffer.wrap(plain,50000,50000),50000)
                unit.writeBlock(ByteBuffer.wrap(plain,0,50000),0)
                val first=file.readBytes()
                unit.writeBlock(ByteBuffer.wrap(plain,0,100),0)
                assertFalse(first.contentEquals(file.readBytes()))
                val encrypted=file.readBytes()
                assertFalse((0..encrypted.size-32).any{start->(0 until 32).all{encrypted[start+it]==plain[it]}})
            }
            EncryptedTorrentUnit(file,key,0,plain.size.toLong()).use{unit->
                val restored=ByteArray(plain.size);unit.readBlock(ByteBuffer.wrap(restored),0);assertArrayEquals(plain,restored)
            }
            java.io.RandomAccessFile(file,"rw").use{it.seek(100);val original=it.read();it.seek(100);it.write(original xor 1)}
            EncryptedTorrentUnit(file,key,0,plain.size.toLong()).use{unit->assertThrows(Exception::class.java){unit.readBlock(ByteBuffer.allocate(128),0)}}
        }finally{key.fill(0);file.delete()}
    }
    @Test fun localPeerDownloadUsesEncryptedStorageAndFinishesAsAnOrdinaryFile()=runBlocking<Unit>{
        val instrument=InstrumentationRegistry.getInstrumentation();check(android.os.Build.MODEL.contains("sdk",true))
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app=(activity.application as VeilApp).state
        val previous=app.prefs.autoClear
        val previousWifi=app.prefs.downloadWifiOnly
        val previousLimit=app.prefs.downloadMegabytes
        val root=File(activity.cacheDir,"bt-seeder-test-${java.util.UUID.randomUUID()}").apply{mkdirs()}
        val content=ByteArray(2*1024*1024){(it*13%251).toByte()};File(root,"sample.bin").writeBytes(content)
        val seedPort=ServerSocket(0).use{it.localPort}
        val tracker=ServerSocket(0)
        val trackerRequests=java.util.concurrent.atomic.AtomicInteger()
        val trackerThread=thread(isDaemon=true){while(!tracker.isClosed)runCatching{
            tracker.accept().use{s->
                s.soTimeout=3000;val input=s.getInputStream().bufferedReader();input.readLine();while(!input.readLine().isNullOrEmpty()){};trackerRequests.incrementAndGet()
                val peers=byteArrayOf(127,0,0,1,(seedPort shr 8).toByte(),seedPort.toByte())
                val bytes=bencode(mapOf("interval" to 1L,"complete" to 1L,"incomplete" to 0L,"peers" to peers))
                s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray()+bytes)
            }
        }}
        val pieces=content.asList().chunked(16384).flatMap{MessageDigest.getInstance("SHA-1").digest(it.toByteArray()).toList()}.toByteArray()
        val info=mapOf("name" to "sample.bin","length" to content.size.toLong(),"piece length" to 16384L,"pieces" to pieces,"private" to 1L)
        val bytes=bencode(mapOf("announce" to "http://127.0.0.1:${tracker.localPort}/announce","info" to info))
        val torrent=MetadataService().fromByteArray(bytes)
        val config=Config().apply{acceptorAddress=java.net.InetAddress.getByName("127.0.0.1");acceptorPort=seedPort;numOfHashingThreads=1}
        val runtime=BtRuntime.builder().config(config).disableLocalServiceDiscovery().module(AndroidTrackerModule()).build()
        val seed=Bt.client(runtime).torrent{torrent}.storage(FileSystemStorage(root)).build()
        // Private torrents deliberately refuse BEP-9 metadata requests. Use a
        // separate public torrent for the metadata-only exchange, still loopback.
        val publicTorrent=MetadataService().fromByteArray(bencode(mapOf("info" to (info-"private"))))
        val metadataSeed=Bt.client(runtime).torrent{publicTorrent}.storage(FileSystemStorage(root)).build()
        var task:DownloadTask?=null
        try{
            withContext(Dispatchers.Main){app.prefs.autoClear=false;app.prefs.downloadWifiOnly=false;app.prefs.downloadMegabytes=1}
            val ready=CompletableDeferred<Unit>()
            seed.startAsync({state->if(state.startedAsSeed())ready.complete(Unit)},100)
            withTimeout(15000){ready.await()}
            val metadataReady=CompletableDeferred<Unit>()
            metadataSeed.startAsync({state->if(state.startedAsSeed())metadataReady.complete(Unit)},100)
            withTimeout(15000){metadataReady.await()}
            val magnet="magnet:?xt=urn:btih:${publicTorrent.torrentId}&x.pe=127.0.0.1:$seedPort"
            val metadata=withTimeout(20000){TorrentEngine.fetchMetadata(magnet,TorrentEngine.runtime(false))}
            assertEquals(publicTorrent.torrentId,metadata.torrentId)
            val links=TorrentEngine.inspect(app.downloads.fetcher,"local-bt","https://fixture.invalid/sample.torrent",false,bytes.copyOf())
            assertEquals(1,links.items.size)
            task=withContext(Dispatchers.Main){app.downloads.enqueue(links.items.single().resource,filename="sample.bin")}
            withTimeout(15000){while(task!!.received<=0&&task!!.state!=DownloadState.FAILED)delay(10)}
            assertNotEquals(DownloadState.COMPLETE,task!!.state)
            withContext(Dispatchers.Main){app.downloads.pause(task!!)}
            delay(500)
            assertEquals(DownloadState.PAUSED,task!!.state)
            assertTrue(app.downloads.store.directory.listFiles().orEmpty().any{it.name.startsWith(task!!.id)&&it.name.endsWith(".btpart")})
            withContext(Dispatchers.Main){app.downloads.resume(task!!)}
            val done=withTimeoutOrNull(20000){while(task!!.state !in listOf(DownloadState.COMPLETE,DownloadState.FAILED))delay(50);true}
            assertEquals("state=${task!!.state} bytes=${task!!.received} trackerRequests=${trackerRequests.get()}",true,done)
            assertEquals(task!!.error,DownloadState.COMPLETE,task!!.state)
            val actual=ByteArray(content.size)
            app.downloads.store.reader(task!!,task!!.parts).use{reader->reader.read(0,actual,0,actual.size)}
            assertArrayEquals(content,actual)
            assertTrue(app.downloads.store.directory.listFiles().orEmpty().none{it.name.startsWith(task!!.id)&&it.name.endsWith(".btpart")})
        }finally{
            withContext(NonCancellable){metadataSeed.stop();seed.stop();runtime.shutdown();task?.let{withContext(Dispatchers.Main){app.downloads.delete(it)}}}
            withContext(Dispatchers.Main){app.prefs.autoClear=previous;app.prefs.downloadWifiOnly=previousWifi;app.prefs.downloadMegabytes=previousLimit;activity.finish()}
            tracker.close();trackerThread.join(1000);root.deleteRecursively()
        }
    }
    private fun bencode(value:Any):ByteArray=when(value){
        is String->bencode(value.toByteArray())
        is ByteArray->"${value.size}:".toByteArray()+value
        is Long->"i${value}e".toByteArray()
        is Map<*,*>->"d".toByteArray()+value.entries.sortedBy{it.key as String}.fold(byteArrayOf()){data,e->data+bencode(e.key!!)+bencode(e.value!!)}+"e".toByteArray()
        else->error("type")
    }
}
