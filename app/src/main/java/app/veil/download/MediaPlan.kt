package app.veil.download

import app.veil.R
import app.veil.core.tr
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Representation
import app.veil.browser.Resource
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.net.URI

data class RemoteSegment(val id: String, val url: String, val offset: Long = 0, val length: Long = -1,
    val durationUs: Long = 0, val init: RemoteSegment? = null, val discontinuity: Boolean = false,
    val keyUrl: String? = null, val iv: ByteArray? = null,val startUs: Long = 0,val periodStartUs: Long = 0)
data class RemoteTrack(val id: String, val mime: String, val codecs: String = "", val playlist: String? = null,
    val segments: List<RemoteSegment> = emptyList())
data class MediaVariant(val id: String, val height: Int, val bitrate: Int, val tracks: List<RemoteTrack>,val subtitles: List<app.veil.subtitle.SubtitleTrack> = emptyList()) {
    val label get() = if (height > 0) "${height}p" else tr(R.string.ui_original_quality)
}
data class MediaPlan(val variants: List<MediaVariant>, val live: Boolean, val durationUs: Long, val reloadMs: Long = 3000) {
    fun choose(id: String) = variants.firstOrNull { it.id == id } ?: variants.maxByOrNull { it.height * 1_000_000L + it.bitrate } ?: throw DownloadFailure(tr(R.string.ui_no_downloadable_media))
}

@OptIn(UnstableApi::class)
class MediaPlanner(private val fetcher: Fetcher) {
    suspend fun inspect(owner: String, resource: Resource): MediaPlan {
        if (resource.audioUrl.isNotEmpty()) return MediaPlan(listOf(MediaVariant("paired",0,0,listOf(
            RemoteTrack("v",resource.mime,segments = listOf(RemoteSegment("full:v",resource.url))),
            RemoteTrack("a","audio/mp4",segments = listOf(RemoteSegment("full:a",resource.audioUrl))),
        ))),false,0)
        if (resource.inlineManifest.isNotEmpty()) return if (resource.inlineManifest.trimStart().startsWith("#EXTM3U")) parseHls(resource.url,resource.inlineManifest) else parseDash(resource.url,resource.inlineManifest)
        val document = fetcher.document(owner, resource.url, resource.headers)
        return if (document.text.trimStart().startsWith("#EXTM3U")) parseHls(document.url, document.text) else parseDash(document.url, document.text)
    }

    suspend fun load(owner: String, resource: Resource, selection: String): MediaPlan {
        val plan = inspect(owner, resource)
        val selected = plan.choose(selection)
        var live = plan.live
        var duration = plan.durationUs
        var reload = plan.reloadMs
        val tracks = selected.tracks.map { track ->
            val url = track.playlist ?: return@map track
            val document = fetcher.document(owner, url, scopedHeaders(resource, url))
            val child = parseHls(document.url, document.text)
            live = live || child.live; duration = maxOf(duration, child.durationUs); reload = minOf(reload, child.reloadMs)
            val loaded = child.choose("").tracks.single()
            track.copy(playlist = null, mime = loaded.mime, segments = loaded.segments)
        }
        return MediaPlan(listOf(selected.copy(tracks = tracks)), live, duration, reload)
    }

