package app.veil.download

import app.veil.R
import app.veil.core.tr
import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.InputStream
import java.util.Locale
import kotlin.math.ceil

/** All preview URIs resolve locally; there is deliberately no network fallback. */
@OptIn(UnstableApi::class)
class EncryptedSource(private val store: DownloadStore, private val task: DownloadTask) : BaseDataSource(false) {
    private var uri: Uri? = null
    private var memory: ByteArray? = null
    private var reader: DownloadStore.ExtentReader? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        check(task.authorized)
        require(dataSpec.uri.scheme == "veil" && dataSpec.uri.host == task.id)
        transferInitializing(dataSpec)
        uri = dataSpec.uri; position = dataSpec.position
        val path = dataSpec.uri.path.orEmpty()
        memory = when {
            path == "/master.m3u8" -> master(task).toByteArray()
            path.matches(Regex("/t/\\d+\\.m3u8")) -> playlist(task, path.substringAfter("/t/").substringBefore('.').toInt()).toByteArray()
            else -> null
        }
        if (memory == null) {
            val parts = if (path.startsWith("/sub/")) task.subtitles.first { it.id == path.substringAfter("/sub/").substringBefore('.') }.parts
            else if (path == "/file") task.parts else {
                val tokens = path.trim('/').split('/')
                require(tokens.size == 4 && tokens[0] == "t" && tokens[2] == "s")
                task.tracks[tokens[1].toInt()].segments[tokens[3].substringBefore('.').toInt()].parts
            }
            reader = store.reader(task, parts)
        }
        val length = memory?.size?.toLong() ?: reader!!.length
        require(position <= length)
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) length - position else minOf(dataSpec.length, length - position)
        opened = true; transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        check(task.authorized)
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n = minOf(length.toLong(), remaining).toInt()
        val data = memory
        val count = if (data != null) { data.copyInto(buffer, offset, position.toInt(), position.toInt() + n); n }
            else reader!!.read(position, buffer, offset, n)
        if (count < 0) return C.RESULT_END_OF_INPUT
        position += count; remaining -= count; bytesTransferred(count)
        return count
    }

    override fun getUri() = uri
    override fun close() {
        reader?.close(); reader = null; memory?.fill(0); memory = null; uri = null
        if (opened) { opened = false; transferEnded() }
    }

    companion object {
        fun uri(task: DownloadTask): Uri = Uri.parse("veil://${task.id}/${if (task.media) "master.m3u8" else "file"}")
        fun factory(store: DownloadStore, task: DownloadTask) = DataSource.Factory { EncryptedSource(store, task) }
        private fun segmentUri(task: DownloadTask, track: Int, segment: Int) = "veil://${task.id}/t/$track/s/$segment.bin"
        fun master(task: DownloadTask): String = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:7\n")
            val audio = task.tracks.indexOfFirst { it.id == "a" }
            if (audio >= 0) append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"Audio\",DEFAULT=YES,AUTOSELECT=YES,URI=\"veil://${task.id}/t/$audio.m3u8\"\n")
            append("#EXT-X-STREAM-INF:BANDWIDTH=10000000")
            if (audio >= 0) append(",AUDIO=\"audio\"")
            append("\nveil://${task.id}/t/0.m3u8\n")
        }
        fun playlist(task: DownloadTask, index: Int): String = buildString {
            val track = task.tracks[index]
            val media = track.segments.filterNot { it.id.startsWith("init:") }
            val target = ceil((media.maxOfOrNull { it.durationUs } ?: 1_000_000L) / 1_000_000.0).toInt().coerceAtLeast(1)
            append("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:$target\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n")
            var initialization: String? = null
            track.segments.forEachIndexed { i, segment ->
                if (segment.id.startsWith("init:")) return@forEachIndexed
                if (segment.discontinuity) append("#EXT-X-DISCONTINUITY\n")
                if (segment.init != null && initialization != segment.init) {
                    val initIndex = track.segments.indexOfFirst { it.id == segment.init }
                    require(initIndex >= 0)
                    append("#EXT-X-MAP:URI=\"${segmentUri(task, index, initIndex)}\"\n")
                    initialization = segment.init
                }
                append("#EXTINF:${String.format(Locale.ROOT, "%.6f", segment.durationUs.coerceAtLeast(1_000L) / 1_000_000.0)},\n")
                append(segmentUri(task, index, i)).append('\n')
            }
            append("#EXT-X-ENDLIST\n")
        }
    }
}

class EncryptedMediaSource(store: DownloadStore, private val task: DownloadTask, parts: List<Extent>, private val prefix: ByteArray = byteArrayOf()) : MediaDataSource() {
    private val source = store.reader(task, parts)
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        check(task.authorized) { tr(R.string.ui_locked) }
        if (size == 0) return 0
        if (position >= getSize()) return -1
        var used = 0
        if (position < prefix.size) {
            val n = minOf(size.toLong(), prefix.size - position).toInt()
            prefix.copyInto(buffer, offset, position.toInt(), position.toInt() + n); used = n
        }
        while (used < size && position + used < getSize()) {
            val n = source.read(position + used - prefix.size, buffer, offset + used, size - used)
            if (n <= 0) break
            used += n
        }
        return used
    }
    override fun getSize() = prefix.size + source.length
    override fun close() { prefix.fill(0); source.close() }
}

class DecryptedInput(store: DownloadStore, task: DownloadTask, parts: List<Extent> = task.parts) : InputStream() {
    private val reader = store.reader(task, parts)
    private var position = 0L
    override fun read(): Int {
        val b = ByteArray(1)
        return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int = reader.read(position, b, off, len).also { if (it > 0) position += it }
    override fun close() = reader.close()
}
