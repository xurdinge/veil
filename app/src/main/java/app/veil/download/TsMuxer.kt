package app.veil.download

import app.veil.R
import app.veil.core.tr
import android.media.MediaCodec
import android.media.MediaMuxer
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.EOFException
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** Streams continuous TS into platform MP4 without native TS scanning or whole-file buffering. */
@OptIn(UnstableApi::class)
internal object TsMuxer {
    fun supports(task: DownloadTask): Boolean = task.tracks.singleOrNull()?.let { track ->
        track.mime == "video/mp2t" && track.segments.isNotEmpty() && track.segments.none { it.init != null || it.discontinuity || it.id.startsWith("init:") }
    } == true

    suspend fun write(store: DownloadStore, task: DownloadTask, fd: FileDescriptor,audioOnly: Boolean = false, progress: (Float) -> Unit = {}) {
        val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val tracks = linkedMapOf<Int, Output>()
        val waiting = ArrayDeque<Sample>()
        var waitingBytes = 0
        var endedTracks = false
        var started = false
        val info = MediaCodec.BufferInfo()
        val annexB = AnnexBAccessUnits()
        fun write(track: Output, data: ByteArray, offset: Int, size: Int, time: Long, flags: Int) {
            val nal = track.format?.sampleMimeType in listOf("video/avc", "video/hevc")
            val bytes = if (nal) annexB.normalize(data, offset, size) else ByteBuffer.wrap(data)
            info.set(if (nal) 0 else offset, if (nal) bytes.remaining() else size, time.coerceAtLeast(0),
                if (flags and C.BUFFER_FLAG_KEY_FRAME != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(track.index, bytes, info)
        }
        fun start() {
            if (started || !endedTracks || tracks.isEmpty() || tracks.values.any { it.format == null }) return
            tracks.values.forEach { track ->
                val format = track.format!!
                if (format.sampleMimeType == "audio/mpeg") throw OriginalExportRequired()
                val platformFormat = MediaFormatUtil.createMediaFormatFromFormat(format)
                if (format.sampleMimeType == "video/avc" || format.sampleMimeType == "video/hevc") {
                    format.initializationData.forEachIndexed { index, data ->
                        val normalized = annexB.normalize(data, 0, data.size)
                        val copy = ByteArray(normalized.remaining()).also { normalized.get(it) }
                        platformFormat.setByteBuffer("csd-$index", ByteBuffer.wrap(copy))
                    }
                }
                track.index = muxer.addTrack(platformFormat)
                if (format.rotationDegrees != 0 && format.sampleMimeType.orEmpty().startsWith("video/")) muxer.setOrientationHint(format.rotationDegrees)
            }
            muxer.start(); started = true
            waiting.forEach { sample -> write(sample.track, sample.data, 0, sample.data.size, sample.time, sample.flags); sample.data.fill(0) }
            waiting.clear(); waitingBytes = 0
        }
        fun sample(track: Output, data: ByteArray, offset: Int, size: Int, time: Long, flags: Int) {
            start()
            if (started) write(track, data, offset, size, time, flags)
            else {
                waitingBytes += size
                if (waitingBytes > 8 * 1024 * 1024) throw OriginalExportRequired()
                waiting += Sample(track, data.copyOfRange(offset, offset + size), time, flags)
            }
        }
        val extractor = TsExtractor(TsExtractor.MODE_HLS, TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
            SubtitleParser.Factory.UNSUPPORTED, TimestampAdjuster(0), DefaultTsPayloadReaderFactory(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                if (type != C.TRACK_TYPE_VIDEO && type != C.TRACK_TYPE_AUDIO) return DiscardingTrackOutput()
                if (audioOnly && type != C.TRACK_TYPE_AUDIO) return DiscardingTrackOutput()
                return tracks.getOrPut(id) { Output({ start() }, { track, bytes, offset, size, time, flags -> sample(track, bytes, offset, size, time, flags) }) }
            }
            override fun endTracks() { endedTracks = true; start() }
            override fun seekMap(seekMap: SeekMap) { }
        })
        try {
            val parts = Exporter.ordered(task.tracks.single().segments.flatMap { it.parts })
            val length = parts.sumOf { it.length }.coerceAtLeast(1)
            var consumed = 0L
            DecryptedInput(store, task, parts).use { input ->
                val reader = DefaultExtractorInput(DataReader { data, offset, count ->
                    input.read(data, offset, count).also { if (it > 0) { consumed += it; progress(consumed.toFloat() / length) } }
                }, 0, C.LENGTH_UNSET.toLong())
                val position = PositionHolder()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    when (extractor.read(reader, position)) {
                        Extractor.RESULT_END_OF_INPUT -> break
                        Extractor.RESULT_SEEK -> throw OriginalExportRequired()
                    }
                }
            }
            start()
            if (!started) throw OriginalExportRequired()
            muxer.stop(); started = false
        } catch (_: IllegalArgumentException) { throw OriginalExportRequired() }
        finally {
            extractor.release()
            if (started) runCatching { muxer.stop() }
            muxer.release()
            annexB.clear()
            tracks.values.forEach { it.clear() }; waiting.forEach { it.data.fill(0) }
        }
    }

    private class Sample(val track: Output, val data: ByteArray, val time: Long, val flags: Int)
    private class Output(private val changed: () -> Unit,
        private val emit: (Output, ByteArray, Int, Int, Long, Int) -> Unit) : TrackOutput {
        var format: Format? = null
        var index = -1
        private var data = ByteArray(64 * 1024)
        private var used = 0
        override fun format(format: Format) {
            val previous = this.format
            if (previous != null && (previous.sampleMimeType != format.sampleMimeType || previous.width != format.width || previous.height != format.height ||
                previous.sampleRate != format.sampleRate || previous.channelCount != format.channelCount || previous.initializationData.size != format.initializationData.size ||
                previous.initializationData.indices.any { !previous.initializationData[it].contentEquals(format.initializationData[it]) })) throw OriginalExportRequired()
            this.format = format; changed()
        }
        private fun room(length: Int) {
            if (used.toLong() + length > 16 * 1024 * 1024) throw OriginalExportRequired()
            if (used + length > data.size) data = data.copyOf(maxOf(data.size * 2, used + length))
        }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            room(length)
            val n = input.read(data, used, length)
            if (n < 0) { if (!allowEndOfInput) throw EOFException(); return C.RESULT_END_OF_INPUT }
            used += n; return n
        }
        override fun sampleData(input: ParsableByteArray, length: Int, sampleDataPart: Int) {
            room(length); input.readBytes(data, used, length); used += length
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            if (cryptoData != null || flags and C.BUFFER_FLAG_ENCRYPTED != 0) throw DownloadFailure(tr(R.string.ui_drm_content_is_not_supported),drm = true)
            val start = used - offset - size
            check(start >= 0 && offset >= 0)
            if (size > 0 && timeUs != C.TIME_UNSET) emit(this, data, start, size, timeUs, flags)
            data.copyInto(data, 0, used - offset, used)
            data.fill(0, offset, used); used = offset
        }
        fun clear() { data.fill(0); used = 0 }
    }
}
