package app.veil.browser

import app.veil.R
import app.veil.core.tr
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.veil.core.SniffDepth
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.net.URI

enum class ResourceKind(@param:androidx.annotation.StringRes private val labelId: Int) { VIDEO(R.string.ui_video), AUDIO(R.string.ui_audio), IMAGE(R.string.ui_images), SUBTITLE(R.string.subtitle_title), OTHER(R.string.ui_other) ;
    val label: String get() = tr(labelId)
}

data class Resource(
    val url: String, val mime: String, val size: Long, val kind: ResourceKind,
    val headers: Map<String, String>, val page: String, val title: String, val vault: Boolean,
    val score: Int = 1, val originHeaders: Map<String,Map<String,String>> = emptyMap(), val audioUrl: String = "",
    val inlineManifest: String = "", val subtitles: List<app.veil.subtitle.SubtitleTrack> = emptyList(),
) {
    val defaultVisible get() = kind != ResourceKind.IMAGE || score > 0
    val playlist get() = mime.contains("mpegurl") || mime.contains("dash+xml") ||
        url.substringBefore('?').substringBefore('#').lowercase().let { it.endsWith(".m3u8") || it.endsWith(".mpd") }
    val name get() = runCatching { android.net.Uri.decode(URI(url).path.substringAfterLast('/')) }.getOrNull().orEmpty().ifBlank { title }
}

/** The list and its badges use the same conservative complete-track pairing. */
private fun pairedResources(items: List<Resource>): List<Resource> {
    fun complete(item: Resource) = item.name.endsWith(".m4s",true)
    val pairs = items.filter { it.kind == ResourceKind.VIDEO && complete(it) }.groupBy { it.page }.mapNotNull { (page,videos) ->
        val audios = items.filter { it.page == page && it.kind == ResourceKind.AUDIO && complete(it) }
        if (videos.size == 1 && audios.size == 1) videos.single().url to audios.single().url else null
    }.toMap()
    val pairedAudio = pairs.values.toSet()
    return items.filterNot { it.url in pairedAudio }.map { item -> pairs[item.url]?.let { item.copy(audioUrl = it) } ?: item }
}

/** The extension's document port binds a browser tab id to this exact Gecko session. */
class Sniffer(private val vault: Boolean) {
    val resources = mutableStateListOf<Resource>()
    val displayResources get() = pairedResources(resources)
    val defaultCount get() = displayResources.count { it.defaultVisible }
    var generation by mutableStateOf(0)
        private set
    private val ports = mutableSetOf<WebExtension.Port>()
    private val rejected = mutableSetOf<String>()
    private var defaultEnabled = true
    var enabled by mutableStateOf(true)
        private set
    private var manualPage: String? = null
    private var startReady: (() -> Unit)? = null
    private var defaultDepth = SniffDepth.STANDARD
    var depth by mutableStateOf(SniffDepth.STANDARD)
        private set
    val deep get() = depth == SniffDepth.DEEP
    private var deepOrigin = ""
    var recording by mutableStateOf(false)
        private set
    var recordingError by mutableStateOf("")
    private var recordPort: WebExtension.Port? = null
    var onCapture: ((JSONObject,(JSONObject) -> Unit) -> Unit)? = null
    fun requestRecording(enabled: Boolean) { recording = enabled; if (enabled) recordingError = ""; configure() }
    fun setDeep(enabled: Boolean, url: String) {
        depth = if (enabled) SniffDepth.DEEP else if (defaultDepth == SniffDepth.BASIC) SniffDepth.BASIC else SniffDepth.STANDARD
        deepOrigin = origin(url)
        configure()
    }
    fun setDefaultDepth(value: SniffDepth, url: String) {
        defaultDepth = value; depth = value
        deepOrigin = origin(url)
        configure()
    }
    fun setDefaultEnabled(value: Boolean) {
        defaultEnabled = value; enabled = value; manualPage = null; startReady = null
        if (!enabled) { recording = false; clear() }
        configure()
    }
    fun startManual(url: String, ready: () -> Unit) {
        enabled = true; manualPage = pageKey(url); startReady = ready
        configure()
    }
    private fun pageKey(url: String): String = runCatching {
        val uri = URI(url)
        if (uri.rawFragment?.matches(Regex("!?/.*")) == true) url else url.substringBefore('#')
    }.getOrDefault(url)
    private fun origin(url: String) = runCatching { URI(url).let { "${it.scheme}://${it.authority}" } }.getOrDefault("")
    private fun configure() { ports.toList().forEach { runCatching { it.postMessage(JSONObject().put("type","config").put("enabled",enabled).put("manual",manualPage != null).put("depth",depth.ordinal).put("deep",deep && enabled).put("origin",deepOrigin).put("record",recording && enabled)) } } }

