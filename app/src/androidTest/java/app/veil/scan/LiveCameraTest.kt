package app.veil.scan

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.TestLanguage
import app.veil.VeilApp
import app.veil.ui.ScanCamera
import app.veil.ui.ScanPhotoCapture
import app.veil.ui.theme.VeilTheme
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class LiveCameraTest {
    @Test fun photographsRequireAShutterAndCameraClosesInBackground()=runBlocking<Unit>{
        val instrument=InstrumentationRegistry.getInstrumentation();check(android.os.Build.MODEL.contains("sdk",true))
        instrument.uiAutomation.grantRuntimePermission("app.veil",android.Manifest.permission.CAMERA)
        val activity=TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        val app=(activity.application as VeilApp).state
        val saved=app.prefs.autoClear
        val camera=AtomicReference<androidx.camera.core.Camera?>()
        val shutter=AtomicReference<ScanPhotoCapture?>()
        val count=AtomicInteger()
        val resolution=AtomicInteger()
        val error=AtomicReference<String?>()
        try{
            withContext(Dispatchers.Main){
                app.prefs.autoClear=false
                activity.setContent{VeilTheme(dark=true){
                    ScanCamera(Modifier.fillMaxSize(),onCamera={camera.set(it)},onResult={it.bitmap.recycle()},onError={error.set(it)},
                        onPhotoReady={shutter.set(it)},onPhoto={resolution.set(maxOf(it.width,it.height));count.incrementAndGet();it.recycle()})
                }}
            }
            withTimeout(20000){while(shutter.get()==null&&error.get()==null)delay(50)}
            assertNull(error.get());assertNotNull(camera.get());assertNotNull(shutter.get())
            delay(1500);assertEquals("Preview must not feed OCR automatically",0,count.get())
            withContext(Dispatchers.Main){shutter.get()!!.takePhoto()}
            withTimeout(20000){while(count.get()<1&&error.get()==null)delay(50)}
            assertNull(error.get());assertEquals(1,count.get());assertTrue("Photograph should retain useful detail",resolution.get()>=1280)
            delay(1200);assertEquals(1,count.get())
            withContext(Dispatchers.Main){shutter.get()!!.takePhoto()}
            withTimeout(20000){while(count.get()<2&&error.get()==null)delay(50)}
            assertNull(error.get());assertEquals(2,count.get())
            withContext(Dispatchers.Main){assertTrue(activity.moveTaskToBack(true))}
            withTimeout(5000){while(camera.get()!=null)delay(50)}
            assertNull(shutter.get())
            val stopped=count.get();delay(1200);assertEquals(stopped,count.get())
        }finally{withContext(Dispatchers.Main){app.prefs.autoClear=saved;activity.finish()}}
    }
}
