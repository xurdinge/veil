package app.veil.subtitle

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.*
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/** DASH text samples are decoded in memory with the same parsers Media3 uses for playback. */
@OptIn(UnstableApi::class)
object SubtitleSamples {
    fun text(bytes: ByteArray,mime: String,offsetUs: Long,durationUs: Long): List<SubtitleCue> {
        require(!String(bytes,Charsets.UTF_8).contains(Regex("<!DOCTYPE|<!ENTITY",RegexOption.IGNORE_CASE)))
        return parsed(bytes,Format.Builder().setSampleMimeType(mime).build(),offsetUs,durationUs)
    }
    private fun parsed(bytes: ByteArray,format: Format,offsetUs: Long,durationUs: Long): List<SubtitleCue> {
        if (format.sampleMimeType == MimeTypes.APPLICATION_TTML)
            require(!String(bytes,Charsets.UTF_8).contains(Regex("<!DOCTYPE|<!ENTITY",RegexOption.IGNORE_CASE)))
        val parser = DefaultSubtitleParserFactory().create(format)
        val subtitle = parser.parseToLegacySubtitle(bytes,0,bytes.size)
        return (0 until subtitle.eventTimeCount).flatMap { index ->
            val start = subtitle.getEventTime(index)
            val end = if (index+1 < subtitle.eventTimeCount) subtitle.getEventTime(index+1) else durationUs
            if (end <= start) emptyList() else subtitle.getCues(start).mapNotNull { cue ->
                cue.text?.toString()?.takeIf { it.isNotBlank() }?.let { SubtitleCue((offsetUs+start).coerceAtLeast(0),(offsetUs+end).coerceAtLeast(0),it) }
            }
        }
    }
    fun fragmented(bytes: ByteArray,startUs: Long,durationUs: Long,periodUs: Long): List<SubtitleCue> {
        data class Sample(val time: Long,val data: ByteArray,val format: Format)
        val samples = mutableListOf<Sample>()
        val extractor = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED,FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int,type: Int): TrackOutput {
                if (type != C.TRACK_TYPE_TEXT) return DiscardingTrackOutput()
                return object : TrackOutput {
                    var format: Format? = null
                    var buffer = ByteArray(65536)
                    var used = 0
                    private fun room(length: Int) {
                        require(used.toLong()+length <= 16*1024*1024)
                        if (used+length > buffer.size) buffer = buffer.copyOf(maxOf(used+length,buffer.size*2))
                    }
                    override fun format(format: Format) { this.format = format }
                    override fun sampleData(input: DataReader,length: Int,allowEndOfInput: Boolean,sampleDataPart: Int): Int {
                        room(length); val n = input.read(buffer,used,length)
                        if (n < 0) { if (!allowEndOfInput) throw java.io.EOFException(); return C.RESULT_END_OF_INPUT }
                        used += n; return n
                    }
                    override fun sampleData(input: ParsableByteArray,length: Int,sampleDataPart: Int) { room(length); input.readBytes(buffer,used,length); used += length }
                    override fun sampleMetadata(timeUs: Long,flags: Int,size: Int,offset: Int,cryptoData: TrackOutput.CryptoData?) {
                        require(cryptoData == null && flags and C.BUFFER_FLAG_ENCRYPTED == 0)
                        require(size >= 0 && offset >= 0 && size+offset <= used)
                        format?.let { samples += Sample(timeUs,buffer.copyOfRange(used-offset-size,used-offset),it) }
                        buffer.copyInto(buffer,0,used-offset,used); buffer.fill(0,offset,used); used = offset
                    }
                }
            }
            override fun endTracks() { }
            override fun seekMap(seekMap: SeekMap) { }
        })
        try {
            var at = 0
            val reader = DataReader { buffer,offset,count ->
                if (at >= bytes.size) -1 else minOf(count,bytes.size-at).also { bytes.copyInto(buffer,offset,at,at+it); at += it }
            }
            var input = DefaultExtractorInput(reader,0,bytes.size.toLong())
            val position = PositionHolder()
            while (true) when (extractor.read(input,position)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> { require(position.position in 0..bytes.size.toLong()); at = position.position.toInt(); input = DefaultExtractorInput(reader,position.position,bytes.size.toLong()) }
            }
            val first = samples.firstOrNull()?.time ?: 0
            return samples.flatMapIndexed { index,sample ->
                val offset = if (sample.format.sampleMimeType == MimeTypes.APPLICATION_TTML) periodUs else startUs+sample.time-first
                val duration = samples.getOrNull(index+1)?.time?.minus(sample.time) ?: (durationUs-(sample.time-first)).coerceAtLeast(0)
                parsed(sample.data,sample.format,offset,duration)
            }
        } finally { extractor.release(); samples.forEach { it.data.fill(0) } }
    }
}
