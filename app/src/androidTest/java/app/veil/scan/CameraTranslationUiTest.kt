package app.veil.scan

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.AppLanguage
import app.veil.core.tr
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class CameraTranslationUiTest {
    @Test fun scannerTranslationKeepsSessionsAndAdaptsToAllLocalesAndStyles()=runBlocking<Unit>{
        val instrument=InstrumentationRegistry.getInstrumentation();check(android.os.Build.MODEL.contains("sdk",true))
        val activity=TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        val app=(activity.application as VeilApp).state
        val oldLanguage=AppLanguage.tag
        val saved=instrument.targetContext.getSharedPreferences("veil",0).all
        val oldOrientation=activity.requestedOrientation
        val liveOcr=InstrumentationRegistry.getArguments().getString("live_ocr")=="true"
        if(liveOcr){
            val files=OcrFiles(instrument.targetContext)
            check(files.remove(files.packs.getValue("eng")))
        }else seedOcrFixture("eng")
        val server=FixtureServer(instrument.context.assets)
        val bitmap=Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply{drawColor(Color.WHITE);drawText("Hello world",120f,280f,Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=72f})}
        val bytes=ByteArrayOutputStream().also{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray();bitmap.recycle()
        server.add("scan-text.png",bytes);server.type("scan-text.png","image/png")
        server.addPage("page/scanner","""<!doctype html><title>scan-translation-fixture</title><script>document.cookie='fixture=source;path=/'</script><img src='/scan-text.png'>""")
        fun node(test:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo?{
            instrument.uiAutomation.clearCache()
            fun visit(n:AccessibilityNodeInfo?):AccessibilityNodeInfo?{
                if(n==null)return null
                if(n.isVisibleToUser&&test(n))return n
                return (0 until n.childCount).firstNotNullOfOrNull{visit(n.getChild(it))}
            }
            return (instrument.uiAutomation.windows.mapNotNull{it.root}+listOfNotNull(instrument.uiAutomation.rootInActiveWindow)).firstNotNullOfOrNull(::visit)
        }
        suspend fun click(label:String){
            val found=withTimeout(20000){var n=node{it.text?.toString()==label||it.contentDescription?.toString()==label};while(n==null){delay(50);n=node{it.text?.toString()==label||it.contentDescription?.toString()==label}};n}
            var current=checkNotNull(found)
            while(!current.isClickable&&current.parent!=null)current=current.parent
            assertTrue(label,current.performAction(AccessibilityNodeInfo.ACTION_CLICK));delay(150)
        }
        var tab:app.veil.browser.Tab?=null
        try{
            instrument.uiAutomation.grantRuntimePermission("app.veil",android.Manifest.permission.CAMERA)
            withContext(Dispatchers.Main){
                app.prefs.autoClear=false;app.prefs.noScreenshots=false;app.prefs.scanCameraAsked=true;app.prefs.translationTarget="zh-Hans"
                app.prefs.scanTranslationSource="en"
                app.menuOpen=false;app.settingsOpen=false;app.editing=false
                if(InstrumentationRegistry.getArguments().getString("test_rotation")=="1")activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                tab=app.browser.newTab(server.base+"/page/scanner")
            }
            withTimeout(20000){while(!withContext(Dispatchers.Main){tab!!.title=="scan-translation-fixture"})delay(50)}
            for((index,language) in listOf("en","zh-Hans","zh-Hant","ja","ru","ko").withIndex()){
                withContext(Dispatchers.Main){
                    AppLanguage.select(activity,language)
                    app.prefs.interfaceStyle=if(index in 2..3)1 else 0;app.prefs.eink=index==4
                    app.prefs.theme=if(index%2==0)1 else 2;app.applyAppearance()
                    app.startScan(tab,server.base+"/scan-text.png")
                }
                click(tr(R.string.scan_photo_translation))
                if(liveOcr && index==0){
                    withTimeout(15000){while(node{it.text?.toString()==tr(R.string.scan_ocr_pack_required)}==null)delay(100)}
                    assertNull(app.ocrPacks.active)
                    click(tr(R.string.ui_download_action))
                    withTimeout(60000){while(app.ocrPacks.active!=null)delay(100)}
                    assertTrue("The on-demand OCR pack was not installed", "eng" in app.ocrPacks.installed)
                }
                try{withTimeout(30000){while(node{it.text?.let{value->value.contains("世界")||value.contains("你好")||value.contains("您好")}==true}==null)delay(100)}}
                catch(e:Exception){
                    instrument.uiAutomation.takeScreenshot()?.let{image->File(activity.getExternalFilesDir(null),"scan-translation-failure.png").outputStream().use{image.compress(Bitmap.CompressFormat.PNG,100,it)};image.recycle()}
                    val labels=mutableListOf<String>();node{n->n.text?.toString()?.let(labels::add);false}
                    throw AssertionError("Translation did not appear: $labels",e)
                }
                assertNotNull(node{it.contentDescription?.toString()==tr(R.string.scan_translation_retake)})
                val photoBounds=android.graphics.Rect()
                checkNotNull(node{it.contentDescription?.toString()==tr(R.string.scan_translation_photo)}).getBoundsInScreen(photoBounds)
                val translationBounds=android.graphics.Rect()
                checkNotNull(node{it.text?.let{value->value.contains("世界")||value.contains("你好")||value.contains("您好")}==true}).getBoundsInScreen(translationBounds)
                assertFalse("Translated paragraphs must not cover the photo",android.graphics.Rect.intersects(photoBounds,translationBounds))
                click(tr(R.string.scan_translation_original))
                assertNotNull(node{it.text?.toString()?.contains("Hello world")==true})
                click(tr(R.string.scan_translation_translated))
                assertTrue(withContext(Dispatchers.Main){tab!!.session.isOpen})
                assertEquals(language,instrument.targetContext.getSharedPreferences("veil",0).getString("app_language",null))
                delay(500)
                instrument.uiAutomation.takeScreenshot()?.let{image->
                    val scale=activity.resources.displayMetrics.density
                    var foreground=0
                    for(y in (48*scale).toInt() until minOf(image.height,(112*scale).toInt()))for(x in 0 until image.width){
                        val color=image.getPixel(x,y)
                        if(Color.red(color)>200&&Color.green(color)>200&&Color.blue(color)>200)foreground++
                    }
                    assertTrue("Scanner header must be visible in $language",foreground>100)
                    val titleBounds=android.graphics.Rect()
                    checkNotNull(node{it.text?.toString()==tr(R.string.scan_photo_translation)}).getBoundsInScreen(titleBounds)
                    var dark=0
                    for(y in titleBounds.top.coerceAtLeast(0) until titleBounds.bottom.coerceAtMost(image.height))for(x in titleBounds.left.coerceAtLeast(0) until titleBounds.right.coerceAtMost(image.width)){
                        val color=image.getPixel(x,y)
                        if(Color.red(color)<150&&Color.green(color)<150&&Color.blue(color)<150)dark++
                    }
                    assertTrue("Scanner title needs a dark backdrop over a white image in $language",dark>titleBounds.width()*titleBounds.height()/4)
                    File(activity.getExternalFilesDir(null),"scan-translation-$language.png").outputStream().use{image.compress(Bitmap.CompressFormat.PNG,100,it)};image.recycle()
                }
                click(tr(R.string.ui_close_scanner))
                delay(400)
                assertNull(withContext(Dispatchers.Main){app.scan})
            }
        }finally{
            withContext(Dispatchers.Main){
                app.closeScan();tab?.let{app.browser.close(it)}
                app.prefs.autoClear=saved["auto_clear"] as? Boolean?:false
                app.prefs.noScreenshots=saved["no_screenshots"] as? Boolean?:false
                app.prefs.scanCameraAsked=saved["scan_camera_asked"] as? Boolean?:false
                app.prefs.translationTarget=saved["translation_target"] as? String?:"zh-Hans"
                app.prefs.scanTranslationSource=saved["scan_translation_source"] as? String?:""
                app.prefs.interfaceStyle=saved["interface_style"] as? Int?:0;app.prefs.theme=saved["theme"] as? Int?:0;app.prefs.eink=saved["eink"] as? Boolean?:false
                AppLanguage.select(activity,oldLanguage);app.applyAppearance();activity.requestedOrientation=oldOrientation;activity.finish()
            }
            server.close()
        }
    }
}
