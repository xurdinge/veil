package app.veil.browser

import android.net.Uri
import android.webkit.WebResourceRequest
import app.veil.adblock.UboBridge
import app.veil.core.SniffDepth
import app.veil.subtitle.SubtitleTrack
import org.json.JSONArray
import org.json.JSONObject

internal object RequestKind {
    fun of(r: WebResourceRequest): String {
        if (r.isForMainFrame) return "document"
        val dest = r.requestHeaders.entries.firstOrNull { it.key.equals("sec-fetch-dest",true) }?.value
        when (dest) {
            "script","image","font","object" -> return dest
            "embed" -> return "object"
            "worker","sharedworker","serviceworker" -> return "script"
            "video","audio","track" -> return "media"
            "iframe","frame" -> return "subdocument"
            "style" -> return "stylesheet"
            "empty" -> return "xmlhttprequest"
        }
        val accept = r.requestHeaders.entries.firstOrNull { it.key.equals("accept",true) }?.value.orEmpty()
        return when (r.url.lastPathSegment?.substringAfterLast('.')?.lowercase()) {
            "js","mjs" -> "script"
            "css" -> "stylesheet"
            "woff","woff2","ttf","otf" -> "font"
            "png","jpg","jpeg","webp","svg","avif","gif","ico" -> "image"
            "mp3","mp4","webm","m4a","ts","m3u8","mpd","m4s" -> "media"
            "html","htm" -> "subdocument"
            else -> when {
                accept.startsWith("image/") -> "image"
                accept.startsWith("text/html") -> "subdocument"
                accept.startsWith("text/css") -> "stylesheet"
                else -> "xmlhttprequest"
            }
        }
    }
}

