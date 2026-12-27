package app.veil.browser

import android.content.Context
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.os.Build
import android.view.View
import org.mozilla.geckoview.GeckoView

/** Promote once per view: replacing an attached texture with a SurfaceView loses its paint. */
class VeilGeckoView(context: Context) : GeckoView(context) {
    private var offeredSession: org.mozilla.geckoview.GeckoSession? = null

    init {
        setAutofillEnabled(false)
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }

    fun allowSystemAutofill(allow: Boolean) {
        if (autofillEnabled == allow) return
        if (!allow) {
            offeredSession = null
            runCatching { context.getSystemService(android.view.autofill.AutofillManager::class.java)?.cancel() }
        }
        importantForAutofill = if (allow) IMPORTANT_FOR_AUTOFILL_YES else IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setAutofillEnabled(allow)
    }

    // GeckoView's delegate flag alone does not block explicit Android structure requests.
    override fun onProvideAutofillVirtualStructure(structure: android.view.ViewStructure, flags: Int) {
        if (!autofillEnabled || session == null) return
        offeredSession = session
        super.onProvideAutofillVirtualStructure(structure,flags)
    }

    override fun autofill(values: android.util.SparseArray<android.view.autofill.AutofillValue>) {
        if (autofillEnabled && session != null && offeredSession === session) super.autofill(values)
    }

    private var usingTexture = false
    private var highContrast = false
    fun setInkDisplay(contrast: Boolean,twoColors: Boolean) {
        if ((contrast || twoColors) && !usingTexture) {
            usingTexture = true
            setViewBackend(BACKEND_TEXTURE_VIEW)
        }
        if (contrast == highContrast) return
        highContrast = contrast
        val filter = if (contrast) ColorMatrixColorFilter(ColorMatrix().apply {
            setSaturation(0f)
            postConcat(ColorMatrix(floatArrayOf(
                1.2f,0f,0f,0f,-25.5f,
                0f,1.2f,0f,0f,-25.5f,
                0f,0f,1.2f,0f,-25.5f,
                0f,0f,0f,1f,0f,
            )))
        }) else null
        if (Build.VERSION.SDK_INT >= 31) setRenderEffect(filter?.let(RenderEffect::createColorFilterEffect))
        else setLayerType(if (contrast) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE,filter?.let { Paint().apply { colorFilter = it } })
    }
}
