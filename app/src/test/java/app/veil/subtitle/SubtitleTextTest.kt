package app.veil.subtitle

import org.junit.Assert.*
import org.junit.Test

class SubtitleTextTest {
    @Test fun srtAndVttRoundTripWithoutStyling() {
        val cues = SubtitleText.parse("1\r\n00:00:01,250 --> 00:00:03,000\r\n<b>Hello</b> &amp; 世界\r\n\r\n2\r\n00:00:04,000 --> 00:00:05,000\r\nNext\r\n")
        assertEquals(2,cues.size); assertEquals("Hello & 世界",cues[0].text)
        assertEquals(cues,SubtitleText.parse(SubtitleText.vtt(cues)))
        assertEquals(cues,SubtitleText.parse(SubtitleText.srt(cues)))
        assertTrue(SubtitleText.srt(cues).contains("00:00:01,250"))
    }
    @Test fun assBecomesTextAndRetainsItsTiming() {
        val cues = SubtitleText.parse("[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.25,0:00:03.50,Default,,0,0,0,,{\\b1}Hello\\N世界\n")
        assertEquals(listOf(SubtitleCue(1250000,3500000,"Hello\n世界")),cues)
    }
    @Test fun timestampMapsStitchLocalSegmentTimelines() {
        fun vtt(stamp: Long) = "WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:$stamp\n\n00:01.000 --> 00:02.000\nText\n"
        val cues = SubtitleText.merge(listOf(SubtitleChunk(vtt(900000),0,10000000),SubtitleChunk(vtt(1800000),10000000,10000000)))
        assertEquals(listOf(1000000L,11000000L),cues.map { it.startUs })
        assertEquals(listOf(2000000L,12000000L),cues.map { it.endUs })
    }
    @Test fun mpegTimestampWrapAndDiscontinuitiesDoNotJumpBackwards() {
        fun vtt(stamp: Long) = "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:$stamp,LOCAL:00:00:00.000\n\n00:00.000 --> 00:01.000\nText\n"
        val cues = SubtitleText.merge(listOf(SubtitleChunk(vtt((1L shl 33)-90000)),SubtitleChunk(vtt(90000),2000000),SubtitleChunk(vtt(180000),20000000,discontinuity = true)))
        assertEquals(listOf(0L,2000000L,20000000L),cues.map { it.startUs })
    }
    @Test fun malformedCuesNotesAndStylesAreNotDisplayed() {
        val source = "WEBVTT\n\nNOTE hidden\n00:00.000 --> 00:01.000\nNot a cue\n\nSTYLE\n::cue { color: red }\n\n00:04.000 --> 00:02.000\nBackwards\n\n00:05.000 --> 00:06.000\nVisible\n"
        assertEquals(listOf("Visible"),SubtitleText.parse(source).map { it.text })
    }
}
