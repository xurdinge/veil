package app.veil.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.nio.ByteBuffer
import java.io.RandomAccessFile
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.*
import androidx.media3.extractor.mp4.Mp4Extractor

/** Synthetic fixtures only: determine whether platform MP4 muxing produces readable text tracks. */
class SubtitleMuxerProbeTest {
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun media3Tracks(file: File): List<String> {
        val result = mutableListOf<String>()
        val extractor = Mp4Extractor()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int,type: Int): TrackOutput = object : TrackOutput by DiscardingTrackOutput() {
                override fun format(format: Format) { result += "$type/${format.sampleMimeType}" }
            }
            override fun endTracks() { }
            override fun seekMap(seekMap: SeekMap) { }
        })
        try { RandomAccessFile(file,"r").use { data ->
            val reader = DataReader { buffer,offset,count -> data.read(buffer,offset,count) }
            var input = DefaultExtractorInput(reader,0,file.length())
            val position = PositionHolder()
            while (true) when (extractor.read(input,position)) {
                Extractor.RESULT_END_OF_INPUT -> break
                Extractor.RESULT_SEEK -> { data.seek(position.position); input = DefaultExtractorInput(reader,position.position,file.length()) }
            }
        } } finally { extractor.release() }
        return result
    }
    @Test fun reportPlatformTextTrackSupport() {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        val instrument = InstrumentationRegistry.getInstrumentation()
        val source = File.createTempFile("subtitle-probe-source",".mp4",instrument.targetContext.cacheDir)
        try {
            source.outputStream().use { out ->
                for (part in listOf("download/fmp4/init.mp4","download/fmp4/index0.m4s"))
                    instrument.context.assets.open(part).use { it.copyTo(out) }
            }
            val results = mutableListOf<String>()
            for (mime in listOf("text/vtt","application/x-subrip","text/3gpp","application/x-quicktime-tx3g","application/ttml+xml")) {
                val target = File.createTempFile("subtitle-probe-output",".mp4",instrument.targetContext.cacheDir)
                val video = MediaExtractor()
                var muxer: MediaMuxer? = null
                try {
                    video.setDataSource(source.absolutePath)
                    val input = (0 until video.trackCount).first { video.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
                    video.selectTrack(input)
                    muxer = MediaMuxer(target.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    val v = muxer.addTrack(video.getTrackFormat(input))
                    val text = muxer.addTrack(MediaFormat.createSubtitleFormat(mime,"en"))
                    muxer.start()
                    val buffer = ByteBuffer.allocate(1024*1024)
                    val length = video.readSampleData(buffer,0)
                    assertTrue(length > 0)
                    muxer.writeSampleData(v,buffer,MediaCodec.BufferInfo().apply { set(0,length,0,MediaCodec.BUFFER_FLAG_KEY_FRAME) })
                    val caption = byteArrayOf(0,5)+"probe".toByteArray()
                    muxer.writeSampleData(text,ByteBuffer.wrap(caption),MediaCodec.BufferInfo().apply { set(0,caption.size,0,0) })
                    muxer.stop(); muxer.release(); muxer = null
                    val check = MediaExtractor()
                    try {
                        check.setDataSource(target.absolutePath)
                        results += "$mime: "+(0 until check.trackCount).map { check.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }.joinToString()+"; Media3="+media3Tracks(target)
                    } finally { check.release() }
                } catch (e: Exception) { results += "$mime: rejected (${e.javaClass.simpleName})" }
                finally { runCatching { muxer?.release() }; video.release(); target.delete() }
            }
            assertEquals(5,results.size)
            instrument.sendStatus(0,Bundle().apply { putString("subtitle_muxer_result",results.joinToString("\n")) })
        } finally { source.delete() }
    }
}