    fun parseHls(url: String, text: String): MediaPlan {
        if (Regex("#EXT-X-(?:SESSION-)?KEY:.*(?:METHOD=(?!NONE(?:,|$)|AES-128(?:,|$))|KEYFORMAT=\"(?!identity\"))").containsMatchIn(text)) {
            throw DownloadFailure(tr(R.string.ui_drm_content_is_not_supported),drm = true)
        }
        val playlist = HlsPlaylistParser().parse(Uri.parse(url), ByteArrayInputStream(text.toByteArray()))
        if (playlist is HlsMultivariantPlaylist) {
            if (playlist.sessionKeyDrmInitData.isNotEmpty()) throw DownloadFailure(tr(R.string.ui_drm_content_is_not_supported),drm = true)
            val variants = playlist.variants.map { v ->
                val video = RemoteTrack("v", "video/mp2t", v.format.codecs.orEmpty(), v.url.toString())
                val audio = playlist.audios.filter { it.groupId == v.audioGroupId && it.url != null }
                    .maxByOrNull { (if (it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) 1_000_000 else 0) + it.format.bitrate }
                val tracks = listOf(video) + listOfNotNull(audio?.let { a -> RemoteTrack("a", "audio/aac", a.format.codecs.orEmpty(), a.url.toString()) })
                val subtitles = playlist.subtitles.filter { it.groupId == v.subtitleGroupId && it.url != null }.map { s ->
                    app.veil.subtitle.SubtitleTrack(s.url.toString(),s.format.language.orEmpty(),s.name,"text/vtt",playlist = true)
                }
                MediaVariant(v.url.toString(), v.format.height, v.format.bitrate.coerceAtLeast(0), tracks,subtitles)
            }
            return MediaPlan(variants, false, 0)
        }
        val p = playlist as? HlsMediaPlaylist ?: throw DownloadFailure(tr(R.string.ui_invalid_playlist))
        if (p.protectionSchemes != null || p.segments.any { it.drmInitData != null }) throw DownloadFailure(tr(R.string.ui_drm_content_is_not_supported),drm = true)
        fun convert(s: HlsMediaPlaylist.Segment, id: String, disc: Boolean): RemoteSegment {
            val key = s.fullSegmentEncryptionKeyUri?.let { URI(url).resolve(it).toString() }
            val iv = s.encryptionIV?.let(::iv)
            return RemoteSegment(id, URI(url).resolve(s.url).toString(), s.byteRangeOffset, s.byteRangeLength,
                s.durationUs, null, disc, key, iv,startUs = s.relativeStartTimeUs)
        }
        var previous = p.discontinuitySequence
        val segments = p.segments.filterNot { it.hasGapTag }.mapIndexed { i, s ->
            val sequence = p.mediaSequence + p.segments.indexOf(s)
            val disc = p.discontinuitySequence + s.relativeDiscontinuitySequence
            val init = s.initializationSegment?.let { init -> convert(init,
                "init:${init.url}:${init.byteRangeOffset}:${init.byteRangeLength}:${init.encryptionIV}", false) }
            convert(s, "hls:$sequence", i > 0 && disc != previous).copy(init = init).also { previous = disc }
        }
        val first = segments.firstOrNull()
        val path = first?.url?.substringBefore('?').orEmpty()
        val mime = when {
            first?.init != null || path.endsWith(".mp4", true) || path.endsWith(".m4s", true) -> "video/mp4"
            path.endsWith(".aac", true) -> "audio/aac"
            path.endsWith(".mp3", true) -> "audio/mpeg"
            path.endsWith(".vtt", true) -> "text/vtt"
            else -> "video/mp2t"
        }
        return MediaPlan(listOf(MediaVariant(url, 0, 0, listOf(RemoteTrack("v", mime, segments = segments)))),
            !p.hasEndTag, p.durationUs, (p.targetDurationUs / 2000).coerceIn(1000, 5000))
    }

