package app.veil.scan

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.TestLanguage
import app.veil.VeilApp
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import app.veil.core.Engine
import app.veil.browser.awaitValue
import org.mozilla.geckoview.WebExtension

class CameraTranslationTest {
    @Test fun densePhotoKeepsTextAtTheBottomOfThePage()=runBlocking<Unit>{
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(android.os.Build.MODEL.contains("sdk",true))
        val bitmap=Bitmap.createBitmap(2048,3000,Bitmap.Config.ARGB_8888)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=34f}
        Canvas(bitmap).apply{
            drawColor(Color.WHITE)
            for(index in 0 until 26)drawText("English learning section ${index+1}. Choose the perfect solution for your needs.",64f,100f+index*100f,paint)
            drawText("Cookie settings and privacy choices",64f,2900f,paint)
        }
        seedOcrFixture("eng")
        val engine=TextRecognition(context)
        try{
            val result=withContext(Dispatchers.Default){engine.read(bitmap,"en")}
            val text=result.blocks.joinToString(" "){it.text}
            assertTrue("Bottom of a dense page was dropped: ${result.blocks.size} blocks",text.contains("Cookie settings",true))
            assertTrue(text,text.contains("section 26",true))
        }finally{withContext(Dispatchers.Default){engine.close()};bitmap.recycle()}
    }
    @Test fun offlineOcrRecognizesTextAndReturnsImageCoordinates()=runBlocking<Unit>{
        val instrument=InstrumentationRegistry.getInstrumentation()
        check(android.os.Build.MODEL.contains("sdk",true))
        val bitmap=Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=72f;typeface=android.graphics.Typeface.DEFAULT_BOLD}
        Canvas(bitmap).apply{drawColor(Color.WHITE);drawText("Hello world",120f,260f,paint);drawText("Welcome home",120f,400f,paint)}
        seedOcrFixture("eng")
        val engine=TextRecognition(instrument.targetContext)
        try{
            val result=withContext(Dispatchers.Default){engine.read(bitmap,"en")}
            assertTrue(result.blocks.joinToString(" "){it.text}.contains("Hello world",true))
            assertTrue(result.blocks.all{it.bounds.left>=0&&it.bounds.right<=1280&&it.bounds.height()>0})
            val again=withContext(Dispatchers.Default){engine.read(bitmap,"en")}
            assertEquals(result.blocks.map{it.text},again.blocks.map{it.text})
        }finally{withContext(Dispatchers.Default){engine.close()};bitmap.recycle()}
    }
    @Test fun localLanguagePackTranslatesTextWithoutAPage()=runBlocking<Unit>{
        val instrument=InstrumentationRegistry.getInstrumentation()
        check(android.os.Build.MODEL.contains("sdk",true))
        val activity=TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        val app=(activity.application as VeilApp).state
        val translator=OfflineTextTranslation()
        val autoClear=app.prefs.autoClear
        var fixture:WebExtension?=null
        var fixturePort:WebExtension.Port?=null
        val responses=mutableMapOf<Int,CompletableDeferred<JSONObject>>()
        var fixtureId=0
        suspend fun fixtureCall(message:JSONObject):JSONObject=withContext(Dispatchers.Main){
            val id=++fixtureId;val answer=CompletableDeferred<JSONObject>();responses[id]=answer
            checkNotNull(fixturePort).postMessage(message.put("id",id))
            withTimeout(30000){answer.await()}.also{assertTrue(it.toString(),it.optBoolean("ok"))}
        }
        try{
            withContext(Dispatchers.Main){app.prefs.autoClear=false}
            val base=InstrumentationRegistry.getArguments().getString("scan_fixture_base")
            if(base!=null){
                withContext(Dispatchers.Main){
                    val connected=CompletableDeferred<Unit>()
                    fixture=Engine.runtime.webExtensionController.installBuiltIn("resource://android/assets/extensions/scan-translation-fixture/").awaitValue()
                    fixture!!.setMessageDelegate(object:WebExtension.MessageDelegate{
                        override fun onConnect(port:WebExtension.Port){
                            fixturePort=port
                            port.setDelegate(object:WebExtension.PortDelegate{
                                override fun onPortMessage(message:Any,port:WebExtension.Port){
                                    (message as? JSONObject)?.let{responses.remove(it.optInt("id"))?.complete(it)}
                                }
                            });connected.complete(Unit)
                        }
                    },"veilScanFixture")
                    withTimeout(10000){connected.await()}
                }
                fixtureCall(JSONObject().put("cmd","seed").put("base",base))
                fixtureCall(JSONObject().put("cmd","offline").put("enabled",true))
            }
            if(InstrumentationRegistry.getArguments().getString("scan_network_probe")=="true"){
                for(address in listOf("https://firefox.settings.services.mozilla.com/v1/","https://firefox-settings-attachments.cdn.mozilla.net/")){
                    try{
                        val response=app.downloads.fetcher.get("scan-probe",address,emptyMap(),0,1)
                        println("scanModelEndpointStatus=${response.status}")
                        app.downloads.fetcher.release("scan-probe",response)
                    }catch(error:Exception){println("scanModelEndpointError=${error.javaClass.simpleName}: ${error.message}")}
                }
            }
            var available=translator.prepare("en","zh-Hans")
            if(!available.optBoolean("ok")&&InstrumentationRegistry.getArguments().getString("download_scan_models")=="true")
                available=translator.prepare("en","zh-Hans",true)
            assertTrue("Preparation result: $available",available.optBoolean("ok"))
            val result=translator.translate(listOf("Hello world","Welcome home"))
            assertEquals(2,result.size)
            assertTrue(result[0].any{it.code in 0x4e00..0x9fff})
            assertTrue(result[1].isNotBlank())
            val document=List(24){"Welcome home"}+listOf("Hello world. ".repeat(160))
            val complete=translator.translate(document)
            assertEquals(document.size,complete.size)
            assertTrue("All document batches, including a long paragraph, must translate",complete.all{value->value.any{it.code in 0x4e00..0x9fff}})
            translator.close()
            assertTrue(translator.prepare("en","zh-Hans").optBoolean("ok"))
            assertTrue(translator.translate(listOf("Hello world")).single().any{it.code in 0x4e00..0x9fff})
            val newer=OfflineTextTranslation()
            try{
                assertTrue(newer.prepare("en","zh-Hans").optBoolean("ok"))
                translator.close()
                assertTrue(newer.translate(listOf("Hello world")).single().any{it.code in 0x4e00..0x9fff})
            }finally{newer.close()}
            val missing=translator.prepare("ja","en")
            assertFalse(missing.optBoolean("ok"));assertEquals("missing",missing.optString("reason"))
            if(base!=null){
                val stats=fixtureCall(JSONObject().put("cmd","stats"))
                assertTrue(stats.optBoolean("offline"));assertEquals(0,stats.optInt("requests"))
            }
        }finally{
            translator.close()
            withContext(Dispatchers.Main){fixture?.let{Engine.runtime.webExtensionController.uninstall(it).awaitValue()};app.prefs.autoClear=autoClear;activity.finish()}
        }
    }
    @Test fun downloadedScriptsRecognizeTheirOwnCharacters()=runBlocking<Unit>{
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val engine=TextRecognition(context)
        try{
            for((language,text) in listOf("zh-Hans" to "欢迎使用浏览器","zh-Hant" to "歡迎使用瀏覽器","ja" to "こんにちは世界","ko" to "안녕하세요","ru" to "Добро пожаловать")){
                seedOcrFixture(TextRecognition.models.getValue(language))
                val bitmap=Bitmap.createBitmap(1280,400,Bitmap.Config.ARGB_8888)
                Canvas(bitmap).apply{drawColor(Color.WHITE);drawText(text,64f,220f,Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=78f})}
                try{
                    val result=withContext(Dispatchers.Default){engine.read(bitmap,language)}
                    assertTrue(language,result.blocks.isNotEmpty())
                    assertTrue(language,result.blocks.joinToString(" "){it.text}.any{character->when(language){
                        "ru"->character.code in 0x400..0x4ff
                        "ko"->character.code in 0xac00..0xd7af
                        "ja"->character.code in 0x3040..0x30ff||character.code in 0x4e00..0x9fff
                        else->character.code in 0x4e00..0x9fff
                    }})
                }finally{bitmap.recycle()}
            }
        }finally{withContext(Dispatchers.Default){engine.close()}}
    }
}
