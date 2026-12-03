package app.veil.download

import app.veil.R
import app.veil.core.tr
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer

class OriginalExportRequired : Exception()

class Exporter(private val context: Context, private val store: DownloadStore) {
    /** A picker reservation authorizes only these completed files, without retaining the vault DEK. */
    fun reserve(task: DownloadTask): DownloadTask {
        check(task.authorized && task.state == DownloadState.COMPLETE)
        return DownloadTask(task.id, task.vault, task.key.copyOf(), task.added, task.resource.copy(headers = emptyMap())).apply {
            privateSlot = task.privateSlot
            name = task.name; state = DownloadState.COMPLETE; total = task.total; received = task.received
            headers = emptyMap(); tracks = task.tracks; parts = task.parts
            subtitles = task.subtitles
            audioExport = task.audioExport
        }
    }

    suspend fun export(task: DownloadTask, uri: Uri, original: Boolean = false, onProgress: (Float) -> Unit = {}) {
        var lastTime = 0L
        var last = 0f
        onProgress(0f)
        exportContent(task, uri, original) { value ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastTime >= 100) {
                last = maxOf(last, value.coerceIn(0f, 0.99f)); lastTime = now
                onProgress(last)
            }
        }
        onProgress(1f)
    }

    private suspend fun exportContent(task: DownloadTask, uri: Uri, original: Boolean, progress: (Float) -> Unit) {
        check(task.authorized)
        if (task.audioExport?.extension == "mp3") { exportMp3(task,uri,progress); return }
        if ((!task.media && task.audioExport == null) || original) {
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw DownloadFailure(tr(R.string.ui_could_not_write_file))
            out.use { output ->
                val parts = if (task.media) task.tracks.first().segments.filterNot { it.id.startsWith("init:") }.flatMap { it.parts } else task.parts
                DecryptedInput(store, task, ordered(parts)).use { input ->
                    val buffer = ByteArray(CryptoFile.BLOCK)
                    var written = 0L
                    val length = parts.sumOf { it.length }.coerceAtLeast(1)
                    try { while (true) {
                        currentCoroutineContext().ensureActive(); val n = input.read(buffer); if (n < 0) break
                        output.write(buffer, 0, n); written += n; progress(written.toFloat() / length * 0.99f)
                    } }
                    finally { buffer.fill(0) }
                }
            }
            return
        }
        var scratch: EncryptedScratch? = null
        val headers = SavedTsHeaders(store, task)
        val tracks = mediaTracks(task)
        var descriptor = runCatching { context.contentResolver.openFileDescriptor(uri, "rwt") }.getOrNull()
        val seekable = descriptor?.let { runCatching { Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_SET) }.isSuccess } == true
        if (!seekable) {
            descriptor?.close()
            if (canExportOriginal(task)) throw OriginalExportRequired()
            scratch = EncryptedScratch(context, store.directory)
            descriptor = scratch.descriptor
        }
        val muxFraction = if (scratch == null) 0.99f else 0.8f
        var consumed = 0L
        val mediaBytes = task.allParts.sumOf { it.length }.coerceAtLeast(1)
        try { descriptor!!.use { pfd ->
            if (TsMuxer.supports(task) && (task.audioExport == null || task.audioExport?.extension == "m4a")) {
                TsMuxer.write(store, task, pfd.fileDescriptor,audioOnly = task.audioExport != null) { progress(it * muxFraction) }
            } else {
            val muxer = MediaMuxer(pfd.fileDescriptor, task.audioExport?.container ?: MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outputs = mutableMapOf<String, Int>()
            val formats = mutableMapOf<Int, MediaFormat>()
            val audioOutputs = mutableSetOf<Int>()
            val audioDurations = mutableMapOf<Int, Long>()
            var started = false
            try {
                // Inspect each stream's first segment before starting the platform muxer.
                for (track in tracks) {
                    val first = track.segments.firstOrNull { !it.id.startsWith("init:") } ?: continue
                    withExtractor(task, track, first, headers) { extractor ->
                        for (i in 0 until extractor.trackCount) {
                            val format = extractor.getTrackFormat(i)
                            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                            if (task.audioExport != null && !mime.startsWith("audio/")) continue
                            if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                            if (track.id == "v" && task.tracks.any { it.id == "a" } && mime.startsWith("audio/")) continue
                            if (mime == "audio/mpeg") throw OriginalExportRequired()
                            if (mime == "audio/mp4a-latm") format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
                            val key = "${track.id}:${mime.substringBefore('/')}"
                            if (key !in outputs) {
                                val output = muxer.addTrack(format)
                                outputs[key] = output
                                formats[output] = format
                                if (mime.startsWith("audio/")) {
                                    audioOutputs += output
                                    val rate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
                                    audioDurations[output] = 1024L * 1_000_000 / rate.coerceAtLeast(1)
                                }
                            }
                        }
                    }
                }
                if (outputs.isEmpty()) throw DownloadFailure(tr(R.string.ui_could_not_read_media_tracks))
                muxer.start(); started = true
                val buffer = ByteBuffer.allocateDirect(16 * 1024 * 1024)
                val info = MediaCodec.BufferInfo()
                for (track in tracks) {
                    var baseUs = 0L
                    val nextAudioTime = mutableMapOf<Int, Long>()
                    data class AudioClock(val rate: Int, val startUs: Long, var samples: Long = 0) {
                        fun time() = startUs + samples * 1_000_000L / rate
                    }
                    val adtsClocks = mutableMapOf<Int, AudioClock>()
                    for (segment in track.segments.filterNot { it.id.startsWith("init:") }) {
                        currentCoroutineContext().ensureActive()
                        var sampleEnd = baseUs
                        withExtractor(task, track, segment, headers) { extractor ->
                            val mapping = mutableMapOf<Int, Int>()
                            for (i in 0 until extractor.trackCount) {
                                val format = extractor.getTrackFormat(i)
                                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                                if (track.id == "v" && task.tracks.any { it.id == "a" } && mime.startsWith("audio/")) continue
                                outputs["${track.id}:${mime.substringBefore('/')}"]?.let {
                                    if (!compatible(formats.getValue(it), format)) throw OriginalExportRequired()
                                    mapping[i] = it; extractor.selectTrack(i)
                                }
                            }
                            var origin: Long? = null
                            val audioOrigins = mutableMapOf<Int, Long>()
                            val audioStarts = mutableMapOf<Int, Long>()
                            val previousAudioInput = mutableMapOf<Int, Long>()
                            val adtsStarted = mutableSetOf<Int>()
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val inputTrack = extractor.sampleTrackIndex
                                if (inputTrack < 0) break
                                val target = mapping[inputTrack] ?: break
                                buffer.clear()
                                val n = extractor.readSampleData(buffer, 0)
                                if (n < 0) break
                                consumed += n
                                progress((consumed.toFloat() / mediaBytes).coerceAtMost(1f) * muxFraction)
                                require(n <= buffer.capacity())
                                val time = extractor.sampleTime
                                if (origin == null) origin = time
                                val nominal = (baseUs + time - origin!!).coerceAtLeast(0L)
                                val adts = if (target in audioOutputs) AdtsAccessUnits.parse(buffer, n) else null
                                if (adts != null) {
                                    if (adtsStarted.add(target) && segment.discontinuity) adtsClocks.remove(target)
                                    for (frame in adts) {
                                        val clock = adtsClocks.getOrPut(target) { AudioClock(frame.rate, maxOf(nominal, nextAudioTime[target] ?: 0L)) }
                                        if (clock.rate != frame.rate) throw OriginalExportRequired()
                                        val pts = clock.time()
                                        info.set(frame.offset, frame.length, pts, 0)
                                        buffer.position(0); buffer.limit(n)
                                        muxer.writeSampleData(target, buffer, info)
                                        clock.samples += frame.samples
                                        nextAudioTime[target] = clock.time(); sampleEnd = maxOf(sampleEnd, pts)
                                    }
                                    extractor.advance()
                                    continue
                                }
                                val pts = if (target in audioOutputs) {
                                    // A TS extractor can rebase each segment independently. Stitch
                                    // complete audio frames instead of overlapping their timestamps.
                                    val first = audioOrigins.getOrPut(target) { time }
                                    val start = audioStarts.getOrPut(target) {
                                        val next = nextAudioTime[target]
                                        if (next == null) nominal else if (segment.discontinuity) maxOf(nominal, next) else next
                                    }
                                    previousAudioInput.put(target, time)?.let { previous ->
                                        val delta = time - previous
                                        if (delta in 1..1_000_000) audioDurations[target] = delta
                                    }
                                    (start + time - first).also { nextAudioTime[target] = it + audioDurations.getValue(target) }
                                } else nominal
                                info.set(0, n, pts, if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                                buffer.position(0); buffer.limit(n)
                                muxer.writeSampleData(target, buffer, info)
                                sampleEnd = maxOf(sampleEnd, pts)
                                extractor.advance()
                            }
                        }
                        baseUs = if (segment.durationUs > 0) baseUs + segment.durationUs else sampleEnd + 1
                    }
                }
                muxer.stop(); started = false
            } catch (e: IllegalArgumentException) { throw OriginalExportRequired() }
            finally { if (started) runCatching { muxer.stop() }; muxer.release() }
            }
        }
            if (scratch != null) {
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw DownloadFailure(tr(R.string.ui_could_not_write_file))
                output.use { scratch.copyTo(it) { fraction -> progress(muxFraction + fraction * (0.99f - muxFraction)) } }
            }
        } finally { scratch?.close() }
    }

    private suspend fun withExtractor(task: DownloadTask, track: SavedTrack, segment: SavedSegment, headers: SavedTsHeaders, action: suspend (MediaExtractor) -> Unit) {
        val init = segment.init?.let { id -> track.segments.firstOrNull { it.id == id } }
        val parts = ordered(init?.parts.orEmpty() + segment.parts)
        EncryptedMediaSource(store, task, parts, headers.prefix(track, segment)).use { source ->
            val extractor = MediaExtractor()
            try { extractor.setDataSource(source); action(extractor) } finally { extractor.release() }
        }
    }

    private fun mediaTracks(task: DownloadTask) = task.tracks.ifEmpty {
        listOf(SavedTrack("v",task.resource.mime,segments = listOf(SavedSegment("full",task.parts))))
    }
    private suspend fun exportMp3(task: DownloadTask,uri: Uri,progress: (Float) -> Unit) {
        val output = context.contentResolver.openOutputStream(uri,"wt") ?: throw DownloadFailure(tr(R.string.ui_could_not_write_file))
        output.use { out ->
            // Preserve an existing MP3 byte for byte, including its metadata.
            if (!task.media && task.resource.mime.substringBefore(';') == "audio/mpeg") {
                DecryptedInput(store,task).use { input ->
                    val buffer = ByteArray(65536); var written = 0L
                    try { while (true) { currentCoroutineContext().ensureActive(); val n = input.read(buffer); if (n < 0) break
                        out.write(buffer,0,n); written += n; progress(written.toFloat()/task.received.coerceAtLeast(1)) } }
                    finally { buffer.fill(0) }
                }
            } else {
                val headers = SavedTsHeaders(store,task)
                val buffer = ByteBuffer.allocate(4*1024*1024)
                var written = 0L; var found = false
                for (track in mediaTracks(task).filter { it.id != "v" || task.tracks.none { it.id == "a" } })
                    for (segment in track.segments.filterNot { it.id.startsWith("init:") }) withExtractor(task,track,segment,headers) { extractor ->
                        val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "audio/mpeg" }
                            ?: return@withExtractor
                        found = true; extractor.selectTrack(index)
                        while (true) {
                            currentCoroutineContext().ensureActive(); buffer.clear(); val n = extractor.readSampleData(buffer,0); if (n < 0) break
                            out.write(buffer.array(),0,n); written += n; progress((written.toFloat()/task.received.coerceAtLeast(1)).coerceAtMost(.99f)); extractor.advance()
                        }
                    }
                buffer.array().fill(0)
                if (!found) throw DownloadFailure(tr(R.string.audio_unavailable))
            }
        }
    }

    fun mime(task: DownloadTask, original: Boolean = false): String = when {
        task.audioExport != null -> task.audioExport!!.mime
        task.resource.kind == app.veil.browser.ResourceKind.SUBTITLE -> "text/vtt"
        task.media -> if (original) "video/mp2t" else "video/mp4"
        task.resource.mime.isNotBlank() -> task.resource.mime
        else -> "application/octet-stream"
    }
    fun filename(task: DownloadTask, original: Boolean = false): String = if (task.audioExport != null) task.name.substringBeforeLast('.')+"."+task.audioExport!!.extension
        else if (original && task.media) task.name.substringBeforeLast('.') + ".ts" else task.name
    fun canExportOriginal(task: DownloadTask) = task.audioExport == null && task.tracks.size == 1 && task.tracks.first().mime == "video/mp2t" && task.tracks.first().segments.none { it.init != null }
    private fun compatible(a: MediaFormat, b: MediaFormat): Boolean {
        if (a.getString(MediaFormat.KEY_MIME) != b.getString(MediaFormat.KEY_MIME)) return false
        for (key in listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT, MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT)) {
            if (a.containsKey(key) != b.containsKey(key) || (a.containsKey(key) && a.getInteger(key) != b.getInteger(key))) return false
        }
        for (i in 0..2) {
            val x = a.getByteBuffer("csd-$i")?.duplicate()
            val y = b.getByteBuffer("csd-$i")?.duplicate()
            if (x != y) return false
        }
        return true
    }
    companion object {
        fun ordered(parts: List<Extent>): List<Extent> {
            var at = 0L
            return parts.map { it.copy(offset = at).also { at += it.length } }
        }
    }
}
