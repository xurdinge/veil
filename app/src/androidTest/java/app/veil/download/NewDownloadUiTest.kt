package app.veil.download

import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.AppLanguage
import app.veil.core.tr
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NewDownloadUiTest {
    @Test fun directLinkStartsFromTheDownloadManagerAndClosesThePanel()=runBlocking<Unit>{
        val instrument=InstrumentationRegistry.getInstrumentation();check(android.os.Build.MODEL.contains("sdk",true))
        val activity=TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        val app=(activity.application as VeilApp).state
        val oldLanguage=AppLanguage.tag
        val oldOrientation=activity.requestedOrientation
        if(InstrumentationRegistry.getArguments().getString("test_rotation")=="1")withContext(Dispatchers.Main){activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE}
        val saved=listOf(app.prefs.autoClear,app.prefs.noScreenshots,app.prefs.theme,app.prefs.interfaceStyle,app.prefs.eink,app.prefs.downloadWifiOnly)
        val server=FixtureServer(instrument.context.assets)
        val data="Manual download fixture"
        server.addPage("page/manual.bin",data);server.add("page/manual.bin",data.toByteArray());server.type("page/manual.bin","application/octet-stream")
        val created=mutableListOf<DownloadTask>()
        fun node(label:String):AccessibilityNodeInfo?{
            instrument.uiAutomation.clearCache()
            fun visit(n:AccessibilityNodeInfo?):AccessibilityNodeInfo?{
                if(n==null)return null
                if(n.isVisibleToUser&&(n.contentDescription?.toString()==label||n.text?.toString()==label))return n
                return (0 until n.childCount).firstNotNullOfOrNull{visit(n.getChild(it))}
            }
            return (instrument.uiAutomation.windows.mapNotNull{it.root}+listOfNotNull(instrument.uiAutomation.rootInActiveWindow))
                .firstNotNullOfOrNull{visit(it)}
        }
        suspend fun click(label:String){
            withTimeout(10000){while(node(label)==null)delay(50)}
            var n=node(label)!!
            while(!n.isClickable&&n.parent!=null)n=n.parent
            assertTrue(label,n.performAction(AccessibilityNodeInfo.ACTION_CLICK));delay(200)
        }
        suspend fun closePanel(){
            instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            val closed=withTimeoutOrNull(1500){while(node(tr(R.string.download_parse))!=null)delay(50);true}
            if(closed!=true)instrument.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            withTimeout(5000){while(node(tr(R.string.download_parse))!=null)delay(50)}
            assertTrue(app.downloadsOpen)
        }
        try{
            withContext(Dispatchers.Main){app.prefs.autoClear=false;app.prefs.noScreenshots=false;app.prefs.downloadWifiOnly=false;app.menuOpen=false;app.settingsOpen=false;app.editing=false;app.openDownloads()}
            for((style,eink) in listOf(0 to false,1 to false,0 to true)){
                withContext(Dispatchers.Main){app.prefs.interfaceStyle=style;app.prefs.eink=eink;app.prefs.theme=1;app.applyAppearance()}
                click(tr(R.string.download_new))
                withTimeout(5000){while(node(tr(R.string.download_link_hint))==null)delay(50)}
                assertNotNull(node(tr(R.string.download_parse)))
                val bitmap=instrument.uiAutomation.takeScreenshot()
                bitmap?.let{image->File(activity.getExternalFilesDir(null),"new-download-$style-$eink.png").outputStream().use{image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};image.recycle()}
                closePanel()
            }
            val tab=withContext(Dispatchers.Main){app.browser.newTab()}
            for(language in listOf("en","zh-Hans","zh-Hant","ja","ru","ko")){
                withContext(Dispatchers.Main){AppLanguage.select(activity,language);app.prefs.eink=false;app.prefs.interfaceStyle=1;app.prefs.theme=2;app.applyAppearance()}
                click(tr(R.string.download_new))
                withTimeout(5000){while(node(tr(R.string.download_link_hint))==null)delay(50)}
                assertNotNull(node(tr(R.string.download_parse)))
                assertTrue(withContext(Dispatchers.Main){tab.session.isOpen})
                assertEquals(language,instrument.targetContext.getSharedPreferences("veil",0).getString("app_language",null))
                closePanel()
            }
            withContext(Dispatchers.Main){app.prefs.eink=false;app.prefs.interfaceStyle=0;app.applyAppearance()}
            click(tr(R.string.download_new))
            val field=withTimeout(5000){while(node(tr(R.string.download_link_hint))==null)delay(50);node(tr(R.string.download_link_hint))!!}
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,server.base+"/page/manual.bin")}))
            click(tr(R.string.ui_download_action))
            val task=withTimeout(15000){while(app.downloads.tasks.none{it.resource.page==server.base+"/page/manual.bin"})delay(50);app.downloads.tasks.first{it.resource.page==server.base+"/page/manual.bin"}}
            created+=task
            withTimeout(15000){while(task.state !in listOf(DownloadState.COMPLETE,DownloadState.FAILED))delay(50)}
            assertEquals(task.error,DownloadState.COMPLETE,task.state)
            withTimeout(5000){while(node(tr(R.string.download_parse))!=null)delay(50)}
            assertTrue(app.downloadsOpen)
            click(tr(R.string.ui_select))
            click(tr(R.string.download_select_all))
            val count=app.downloads.tasks.count{!it.vault}
            assertNotNull(node(tr(R.string.ui_selected,count.toString())))
            click(tr(R.string.download_deselect_all))
            assertNotNull(node(tr(R.string.ui_selected,"0")))
        }finally{
            withContext(Dispatchers.Main){created.forEach{app.downloads.delete(it)};app.prefs.autoClear=saved[0] as Boolean;app.prefs.noScreenshots=saved[1] as Boolean;app.prefs.theme=saved[2] as Int;app.prefs.interfaceStyle=saved[3] as Int;app.prefs.eink=saved[4] as Boolean;app.prefs.downloadWifiOnly=saved[5] as Boolean;AppLanguage.select(activity,oldLanguage);app.applyAppearance();app.downloadsOpen=false;activity.requestedOrientation=oldOrientation;app.browser.closeAll();activity.finish()}
            server.close()
        }
    }
}
