package app.veil.ui

import app.veil.ui.theme.VeilSwitch as Switch

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import app.veil.ui.theme.styleSurface
import app.veil.ui.theme.C
import app.veil.ui.theme.S
import app.veil.ui.theme.D
import app.veil.ui.theme.T
import app.veil.ui.theme.styleBorder
import app.veil.ui.theme.GlassSurface

/** 48dp touch target with a 24dp icon. The only icon button used in the app. */
@Composable
fun IconBtn(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = C.c.text,
    size: Dp = D.touch,
    text: String? = null,
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val glass = S.current.material.glass
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .combinedClickable(enabled = enabled, onClick = {
                if (glass) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                onClick()
            }, onClickLabel = label),
        contentAlignment = Alignment.Center,
    ) {
        if (text == null) Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(D.icon).alpha(if (enabled || S.current.binary) 1f else 0.35f))
        else Text(text,style = T.bodyStrong,color = tint,modifier = Modifier.semantics { contentDescription = label })
    }
}

/** Square tile with the first letter of a site; avoids fetching favicons over the network. */
@Composable
fun LetterTile(text: String, size: Dp = D.tile, modifier: Modifier = Modifier) {
    val c = C.c
    val letter = text.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"
    if (S.current.material.glass) {
        GlassSurface(modifier.size(size),outline = false,elevation = 2.dp) {
            Text(letter,style = T.title,color = c.text,textAlign = TextAlign.Center,modifier = Modifier.align(Alignment.Center))
        }
        return
    }
    Box(
        modifier.size(size).styleSurface(c.pill,outline = S.current.eink),
        contentAlignment = Alignment.Center,
    ) {
        Text(letter, style = T.title, color = c.text, textAlign = TextAlign.Center)
    }
}

/** Standard list row: 56dp min height, 16dp side padding, optional caption and trailing slot. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    titleColor: Color = C.c.text,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    centered: Boolean = false,
) {
    val c = C.c
    Row(
        modifier
            .fillMaxWidth()
            .settingTarget(title)
            .heightIn(min = D.bar)
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick)
                } else Modifier,
            )
            // 4dp vertical padding: a 48dp switch then fits the same 56dp row as plain rows.
            .padding(horizontal = D.s4, vertical = D.s1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(D.s4))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(title, style = T.body, color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,modifier = Modifier.fillMaxWidth())
            if (caption != null) {
                Spacer(Modifier.height(2.dp))
                Text(caption, style = T.caption, color = c.textDim, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(D.s4))
            trailing()
        }
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, caption: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val c = C.c
    val track = S.current.controls.switchColor
    ListRow(title, caption = caption, titleColor = if (enabled) c.text else c.textDim,
        onClick = if (enabled) { { onChange(!checked) } } else null, trailing = {
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = title },
            colors = SwitchDefaults.colors(
                checkedThumbColor = if (S.current.material.glass) Color.White else c.onAccent, checkedTrackColor = track,
                uncheckedThumbColor = c.textDim, uncheckedTrackColor = c.pill, uncheckedBorderColor = c.line,
            ),
        )
    })
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text,
        style = T.caption,
        color = C.c.accent,
        modifier = Modifier.padding(start = D.s4, end = D.s4, top = D.s6, bottom = D.s2),
    )
}

@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(if (S.current.eink) S.stroke else D.hairline).background(C.c.line))
}

/**
 * Text field backed by a platform EditText so we can set IME_FLAG_NO_PERSONALIZED_LEARNING
 * (Compose does not expose it). Keyboards that honour the flag won't learn or upload what you type.
 */
@Composable
fun PrivateField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    kind: FieldKind = FieldKind.Text,
    imeAction: Int = EditorInfo.IME_ACTION_DONE,
    onAction: () -> Unit = {},
    autoFocus: Boolean = false,
    selectAll: Boolean = false,
    hideKeyboardOnAction: Boolean = true,
) {
    val c = C.c
    val change by rememberUpdatedState(onChange)
    val ink = S.current.eink
    val bodySize = T.body.fontSize.value
    val regularFont = remember { arrayOfNulls<android.graphics.Typeface>(1) }
    val action by rememberUpdatedState(onAction)
    val textColor = c.text.toArgb()
    val hintColor = c.textDim.toArgb()
    val accent = c.accent.toArgb()
    // Closing the screen that holds the field must also close the keyboard. The EditText is
    // already detached by then, so use the host window instead.
    val host = LocalView.current
    val focused = remember { booleanArrayOf(false) }
    DisposableEffect(Unit) {
        onDispose { if (focused[0]) hideKeyboard(host) }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            EditText(ctx).apply {
                importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                background = null
                setPadding(0, 0, 0, 0)
                isSingleLine = true
                textSize = bodySize
                inputType = when (kind) {
                    FieldKind.Url -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    FieldKind.Password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    FieldKind.Text -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
                imeOptions = imeAction or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                    EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                setText(value)
                regularFont[0] = typeface
                setSelection(text.length)
                // Detaching clears focus before onDispose runs, so remember "was focused at all".
                setOnFocusChangeListener { _, f -> if (f) focused[0] = true }
                doAfterTextChanged { change(it?.toString().orEmpty()) }
                setOnEditorActionListener { _, id, ev ->
                    val enter = ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
                    if (id == imeAction || enter) {
                        if (hideKeyboardOnAction) {
                            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                                .hideSoftInputFromWindow(windowToken, 0)
                            clearFocus()
                        }
                        action()
                        true
                    } else false
                }
                if (autoFocus) {
                    post {
                        requestFocus()
                        if (selectAll) selectAll()
                        // The insets controller waits for window focus, so the keyboard opens reliably.
                        val window = ctx.findActivity()?.window
                        if (window != null) WindowInsetsControllerCompat(window, this).show(WindowInsetsCompat.Type.ime())
                        else (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, 0)
                    }
                }
            }
        },
        update = { et ->
            // Only touch the view when something changed: each setter can re-layout the field,
            // and this block runs while you type.
            if (et.currentTextColor != textColor) et.setTextColor(textColor)
            if (et.hintTextColors.defaultColor != hintColor) et.setHintTextColor(hintColor)
            val font = if (ink) android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL) else regularFont[0]
            if (et.typeface != font) et.typeface = font
            val highlight = if (ink) android.graphics.Color.rgb(if (c.isDark) 64 else 192,if (c.isDark) 64 else 192,if (c.isDark) 64 else 192) else (accent and 0x00FFFFFF) or 0x55000000
            if (et.highlightColor != highlight) {
                et.highlightColor = highlight
                if (Build29.atLeast) et.textCursorDrawable?.setTint(accent)
            }
            if (et.hint?.toString() != hint) et.hint = hint
            if (et.text.toString() != value) {
                et.setText(value)
                et.setSelection(value.length)
            }
        },
    )
}

enum class FieldKind { Text, Url, Password }

fun hideKeyboard(view: android.view.View) {
    (view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
        .hideSoftInputFromWindow(view.windowToken, 0)
}

private tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal object Build29 {
    val atLeast = android.os.Build.VERSION.SDK_INT >= 29
}

/** Small rounded container used for inputs, matching the address pill. */
@Composable
fun FieldBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (S.current.material.glass) {
        GlassSurface(modifier.fillMaxWidth().height(D.touch),shape = RoundedCornerShape(S.control)) {
            Box(Modifier.align(Alignment.CenterStart).padding(horizontal = D.s3)) { content() }
        }
        return
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(D.pill + D.s2)
            .styleSurface(C.c.pill,outline = S.current.eink)
            .padding(horizontal = D.s3),
        contentAlignment = Alignment.CenterStart,
    ) { content() }
}
