package app.veil.ui

import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import app.veil.ui.theme.*

/** No password String or saved state. Own the editable and clear it on exit. */
internal class BackupSecret {
    private var field: EditText? = null
    var length by mutableIntStateOf(0)
        private set
    fun attach(view: EditText) { field = view }
    fun changed() { length = field?.text?.length ?: 0 }
    fun copy(): CharArray = field?.text?.let { editable -> CharArray(editable.length) { editable[it] } } ?: charArrayOf()
    fun clear() {
        field?.text?.let { text ->
            for (i in text.indices) text.replace(i,i+1,"\u0000")
            text.clear()
        }
        length = 0
    }
    fun detach() { clear(); field?.let(::hideKeyboard); field = null }
    fun release(view: EditText) {
        val text = view.text
        for (i in text.indices) text.replace(i,i+1,"\u0000")
        text.clear()
        if (field === view) { field = null; length = 0 }
    }
}

@Composable internal fun BackupSecretField(secret: BackupSecret,label: String,enabled: Boolean) {
    val c = C.c
    val bodySize = T.body.fontSize.value
    DisposableEffect(secret) { onDispose { secret.detach() } }
    FieldBox {
        AndroidView(modifier = Modifier.fillMaxWidth(), factory = { context ->
            EditText(context).apply {
                background = null; setPadding(0,0,0,0); isSingleLine = true
                isSaveEnabled = false; isSaveFromParentEnabled = false
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                filters = arrayOf(android.text.InputFilter.LengthFilter(1024))
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                customSelectionActionModeCallback = object : android.view.ActionMode.Callback {
                    override fun onCreateActionMode(mode: android.view.ActionMode?,menu: android.view.Menu?) = false
                    override fun onPrepareActionMode(mode: android.view.ActionMode?,menu: android.view.Menu?) = false
                    override fun onActionItemClicked(mode: android.view.ActionMode?,item: android.view.MenuItem?) = false
                    override fun onDestroyActionMode(mode: android.view.ActionMode?) {}
                }
                secret.attach(this); doAfterTextChanged { secret.changed() }
            }
        },onRelease = { secret.release(it) },update = { field ->
            field.hint = label; field.contentDescription = label; field.isEnabled = enabled
            field.setTextColor(c.text.toArgb()); field.setHintTextColor(c.textDim.toArgb()); field.textSize = bodySize
        })
    }
}
