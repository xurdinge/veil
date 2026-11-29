package app.veil.browser

import app.veil.R
import app.veil.core.tr
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.veil.core.Search
import app.veil.scan.SessionImages
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

class Tab(
    val id: Long,
    val session: GeckoSession,
    /** Opened from the private space: separate cookie container, closed on lock. */
    val vault: Boolean,
    val parentId: Long?,
) {
    val images = SessionImages()
    val sniffer = Sniffer(vault)
    lateinit var reader: PageTools
    val translation = PageTranslation().also { it.attach(session) }
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var progress by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    internal var navigationGeneration = 0L
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var secure by mutableStateOf(false)
    var desktop by mutableStateOf(false)
    var jsDisabled by mutableStateOf(false)
    var allowAudibleAutoplay by mutableStateOf(false)
    var mediaPlaying by mutableStateOf(false)
    var mediaControls: org.mozilla.geckoview.MediaSession? = null
    var identity by mutableStateOf(AgentChoice())
    val identityOverrides = mutableMapOf<String, AgentChoice>()
    val identityBridge = IdentityBridge { identity.json().put("host",BrowserIdentity.host(url)).put("vault",vault) }

    /** True while the tab shows Veil's home page instead of web content. */
    var home by mutableStateOf(parentId == null)

    /**
     * A fresh session paints a blank about:blank before the real page. While this is true the UI
     * keeps showing the home page over it; cleared on the first real paint (or when loading ends).
     */
    var covering by mutableStateOf(false)

    /** uBO's toolbar action for this tab (opens its popup panel). */
    var uboAction: WebExtension.Action? = null

    val host: String get() = Search.host(url)
    val label: String get() = if (home) tr(R.string.ui_new_tab) else title.ifBlank { host }
}
