package app.veil.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix

/** Display-only conversion: decoded originals and exported files retain their colors. */
@Composable internal fun einkImageFilter(): ColorFilter? {
    val grayscale = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
    return if (S.current.eink) grayscale else null
}
