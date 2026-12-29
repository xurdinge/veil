package app.veil.browser

import android.net.Uri
import androidx.webkit.*
import app.veil.adblock.UboBridge
import app.veil.core.Prefs
import org.json.JSONObject
import java.util.UUID

/** Per-document, bounded messages. Only the registered content tools can answer a frame.
 * Never expose a Java object, cookies, filesystem or a generic URL loader to page code. */
class DocumentController {
    private val listeners = mutableMapOf<String,DocumentListener>()
    private val documents = mutableMapOf<JavaScriptReplyProxy,MutableMap<String,DocumentPort>>()
    private var network: DocumentPort? = null
    private var active: JavaScriptReplyProxy? = null
    fun setMessageDelegate(extension: DocumentExtension,listener: DocumentListener,name: String) {
        listeners[name] = listener
    }
    fun clear() {
        documents.values.flatMap { it.values }.forEach { it.disconnect() }
        documents.clear()
        active = null
    }
    fun notify(message: JSONObject) { network?.receive(message) }

    fun install(tab: Tab,prefs: Prefs) {
        val web = tab.session.view
        network = DocumentPort(true) { msg ->
            if (msg.optString("type") == "config" && msg.optBoolean("manual")) web.post {
                notify(JSONObject().put("type","configured").put("enabled",true).put("page",tab.url))
            }
        }.also { listeners.getValue("veilSniff").onConnect(it) }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val name = "v"+UUID.randomUUID().toString().replace("-","")
        val nonce = UUID.randomUUID().toString()
        val allowed = setOf("*")
        val script = scriptSource(web.context).replace("__VEIL_NAME__",name).replace("__VEIL_NONCE__",nonce)
        WebViewCompat.addWebMessageListener(web,name,allowed) { _,message,origin,top,proxy ->
            if (!tab.session.isOpen || origin.scheme !in listOf("https","http") || message.type != WebMessageCompat.TYPE_STRING) return@addWebMessageListener
            val data = message.data ?: return@addWebMessageListener
            if (data.length > 1_600_000 || !data.startsWith(nonce)) return@addWebMessageListener
            runCatching {
                val value = JSONObject(data.substring(nonce.length))
                val channel = value.getString("channel")
                val payload = value.getJSONObject("value")
                val page = tab.session.page
                if (top && origin.host != Uri.parse(page).host) return@runCatching
                if (channel == "start") {
                    if (top && active !== proxy) { clear(); active = proxy }
                    if (documents.size >= 80) return@runCatching
                    documents[proxy] = mutableMapOf()
                    val css = UboBridge.cosmetic(page,origin.host.orEmpty()) +
                        if (prefs.eink && prefs.einkReducedMotion) "*{transition:none!important;animation:none!important}" else ""
                    if (css.isNotEmpty()) proxy.postMessage(JSONObject().put("channel","css").put("value",css).toString())
                    return@runCatching
                }
                val ports = documents[proxy] ?: return@runCatching
                if (channel == "end") { documents.remove(proxy)?.values?.forEach { it.disconnect() }; return@runCatching }
                if (channel == "selectors") {
                    val array = payload.optJSONArray("tokens") ?: return@runCatching
                    val tokens = (0 until minOf(500,array.length())).map { array.optString(it) }
                    val css = UboBridge.cosmetic(page,origin.host.orEmpty(),tokens)
                    if (css.isNotBlank()) proxy.postMessage(JSONObject().put("channel","css").put("value",css).toString())
                    return@runCatching
                }
                if (channel == "observe") {
                    if (top && tab.sniffer.pageKey(payload.optString("page")) != tab.sniffer.pageKey(page)) return@runCatching
                    tab.media.receive(payload,top)
                    return@runCatching
                }
                if (channel == "open") {
                    val key = payload.getString("name")
                    if (!top && key !in setOf("veilSniff","veilScan")) return@runCatching
                    val listener = listeners[key] ?: return@runCatching
                    ports.remove(key)?.disconnect()
                    val port = DocumentPort(top) { reply ->
                        proxy.postMessage(JSONObject().put("channel",key).put("value",reply).toString())
                    }
                    ports[key] = port
                    listener.onConnect(port)
                    return@runCatching
                }
                if (channel == "veilSniff" && (!tab.sniffer.recording || !payload.optString("type").startsWith("capture"))) return@runCatching
                ports[channel]?.receive(payload)
            }
        }
        WebViewCompat.addDocumentStartJavaScript(web,script,allowed)
    }

    companion object {
        private var cached: String? = null
        private fun scriptSource(ctx: android.content.Context): String {
            cached?.let { return it }
            fun source(name: String) = ctx.assets.open(name).bufferedReader().use { it.readText() }
            val modules = listOf("Readability","Readability-readerable","reader","search-paging","identity","scan-image","content")
            val content = modules.joinToString("\n;\n") { source("extensions/veil/$it.js").replace("window.wrappedJSObject","window") }
            return source("lite-document.js")
                .replace("/* MEDIA_TOOLS */",source("lite-media.js"))
                .replace("/* CONTENT_TOOLS */",content).also { cached = it }
        }
    }
}
