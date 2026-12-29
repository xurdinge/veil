package app.veil.browser

import app.veil.R
import app.veil.core.tr

/**
 * Everything that needs a dialog or a sheet from the UI. The Browser queues these; the UI shows
 * the first one and calls its callback exactly once.
 */
sealed interface UiRequest {
    /** Set when the page withdrew the prompt; the UI should just drop it. */
    val id: Long

    data class Message(
        override val id: Long,
        val title: String?,
        val message: String,
        val confirm: String = tr(R.string.ui_ok),
        val cancel: String? = null,
        val danger: Boolean = false,
        val onResult: (Boolean) -> Unit,
    ) : UiRequest

    data class TextInput(
        override val id: Long,
        val title: String?,
        val message: String?,
        val initial: String,
        val onResult: (String?) -> Unit,
    ) : UiRequest

    data class Auth(
        override val id: Long,
        val title: String?,
        val message: String?,
        val username: String,
        val passwordOnly: Boolean,
        val onResult: (Pair<String, String>?) -> Unit,
    ) : UiRequest

    data class Choice(
        override val id: Long,
        val title: String?,
        val options: List<Option>,
        val multiple: Boolean,
        val onResult: (List<String>?) -> Unit,
    ) : UiRequest {
        data class Option(val id: String, val label: String, val selected: Boolean, val enabled: Boolean, val group: Boolean)
    }

    data class DateTime(
        override val id: Long,
        val kind: Int,
        val initial: String?,
        val min: String?,
        val max: String?,
        val onResult: (String?) -> Unit,
    ) : UiRequest

    data class Context(
        override val id: Long,
        val tab: Tab,
        val link: String?,
        val linkText: String?,
        val image: String?,
        val media: Boolean,
    ) : UiRequest
}

/** Implemented by the Activity: things only it can do. */
interface Host {
    fun requestAndroidPermissions(perms: Array<String>, done: (Boolean) -> Unit)
    fun pickFiles(mimeTypes: Array<String>, multiple: Boolean, done: (Array<android.net.Uri>?) -> Unit)
    fun openExternal(intent: android.content.Intent): Boolean
    fun share(text: String)
    fun toast(text: String)
    fun exitBrowser()
}

/** Lets the UI find the tab for a session coming back from Gecko. */
internal fun List<Tab>.of(session: WebSession) = firstOrNull { it.session === session }