    fun parseDash(url: String, text: String): MediaPlan {
        if (text.contains("<!DOCTYPE", true) || text.contains("<!ENTITY", true)) throw DownloadFailure(tr(R.string.ui_invalid_playlist))
        if (text.contains("ContentProtection", true)) throw DownloadFailure(tr(R.string.ui_drm_content_is_not_supported),drm = true)
        val manifest = DashManifestParser().parse(Uri.parse(url), ByteArrayInputStream(text.toByteArray()))
        if (manifest.periodCount == 0) throw DownloadFailure(tr(R.string.ui_empty_playlist))
        val first = manifest.getPeriod(0)
        val videos = first.adaptationSets.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { it.representations }
        val audios = first.adaptationSets.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { it.representations }
        val choices = videos.ifEmpty { audios }
        val subtitles = first.adaptationSets.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { it.representations }.map { choice ->
            val segments = (0 until manifest.periodCount).flatMap { i ->
                val period = manifest.getPeriod(i)
                val selected = period.adaptationSets.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { it.representations }
                    .firstOrNull { it.format.language == choice.format.language && it.format.sampleMimeType == choice.format.sampleMimeType } ?: return@flatMap emptyList()
                val offset = (period.startMs-first.startMs)*1000
                dashSegments(selected,manifest.getPeriodDurationUs(i),manifest.dynamic,"${period.id ?: period.startMs}",i > 0)
                    .map { it.copy(startUs = it.startUs+offset,periodStartUs = offset) }
            }
            app.veil.subtitle.SubtitleTrack(segments.firstOrNull()?.url ?: choice.baseUrls.first().url,
                choice.format.language.orEmpty(),choice.format.label.orEmpty(),choice.format.sampleMimeType ?: "text/vtt",segments = segments)
        }
        val variants = choices.map { choice ->
            val videoSegments = mutableListOf<RemoteSegment>()
            val audioSegments = mutableListOf<RemoteSegment>()
            var audioCodecs = ""
            for (i in 0 until manifest.periodCount) {
                val period = manifest.getPeriod(i)
                val duration = manifest.getPeriodDurationUs(i)
                fun pick(type: Int, preferred: Representation): Representation? = period.adaptationSets.filter { it.type == type }
                    .flatMap { it.representations }.filter { it.format.drmInitData == null }
                    .minByOrNull { kotlin.math.abs(it.format.height - preferred.format.height) * 1_000_000L + kotlin.math.abs(it.format.bitrate - preferred.format.bitrate) }
                val video = pick(if (videos.isEmpty()) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_VIDEO, choice)
                if (video != null) videoSegments += dashSegments(video, duration, manifest.dynamic, "${period.id ?: period.startMs}", i > 0)
                if (videos.isNotEmpty() && audios.isNotEmpty()) {
                    val audio = pick(C.TRACK_TYPE_AUDIO, audios.maxBy { it.format.bitrate })
                    if (audio != null) {
                        audioCodecs = audio.format.codecs.orEmpty()
                        audioSegments += dashSegments(audio, duration, manifest.dynamic, "${period.id ?: period.startMs}", i > 0)
                    }
                }
            }
            val tracks = listOf(RemoteTrack("v", if (videos.isEmpty()) "audio/mp4" else "video/mp4", choice.format.codecs.orEmpty(), segments = videoSegments)) +
                if (audioSegments.isEmpty()) emptyList() else listOf(RemoteTrack("a", "audio/mp4", audioCodecs, segments = audioSegments))
            MediaVariant(choice.format.id ?: choice.format.height.toString(), choice.format.height, choice.format.bitrate.coerceAtLeast(0), tracks,subtitles)
        }
        return MediaPlan(variants, manifest.dynamic, if (manifest.durationMs > 0) manifest.durationMs * 1000 else 0,
            manifest.minUpdatePeriodMs.coerceIn(1000, 5000))
    }

    private fun dashSegments(r: Representation, duration: Long, live: Boolean, period: String, discontinuity: Boolean): List<RemoteSegment> {
        if (r.format.drmInitData != null) throw DownloadFailure(tr(R.string.ui_drm_content_is_not_supported),drm = true)
        val base = r.baseUrls.first().url
        val index = r.index
        val initialization = r.initializationUri?.let { init -> RemoteSegment("init:$period:${r.format.id}", init.resolveUriString(base), init.start, init.length) }
        if (index == null) {
            val target = initialization?.url ?: base
            return listOf(RemoteSegment("dash:$period:${r.format.id}:full", target, durationUs = duration.coerceAtLeast(0), discontinuity = discontinuity))
        }
        val now = System.currentTimeMillis() * 1000
        var first = if (live) index.getFirstAvailableSegmentNum(duration, now) else index.firstSegmentNum
        var count = if (live) index.getAvailableSegmentCount(duration, now) else index.getSegmentCount(duration)
        if (count < 0 || count > 100_000) throw DownloadFailure(tr(R.string.ui_playlist_is_too_large))
        if (live && count > 1000) { first += count - 1000; count = 1000 }
        return (0 until count).map { n ->
            val number = first + n
            val ranged = index.getSegmentUrl(number)
            val target = ranged.resolveUriString(base)
            val containedInit = initialization != null && initialization.url == target && ranged.start == 0L &&
                (ranged.length < 0 || ranged.length >= initialization.offset + initialization.length)
            RemoteSegment("dash:$period:${r.format.id}:$number", target, ranged.start, ranged.length,
                index.getDurationUs(number, duration), if (containedInit) null else initialization, discontinuity && n == 0L,startUs = index.getTimeUs(number))
        }
    }

    companion object {
        fun iv(value: String): ByteArray {
            val n = BigInteger(value.removePrefix("0x").removePrefix("0X"), 16)
            require(n.signum() >= 0 && n.bitLength() <= 128)
            val bytes = n.toByteArray()
            return ByteArray(16).also { val count = minOf(16, bytes.size); bytes.copyInto(it, 16 - count, bytes.size - count) }
        }
        fun scopedHeaders(resource: Resource, url: String): Map<String, String> = if (Fetcher.sameOrigin(resource.url, url)) resource.headers
            else resource.originHeaders.entries.firstOrNull { Fetcher.sameOrigin(it.key,url) }?.value
                ?: resource.headers.filterKeys { it.lowercase() !in setOf("cookie", "authorization", "proxy-authorization") }
    }
}
