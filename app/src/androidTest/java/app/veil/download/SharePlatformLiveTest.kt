package app.veil.download

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.download.links.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.io.File

/** Opt-in: visits only the exact user-supplied public samples, never part of offline checks. */
class SharePlatformLiveTest {
    @Test fun savedDoubaoDocument(){
        if(InstrumentationRegistry.getArguments().getString("share_fixture")!="true")return
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val document=File(context.getExternalFilesDir(null),"share-DOUBAO.html").readText()
        val roots=ShareMedia.documents(document)
        assertTrue("root keys: ${roots.map{it.keys().asSequence().toList()}}",roots.flatMap{ShareMedia.doubao(it,"https://www.doubao.com/thread/fixture",false)}.isNotEmpty())
    }
    @Test fun userProvidedShareLinks()=runBlocking<Unit>{
        if(InstrumentationRegistry.getArguments().getString("share_live")!="true")return@runBlocking
        val instrument=InstrumentationRegistry.getInstrumentation();check(android.os.Build.MODEL.contains("sdk",true))
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app=(activity.application as VeilApp).state;val report=JSONArray()
        val resolver=ShareResolver(app.downloads.fetcher)
        val savedWifi=app.prefs.downloadWifiOnly
        val savedExport=app.prefs.autoExport
        try{
            val only=InstrumentationRegistry.getArguments().getString("share_platform")
            val sample=InstrumentationRegistry.getArguments().getString("share_sample")
            val samples=if(sample!=null){
                require(only=="DOUYIN" && sample.matches(Regex("[A-Za-z0-9_-]{1,80}")))
                listOf("https://v.douyin.com/$sample/")
            }else listOf("https://bili2233.cn/ep8037459","https://www.doubao.com/thread/xXcPSD8OAV69pWA1Y","https://xhslink.com/o/6SYMIMX0U79","https://v.douyin.com/P9lNl-sc4T0/")
            for(address in samples.filter{only==null||DownloadLink.platform(it)?.name==only}){
                val owner="live-share-${java.util.UUID.randomUUID()}";val row=JSONObject().put("platform",DownloadLink.platform(address)?.name)
                try{
                    val input=if(InstrumentationRegistry.getArguments().getString("escaped_share")=="true")
                        "5.10 复制打开抖音，看看【示例的作品】视频 # 日记... ${address.replace("://","\\://")} 05/12 :9pm"
                    else address
                    val result=withTimeout(60000){resolver.resolve(owner,input,false)}
                    row.put("items",result.items.size).put("pairedAudio",result.items.count{it.resource.audioUrl.isNotBlank()}).put("kinds",JSONArray(result.items.map{it.resource.kind.name}))
                    val first=result.items.first().resource
                    row.put("qualities",JSONArray(result.items.map{it.quality}))
                    val response=app.downloads.fetcher.get(owner,first.url,first.headers,0,4095)
                    try{row.put("mediaStatus",response.status).put("mediaType",response.header("Content-Type"))}finally{app.downloads.fetcher.release(owner,response)}
                    if(InstrumentationRegistry.getArguments().getString("share_download")=="true"){
                        withContext(Dispatchers.Main){app.prefs.downloadWifiOnly=false;app.prefs.autoExport=false}
                        val task=withContext(Dispatchers.Main){app.downloads.enqueue(first,filename=result.items.first().filename)}
                        try{
                            withTimeout(180000){while(task.state !in listOf(DownloadState.COMPLETE,DownloadState.FAILED))delay(100)}
                            assertEquals(task.error,DownloadState.COMPLETE,task.state)
                            row.put("downloaded",task.received).put("tracks",task.tracks.size)
                            if(first.audioUrl.isNotBlank())assertTrue(task.tracks.size>=2)
                            // Test-only plaintext evidence stays on the emulator / ignored build
                            // directory; the production path remains encrypted throughout.
                            if(DownloadLink.platform(address)==SharePlatform.DOUYIN){
                                app.downloads.store.reader(task,task.parts).use{reader->
                                    File(activity.getExternalFilesDir(null),"share-douyin-original.mp4").outputStream().use{output->
                                        val bytes=ByteArray(65536);var at=0L
                                        while(at<task.received){val n=reader.read(at,bytes,0,minOf(bytes.size.toLong(),task.received-at).toInt());if(n<=0)break;output.write(bytes,0,n);at+=n}
                                        assertEquals(task.received,at)
                                    }
                                }
                            }
                        }finally{withContext(NonCancellable+Dispatchers.Main){app.downloads.delete(task)}}
                    }
                }catch(e:CancellationException){if(e is TimeoutCancellationException)row.put("failure","timeout")else throw e}
                catch(e:Exception){
                    row.put("failure",(e as? LinkFailure)?.reason?.name?:e.javaClass.simpleName)
                    runCatching{
                        val document=app.downloads.fetcher.document(owner,address,mapOf("User-Agent" to ShareResolver.DESKTOP_UA))
                        File(activity.getExternalFilesDir(null),"share-${DownloadLink.platform(address)?.name}.html").writeText(document.text)
                        row.put("htmlLength",document.text.length).put("documents",ShareMedia.documents(document.text).size)
                    }
                }
                finally{app.downloads.fetcher.cancel(owner);report.put(row);File(activity.getExternalFilesDir(null),"share-live.json").writeText(report.toString(2))}
            }
            if(sample!=null){
                assertEquals(1,report.length())
                val row=report.getJSONObject(0)
                assertTrue(row.toString(),row.optInt("items")>0 && row.optInt("mediaStatus") in 200..299 && !row.has("failure"))
            }
        }finally{withContext(Dispatchers.Main){app.prefs.downloadWifiOnly=savedWifi;app.prefs.autoExport=savedExport;activity.finish()}}
    }
}
