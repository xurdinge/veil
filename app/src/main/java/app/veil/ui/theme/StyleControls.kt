package app.veil.ui.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp

/** Shared native controls retain Material's classic geometry and accessibility contracts. */
@Composable fun VeilSwitch(checked: Boolean,onCheckedChange: ((Boolean) -> Unit)?,modifier: Modifier = Modifier,
    enabled: Boolean = true,colors: SwitchColors = SwitchDefaults.colors()) {
    val style = S.current
    val control = modifier.size(52.dp,D.touch).then(if (onCheckedChange != null) Modifier.toggleable(checked,enabled,Role.Switch,onValueChange = onCheckedChange)
        else Modifier.semantics { toggleableState = ToggleableState(checked); role = Role.Switch }).alpha(if (enabled || style.binary) 1f else .5f)
    if (!style.material.glass && !style.eink) {
        Box(control,contentAlignment = Alignment.Center) { Switch(checked,null,enabled = enabled,
            colors = colors.copy(uncheckedBorderColor = C.c.textDim)) }
        return
    }
    val target = if (checked) 1f else 0f
    val position = if (style.motion.reduced) target else animateFloatAsState(target,style.motion.springSpec()).value
    Box(control,contentAlignment = Alignment.Center) {
        // A control's off-state track needs a fixed fill; glass cards intentionally replace their fill.
        Box(Modifier.size(52.dp,32.dp).background(if (checked) style.controls.switchColor else if (style.material.glass) C.c.line else C.c.pill,CircleShape)
            .then(if (style.eink && !checked) Modifier.border(S.stroke,C.c.text,CircleShape) else Modifier)) {
            Box(Modifier.align(Alignment.CenterStart).offset(x = (2+20*position).dp).size(28.dp)
                .background(if (style.eink) { if (checked) C.c.onAccent else C.c.text } else Color.White,CircleShape)
                // White on the light track and card is nearly invisible; #8E8E93 keeps 3:1 to both.
                .then(if (style.material.glass && !C.c.isDark) Modifier.border(1.dp,GlassStyle.thumbOutline,CircleShape) else Modifier))
        }
    }
}

@Composable fun VeilCheckbox(checked: Boolean,onCheckedChange: ((Boolean) -> Unit)?,modifier: Modifier = Modifier,
    enabled: Boolean = true,colors: CheckboxColors = CheckboxDefaults.colors()) {
    val style = S.current
    if (!style.material.glass && !style.eink) { Checkbox(checked,onCheckedChange,modifier,enabled,colors = colors); return }
    Box(modifier.size(D.touch).then(if (onCheckedChange != null) Modifier.toggleable(checked,enabled,Role.Checkbox,onValueChange = onCheckedChange)
        else Modifier.semantics { toggleableState = ToggleableState(checked); role = Role.Checkbox }).alpha(if (enabled || style.binary) 1f else .5f),contentAlignment = Alignment.Center) {
        Box(Modifier.size(22.dp).background(C.c.pill,CircleShape).border(if (style.eink) S.stroke else 1.dp,C.c.textDim,CircleShape)
            .then(if (checked) Modifier.background(C.c.accent,CircleShape) else Modifier),contentAlignment = Alignment.Center) {
            if (checked) Icon(Icons.Rounded.Check,null,tint = C.c.onAccent,modifier = Modifier.size(18.dp))
        }
    }
}

@Composable fun VeilRadioButton(selected: Boolean,onClick: (() -> Unit)?,modifier: Modifier = Modifier,
    enabled: Boolean = true,colors: RadioButtonColors = RadioButtonDefaults.colors()) {
    val style = S.current
    if (!style.material.glass && !style.eink) { RadioButton(selected,onClick,modifier,enabled,colors = colors); return }
    Box(modifier.size(D.touch).then(if (onClick != null) Modifier.selectable(selected,enabled,Role.RadioButton,onClick = onClick)
        else Modifier.semantics { this.selected = selected; role = Role.RadioButton }).alpha(if (enabled || style.binary) 1f else .5f),contentAlignment = Alignment.Center) {
        Box(Modifier.size(20.dp).background(Color.Transparent,CircleShape)
            .border(if (style.eink) S.stroke else 1.dp,if (selected) C.c.accent else C.c.textDim,CircleShape),contentAlignment = Alignment.Center) {
            if (selected) Box(Modifier.size(12.dp).background(C.c.accent,CircleShape))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun VeilSlider(value: Float,onValueChange: (Float) -> Unit,modifier: Modifier = Modifier,
    enabled: Boolean = true,valueRange: ClosedFloatingPointRange<Float> = 0f..1f,steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null) {
    val style = S.current
    val source = remember { MutableInteractionSource() }
    if (!style.material.glass && !style.eink) {
        Slider(value,onValueChange,modifier.heightIn(min = D.touch),enabled,onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,steps = steps,interactionSource = source,
            thumb = { Box(Modifier.height(D.touch),contentAlignment = Alignment.Center) { SliderDefaults.Thumb(source,enabled = enabled) } })
        return
    }
    val colors = SliderDefaults.colors(thumbColor = if (style.eink) C.c.bg else Color.White,
        activeTrackColor = C.c.accent,inactiveTrackColor = if (style.eink) C.c.textDim else C.c.textDim.copy(alpha = .18f),
        activeTickColor = C.c.onAccent,inactiveTickColor = C.c.textDim)
    Slider(value,onValueChange,modifier.heightIn(min = D.touch),enabled,onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,steps = steps,colors = colors,interactionSource = source,
        thumb = { Box(Modifier.height(D.touch),contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).then(if (style.material.glass) Modifier.shadow(2.dp,CircleShape) else Modifier)
            .background(if (style.eink) C.c.bg else Color.White,CircleShape)
            .then(if (style.eink) Modifier.border(S.stroke,C.c.text,CircleShape) else Modifier)) } },
        track = { SliderDefaults.Track(it,Modifier.height(8.dp),colors = colors,thumbTrackGapSize = 0.dp,drawStopIndicator = null) })
}
