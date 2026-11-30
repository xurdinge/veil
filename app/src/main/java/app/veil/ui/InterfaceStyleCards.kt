package app.veil.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.veil.AppState
import app.veil.R
import app.veil.core.tr
import app.veil.ui.theme.*

@Composable internal fun InterfaceStyleCards(app: AppState) {
    val c = C.c
    Column(Modifier.fillMaxWidth().settingTarget(tr(R.string.appearance_style)).padding(horizontal = D.s4)) {
        Text(tr(R.string.appearance_style),style = T.body,color = c.text,
            modifier = Modifier.padding(horizontal = D.s4,vertical = D.s3))
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            val minimumCardWidth = 152.dp*LocalDensity.current.fontScale.coerceAtLeast(1f)
            if (maxWidth < minimumCardWidth*2+D.s3) {
                Column(verticalArrangement = Arrangement.spacedBy(D.s3)) {
                    repeat(2) { StyleCard(app,it,Modifier.fillMaxWidth()) }
                }
            } else Row(horizontalArrangement = Arrangement.spacedBy(D.s3)) {
                repeat(2) { StyleCard(app,it,Modifier.weight(1f)) }
            }
        }
    }
}

@Composable private fun StyleCard(app: AppState,index: Int,modifier: Modifier) {
    val c = C.c
    val selected = app.prefs.interfaceStyle.coerceIn(0,1) == index
    val shape = RoundedCornerShape(S.card)
    Column(modifier.styleSurface(shape = shape,outline = false,elevation = 0.dp)
        .border(if (selected) 2.dp else 1.dp,if (selected) c.accent else c.line,shape)
        .selectable(selected,role = Role.RadioButton,onClick = { app.prefs.interfaceStyle = index; app.applyAppearance() })
        .padding(D.s2)) {
        StylePreview(index,Modifier.fillMaxWidth().height(144.dp).clip(RoundedCornerShape(12.dp)))
        Row(Modifier.fillMaxWidth().heightIn(min = D.touch).padding(horizontal = D.s2),verticalAlignment = Alignment.CenterVertically) {
            Text(tr(if (index == 0) R.string.appearance_classic else R.string.appearance_glass),
                style = T.bodyStrong,color = if (selected) c.accent else c.text,modifier = Modifier.weight(1f))
            if (selected) Icon(Icons.Rounded.Check,null,tint = c.accent,modifier = Modifier.size(20.dp))
        }
    }
}

/** Decorative browser samples use the same palettes and geometry as the actual styles. */
@Composable private fun StylePreview(index: Int,modifier: Modifier) {
    val style = resolveStyle(C.c.isDark,index,S.current.eink,.8f)
    val c = style.colors
    val glass = index == 1
    Canvas(modifier.background(c.bg)) {
        val w = size.width; val h = size.height
        val unit = minOf(w/180f,h/144f)
        fun rect(color: Color,x: Float,y: Float,width: Float,height: Float,radius: Float) =
            drawRoundRect(color,Offset(x,y),Size(width,height),CornerRadius(radius,radius))
        if (glass) drawRect(Brush.linearGradient(listOf(c.bg,c.accent.copy(alpha = .20f),c.bg)))
        val margin = 12*unit
        val barY = h*.18f
        rect(c.surface.copy(alpha = if (glass) .78f else 1f),margin,barY,w-2*margin,26*unit,if (glass) 13*unit else 8*unit)
        drawCircle(c.textDim,4*unit,Offset(margin+12*unit,barY+13*unit),style = Stroke(1.5f*unit))
        drawLine(c.textDim,Offset(margin+15*unit,barY+16*unit),Offset(margin+18*unit,barY+19*unit),1.5f*unit)
        rect(c.line,margin+28*unit,barY+11*unit,w*.35f,4*unit,2*unit)
        repeat(3) { column ->
            val x = margin+(w-2*margin)*(column+.5f)/3
            if (glass) drawCircle(c.accent.copy(alpha = .10f),17*unit,Offset(x,h*.59f+unit))
            drawCircle(c.surface.copy(alpha = if (glass) .85f else 1f),15*unit,Offset(x,h*.59f))
            drawCircle(if (column == 1) c.accent else c.textDim,4*unit,Offset(x,h*.59f))
            rect(c.line,x-10*unit,h*.75f,20*unit,3*unit,1.5f*unit)
        }
        val chromeX = if (glass) margin else 0f
        val chromeWidth = w-2*chromeX
        val chromeY = h-30*unit
        rect(c.surface.copy(alpha = if (glass) .88f else 1f),chromeX,chromeY,chromeWidth,26*unit,if (glass) 13*unit else 0f)
        if (!glass) drawLine(c.line,Offset(0f,chromeY),Offset(w,chromeY),unit)
        rect(c.pill,chromeX+8*unit,chromeY+8*unit,chromeWidth*.45f,10*unit,5*unit)
        repeat(3) { drawCircle(c.textDim,2*unit,Offset(chromeX+chromeWidth*(.67f+it*.10f),chromeY+13*unit)) }
    }
}