/** Network, performance and DOM observations are reconciled on the main thread per tab. */
internal class MediaObserver(private val tab: Tab) {
    private val sniff get() = tab.sniffer
    var aspect = 0f
        private set
    private var protectedContent = false
    private val denied = mutableSetOf<String>()
    // WebView supplies request headers before we know that an extensionless URL is media.
    // Retain only the small allowlist passed by Browser, scoped to this tab and document.
    private val recent = object : LinkedHashMap<String,Map<String,String>>(128,0.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,Map<String,String>>?) = size > 128
    }
    private var seenGeneration = -1
    private val tracks = mutableMapOf<String,MutableSet<SubtitleTrack>>()
    private val manifests = mutableSetOf<String>()
    private val bridge get() = tab.session.webExtensionController
    fun reset(url: String) {
        aspect = 0f; protectedContent = false; denied.clear(); tracks.clear(); manifests.clear(); recent.clear()
        bridge.notify(JSONObject().put("type","reset").put("url",url))
    }
    fun request(url: String, headers: Map<String,String>) {
        if (!sniff.enabled || !valid(url)) return
        syncCache()
        if (headers.isNotEmpty() && headers.values.sumOf { it.length } <= 8192) recent[url] = headers
        observe(url,"")
    }
    private fun syncCache() {
        if (seenGeneration != sniff.generation) {
            recent.clear()
            seenGeneration = sniff.generation
        }
    }
    fun deny(url: String) {
        if (denied.size < 2000) { denied += url; sniff.reject(url) }
    }
    fun failed(url:String) { recent.remove(url); sniff.resources.removeAll { it.url == url } }
    fun receive(data: JSONObject,top: Boolean) {
        val type = data.optString("type")
        if (type == "playing") {
            val width = data.optInt("width")
            val height = data.optInt("height")
            if (width > 0 && height > 0) aspect = width.toFloat()/height
            tab.mediaControls = tab.session
            tab.mediaPlaying = data.optBoolean("active")
            return
        }
        if (!sniff.enabled) return
        when (type) {
            "fragment","invalid" -> data.optString("url").takeIf(::valid)?.let { deniedUrl ->
                recent.remove(deniedUrl)
                deny(deniedUrl)
            }
            "drm" -> { protectedContent = true; bridge.notify(JSONObject().put("type","drm")) }
            "resource" -> observe(data.optString("url"),data.optString("mime"),size=data.optLong("size",-1))
            "images" -> if (top) {
                val removed = data.optJSONArray("removed")
                if (removed != null) {
                    val urls = (0 until minOf(500,removed.length())).map { removed.optString(it) }.toSet()
                    sniff.resources.removeAll { it.kind == ResourceKind.IMAGE && it.url in urls }
                }
                data.optJSONArray("items")?.each(500) {
                    observe(it.optString("url"),"image/*",score=it.optInt("score",0))
                }
            }
            "subtitles" -> data.optJSONArray("items")?.each(100) {
                val url = it.optString("url")
                val video = it.optString("video")
                if (valid(url) && !protectedContent && !UboBridge.block(url,tab.url,"media",false)) {
                    val track = SubtitleTrack(url,it.optString("language").take(32),it.optString("label").take(128))
                    if (valid(video) && tracks.size < 100) {
                        val linked = tracks.getOrPut(video) { mutableSetOf() }
                        if (linked.size < 100 && linked.add(track)) sniff.attachSubtitle(video,track)
                    }
                    observe(url,"text/vtt",track=track)
                }
            }
            "manifest" -> if (!protectedContent && sniff.deep && manifests.size < 8) {
                val text = data.optString("text")
                val base = data.optString("base")
                if (!valid(base) || text.length > 1048576 || !manifests.add(text)) return
                val hls = text.startsWith("#EXTM3U")
                if (!hls && !text.take(250).contains("<MPD")) return
                if (text.contains("ContentProtection",true) || text.contains("SAMPLE-AES",true)) return
                observe(base.substringBefore('#')+"#veil-"+manifests.size,if (hls) "application/vnd.apple.mpegurl" else "application/dash+xml",manifest=text)
            }
        }
    }
    private inline fun JSONArray.each(limit: Int,action:(JSONObject)->Unit) {
        for (i in 0 until minOf(length(),limit)) optJSONObject(i)?.let(action)
    }
    private fun valid(url: String): Boolean {
        if (url.length !in 8..16384 || url in denied) return false
        val uri = Uri.parse(url)
        return uri.scheme in listOf("http","https") && uri.host != null && uri.userInfo == null
    }
    private fun observe(url: String,rawMime: String,size: Long = -1,
                score: Int = 1,track: SubtitleTrack? = null,manifest: String = "") {
        if (!sniff.enabled || !valid(url)) return
        syncCache()
        val ext = Uri.parse(url).lastPathSegment.orEmpty().substringAfterLast('.',"").lowercase()
        var mime = rawMime.substringBefore(';').lowercase().trim().take(128)
        if (ext in setOf("ts","cmfv","cmfa","key") || mime.contains("mp2t") || mime.startsWith("text/html") || mime.contains("javascript")) return
        if (ext == "m4s" && (size < 256000 || !mime.startsWith("audio/") && !mime.startsWith("video/"))) return
        val old = sniff.resources.firstOrNull { it.url == url }
        // Never downgrade a detected manifest to a generic <video> or binary response.
        if (old != null && (old.playlist || mime.isEmpty() || mime.endsWith("/*") || mime == "application/octet-stream")) {
            mime = old.mime.ifBlank { mime }
        }
        val kind = when {
            mime.startsWith("image/") -> ResourceKind.IMAGE
            ext in setOf("vtt","srt","ass","ssa") || mime in setOf("text/vtt","application/x-subrip","text/x-ass","text/x-ssa","application/x-ass") -> ResourceKind.SUBTITLE
            mime.contains("mpegurl") || ext == "m3u8" -> { mime = "application/vnd.apple.mpegurl"; ResourceKind.VIDEO }
            mime.contains("dash+xml") || ext == "mpd" -> { mime = "application/dash+xml"; ResourceKind.VIDEO }
            mime.startsWith("audio/") || ext in setOf("m4a","mp3","aac","flac","ogg","opus","wav") -> ResourceKind.AUDIO
            mime.startsWith("video/") || ext in setOf("mp4","webm","mkv","flv","mov","m4v") -> ResourceKind.VIDEO
            ext in setOf("pdf","zip","rar","7z","apk","torrent") || mime in setOf("application/pdf","application/zip","application/vnd.android.package-archive") -> ResourceKind.OTHER
            else -> return
        }
        if (protectedContent && kind in listOf(ResourceKind.AUDIO,ResourceKind.VIDEO,ResourceKind.SUBTITLE)) return
        if (sniff.depth == SniffDepth.BASIC && (kind == ResourceKind.OTHER || kind == ResourceKind.IMAGE && score <= 0)) return
        if (UboBridge.block(url,tab.url,if (kind == ResourceKind.IMAGE) "image" else "media",false)) return
        if (old == null && sniff.resources.size >= 500) return
        if (mime.isBlank() || mime.endsWith("/*") || mime == "application/octet-stream")
            mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: mime
        val safeHeaders = recent[url] ?: old?.headers ?: mapOf("User-Agent" to tab.session.view.settings.userAgentString)
        if (old != null && old.kind == kind && old.mime == mime && old.headers == safeHeaders &&
            old.score == score && (size <= 0 || size == old.size) && old.title == tab.label &&
            manifest.isEmpty() && track == null) return
        val item = JSONObject().put("url",url).put("kind",kind.name).put("mime",mime)
            .put("score",score).put("size",if (size <= 0) old?.size ?: -1 else size)
            .put("page",tab.url).put("title",tab.label).put("headers",JSONObject(safeHeaders))
            .put("manifest",manifest.ifEmpty { old?.inlineManifest.orEmpty() })
        if (track != null) item.put("language",track.language).put("label",track.label)
        bridge.notify(JSONObject().put("type","resources").put("items",JSONArray().put(item)))
        tracks[url]?.forEach { sniff.attachSubtitle(url,it) }
    }
}
