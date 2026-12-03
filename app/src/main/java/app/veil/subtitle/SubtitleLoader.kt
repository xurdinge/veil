package app.veil.subtitle

import app.veil.browser.Resource
import app.veil.download.Fetcher
import app.veil.download.MediaPlanner
import app.veil.download.RemoteSegment
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class SubtitleLoader(private val fetcher: Fetcher,private val planner: MediaPlanner) {
    suspend fun load(owner: String,resource: Resource,track: SubtitleTrack,beforeRequest: suspend () -> Unit = {}): ByteArray {
        val segments = if (track.segments.isNotEmpty()) track.segments else if (track.playlist || track.url.substringBefore('?').endsWith(".m3u8",true)) {
            beforeRequest()
            val doc = fetcher.document(owner,track.url,MediaPlanner.scopedHeaders(resource,track.url))
            planner.parseHls(doc.url,doc.text).choose("").tracks.single().segments
        } else listOf(RemoteSegment("subtitle",track.url))
        val chunks = mutableListOf<SubtitleChunk>()
        val samples = mutableListOf<SubtitleCue>()
        val keys = mutableMapOf<String,ByteArray>()
        var loaded = 0L
        suspend fun bytes(segment: RemoteSegment): ByteArray {
            beforeRequest()
            val response = fetcher.get(owner,segment.url,MediaPlanner.scopedHeaders(resource,segment.url),
                segment.offset.takeIf { segment.length >= 0 },if (segment.length >= 0) segment.offset+segment.length-1 else null)
            val raw = try {
                if (segment.length >= 0) require(response.status == 206 && response.header("Content-Range")?.startsWith("bytes ${segment.offset}-") == true)
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(65536)
                try { while (true) {
                    val n = response.body.read(buffer); if (n < 0) break
                    loaded += n; require(loaded <= 32*1024*1024)
                    out.write(buffer,0,n)
                }; out.toByteArray() } finally { buffer.fill(0); out.close() }
            } finally { fetcher.release(owner,response) }
            val keyUrl = segment.keyUrl ?: return raw
            val key = keys[keyUrl] ?: fetcher.bytes(owner,keyUrl,MediaPlanner.scopedHeaders(resource,keyUrl),16).also { require(it.size == 16); keys[keyUrl] = it }
            return try { Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),IvParameterSpec(requireNotNull(segment.iv)))
            }.doFinal(raw) } finally { raw.fill(0) }
        }
        try {
            for (segment in segments) {
                val body = bytes(segment)
                val init = segment.init?.let { bytes(it) }
                try {
                    val binary = init != null || track.mime.contains("mp4") || body.size >= 8 && String(body,4,4,Charsets.US_ASCII) in listOf("ftyp","styp","moof","moov")
                    if (binary) {
                        val combined = if (init == null) body else init+body
                        try { samples += SubtitleSamples.fragmented(combined,segment.startUs,segment.durationUs,segment.periodStartUs) }
                        finally { if (combined !== body) combined.fill(0) }
                    } else {
                        val text = SubtitleText.decode(body)
                        if (track.mime.contains("ttml") || Regex("<(?:[a-zA-Z]+:)?tt(?:\\s|>)").containsMatchIn(text))
                            samples += SubtitleSamples.text(body,"application/ttml+xml",segment.periodStartUs,segment.durationUs)
                        else chunks += SubtitleChunk(text,segment.startUs,segment.durationUs,segment.discontinuity)
                    }
                } finally { body.fill(0); init?.fill(0) }
            }
            val cues = (SubtitleText.merge(chunks)+samples).distinct().sortedBy { it.startUs }
            require(cues.isNotEmpty() && cues.size <= 100000)
            return SubtitleText.vtt(cues).toByteArray().also { require(it.size <= 16*1024*1024) }
        } finally { keys.values.forEach { it.fill(0) } }
    }
}
