package app.veil.download

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.download.links.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class DouyinQualityTest {
    private fun box(type:String,bytes:ByteArray) = ByteBuffer.allocate(8+bytes.size)
        .putInt(bytes.size+8).put(type.toByteArray()).put(bytes).array()
    private fun mp4(width:Int,height:Int,tail:Boolean=false,audioTable:Int=0):ByteArray {
        fun track(w:Int,h:Int,payload:ByteArray=byteArrayOf())=box("trak",box("tkhd",ByteBuffer.allocate(84)
            .putInt(76,w shl 16).putInt(80,h shl 16).array())+payload)
        val header=box("ftyp","isom0000".toByteArray())
        val movie=box("moov",track(0,0,box("mdia",ByteArray(audioTable)))+track(width,height))
        val media=box("mdat",ByteArray(if(tail)70000 else 100))
        return if(tail)header+media+movie else header+movie+media
    }

    @Test fun multiRatePlaybackUsesActualVideoSizeAndFallsBackWhenTheFirstHostFails()=runBlocking<Unit>{
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        check(android.os.Build.MODEL.contains("sdk",true))
        val activity=TestLanguage.startActivity(instrumentation,Intent(instrumentation.targetContext,MainActivity::class.java)) as MainActivity
        val app=(activity.application as VeilApp).state
        val fetcher=app.downloads.fetcher
        val server=FixtureServer(instrumentation.context.assets)
        val base=server.base+"/public-video"
        val https=app.prefs.httpsStrict
        try{
            withContext(Dispatchers.Main){app.prefs.httpsStrict=false}
            server.add("public-video/low",mp4(576,1024))
            server.add("public-video/middle",mp4(720,1280,audioTable=134000))
            server.add("public-video/high",mp4(1080,1920,true))
            server.add("public-video/same",mp4(1080,1920))
            server.status("/public-video/expired",403)
            val json=JSONObject("""{"items":[{"awemeId":"42","video":{
              "playAddr":{"urlList":["$base/middle"]},
              "play_addr_h264":{"url_list":["$base/low"]},
              "play_addr_bytevc1":{"url_list":["$base/same"]},
              "download_addr":{"url_list":["$base/forbidden"]},
              "bitRate":[
                {"bitRate":8000000,"gearName":"1080p","playAddr":{"urlList":["$base/low"]}},
                {"bitRate":4000000,"playAddr":{"urlList":["$base/expired","$base/high"]}},
                {"bitRate":6000000,"playAddr":{"urlKey":"bytevc2","urlList":["$base/forbidden"]}}
              ]}},{"awemeId":"43","video":{"playAddr":{"urlList":["$base/forbidden"]}}}]}""")
            val items=ShareMedia.douyin(json,"https://www.douyin.com/?modal_id=42",true)
            assertEquals(4,items.size)
            val best=DouyinQuality(fetcher).bestAvailable("quality",items)
            assertEquals(listOf("1080×1920","720×1280","576×1024"),best.map{it.quality})
            assertEquals("$base/high",best.first().resource.url)
            assertTrue(best.all{it.resource.vault && it.resource.size>0})
            // An unreadable size must never make the other renditions fail to sort.
            server.add("public-video/unknown",mp4(0,0))
            val unknown=items.first().let{it.copy(resource=it.resource.copy(url="$base/unknown"))}
            val mixed=DouyinQuality(fetcher).bestAvailable("quality",listOf(unknown,best.first()))
            assertEquals(listOf("1080×1920",""),mixed.map{it.quality})
            assertTrue(server.requests.none{it.path.contains("forbidden")})
            assertTrue(server.requests.all{it.headers["range"]!=null && it.headers["cookie"]==null})
        }finally{
            fetcher.cancel("quality")
            server.close()
            withContext(Dispatchers.Main){app.prefs.httpsStrict=https;activity.finish()}
        }
    }
}
