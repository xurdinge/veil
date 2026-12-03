package app.veil.subtitle

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

data class SubtitleCue(val startUs: Long,val endUs: Long,val text: String)
data class SubtitleChunk(val text: String,val startUs: Long = 0,val durationUs: Long = 0,val discontinuity: Boolean = false)

/** Text-only normalization. No HTML renderer, script evaluation, files or external entity loading. */
object SubtitleText {
    private val timing = Regex("(?m)^\\s*((?:\\d+:)?\\d{1,2}:\\d{2}[.,]\\d{1,3})\\s*-->\\s*((?:\\d+:)?\\d{1,2}:\\d{2}[.,]\\d{1,3})[^\\n]*$")
    fun decode(bytes: ByteArray): String {
        require(bytes.size <= 16*1024*1024)
        if (bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) return String(bytes,2,bytes.size-2,Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) return String(bytes,2,bytes.size-2,Charsets.UTF_16BE)
        return runCatching { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
            .getOrElse { String(bytes,charset("GB18030")) }.removePrefix("\uFEFF")
    }
    fun parse(text: String): List<SubtitleCue> {
        val source = text.removePrefix("\uFEFF").replace("\r\n","\n").replace('\r','\n')
        if (source.contains(Regex("(?im)^\\s*\\[Events\\]"))) return ass(source)
        val clean = source.replace(Regex("(?ms)^(?:NOTE(?:[ \\t][^\\n]*)?|STYLE|REGION)\\n.*?(?:\\n\\s*\\n|$)"),"\n")
        val matches = timing.findAll(clean).toList()
        return matches.mapNotNull { match ->
            val start = time(match.groupValues[1]) ?: return@mapNotNull null
            val end = time(match.groupValues[2]) ?: return@mapNotNull null
            var from = match.range.last+1
            while (from < clean.length && clean[from] == '\n') from++
            val until = clean.indexOf("\n\n",from).takeIf { it >= 0 } ?: clean.length
            val body = clean.substring(from,until).trim()
            val plain = plain(body)
            if (end <= start || plain.isBlank()) null else SubtitleCue(start,end,plain)
        }.distinct().sortedBy { it.startUs }
    }
    private fun ass(source: String): List<SubtitleCue> {
        var events = false
        var fields = listOf("layer","start","end","style","name","marginl","marginr","marginv","effect","text")
        return buildList {
            for (line in source.lineSequence()) {
                if (line.trim().startsWith('[')) { events = line.trim().equals("[Events]",true); continue }
                if (!events) continue
                if (line.startsWith("Format:",true)) { fields = line.substringAfter(':').split(',').map { it.trim().lowercase(Locale.ROOT) }; continue }
                if (!line.startsWith("Dialogue:",true)) continue
                val values = line.substringAfter(':').trimStart().split(',',limit = fields.size)
                fun value(name: String) = fields.indexOf(name).takeIf { it >= 0 }?.let(values::getOrNull)
                val start = value("start")?.let(::time) ?: continue
                val end = value("end")?.let(::time) ?: continue
                val body = value("text").orEmpty()
                    .replace(Regex("\\{[^}]*\\\\p[1-9][^}]*\\}.*?(?:\\{[^}]*\\\\p0[^}]*\\}|$)"),"")
                    .replace(Regex("\\{[^}]*\\}"),"").replace("\\N","\n").replace("\\n","\n").replace("\\h"," ")
                val text = plain(body)
                if (end > start && text.isNotBlank()) add(SubtitleCue(start,end,text))
            }
        }.distinct().sortedBy { it.startUs }
    }
    fun merge(chunks: List<SubtitleChunk>): List<SubtitleCue> {
        var origin: Long? = null
        var previous = 0L
        var wraps = 0L
        val wrap = 1L shl 33
        return chunks.flatMap { chunk ->
            val cues = parse(chunk.text)
            val map = Regex("(?m)^X-TIMESTAMP-MAP[^\\n]*").find(chunk.text)?.value
            val fields = map?.let { Regex("(LOCAL|MPEGTS):([^,\\s]+)").findAll(it).associate { v -> v.groupValues[1] to v.groupValues[2] } }
            val stamp = fields?.get("MPEGTS")?.toLongOrNull()?.takeIf { it in 0 until wrap }
            val local = fields?.get("LOCAL")?.let(::time)
            val offset = if (stamp != null && local != null) {
                if (chunk.discontinuity) { origin = null; wraps = 0 }
                if (stamp < previous-(wrap/2)) wraps += wrap
                previous = stamp
                val mapped = (stamp+wraps)*1_000_000L/90000-local
                if (origin == null) origin = mapped-chunk.startUs
                mapped-origin!!
            } else if (chunk.startUs > 0 && cues.firstOrNull()?.startUs?.let { it >= chunk.startUs &&
                    (chunk.durationUs <= 0 || it < chunk.startUs+chunk.durationUs) } == true) 0 else chunk.startUs
            cues.mapNotNull { cue ->
                val start = (cue.startUs+offset).coerceAtLeast(0)/1000*1000
                val end = (cue.endUs+offset).coerceAtLeast(0)/1000*1000
                if (end > start) cue.copy(startUs = start,endUs = end) else null
            }
        }.distinct().sortedWith(compareBy({it.startUs},{it.endUs},{it.text}))
    }
    fun vtt(cues: List<SubtitleCue>): String = "WEBVTT\n\n"+cues.joinToString("\n\n",postfix = if (cues.isEmpty()) "" else "\n") {
        "${clock(it.startUs,'.')} --> ${clock(it.endUs,'.')}\n${escape(it.text)}"
    }
    fun srt(cues: List<SubtitleCue>): String = cues.mapIndexed { i,cue ->
        "${i+1}\n${clock(cue.startUs,',')} --> ${clock(cue.endUs,',')}\n${cue.text}"
    }.joinToString("\n\n",postfix = if (cues.isEmpty()) "" else "\n")
    private fun escape(text: String) = text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
    private fun plain(text: String): String = text.replace(Regex("<[^>]*>"),"")
        .replace("&nbsp;"," ").replace("&lt;","<").replace("&gt;",">").replace("&quot;","\"").replace("&#39;","'").replace("&amp;","&")
        .filter { !it.isISOControl() || it == '\n' || it == '\t' }.trim()
    private fun time(value: String): Long? = runCatching {
        val parts = value.trim().replace(',','.').split(':')
        require(parts.size in 2..3)
        val seconds = parts.last().split('.')
        val hours = if (parts.size == 3) parts[0].toLong() else 0L
        val minutes = parts[parts.size-2].toLong(); val sec = seconds[0].toLong()
        require(hours in 0..9999 && minutes in 0..59 && sec in 0..59)
        Math.addExact(Math.multiplyExact(hours*3600+minutes*60+sec,1_000_000L),seconds.getOrNull(1).orEmpty().padEnd(3,'0').take(3).toLongOrNull().orEmptyLong()*1000)
    }.getOrNull()
    private fun Long?.orEmptyLong() = this ?: 0L
    private fun clock(us: Long,separator: Char): String {
        val ms = us.coerceAtLeast(0)/1000
        return String.format(Locale.ROOT,"%02d:%02d:%02d%c%03d",ms/3600000,ms/60000%60,ms/1000%60,separator,ms%1000)
    }
}
