package app.veil.browser

import android.content.Intent
import android.graphics.Color as PixelColor
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.ui.theme.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File
import kotlin.math.abs

class MediaAndSwitchAppearanceTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var saved: Map<String,*>
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        saved = instrument.targetContext.getSharedPreferences("veil",0).all
        activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            app.prefs.autoClear = false; app.prefs.noScreenshots = false
            app.closePreview(); app.closeScan(); app.settingsOpen = false; app.menuOpen = false; app.downloadsOpen = false
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.prefs.theme = saved["theme"] as? Int ?: 0; app.prefs.interfaceStyle = saved["interface_style"] as? Int ?: 0
            app.prefs.eink = saved["eink"] as? Boolean ?: false; app.prefs.einkBinary = saved["eink_binary"] as? Boolean ?: false
            app.prefs.noScreenshots = saved["no_screenshots"] as? Boolean ?: false; app.prefs.autoClear = saved["auto_clear"] as? Boolean ?: false
            app.applyAppearance(); activity.finish()
        }
    }
    private fun node(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && (node.contentDescription?.toString() == label || node.text?.toString() == label)) return node
            return (0 until node.childCount).firstNotNullOfOrNull { visit(node.getChild(it)) }
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun bounds(label: String): Rect = withTimeout(10000) {
        while (true) {
            node(label)?.let { return@withTimeout Rect().also(it::getBoundsInScreen) }
            delay(50)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    }
    private suspend fun screenshot(name: String): android.graphics.Bitmap {
        delay(600); instrument.waitForIdleSync()
        val bitmap = requireNotNull(instrument.uiAutomation.takeScreenshot())
        val folder = File(activity.getExternalFilesDir(null),"media-switch-validation").apply { mkdirs() }
        File(folder,"$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        return bitmap
    }
    @Test fun downloadedThumbnailLosesColorInEinkAndRestoresColorWithoutReloading() = runBlocking<Unit> {
        val bitmap = android.graphics.Bitmap.createBitmap(120,120,android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint()
        for ((i,color) in listOf(PixelColor.RED,PixelColor.GREEN,PixelColor.BLUE).withIndex()) {
            paint.color = color; canvas.drawRect(i*40f,0f,(i+1)*40f,120f,paint)
        }
        val bytes = java.io.ByteArrayOutputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it); it.toByteArray() }; bitmap.recycle()
        val task = withContext(Dispatchers.Main) { app.downloads.saveGeneratedImage(bytes,false).also { app.openDownloads(false) } }
        try {
            for (ink in listOf(false,true,false)) {
                withContext(Dispatchers.Main) { app.prefs.eink = ink; app.prefs.einkBinary = false; app.prefs.theme = 1; app.applyAppearance() }
                val title = bounds(task.name)
                delay(400)
                val shot = screenshot("download-thumbnail-$ink")
                val density = activity.resources.displayMetrics.density
                // The leading tile is 48dp wide and starts 32dp from the page edge.
                val pixels = (0..2).map { shot.getPixel(((32+(it+.5f)*48/3)*density).toInt(),title.top+(20*density).toInt()) }
                val chroma = pixels.maxOf { maxOf(PixelColor.red(it),PixelColor.green(it),PixelColor.blue(it))-minOf(PixelColor.red(it),PixelColor.green(it),PixelColor.blue(it)) }
                shot.recycle()
                if (ink) assertTrue("E-ink still has a colored download thumbnail: $pixels",chroma <= 2)
                else assertTrue("Normal thumbnail must retain its color: $pixels",chroma > 180)
            }
        } finally { withContext(Dispatchers.Main) { app.downloads.delete(task); app.downloadsOpen = false } }
    }
    @Test fun offSwitchRetainsItsTrackInEveryStyleAndTheme() = runBlocking<Unit> {
        var checked by mutableStateOf(false)
        withContext(Dispatchers.Main) { activity.setContent {
            VeilTheme(app.prefs.theme == 2,app.prefs.interfaceStyle,app.prefs.eink,.1f) {
                NativeStylePage { Box(Modifier.fillMaxSize().padding(48.dp)) {
                    GlassSurface(Modifier.fillMaxWidth().padding(top = 48.dp)) {
                        Box(Modifier.padding(24.dp)) { VeilSwitch(checked,{checked=it},Modifier.semantics { contentDescription="fixture-switch" }) }
                    }
                } }
            }
        } }
        val failures = mutableListOf<String>()
        for (kind in 0..2) for (dark in listOf(false,true)) {
            withContext(Dispatchers.Main) {
                app.prefs.theme = if (dark) 2 else 1; app.prefs.interfaceStyle = if (kind == 1) 1 else 0; app.prefs.eink = kind == 2
                checked = false
            }
            delay(300)
            val rect = bounds("fixture-switch")
            val bitmap = screenshot("switch-$kind-$dark")
            val density = activity.resources.displayMetrics.density
            val background = bitmap.getPixel(rect.right+(8*density).toInt(),rect.centerY())
            val ys = (rect.centerY()-16*density).toInt()..(rect.centerY()+16*density).toInt()
            val x = rect.left+(rect.width()*.78f).toInt()
            val maxDifference = ys.maxOf { y ->
                val pixel = bitmap.getPixel(x,y)
                abs(PixelColor.red(pixel)-PixelColor.red(background))+abs(PixelColor.green(pixel)-PixelColor.green(background))+abs(PixelColor.blue(pixel)-PixelColor.blue(background))
            }
            bitmap.recycle()
            if (maxDifference < 120) failures += "style=$kind dark=$dark rail contrast=$maxDifference"
            var action = requireNotNull(node("fixture-switch"))
            while (!action.isClickable) action = requireNotNull(action.parent)
            assertTrue(action.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            withTimeout(2000) { while (!checked) delay(25) }
            assertTrue(rect.height() >= 48*density-1)
        }
        assertTrue("Off-state switch track disappeared: $failures",failures.isEmpty())
    }
    @Test fun mediaWindowConvertsSyntheticTextureFramesToGrayAndRestoresColor() = runBlocking<Unit> {
        // Generated swatches in a standalone fixture window, never protected resource previews.
        var painted by mutableStateOf(false)
        withContext(Dispatchers.Main) { activity.setContent {
            VeilTheme(false,0,app.prefs.eink,binary = app.prefs.einkBinary) {
                Dialog({},properties = DialogProperties(usePlatformDefaultWidth=false)) {
                    StyleDialogWindow(grayscaleMedia = true)
                    Box(Modifier.size(240.dp).semantics { contentDescription="fixture-frames" }) {
                    AndroidView(factory = { context -> TextureView(context).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(texture: SurfaceTexture,width: Int,height: Int) {
                                val surface = Surface(texture)
                                try {
                                    val canvas = surface.lockCanvas(null)
                                    val paint = android.graphics.Paint()
                                    for ((index,color) in listOf(PixelColor.RED,PixelColor.GREEN,PixelColor.BLUE).withIndex()) {
                                        paint.color = color; canvas.drawRect(index*width/3f,0f,(index+1)*width/3f,height.toFloat(),paint)
                                    }
                                    surface.unlockCanvasAndPost(canvas); painted = true
                                } finally { surface.release() }
                            }
                            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture,width: Int,height: Int) {}
                            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true
                            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                        }
                    } },modifier = Modifier.fillMaxSize())
                    }
                }
            }
        } }
        assertTrue("Synthetic frame producer did not attach",withTimeoutOrNull(10000) { while (!painted) delay(50); true } == true)
        for ((name,ink,binary) in listOf(Triple("color",false,false),Triple("gray",true,false),Triple("binary",true,true),Triple("restored",false,false))) {
            withContext(Dispatchers.Main) { app.prefs.eink = ink; app.prefs.einkBinary = binary }
            val rect = bounds("fixture-frames")
            val bitmap = screenshot("frames-$name")
            val samples = (0..2).map { bitmap.getPixel(rect.left+((it+.5f)*rect.width()/3).toInt(),rect.centerY()) }
            bitmap.recycle()
            val chroma = samples.maxOf { maxOf(PixelColor.red(it),PixelColor.green(it),PixelColor.blue(it))-minOf(PixelColor.red(it),PixelColor.green(it),PixelColor.blue(it)) }
            if (ink) assertTrue("E-ink $name still renders colored video frames: $samples",chroma <= 2)
            else assertTrue("Normal media must restore color: $samples",chroma > 200)
            if (name == "gray") assertTrue("Gray video must preserve tonal detail",samples.map(PixelColor::red).distinct().size == 3)
        }
    }
}
