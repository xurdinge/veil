package app.veil.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.veil.browser.ResourceKind
import app.veil.ui.theme.styleSurface
import app.veil.ui.theme.C
import app.veil.ui.theme.styleBorder
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.T
import app.veil.ui.theme.selectionTextColor
import java.util.Locale

fun resourceIcon(kind: ResourceKind): ImageVector = when (kind) {
    ResourceKind.VIDEO -> Icons.Rounded.PlayArrow
    ResourceKind.AUDIO -> Icons.Rounded.VolumeUp
    ResourceKind.IMAGE -> Icons.Rounded.Image
    ResourceKind.SUBTITLE -> Icons.Rounded.ClosedCaption
    ResourceKind.OTHER -> Icons.Rounded.Description
}

@Composable
fun ResourceTile(kind: ResourceKind) {
    Box(Modifier.size(40.dp).styleSurface(C.c.pill,outline = S.current.eink), contentAlignment = Alignment.Center) {
        Icon(resourceIcon(kind), null, tint = C.c.textDim, modifier = Modifier.size(D.icon))
    }
}

/** A low capsule with a full-height touch target, shared by the two download lists. */
@Composable
internal fun DownloadFilter(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = C.c
    val visibility = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) visibility.bringIntoView() }
    Box(Modifier.heightIn(min = D.touch).bringIntoViewRequester(visibility).clip(CircleShape).semantics { this.selected = selected }
        .clickable(role = Role.Tab,onClick = onClick),contentAlignment = Alignment.Center) {
        Box(Modifier.heightIn(min = D.s4*2)
            .styleSurface(if (selected) c.accent.copy(alpha = 0.12f) else c.pill,CircleShape,
                selected = selected,outline = S.current.eink)
            .padding(horizontal = D.s3,vertical = D.s1),contentAlignment = Alignment.Center) {
            Text(label,style = if (selected) T.caption.copy(fontWeight = FontWeight.Medium) else T.caption,
                color = selectionTextColor(selected),maxLines = 1)
        }
    }
}

fun fileSize(bytes: Long): String = when {
    bytes < 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0)
}
fun mediaTime(millis: Long): String {
    val s = (millis / 1000).coerceAtLeast(0)
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}
