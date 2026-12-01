package app.veil.ui.theme

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** Classic geometry stays with Material; alternate styles share the same surface treatment. */
@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable fun VeilAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    wide: Boolean = false,
) {
    if (!S.current.material.glass && !S.current.eink && !wide) {
        AlertDialog(onDismissRequest,confirmButton,dismissButton = dismissButton,title = title,text = text,
            shape = shape,containerColor = containerColor,titleContentColor = titleContentColor,textContentColor = textContentColor)
        return
    }
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    BasicAlertDialog(onDismissRequest,properties = DialogProperties(usePlatformDefaultWidth = !wide)) {
    // A dialog is its own window: the backdrop recorded in the main window does not line up with it.
    CompositionLocalProvider(LocalVeilBackdrop provides null,LocalNativeSheet provides true) {
        StyleDialogWindow()
        Box(Modifier.widthIn(max = 560.dp).fillMaxWidth().imePadding()) {
        GlassSurface(Modifier.fillMaxWidth().padding(horizontal = if (wide && width >= 384.dp) D.s4 else 0.dp).heightIn(max = height-48.dp),
            web = LocalVeilBackdrop.current == null,shape = RoundedCornerShape(S.panel)) {
            Column(Modifier.fillMaxWidth().padding(if (wide) D.s2 else 24.dp)) {
                if (title != null) {
                    CompositionLocalProvider(LocalContentColor provides C.c.text) { title() }
                    Spacer(Modifier.height(16.dp))
                }
                if (text != null) {
                    Column(Modifier.fillMaxWidth().weight(1f,fill = false).verticalScroll(rememberScrollState())) {
                        CompositionLocalProvider(LocalContentColor provides C.c.text) { text() }
                        Spacer(Modifier.height(24.dp))
                    }
                }
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(8.dp,androidx.compose.ui.Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) { dismissButton?.invoke(); confirmButton() }
            }
        }
        }
    }
    }
    }
