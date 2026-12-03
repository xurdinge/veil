package app.veil.download

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer

data class AudioExportFormat(val sourceMime: String,val mime: String,val extension: String,val container: Int?) {
    val webm get() = extension == "webm"
}
object AudioExport {
    fun format(mime: String): AudioExportFormat? = when (mime) {
        "audio/mp4a-latm","audio/aac" -> AudioExportFormat(mime,"audio/mp4","m4a",MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        "audio/mpeg" -> AudioExportFormat(mime,"audio/mpeg","mp3",null)
        "audio/opus","audio/vorbis" -> AudioExportFormat(mime,"audio/webm","webm",MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM)
        else -> null
    }
    fun inspect(store: DownloadStore,task: DownloadTask): AudioExportFormat? {
        if (!task.authorized || task.state != DownloadState.COMPLETE) return null
        val headers = SavedTsHeaders(store,task)
        for (track in task.tracks.ifEmpty { listOf(SavedTrack("v",task.resource.mime,segments = listOf(SavedSegment("full",task.parts)))) }
            .sortedBy { if (it.id == "a") 0 else 1 }) {
            val segment = track.segments.firstOrNull { !it.id.startsWith("init:") } ?: continue
            val init = segment.init?.let { id -> track.segments.firstOrNull { it.id == id } }
            val parts = Exporter.ordered(init?.parts.orEmpty()+segment.parts)
            EncryptedMediaSource(store,task,parts,headers.prefix(track,segment)).use { source ->
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(source)
                    for (i in 0 until extractor.trackCount) {
                        val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) return format(mime)
                    }
                } finally { extractor.release() }
            }
        }
        return null
    }
}