    fun attach(session: GeckoSession, extension: WebExtension) {
        session.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                ports += port
                configure()
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val msg = message as? JSONObject ?: return
                        if (msg.optString("type").startsWith("capture")) {
                            if (msg.optString("type") == "captureAbort" && msg.optString("reason").isNotBlank()) recordingError = tr(R.string.ui_recording_failed_reload_the_page)
                            // A reload retires an empty recorder in the old document. It must
                            // not turn off the user's capture request for the new document.
                            if (msg.optString("type") == "captureEnd" && recordPort == null) return
                            if (msg.optString("type") == "captureChunk" && !recording && recordPort !== port) return
                            if (recordPort != null && recordPort !== port) { port.postMessage(JSONObject().put("type","captureAck").put("seq",msg.optInt("seq")).put("error",true)); return }
                            recordPort = port
                            if (msg.optString("type") in setOf("captureEnd","captureAbort")) { recording = false; recordPort = null }
                            onCapture?.invoke(msg) { reply -> runCatching { port.postMessage(reply) } }
                            return
                        }
                        when (msg.optString("type")) {
                            "configured" -> if (enabled && msg.optBoolean("enabled") && pageKey(msg.optString("page")) == manualPage) {
                                val ready = startReady; startReady = null; ready?.invoke()
                            }
                            "reset" -> {
                                if (recordPort != null) { recording = false; recordPort = null; onCapture?.invoke(JSONObject().put("type","captureEnd")) { } }
                                clear()
                                val nextOrigin = origin(msg.optString("url"))
                                if (nextOrigin != deepOrigin) depth = defaultDepth
                                deepOrigin = nextOrigin
                                if (!defaultEnabled) {
                                    enabled = manualPage != null && manualPage == pageKey(msg.optString("url"))
                                    if (!enabled) { manualPage = null; startReady = null }
                                }
                                configure()
                            }
                            "drm" -> { resources.removeAll { it.kind == ResourceKind.VIDEO || it.kind == ResourceKind.AUDIO }
                                recording = false; configure(); onCapture?.invoke(JSONObject().put("type","captureAbort")) { } }
                            "remove" -> {
                                val removed = msg.optJSONArray("urls") ?: return
                                val urls = (0 until removed.length()).map { removed.getString(it) }.toSet()
                                resources.removeAll { it.url in urls }
                            }
                            "resources" -> {
                                if (!enabled) return
                                val origins = msg.optJSONObject("origins")
                                val byOrigin = origins?.keys()?.asSequence()?.associateWith { key ->
                                    val h = origins.getJSONObject(key); h.keys().asSequence().associateWith { h.getString(it) }
                                }.orEmpty()
                                val array = msg.optJSONArray("items") ?: return
                                if (msg.optBoolean("full")) {
                                    val current = (0 until array.length()).map { array.getJSONObject(it).optString("url") }.toSet()
                                    resources.removeAll { it.url !in current }
                                }
                                for (i in 0 until array.length()) {
                                    val o = array.getJSONObject(i)
                                    val url = o.optString("url")
                                    if (url in rejected) continue
                                    val existing = resources.indexOfFirst { it.url == url }
                                    if (resources.size >= 500 && existing < 0) continue
                                    val h = o.optJSONObject("headers") ?: JSONObject()
                                    val headers = h.keys().asSequence().associateWith { h.getString(it) }
                                    val kind = runCatching { ResourceKind.valueOf(o.getString("kind")) }.getOrNull() ?: continue
                                    val resource = Resource(url, o.optString("mime"), o.optLong("size", -1), kind,
                                        headers, o.optString("page"), o.optString("title"), vault,o.optInt("score",1),byOrigin,inlineManifest = o.optString("manifest").takeUnless { it == "null" }.orEmpty())
                                    val subtitles = o.optJSONArray("subtitles")?.let { a -> (0 until a.length()).map { app.veil.subtitle.SubtitleTrack.read(a.getJSONObject(it)) } }.orEmpty()+
                                        if (kind == ResourceKind.SUBTITLE) listOf(app.veil.subtitle.SubtitleTrack(url,o.optString("language"),o.optString("label"),o.optString("mime"))) else emptyList()
                                    val enriched = resource.copy(subtitles = (subtitles+if (existing >= 0) resources[existing].subtitles else emptyList()).distinctBy { it.id })
                                    if (existing < 0) resources += enriched else resources[existing] = enriched
                                }
                            }
                        }
                    }
                    override fun onDisconnect(port: WebExtension.Port) {
                        ports -= port
                        if (recordPort === port) { recordPort = null; recording = false; onCapture?.invoke(JSONObject().put("type","captureEnd")) { } }
                    }
                })
            }
        }, "veilSniff")
    }

    fun attachSubtitle(url: String,subtitle: app.veil.subtitle.SubtitleTrack) {
        val index = resources.indexOfFirst { it.url == url }
        if (index >= 0) resources[index] = resources[index].copy(subtitles = (resources[index].subtitles+subtitle).distinctBy { it.id })
    }
    fun reject(url: String) { rejected += url; resources.removeAll { it.url == url } }
    fun clear() { resources.clear(); rejected.clear(); generation++ }
    fun close() { startReady = null; manualPage = null; recording = false; onCapture?.invoke(JSONObject().put("type","captureEnd")) { }; clear(); ports.toList().forEach { runCatching { it.disconnect() } }; ports.clear() }
}
