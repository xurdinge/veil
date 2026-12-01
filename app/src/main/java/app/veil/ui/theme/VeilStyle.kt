package app.veil.ui.theme

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable data class VeilShapes(val card: Dp = 12.dp, val control: Dp = 20.dp, val panel: Dp = 20.dp, val stroke: Dp = 1.dp)
@Immutable data class VeilType(
    val title: TextStyle = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    val body: TextStyle = TextStyle(fontSize = 15.sp, lineHeight = 20.sp),
    val caption: TextStyle = TextStyle(fontSize = 13.sp, lineHeight = 16.sp),
    val large: TextStyle = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
) { val bodyStrong get() = body.copy(fontWeight = FontWeight.Medium) }
@Immutable data class VeilMaterial(val glass: Boolean = false, val tint: Float = 1f)
object GlassStyle {
    const val minimumTint = 10
    const val minimumWebTint = .96f
    const val minimumFallbackTint = .76f
    val thumbOutline = Color(0xFF8E8E93)
}
@Immutable data class VeilMotion(val reduced: Boolean = false,val pressScale: Float = 1f) {
    fun duration(ms: Int) = if (reduced) 0 else ms
    fun <T> springSpec(): androidx.compose.animation.core.SpringSpec<T> = androidx.compose.animation.core.spring(dampingRatio = .72f,stiffness = 700f)
}
@Immutable data class VeilControls(val switchColor: Color)
@Immutable data class VeilChrome(val floating: Boolean = false)
@Immutable data class VeilStyle(
    val colors: VeilColors, val shapes: VeilShapes, val type: VeilType,
    val material: VeilMaterial, val motion: VeilMotion, val controls: VeilControls,
    val chrome: VeilChrome, val eink: Boolean,
    val binary: Boolean = false,
)

internal fun resolveStyle(dark: Boolean, style: Int, eink: Boolean, tint: Float, binary: Boolean = false): VeilStyle {
    val glass = style == 1 && !eink
    val colors = when {
        eink -> {
            val bg = if (dark) Color.Black else Color.White
            val fg = if (dark) Color.White else Color.Black
            VeilColors(bg,bg,bg,fg,if (dark) Color(0xFFC0C0C0) else Color(0xFF404040),fg,fg,bg,fg,dark)
        }
        glass && dark -> VeilColors(Color.Black,Color(0xFF1C1C1E),Color(0xFF2C2C2E),Color.White,
            Color(0xFFB7B7BF),Color(0xFF48484A),Color(0xFF0A84FF),Color.White,Color(0xFFFF6961),true)
        glass -> VeilColors(Color(0xFFF2F2F7),Color.White,Color(0xFFE5E5EA),Color(0xFF1C1C1E),
            Color(0xFF636366),Color(0xFFC7C7CC),Color(0xFF007AFF),Color.White,Color(0xFFD03232),false)
        dark -> Dark
        else -> Light
    }
    val type = if (eink) VeilType().let { it.copy(title = it.title.copy(fontWeight = FontWeight.Bold),
        body = it.body.copy(fontWeight = FontWeight.Medium),caption = it.caption.copy(fontWeight = FontWeight.Medium)) } else VeilType()
    return VeilStyle(colors,if (glass) VeilShapes(24.dp,28.dp,28.dp) else VeilShapes(stroke = if (eink) 1.5.dp else 1.dp),
        type,VeilMaterial(glass,if (glass) tint.coerceIn(GlassStyle.minimumTint/100f,1f) else 1f),VeilMotion(eink,if (glass) .96f else 1f),
        VeilControls(if (glass) Color(0xFF34C759) else colors.accent),VeilChrome(glass),eink,eink && binary)
}

val LocalVeilStyle = staticCompositionLocalOf { resolveStyle(false,0,false,1f) }
object S {
    val current: VeilStyle @Composable get() = LocalVeilStyle.current
    val card: Dp @Composable get() = current.shapes.card
    val control: Dp @Composable get() = current.shapes.control
    val panel: Dp @Composable get() = current.shapes.panel
    val stroke: Dp @Composable get() = current.shapes.stroke
}
