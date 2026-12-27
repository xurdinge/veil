package app.veil.ui

import app.veil.R
import app.veil.core.tr
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.veil.scan.ScanDecoder
import app.veil.scan.ScanImage
import app.veil.scan.TextRecognition
import app.veil.ui.theme.S
import app.veil.ui.theme.ScanStyle
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal fun interface ScanPhotoCapture { fun takePhoto() }

/** QR analysis or an explicit in-memory photograph; neither mode writes images to disk. */
@Composable
internal fun ScanCamera(
    modifier: Modifier,
    onCamera: (Camera?) -> Unit,
    onResult: (ScanImage) -> Unit,
    onError: (String) -> Unit,
    onPhoto: ((Bitmap) -> Unit)? = null,
    onPhotoReady: (ScanPhotoCapture?) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val ready = rememberUpdatedState(onCamera)
    val result = rememberUpdatedState(onResult)
    val failure = rememberUpdatedState(onError)
    val photo = rememberUpdatedState(onPhoto)
    val photoReady = rememberUpdatedState(onPhotoReady)
    val photoMode=onPhoto!=null
    val view = remember { PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    } }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusToken by remember { mutableIntStateOf(0) }
    val reducedMotion = S.current.motion.reduced
    val focusScale = remember { Animatable(1f) }
    LaunchedEffect(focusToken) {
        if (focusToken == 0) return@LaunchedEffect
        if (reducedMotion) {
            focusScale.snapTo(1f)
            delay(450)
        } else {
            focusScale.snapTo(1.25f)
            focusScale.animateTo(1f, tween(180))
            delay(650)
        }
        focusPoint = null
    }
    Box(modifier) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        focusPoint?.let { point ->
            Canvas(Modifier.fillMaxSize()) {
                val radius = 28.dp.toPx() * focusScale.value
                drawCircle(Color.Black.copy(alpha = 0.4f), radius = radius, center = point, style = Stroke(3.dp.toPx()))
                drawCircle(ScanStyle.foreground, radius = radius, center = point, style = Stroke(1.5.dp.toPx()))
            }
        }
    }

    DisposableEffect(view, lifecycle,photoMode) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        val running = AtomicBoolean(false)
        val generation = AtomicInteger(0)
        var provider: ProcessCameraProvider? = null
        var camera: Camera? = null
        var disposed = false
        var lastFrame = 0L
        var takingPhoto=false
        val decoder by lazy { ScanDecoder() }
        val resolution=ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(android.util.Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
        ).build()
        val preview = Preview.Builder().setResolutionSelector(resolution).build().apply { surfaceProvider = view.surfaceProvider }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(resolution)
            .build()
        val capture=ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(android.util.Size(3264,2448),ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
            ).build()).build()

        fun stop() {
            running.set(false)
            generation.incrementAndGet()
            camera?.cameraControl?.enableTorch(false)
            provider?.unbind(preview, analysis,capture)
            camera = null
            ready.value(null)
            photoReady.value(null)
            takingPhoto=false
        }

        fun focus(x: Float, y: Float) {
            if (view.width == 0 || view.height == 0) return
            val point = view.meteringPointFactory.createPoint(x, y)
            camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point)
                .setAutoCancelDuration(3, TimeUnit.SECONDS).build())
        }

        fun takePhoto(){
            if(disposed||!running.get()||takingPhoto)return
            takingPhoto=true
            val epoch=generation.get()
            capture.takePicture(executor,object:ImageCapture.OnImageCapturedCallback(){
                override fun onCaptureSuccess(image:ImageProxy){
                    var bitmap:Bitmap?=null
                    try{
                        val raw=image.toBitmap()
                        val rotation=image.imageInfo.rotationDegrees
                        val rotated=if(rotation==0)raw else Bitmap.createBitmap(raw,0,0,raw.width,raw.height,
                            Matrix().apply{postRotate(rotation.toFloat())},true).also{if(it!==raw)raw.recycle()}
                        bitmap=TextRecognition.bounded(rotated)
                        val captured=checkNotNull(bitmap);bitmap=null
                        main.execute{
                            if(!disposed&&epoch==generation.get()&&running.get()){
                                takingPhoto=false
                                photo.value?.invoke(captured)?:captured.recycle()
                            }else captured.recycle()
                        }
                    }catch(_:Exception){main.execute{if(!disposed&&epoch==generation.get()){
                        takingPhoto=false;failure.value(tr(R.string.scan_translation_capture_failed))
                    }}}
                    finally{bitmap?.recycle();image.close()}
                }
                override fun onError(exception:ImageCaptureException){main.execute{if(!disposed&&epoch==generation.get()){
                    takingPhoto=false;failure.value(tr(R.string.scan_translation_capture_failed))
                }}}
            })
        }

        if(!photoMode)analysis.setAnalyzer(executor) { frame ->
            val epoch = generation.get()
            var bitmap: Bitmap? = null
            try {
                val now = SystemClock.elapsedRealtime()
                if (!running.get() || now - lastFrame < 200) return@setAnalyzer
                lastFrame = now
                val raw = frame.toBitmap()
                val rotation = frame.imageInfo.rotationDegrees
                bitmap = if (rotation == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height,
                    Matrix().apply { postRotate(rotation.toFloat()) }, true).also { if (it !== raw) raw.recycle() }
                val codes = decoder.read(bitmap)
                if (codes.isNotEmpty()) {
                    val captured = ScanImage(bitmap, codes)
                    bitmap = null
                    main.execute {
                        if (!disposed && epoch == generation.get() && running.compareAndSet(true, false)) {
                            stop()
                            result.value(captured)
                        } else captured.bitmap.recycle()
                    }
                }
            } catch (_: Exception) {
                // A frame can disappear during pause/unbind; the next frame can still be decoded.
            } finally {
                bitmap?.recycle()
                frame.close()
            }
        }

        fun start() {
            val p = provider ?: return
            if (disposed || !lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || running.get()) return
            try {
                val selector = when {
                    p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    else -> error("no camera")
                }
                camera = if(photoMode)p.bindToLifecycle(lifecycle,selector,preview,capture) else p.bindToLifecycle(lifecycle, selector, preview, analysis)
                generation.incrementAndGet()
                running.set(true)
                ready.value(camera)
                if(photoMode)photoReady.value(ScanPhotoCapture(::takePhoto))
                view.post { if (running.get()) focus(view.width / 2f, view.height / 2f) }
            } catch (_: Exception) {
                stop()
                failure.value(tr(R.string.ui_camera_unavailable_you_can_still_scan_a_photo))
            }
        }

        val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val c = camera ?: return false
                val state = c.cameraInfo.zoomState.value ?: return false
                c.cameraControl.setZoomRatio((state.zoomRatio * detector.scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio))
                return true
            }
        })
        var pinching = false
        var focusX: Float? = null
        var focusY: Float? = null
        view.contentDescription = tr(R.string.ui_camera_preview_pinch_to_zoom_tap_to_focus)
        view.setOnClickListener {
            val fx = focusX ?: (view.width / 2f)
            val fy = focusY ?: (view.height / 2f)
            focus(fx, fy)
            if (focusX != null && focusY != null) {
                focusPoint = Offset(fx, fy)
                focusToken++
            }
            focusX = null
            focusY = null
        }
        view.setOnTouchListener { touched, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) pinching = false
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) pinching = true
            scale.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP && !pinching) {
                focusX = event.x
                focusY = event.y
                touched.performClick()
            }
            true
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> start()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stop()
                else -> Unit
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        future.addListener({
            if (!disposed) try { provider = future.get(); start() }
            catch (_: Exception) { failure.value(tr(R.string.ui_camera_unavailable_you_can_still_scan_a_photo)) }
        }, main)
        onDispose {
            disposed = true
            lifecycle.lifecycle.removeObserver(observer)
            stop()
            analysis.clearAnalyzer()
            view.setOnTouchListener(null)
            view.setOnClickListener(null)
            executor.shutdown()
        }
    }
}
