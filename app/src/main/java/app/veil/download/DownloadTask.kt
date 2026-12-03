package app.veil.download

import app.veil.R
import app.veil.core.tr
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import org.json.JSONArray
import org.json.JSONObject

enum class DownloadState(@param:androidx.annotation.StringRes private val labelId: Int) { QUEUED(R.string.ui_queued), WAITING_WIFI(R.string.download_waiting_wifi), RUNNING(R.string.ui_downloading), RECORDING(R.string.ui_recording), PAUSED(R.string.ui_paused), FAILED(R.string.ui_download_failed), COMPLETE(R.string.ui_completed) ;
    val label: String get() = tr(labelId)
}
data class Extent(val id: String, val offset: Long, val length: Long)
data class SavedSegment(val id: String, val parts: List<Extent>, val durationUs: Long = 0, val init: String? = null, val discontinuity: Boolean = false)
data class SavedTrack(val id: String, val mime: String, val codecs: String = "", val segments: List<SavedSegment> = emptyList())

class DownloadTask(val id: String, val vault: Boolean, val key: ByteArray, val added: Long, val resource: Resource) {
    var name by mutableStateOf(resource.name)
    var state by mutableStateOf(DownloadState.QUEUED)
    var total by mutableStateOf(resource.size)
    var received by mutableStateOf(0L)
    var speed by mutableStateOf(0L)
    var error by mutableStateOf("")
    var headers: Map<String, String> = resource.headers
    var validator: String = ""
    var selection: String = ""
    var tracks: List<SavedTrack> = emptyList()
    var subtitles by mutableStateOf<List<app.veil.subtitle.SavedSubtitle>>(emptyList())
    var subtitleSources: List<app.veil.subtitle.SubtitleTrack> = if (resource.kind == ResourceKind.SUBTITLE) emptyList() else resource.subtitles
    var subtitleFailed by mutableStateOf(false)
    /** A picker reservation's output mode; never persisted into a download record. */
    var audioExport: AudioExportFormat? = null
    var parts: List<Extent> = emptyList()
    var wrappedKey: ByteArray? = null
    internal var privateSlot: Int = if (vault) 0 else -1
    @Volatile var authorized = true
    @Volatile var stopRecording = false
    var resumeRequested = false
    var liveRecording = false
    internal var transferLease: TransferGate.Lease? = null
    val transfer = TransferRate()
    val active get() = state == DownloadState.RUNNING || state == DownloadState.RECORDING || state == DownloadState.QUEUED || state == DownloadState.WAITING_WIFI
    /** Recorded from a page's player rather than fetched from a URL; it can never be resumed. */
    val capture get() = resource.url.contains("#veil-capture-")
    val media get() = tracks.isNotEmpty()
    val pdf get() = resource.mime.equals("application/pdf", true) || name.endsWith(".pdf", true)
    val progress get() = if (total > 0) (received.toFloat() / total).coerceIn(0f, 1f) else 0f
    val allParts get() = parts + tracks.flatMap { t -> t.segments.flatMap { it.parts } } + subtitles.flatMap { it.parts }

    fun toJson(wrapped: String): JSONObject = JSONObject().put("id", id).put("k", wrapped).put("a", added)
        .put("ps",privateSlot).put("n", name).put("s", state.name).put("u", resource.url).put("p", resource.page).put("t", resource.title)
        .put("m", resource.mime).put("kind", resource.kind.name).put("total", total).put("v", validator)
        .put("sel", selection).put("e", error).put("h", JSONObject(headers)).put("audio",resource.audioUrl).put("live",liveRecording)
        .put("manifest",if (state == DownloadState.COMPLETE) "" else resource.inlineManifest)
        .put("origins",if (state == DownloadState.COMPLETE) JSONObject() else JSONObject(resource.originHeaders)).put("parts", partsJson(parts))
        .put("subtitles",JSONArray().apply { subtitles.forEach { put(it.json()) } })
        .put("subtitleSources",JSONArray().apply { subtitleSources.filter { source -> subtitles.none { it.id == source.id } }.forEach { put(it.json()) } })
        .put("subtitleFailed",subtitleFailed)
        .put("tracks", JSONArray().apply { tracks.forEach { t -> put(JSONObject().put("id", t.id).put("mime", t.mime).put("codecs", t.codecs)
            .put("segments", JSONArray().apply { t.segments.forEach { s -> put(JSONObject().put("id", s.id).put("parts", partsJson(s.parts))
                .put("duration", s.durationUs).put("init", s.init).put("disc", s.discontinuity)) } })) } })

    companion object {
        fun partsJson(parts: List<Extent>) = JSONArray().apply { parts.forEach { put(JSONObject().put("id", it.id).put("o", it.offset).put("l", it.length)) } }
        fun partsFrom(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it).let { o -> Extent(o.getString("id"), o.getLong("o"), o.getLong("l")) } }
        fun fromJson(o: JSONObject, key: ByteArray, vault: Boolean): DownloadTask {
            val h = o.optJSONObject("h") ?: JSONObject()
            val headers = h.keys().asSequence().associateWith { h.getString(it) }
            val r = Resource(o.getString("u"), o.getString("m"), o.optLong("total", -1), ResourceKind.valueOf(o.getString("kind")),
                headers, o.optString("p"), o.optString("t"), vault,subtitles = o.optJSONArray("subtitleSources")?.let { list -> (0 until list.length()).map { app.veil.subtitle.SubtitleTrack.read(list.getJSONObject(it)) } }.orEmpty(),originHeaders = o.optJSONObject("origins")?.let { origins -> origins.keys().asSequence().associateWith { key ->
                    val h = origins.getJSONObject(key); h.keys().asSequence().associateWith { h.getString(it) }
                } }.orEmpty(),audioUrl = o.optString("audio"),inlineManifest = o.optString("manifest"))
            return DownloadTask(o.getString("id"), vault, key, o.getLong("a"), r).apply {
                privateSlot = if (vault) o.optInt("ps",0) else -1
                name = o.getString("n"); total = o.optLong("total", -1); validator = o.optString("v"); selection = o.optString("sel")
                liveRecording = o.optBoolean("live")
                state = DownloadState.valueOf(o.getString("s")).let { if (it == DownloadState.RUNNING || it == DownloadState.RECORDING || it == DownloadState.QUEUED || it == DownloadState.WAITING_WIFI) DownloadState.PAUSED else it }
                error = o.optString("e"); parts = partsFrom(o.optJSONArray("parts") ?: JSONArray())
                val ts = o.optJSONArray("tracks") ?: JSONArray()
                tracks = (0 until ts.length()).map { i -> val t = ts.getJSONObject(i); val ss = t.getJSONArray("segments")
                    SavedTrack(t.getString("id"), t.getString("mime"), t.optString("codecs"), (0 until ss.length()).map { j -> val s = ss.getJSONObject(j)
                        SavedSegment(s.getString("id"), partsFrom(s.getJSONArray("parts")), s.optLong("duration"), s.optString("init").takeIf { it.isNotEmpty() && it != "null" }, s.optBoolean("disc")) }) }
                subtitles = o.optJSONArray("subtitles")?.let { list -> (0 until list.length()).map { app.veil.subtitle.SavedSubtitle.read(list.getJSONObject(it)) } }.orEmpty()
                subtitleFailed = o.optBoolean("subtitleFailed")
                received = allParts.sumOf { it.length }
                if (state == DownloadState.COMPLETE) this.headers = emptyMap()
            }
        }
    }
}
