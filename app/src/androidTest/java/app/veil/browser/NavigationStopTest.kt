package app.veil.browser

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class NavigationStopTest {
    @Test fun stopAndRetryStayUsableBeforeTheFirstResponse() = runBlocking<Unit> {
        check(android.os.Build.MODEL.contains("sdk",true))
        val instrument=InstrumentationRegistry.getInstrumentation()
        val activity=TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        val app=(activity.application as VeilApp).state
        val saved=withContext(Dispatchers.Main){app.prefs.backupSettings(true)}
        val server=ServerSocket(0)
        val requests=AtomicInteger()
        val release=CountDownLatch(1)
        val sockets=java.util.Collections.synchronizedList(mutableListOf<Socket>())
        thread(isDaemon=true) {
            while(!server.isClosed) try {
                val socket=server.accept();socket.soTimeout=1500;sockets.add(socket)
                thread(isDaemon=true) { socket.use { connection ->
                    try {
                        val input=connection.getInputStream().bufferedReader()
                        while(true){val line=input.readLine() ?: return@use;if(line.isEmpty())break}
                        requests.incrementAndGet();release.await()
                    } catch(_:Exception){}
                } }
            } catch(_:Exception){}
        }
        fun find(label:String):AccessibilityNodeInfo? {
            instrument.uiAutomation.clearCache()
            fun walk(node:AccessibilityNodeInfo?):AccessibilityNodeInfo? {
                if(node==null || !node.isVisibleToUser)return null
                if(node.text?.toString()==label || node.contentDescription?.toString()==label)return node
                return (0 until node.childCount).firstNotNullOfOrNull{walk(node.getChild(it))}
            }
            return walk(instrument.uiAutomation.rootInActiveWindow)
        }
        suspend fun ready(stage:String,check:suspend ()->Boolean){
            try{withTimeout(30000){while(!check())delay(50)}}catch(error:TimeoutCancellationException){
                val folder=java.io.File(activity.getExternalFilesDir(null),"navigation-validation").apply{mkdirs()}
                instrument.uiAutomation.takeScreenshot()?.let{bitmap->
                    java.io.File(folder,"failure.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
                }
                throw AssertionError("Navigation stop fixture: $stage, requests=${requests.get()}",error)
            }
        }
        suspend fun tap(label:String){
            ready("button $label"){find(label)!=null}
            var node=checkNotNull(find(label));while(!node.isClickable)node=checkNotNull(node.parent)
            val bounds=android.graphics.Rect().also{node.getBoundsInScreen(it)}
            val minimum=(48*instrument.targetContext.resources.displayMetrics.density).toInt()-2
            assertTrue(bounds.width()>=minimum && bounds.height()>=minimum)
            val downAt=android.os.SystemClock.uptimeMillis()
            val down=android.view.MotionEvent.obtain(downAt,downAt,android.view.MotionEvent.ACTION_DOWN,bounds.exactCenterX(),bounds.exactCenterY(),0)
            try{assertTrue(instrument.uiAutomation.injectInputEvent(down,true))}finally{down.recycle()}
            delay(40)
            val up=android.view.MotionEvent.obtain(downAt,android.os.SystemClock.uptimeMillis(),android.view.MotionEvent.ACTION_UP,bounds.exactCenterX(),bounds.exactCenterY(),0)
            try{assertTrue(instrument.uiAutomation.injectInputEvent(up,true))}finally{up.recycle()}
        }
        try {
            val tab=withContext(Dispatchers.Main){
                app.prefs.extremePrivacy=false;app.prefs.autoClear=false;app.prefs.interfaceStyle=1;app.prefs.theme=2;app.prefs.eink=false
                app.applyAppearance();app.nav.clear();app.browser.closeAll(keepHome=false)
                app.browser.newTab("http://127.0.0.1:${server.localPort}/pending")
            }
            ready("initial request"){requests.get()>=1}
            tap(tr(R.string.ui_stop));ready("first stop"){withContext(Dispatchers.Main){!tab.loading} && find(tr(R.string.ui_reload))!=null}
            delay(300);withContext(Dispatchers.Main){assertFalse(tab.loading)}
            tap(tr(R.string.ui_reload));ready("retry request"){requests.get()>=2 && withContext(Dispatchers.Main){tab.loading}}
            tap(tr(R.string.ui_stop));ready("second stop"){withContext(Dispatchers.Main){!tab.loading} && find(tr(R.string.ui_reload))!=null}
        } finally {
            server.close();release.countDown();synchronized(sockets){sockets.forEach{runCatching{it.close()}}}
            withContext(Dispatchers.Main){app.browser.closeAll(keepHome=false);app.prefs.restoreSettings(saved);app.applyAppearance();activity.finish()}
        }
    }
}
