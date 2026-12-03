package app.veil.subtitle

import app.veil.download.Extent
import app.veil.download.DownloadTask
import app.veil.download.RemoteSegment
import org.json.JSONObject
import org.json.JSONArray
import java.security.MessageDigest

data class SubtitleTrack(val url: String,val language: String = "",val label: String = "",val mime: String = "text/vtt",
    val playlist: Boolean = false,val segments: List<RemoteSegment> = emptyList()) {
    val id get() = MessageDigest.getInstance("SHA-256").digest((url+"\n"+language).toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    fun json(): JSONObject = JSONObject().put("url",url).put("language",language).put("label",label).put("mime",mime).put("playlist",playlist)
        .put("segments",JSONArray().apply { segments.forEach { put(segmentJson(it)) } })
    companion object {
        fun read(o: JSONObject) = SubtitleTrack(o.getString("url"),o.optString("language"),o.optString("label"),o.optString("mime","text/vtt"),o.optBoolean("playlist"),
            o.optJSONArray("segments")?.let { a -> (0 until a.length()).map { segmentRead(a.getJSONObject(it)) } }.orEmpty())
        private fun segmentJson(s: RemoteSegment): JSONObject = JSONObject().put("id",s.id).put("url",s.url).put("offset",s.offset).put("length",s.length)
            .put("duration",s.durationUs).put("start",s.startUs).put("period",s.periodStartUs).put("disc",s.discontinuity)
            .put("key",s.keyUrl).put("iv",s.iv?.let { java.util.Base64.getEncoder().encodeToString(it) }).put("init",s.init?.let(::segmentJson))
        private fun segmentRead(o: JSONObject): RemoteSegment = RemoteSegment(o.getString("id"),o.getString("url"),o.optLong("offset"),o.optLong("length",-1),o.optLong("duration"),
            o.optJSONObject("init")?.let(::segmentRead),o.optBoolean("disc"),o.optString("key").takeUnless { it.isBlank() || it == "null" },
            o.optString("iv").takeUnless { it.isBlank() || it == "null" }?.let { java.util.Base64.getDecoder().decode(it) },o.optLong("start"),o.optLong("period"))
    }
}
data class SavedSubtitle(val id: String,val language: String,val label: String,val parts: List<Extent>) {
    fun json(): JSONObject = JSONObject().put("id",id).put("language",language).put("label",label).put("parts",DownloadTask.partsJson(parts))
    companion object {
        fun read(o: JSONObject) = SavedSubtitle(o.getString("id"),o.optString("language"),o.optString("label"),DownloadTask.partsFrom(o.getJSONArray("parts")))
    }
}
