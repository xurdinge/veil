package app.veil.browser

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class ReaderTtsTest {
    private class Engine : SpeechBackend {
        lateinit var initialized: (Boolean) -> Unit
        val spoken = mutableListOf<String>()
        val completions = mutableListOf<() -> Unit>()
        var closed = false
        var voices = listOf(SpeechVoice("offline",Locale.US,false))
        override fun initialize(ready: (Boolean) -> Unit) { initialized = ready }
        override fun voices() = voices
        override fun speak(text: String,voice: SpeechVoice,rate: Float,done: () -> Unit,error: () -> Unit) {
            assertFalse(voice.network); spoken += text; completions += done
        }
        override fun stop() {}
        override fun shutdown() { closed = true }
    }
    @Test fun requiresAnOfflineVoiceInTheArticleLanguage() {
        val engine = Engine().apply { voices = listOf(SpeechVoice("network",Locale.JAPAN,true),SpeechVoice("other",Locale.US,false),SpeechVoice("not-installed",Locale.JAPAN,false,false)) }
        val speech = ReaderTts({engine},{it()}); var unavailable = 0
        speech.start(listOf("日本語"),"ja",42) { unavailable++ }; engine.initialized(true)
        assertEquals(1,unavailable); assertFalse(speech.speaking); assertNull(speech.owner); assertTrue(engine.spoken.isEmpty())
    }
    @Test fun stoppingBeforeInitializationCannotStartLateSpeech() {
        val engine = Engine(); val speech = ReaderTts({engine},{it()})
        speech.start(listOf("secret"),"en",42); speech.stop(); engine.initialized(true)
        assertTrue(engine.spoken.isEmpty()); assertFalse(speech.speaking)
    }
    @Test fun aFailedEngineCanBeReinitialized() {
        val engines = mutableListOf<Engine>(); val speech = ReaderTts({Engine().also(engines::add)},{it()})
        speech.start(listOf("first"),"en"); engines[0].initialized(false)
        assertTrue(engines[0].closed)
        speech.start(listOf("second"),"en"); engines[1].initialized(true)
        assertEquals(listOf("second"),engines[1].spoken); assertTrue(speech.speaking)
    }
    @Test fun lateCallbacksCannotAdvanceAnotherTabOrResumePausedSpeech() {
        val engine = Engine(); val speech = ReaderTts({engine},{it()})
        speech.start(listOf("old","old-next"),"en",1); engine.initialized(true)
        val old = engine.completions.last()
        speech.start(listOf("new","new-next"),"en",2); old()
        assertEquals(listOf("old","new"),engine.spoken); assertEquals(2L,speech.owner)
        val pending = engine.completions.last(); speech.togglePause(); pending()
        assertTrue(speech.paused); assertEquals(2,engine.spoken.size)
        speech.togglePause(); assertEquals("new",engine.spoken.last())
        engine.completions.last()(); assertEquals("new-next",engine.spoken.last())
        speech.stop(1); assertTrue(speech.speaking)
        speech.stop(2); assertFalse(speech.speaking)
    }
    @Test fun longTextKeepsUnicodeBoundariesAndOnlyQueuesOneChunk() {
        val engine = Engine(); val speech = ReaderTts({engine},{it()})
        val text = "a".repeat(2999)+"\uD83D\uDE00"+"b".repeat(3000)
        speech.start(listOf(text),"en"); engine.initialized(true)
        assertEquals(1,engine.spoken.size)
        engine.completions.last()(); engine.completions.last()()
        assertEquals(text,engine.spoken.joinToString("")); assertTrue(engine.spoken.all { it.length <= 3000 })
        engine.completions.last()(); assertFalse(speech.speaking)
    }
    @Test fun shutdownDiscardsPendingEngineAndRateDoesNotChangeTheSession() {
        val engine = Engine(); val speech = ReaderTts({engine},{it()})
        speech.start(listOf("one","two"),"en",9); engine.initialized(true)
        val previous = engine.completions.last(); speech.cycleRate(); previous()
        assertEquals(1.25f,speech.rate); assertEquals(listOf("one","one"),engine.spoken)
        speech.shutdown(); engine.completions.last()(); assertTrue(engine.closed); assertNull(speech.owner)
    }
}
