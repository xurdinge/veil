package app.veil.browser

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.*
import app.veil.core.AppLanguage
import java.util.Locale

internal data class SpeechVoice(val id: String,val locale: Locale,val network: Boolean,val installed: Boolean = true)
internal interface SpeechBackend {
    fun initialize(ready: (Boolean) -> Unit)
    fun voices(): List<SpeechVoice>
    fun speak(text: String,voice: SpeechVoice,rate: Float,done: () -> Unit,error: () -> Unit)
    fun stop()
    fun shutdown()
}

/** Text exists only for this reading session. A network voice is never selected as a fallback. */
class ReaderTts internal constructor(private val create: () -> SpeechBackend,private val post: (() -> Unit) -> Unit) {
    constructor(context: Context) : this({ AndroidSpeech(context.applicationContext) },{ action -> Handler(Looper.getMainLooper()).post(action) })
    var speaking by mutableStateOf(false); private set
    var paused by mutableStateOf(false); private set
    var rate by mutableFloatStateOf(1f); private set
    var owner: Long? = null; private set
    private var backend: SpeechBackend? = null
    private var ready = false
    private var chunks = emptyList<String>()
    private var index = 0
    private var epoch = 0L
    private var utterance = 0L
    private var locale = Locale.getDefault()
    private var unavailable: () -> Unit = {}

    fun start(items: List<String>,language: String = "",tabId: Long = 0,onUnavailable: () -> Unit = {}) {
        stop()
        chunks = items.flatMap { text ->
            val result = mutableListOf<String>(); var offset = 0
            while (offset < text.length) {
                var end = minOf(offset+3000,text.length)
                if (end < text.length && Character.isHighSurrogate(text[end-1])) end--
                text.substring(offset,end).trim().takeIf(String::isNotEmpty)?.let(result::add); offset = end
            }
            result
        }.take(1000)
        if (chunks.isEmpty()) { onUnavailable(); return }
        locale = language.takeIf(String::isNotBlank)?.let(Locale::forLanguageTag)?.takeIf { it.language.isNotBlank() } ?: AppLanguage.locale
        unavailable = onUnavailable; owner = tabId; speaking = true
        if (backend == null) {
            val engine = create(); backend = engine
            engine.initialize { success -> post {
                if (backend !== engine) return@post
                ready = success
                if (!success) {
                    backend = null; engine.shutdown(); fail()
                } else if (speaking && !paused) speakCurrent()
            } }
        } else if (ready) speakCurrent()
    }
    private fun fail() { val notify = unavailable; stop(); notify() }
    private fun speakCurrent() {
        val engine = backend ?: return
        val voice = selectVoice(engine.voices(),locale) ?: run { fail(); return }
        if (!speaking || paused || index !in chunks.indices) return
        val generation = epoch; val ticket = ++utterance
        engine.speak(chunks[index],voice,rate,{ post {
            if (epoch == generation && utterance == ticket && speaking && !paused) {
                index++; if (index >= chunks.size) stop() else speakCurrent()
            }
        } },{ post { if (epoch == generation && utterance == ticket) fail() } })
    }
    fun togglePause() {
        if (!speaking) return
        paused = !paused; utterance++
        if (paused) backend?.stop() else if (ready) speakCurrent()
    }
    fun cycleRate() {
        val rates = listOf(.75f,1f,1.25f,1.5f,2f)
        rate = rates[(rates.indexOf(rate)+1)%rates.size]
        if (speaking && !paused && ready) { utterance++; backend?.stop(); speakCurrent() }
    }
    fun stop() {
        epoch++; utterance++; speaking = false; paused = false; owner = null
        chunks = emptyList(); index = 0; unavailable = {}; backend?.stop()
    }
    fun stop(tabId: Long) { if (owner == tabId) stop() }
    fun shutdown() { stop(); backend?.shutdown(); backend = null; ready = false }
    companion object {
        internal fun selectVoice(voices: List<SpeechVoice>,locale: Locale): SpeechVoice? = voices.filter {
            !it.network && it.installed && it.locale.language == locale.language
        }.maxByOrNull { if (it.locale == locale) 2 else if (it.locale.country == locale.country) 1 else 0 }
    }
}

private class AndroidSpeech(private val context: Context) : SpeechBackend {
    private var engine: TextToSpeech? = null
    private var ticket = 0L
    private val callbacks = mutableMapOf<String,Pair<() -> Unit,() -> Unit>>()
    override fun initialize(ready: (Boolean) -> Unit) {
        engine = TextToSpeech(context) { status -> Handler(Looper.getMainLooper()).post {
            engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { synchronized(callbacks) { callbacks.remove(id) }?.first?.invoke() }
                @Deprecated("Platform callback") override fun onError(id: String?) { synchronized(callbacks) { callbacks.remove(id) }?.second?.invoke() }
            })
            ready(status == TextToSpeech.SUCCESS)
        } }
    }
    override fun voices() = engine?.voices.orEmpty().map {
        SpeechVoice(it.name,it.locale,it.isNetworkConnectionRequired,it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true)
    }
    override fun speak(text: String,voice: SpeechVoice,rate: Float,done: () -> Unit,error: () -> Unit) {
        val tts = engine ?: run { error(); return }
        val selected = tts.voices?.firstOrNull { it.name == voice.id && !it.isNetworkConnectionRequired &&
            it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true } ?: run { error(); return }
        stop(); val id = (++ticket).toString()
        synchronized(callbacks) { callbacks[id] = done to error }
        if (tts.setVoice(selected) == TextToSpeech.ERROR || tts.setSpeechRate(rate) == TextToSpeech.ERROR ||
            tts.speak(text,TextToSpeech.QUEUE_FLUSH,Bundle().apply { putBoolean(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS,false) },id) == TextToSpeech.ERROR) {
            synchronized(callbacks) { callbacks.remove(id) }; error()
        }
    }
    override fun stop() { synchronized(callbacks) { callbacks.clear() }; engine?.stop() }
    override fun shutdown() { stop(); engine?.shutdown(); engine = null }
}
