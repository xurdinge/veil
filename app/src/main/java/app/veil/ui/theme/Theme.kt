package app.veil.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Every size in the UI comes from here. Base grid is 4dp; spacing only uses 8/12/16/24.
 * Keeping all components on these values is what keeps edges and baselines aligned.
 */
object D {
    val s1 = 4.dp
    val s2 = 8.dp
    val s3 = 12.dp
    val s4 = 16.dp
    val s6 = 24.dp

    val touch = 48.dp      // minimum touch target
    val icon = 24.dp       // all icons
    val bar = 56.dp        // bottom bar / top bars / list rows
    val pill = 40.dp       // address pill height (centred in the 56dp bar)
    val tile = 48.dp       // letter tiles on home and in lists
    val radiusS = 12.dp
    val radiusL = 20.dp
    val hairline = 1.dp
    val scanFrame = 360.dp
    val scanCorner = 16.dp
}

/** Camera overlays stay legible over the preview in both application themes. */
object ScanStyle {
    val background = Color.Black
    val foreground = Color.White
    val scrim: Color @Composable get() = if (S.current.eink) Color.Black else Color.Black.copy(alpha = 0.4f)
    val chromeShade = Color.Black.copy(alpha = 0.45f)
    val control: Color @Composable get() = if (S.current.eink) Color(0xFF404040) else if (S.current.material.glass) Color(0xD91C1C1E) else Color.White.copy(alpha = 0.16f)
    val activeControl: Color @Composable get() = if (S.current.eink || S.current.material.glass) Color.White else Color.White.copy(alpha = 0.9f)
    val onActiveControl = Color.Black
    val message: Color @Composable get() = if (S.current.eink) Color.Black else Color.Black.copy(alpha = 0.6f)
    val frame: Color @Composable get() = if (S.current.eink) Color.White else Color.White.copy(alpha = 0.35f)
}

/** Small visuals retain the same 48dp touch targets as the rest of the app. */
object PlayerStyle {
    val accent: Color @Composable get() = if (S.current.eink) Color.White else C.c.accent
    val panel: Color @Composable get() = if (S.current.eink) Color.Black else if (S.current.material.glass) Color(0xD91C1C1E) else Color(0xEB17181B)
    val inactiveTrack: Color @Composable get() = if (S.current.eink) Color(0xFF404040) else Color.White.copy(alpha = .22f)
    val bufferedTrack: Color @Composable get() = if (S.current.eink) Color(0xFFC0C0C0) else Color.White.copy(alpha = .42f)
    val foreground = Color.White
    val icon = 20.dp
    val track = 2.dp
    val activeTrack = 3.dp
    val thumb = 8.dp
    val activeThumb = 12.dp
}

@Immutable
data class VeilColors(
    val bg: Color,
    val surface: Color,
    val pill: Color,
    val text: Color,
    val textDim: Color,
    val line: Color,
    val accent: Color,
    val onAccent: Color,
    val danger: Color,
    val isDark: Boolean,
)

internal val Light = VeilColors(
    bg = Color(0xFFF7F7F8),
    surface = Color(0xFFFFFFFF),
    pill = Color(0xFFECEDF0),
    text = Color(0xFF16171A),
    textDim = Color(0xFF6B6F76),
    line = Color(0xFFE3E4E7),
    accent = Color(0xFF4F5BD5),
    onAccent = Color(0xFFFFFFFF),
    danger = Color(0xFFD14343),
    isDark = false,
)

internal val Dark = VeilColors(
    bg = Color(0xFF0E0F11),
    surface = Color(0xFF17181B),
    pill = Color(0xFF232428),
    text = Color(0xFFEDEEF0),
    textDim = Color(0xFF9A9DA4),
    line = Color(0xFF2A2B30),
    accent = Color(0xFF8C95FF),
    onAccent = Color(0xFF0E0F11),
    danger = Color(0xFFFF7A7A),
    isDark = true,
)

/** Three sizes only: 17 (titles), 15 (body), 13 (captions). */
object T {
    val title: TextStyle @Composable get() = S.current.type.title
    val body: TextStyle @Composable get() = S.current.type.body
    val bodyStrong: TextStyle @Composable get() = S.current.type.bodyStrong
    val caption: TextStyle @Composable get() = S.current.type.caption
    val large: TextStyle @Composable get() = S.current.type.large
}

val LocalColors = staticCompositionLocalOf { Light }

object C {
    val c: VeilColors @Composable get() = LocalColors.current
}

/** theme: 0 = follow system, 1 = light, 2 = dark */
@Composable
fun isDark(theme: Int): Boolean = when (theme) {
    1 -> false
    2 -> true
    else -> isSystemInDarkTheme()
}

@Composable
fun VeilTheme(dark: Boolean, style: Int = 0, eink: Boolean = false, tint: Float = 0.75f, binary: Boolean = false, grayscaleMedia: Boolean = false, content: @Composable () -> Unit) {
    val appearance = resolveStyle(dark,style,eink,tint,binary)
    val colors = appearance.colors
    val baseScheme: ColorScheme = if (dark) {
        darkColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent,
            background = colors.bg, onBackground = colors.text,
            surface = colors.surface, onSurface = colors.text,
            surfaceVariant = colors.pill, onSurfaceVariant = colors.textDim,
            surfaceContainerHigh = colors.surface, surfaceContainerHighest = colors.pill,
            surfaceContainerLow = colors.surface, surfaceContainer = colors.surface,
            outline = colors.line, outlineVariant = colors.line, error = colors.danger,
        )
    } else {
        lightColorScheme(
            primary = colors.accent, onPrimary = colors.onAccent,
            background = colors.bg, onBackground = colors.text,
            surface = colors.surface, onSurface = colors.text,
            surfaceVariant = colors.pill, onSurfaceVariant = colors.textDim,
            surfaceContainerHigh = colors.surface, surfaceContainerHighest = colors.pill,
            surfaceContainerLow = colors.surface, surfaceContainer = colors.surface,
            outline = colors.line, outlineVariant = colors.line, error = colors.danger,
        )
    }
    val scheme = if (appearance.eink || appearance.material.glass) baseScheme.copy(
        primaryContainer = colors.pill,onPrimaryContainer = colors.text,
        secondary = colors.accent,onSecondary = colors.onAccent,secondaryContainer = colors.pill,onSecondaryContainer = colors.text,
        tertiary = colors.accent,onTertiary = colors.onAccent,tertiaryContainer = colors.pill,onTertiaryContainer = colors.text,
        errorContainer = colors.pill,onErrorContainer = colors.danger,surfaceTint = colors.accent,
        inverseSurface = colors.text,inverseOnSurface = colors.bg,inversePrimary = colors.bg,
    ) else baseScheme
    val type = appearance.type
    val typography = Typography(
        titleMedium = type.title, bodyLarge = type.body, bodyMedium = type.body,
        labelLarge = type.bodyStrong, bodySmall = type.caption, labelMedium = type.caption,
    )
    CompositionLocalProvider(LocalColors provides colors,LocalVeilStyle provides appearance) {
        MaterialTheme(colorScheme = scheme, typography = typography) { StyleEffects(appearance) { BinaryWindow(grayscaleMedia); content() } }
    }
}
