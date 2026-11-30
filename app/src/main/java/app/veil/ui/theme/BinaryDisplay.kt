package app.veil.ui.theme

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView

/** Quantizes the final GPU layer, including text antialiasing; no pixels leave the renderer. */
internal object BinaryDisplay {
    val supported get() = Build.VERSION.SDK_INT >= 31
    @RequiresApi(33)
    private fun effect(): RenderEffect = RenderEffect.createRuntimeShaderEffect(RuntimeShader("""
        uniform shader content;
        half4 main(float2 position) {
            half4 color = content.eval(position);
            if (color.a < 0.5) return half4(0.0);
            float luminance = dot(float3(color.rgb / color.a), float3(0.299, 0.587, 0.114));
            float value = step(0.5, luminance);
            return half4(value, value, value, 1.0);
        }
    """.trimIndent()),"content")

    // The input layer is RGBA8888. Separate adjacent luminance levels before clamping.
    internal fun legacyFilter() = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        153088f,300544f,58368f,0f,-65280256f,
        153088f,300544f,58368f,0f,-65280256f,
        153088f,300544f,58368f,0f,-65280256f,
        0f,0f,0f,512f,-65280f,
    )))

    fun attach(view: View): () -> Unit {
        if (Build.VERSION.SDK_INT >= 33) {
            view.setRenderEffect(effect())
            return { view.setRenderEffect(null) }
        }
        return attachLegacy(view)
    }
    internal fun attachGrayscale(view: View): () -> Unit {
        val filter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        if (Build.VERSION.SDK_INT >= 31) {
            view.setRenderEffect(RenderEffect.createColorFilterEffect(filter))
            return { view.setRenderEffect(null) }
        }
        val previousLayer = view.layerType
        view.setLayerType(View.LAYER_TYPE_HARDWARE,Paint().apply { colorFilter = filter })
        return { view.setLayerType(previousLayer,null) }
    }
    internal fun attachLegacy(view: View): () -> Unit {
        if (Build.VERSION.SDK_INT >= 31) {
            view.setRenderEffect(RenderEffect.createColorFilterEffect(legacyFilter()))
            return { view.setRenderEffect(null) }
        }
        return {}
    }
}

/** Dialogs and popups have separate roots and must opt in at their own window boundary. */
@Composable fun BinaryWindow(grayscaleMedia: Boolean = false) {
    val root = LocalView.current.rootView
    // Veil renders both palettes itself; OEM Force Dark must not invert glass fills only.
    SideEffect { if (Build.VERSION.SDK_INT >= 29) root.isForceDarkAllowed = false }
    val enabled = S.current.binary
    val grayscale = grayscaleMedia && S.current.eink && !enabled
    DisposableEffect(root,enabled,grayscale) {
        val release = when { enabled -> BinaryDisplay.attach(root); grayscale -> BinaryDisplay.attachGrayscale(root); else -> ({}) }
        onDispose { release() }
    }
}
