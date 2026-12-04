package app.veil.browser

import app.veil.R
import app.veil.core.tr
import app.veil.core.Prefs
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.net.IDN
import java.net.URI

data class AgentPreset(val id: String, val label: String, val desktop: Boolean, val ua: String?, val platform: String, val vendor: String = "")

data class AgentChoice(val id: String = "default", val custom: String = "", val desktop: Boolean = false, val enhanced: Boolean = false) {
    val preset get() = BrowserIdentity.presets.firstOrNull { it.id == id } ?: BrowserIdentity.presets.first()
    val isDesktop get() = if (id == "custom") desktop else preset.desktop
    val userAgent get() = if (id == "custom") custom else preset.ua
    val label get() = if (id == "custom") tr(R.string.ui_custom) else preset.label
    fun json() = JSONObject().put("id", id).put("custom", custom).put("desktop", desktop).put("enhanced", enhanced)
    fun valid() = id != "custom" || custom.isNotBlank() && custom.length <= 2048 && custom.all { it.code in 32..126 }
    companion object {
        fun parse(text: String) = runCatching { fromJson(JSONObject(text)) }.getOrDefault(AgentChoice())
        fun fromJson(o: JSONObject) = AgentChoice(o.optString("id", "default"), o.optString("custom"), o.optBoolean("desktop"), o.optBoolean("enhanced"))
            .let { if (it.valid() && (it.id == "custom" || BrowserIdentity.presets.any { p -> p.id == it.id })) it else AgentChoice() }
    }
}

/** Exact-host rules are persisted only by an explicit remember action. Transient rules belong to a tab. */
object BrowserIdentity {
    private const val CHROME = "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0"
    val presets get() = listOf(
        AgentPreset("default", tr(R.string.ui_default_firefox_android), false, null, "Linux armv8l"),
        AgentPreset("chrome_android", tr(R.string.ui_chrome_android), false, "Mozilla/5.0 (Linux; Android 10; K) $CHROME Mobile Safari/537.36", "Linux armv8l", "Google Inc."),
        AgentPreset("safari_iphone", tr(R.string.ui_safari_iphone), false, "Mozilla/5.0 (iPhone; CPU iPhone OS 18_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.6 Mobile/15E148 Safari/604.1", "iPhone", "Apple Computer, Inc."),
        AgentPreset("safari_ipad", tr(R.string.ui_safari_ipad), true, "Mozilla/5.0 (iPad; CPU OS 18_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.6 Mobile/15E148 Safari/604.1", "iPad", "Apple Computer, Inc."),
        AgentPreset("chrome_windows", tr(R.string.ui_chrome_windows), true, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) $CHROME Safari/537.36", "Win32", "Google Inc."),
        AgentPreset("firefox_windows", tr(R.string.ui_firefox_windows), true, "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:160.0) Gecko/20100101 Firefox/160.0", "Win32"),
        AgentPreset("safari_macos", tr(R.string.ui_safari_macos), true, "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.6 Safari/605.1.15", "MacIntel", "Apple Computer, Inc."),
    )
    fun host(url: String): String = runCatching {
        val uri = URI(url)
        if (uri.scheme?.lowercase() !in listOf("http", "https")) "" else {
            val host = uri.host ?: android.net.Uri.parse(url).host.orEmpty()
            (if (':' in host) host else IDN.toASCII(host)).lowercase().trimEnd('.')
        }
    }.getOrDefault("")
    fun global(prefs: Prefs) = AgentChoice.parse(prefs.browserIdentity)
    fun remembered(prefs: Prefs, host: String): AgentChoice? = runCatching {
        JSONObject(prefs.identitySites).optJSONObject(host)?.let(AgentChoice::fromJson)
    }.getOrNull()
    fun remember(prefs: Prefs, host: String, choice: AgentChoice?) {
        if (prefs.extremePrivacy) return
        if (host.isBlank()) return
        val entries = runCatching { JSONObject(prefs.identitySites) }.getOrDefault(JSONObject())
        if (choice == null) entries.remove(host) else entries.put(host, choice.json())
        prefs.identitySites = entries.toString()
    }
}

/** The document's native port is bound to this session, including its private container. */
class IdentityBridge(private val current: () -> JSONObject) {
    private val ports = mutableSetOf<WebExtension.Port>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var serial = 0
    private var pending: Runnable? = null
    fun attach(session: GeckoSession, extension: WebExtension) {
        session.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                ports += port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val ack = (message as? JSONObject)?.optInt("ack") ?: return
                        if (ack == serial && port.sender.isTopLevel) pending?.let { main.removeCallbacks(it); it.run() }
                    }
                    override fun onDisconnect(port: WebExtension.Port) { ports -= port }
                })
                port.postMessage(current())
            }
        }, "veilIdentity")
    }
    fun update(ready: (() -> Unit)? = null) {
        if (ready != null) {
            pending?.let(main::removeCallbacks)
            if (ports.none { it.sender.isTopLevel }) { ready(); return }
            serial++
            pending = Runnable { pending = null; ready() }.also { main.postDelayed(it,1000) }
        }
        ports.toList().forEach { runCatching { it.postMessage(current().apply { if (ready != null) put("token",serial) }) } }
    }
    fun close() {
        pending?.let(main::removeCallbacks); pending = null
        ports.toList().forEach { runCatching { it.disconnect() } }; ports.clear()
    }
}
