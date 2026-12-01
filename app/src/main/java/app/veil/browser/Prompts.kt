package app.veil.browser

import app.veil.R
import app.veil.core.tr
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.BasePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

/** Web page dialogs (alert/confirm/prompt/select/date/file/auth) rendered as Veil dialogs. */
internal class Prompts(private val b: Browser, private val tab: Tab) : PromptDelegate {

    private fun ask(prompt: BasePrompt, build: (Long, (PromptResponse) -> Unit) -> UiRequest): GeckoResult<PromptResponse> {
        val result = GeckoResult<PromptResponse>()
        val id = b.nextId()
        var done = false
        val finish: (PromptResponse) -> Unit = { r ->
            if (!done) {
                done = true
                b.requests.removeAll { it.id == id }; b.answered(id)
                result.complete(r)
            }
        }
        prompt.setDelegate(object : PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(p: BasePrompt) {
                b.post {
                    done = true
                    b.requests.removeAll { it.id == id }; b.answered(id)
                }
            }
        })
        b.ask(tab, build(id, finish)) { finish(prompt.dismiss()) }
        return result
    }

    private fun title(t: String?) = t?.takeIf { it.isNotBlank() } ?: tab.host

    override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt) =
        ask(prompt) { id, done ->
            UiRequest.Message(id, title(prompt.title), prompt.message.orEmpty()) { done(prompt.dismiss()) }
        }

    override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt) =
        ask(prompt) { id, done ->
            UiRequest.Message(id, title(prompt.title), prompt.message.orEmpty(), cancel = tr(R.string.ui_cancel)) { ok ->
                done(
                    prompt.confirm(
                        if (ok) PromptDelegate.ButtonPrompt.Type.POSITIVE else PromptDelegate.ButtonPrompt.Type.NEGATIVE,
                    ),
                )
            }
        }

    override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt) =
        ask(prompt) { id, done ->
            UiRequest.TextInput(id, title(prompt.title), prompt.message, prompt.defaultValue.orEmpty()) { text ->
                done(if (text == null) prompt.dismiss() else prompt.confirm(text))
            }
        }

    override fun onAuthPrompt(session: GeckoSession, prompt: PromptDelegate.AuthPrompt) =
        ask(prompt) { id, done ->
            val onlyPw = prompt.authOptions.flags and PromptDelegate.AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD != 0
            UiRequest.Auth(id, title(prompt.title), prompt.message, prompt.authOptions.username.orEmpty(), onlyPw) { r ->
                done(
                    when {
                        r == null -> prompt.dismiss()
                        onlyPw -> prompt.confirm(r.second)
                        else -> prompt.confirm(r.first, r.second)
                    },
                )
            }
        }

    override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt) =
        ask(prompt) { id, done ->
            val options = mutableListOf<UiRequest.Choice.Option>()
            fun flatten(items: Array<PromptDelegate.ChoicePrompt.Choice>?, depth: Int) {
                items?.forEach { c ->
                    if (c.separator) return@forEach
                    val group = c.items != null
                    options += UiRequest.Choice.Option(c.id, (if (depth > 0) "  " else "") + c.label, c.selected, !c.disabled && !group, group)
                    if (group) flatten(c.items, depth + 1)
                }
            }
            flatten(prompt.choices, 0)
            val multiple = prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE
            UiRequest.Choice(id, prompt.title?.takeIf { it.isNotBlank() }, options, multiple) { ids ->
                done(
                    when {
                        ids == null -> prompt.dismiss()
                        multiple -> prompt.confirm(ids.toTypedArray())
                        ids.isEmpty() -> prompt.dismiss()
                        else -> prompt.confirm(ids.first())
                    },
                )
            }
        }

    override fun onDateTimePrompt(session: GeckoSession, prompt: PromptDelegate.DateTimePrompt) =
        ask(prompt) { id, done ->
            UiRequest.DateTime(id, prompt.type, prompt.defaultValue, prompt.minValue, prompt.maxValue) { v ->
                done(if (v == null) prompt.dismiss() else prompt.confirm(v))
            }
        }

    override fun onColorPrompt(session: GeckoSession, prompt: PromptDelegate.ColorPrompt) =
        ask(prompt) { id, done ->
            UiRequest.TextInput(id, tr(R.string.ui_color), tr(R.string.ui_enter_a_color_e_g_4f5bd5), prompt.defaultValue ?: "#000000") { v ->
                val ok = v != null && Regex("^#[0-9a-fA-F]{6}$").matches(v.trim())
                done(if (ok) prompt.confirm(v!!.trim()) else prompt.dismiss())
            }
        }

    override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptResponse> {
        val result = GeckoResult<PromptResponse>()
        val host = b.host
        if (host == null) {
            result.complete(prompt.dismiss())
            return result
        }
        val mimes = prompt.mimeTypes?.filter { it.isNotBlank() }?.toTypedArray()?.takeIf { it.isNotEmpty() } ?: arrayOf("*/*")
        host.pickFiles(mimes, prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE) { uris ->
            result.complete(
                if (uris.isNullOrEmpty()) prompt.dismiss() else prompt.confirm(b.contextForFiles(), uris),
            )
        }
        return result
    }

    /** Popups opened without a tap are always blocked. */
    override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptResponse> =
        GeckoResult.fromValue(prompt.confirm(AllowOrDeny.DENY))

    /** "Leave this page?" dialogs are skipped: leaving is always allowed. */
    override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptResponse> =
        GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW))

    override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt) =
        ask(prompt) { id, done ->
            UiRequest.Message(id, tr(R.string.ui_resubmit_form), tr(R.string.ui_reloading_will_submit_the_information_you_just_entered_again), confirm = tr(R.string.ui_resubmit), cancel = tr(R.string.ui_cancel)) { ok ->
                done(prompt.confirm(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY))
            }
        }

    override fun onSharePrompt(session: GeckoSession, prompt: PromptDelegate.SharePrompt): GeckoResult<PromptResponse> {
        val text = listOfNotNull(prompt.title, prompt.text, prompt.uri).filter { it.isNotBlank() }.joinToString("\n")
        b.host?.share(text)
        return GeckoResult.fromValue(prompt.confirm(PromptDelegate.SharePrompt.Result.SUCCESS))
    }
}
