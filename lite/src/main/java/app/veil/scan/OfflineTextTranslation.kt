package app.veil.scan

import android.os.Build
import android.os.CancellationSignal
import android.view.translation.*
import androidx.annotation.RequiresApi
import app.veil.core.Engine
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Prefer an installed, verified pack, then the Android on-device service. */
class OfflineTextTranslation {
    private var session: LocalTranslator? = null
    private var local:Bergamot? = null
    var progress:suspend (String,Long,Long)->Unit = { _,_,_ -> }
    suspend fun prepare(from:String,to:String,allowDownload:Boolean=false):JSONObject {
        close()
        val route = TranslationPacks.route(from,to)
        val missing = route.isEmpty() || TranslationPacks.missing(route) > 0
        if (missing && Build.VERSION.SDK_INT >= 31) {
            try { session = LocalTranslator.create(from,to) }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { }
            if (session != null) return JSONObject().put("ok",true)
        }
        if (route.isEmpty()) return JSONObject().put("ok",false)
        if (missing && !allowDownload) return JSONObject().put("ok",false).put("reason","missing")
        if (missing) for (pack in route) TranslationPacks.install(pack) { done,total -> progress(pack.code,done,total) }
        val translator = Bergamot()
        try { translator.prepare(route); local = translator }
        catch (e:Throwable) { translator.close(); throw e }
        return JSONObject().put("ok",true)
    }
    suspend fun translate(texts:List<String>):List<String> {
        local?.let { return it.translate(texts) }
        check(Build.VERSION.SDK_INT >= 31)
        return checkNotNull(session).translate(texts)
    }
    suspend fun close() {
        local?.close()
        local = null
        if (Build.VERSION.SDK_INT >= 31) session?.close()
        session = null
    }
    companion object {
        suspend fun supported(from:String,to:String) = Build.VERSION.SDK_INT >= 31 && LocalTranslator.find(from,to) != null
    }
}

@RequiresApi(31)
private class LocalTranslator(private val translator:Translator) {
    fun close() = translator.destroy()
    suspend fun translate(texts:List<String>):List<String> {
        val result = mutableListOf<String>()
        for (part in texts.chunked(12)) {
            val request = TranslationRequest.Builder().setTranslationRequestValues(part.map { TranslationRequestValue.forText(it) }).build()
            val reply = withTimeoutOrNull(30000) {
                suspendCancellableCoroutine<TranslationResponse> { c ->
                    val signal = CancellationSignal()
                    c.invokeOnCancellation { signal.cancel() }
                    translator.translate(request,signal,Engine.context.mainExecutor) { response -> if (c.isActive) c.resume(response) }
                }
            } ?: error("Translator timeout")
            check(reply.translationStatus == TranslationResponse.TRANSLATION_STATUS_SUCCESS)
            part.forEachIndexed { i,text -> result += reply.translationResponseValues[i]?.text?.toString()?.takeIf { it.isNotEmpty() } ?: text }
        }
        return result
    }
    companion object {
        private val service get() = Engine.context.getSystemService(TranslationManager::class.java)
        suspend fun capabilities():List<TranslationCapability> = withContext(Dispatchers.IO) {
            runCatching {
                service?.getOnDeviceTranslationCapabilities(TranslationSpec.DATA_FORMAT_TEXT,TranslationSpec.DATA_FORMAT_TEXT)
                    ?.filter { it.state == TranslationCapability.STATE_ON_DEVICE }.orEmpty()
            }.getOrDefault(emptyList())
        }
        suspend fun find(from:String,to:String):TranslationCapability? {
            fun matches(spec:TranslationSpec,code:String) = spec.locale.toLanguageTag() == code ||
                spec.locale.language == code.substringBefore('-') && (spec.locale.script.isEmpty() || !code.contains('-'))
            return capabilities().firstOrNull { matches(it.sourceSpec,from) && matches(it.targetSpec,to) }
        }
        suspend fun create(from:String,to:String):LocalTranslator? {
            val pair = find(from,to) ?: return null
            val manager = service ?: return null
            val request = TranslationContext.Builder(pair.sourceSpec,pair.targetSpec).build()
            return withTimeoutOrNull(15000) {
                suspendCancellableCoroutine { c ->
                    manager.createOnDeviceTranslator(request,Engine.context.mainExecutor) {
                        if (c.isActive) c.resume(it?.let(::LocalTranslator)) else it?.destroy()
                    }
                }
            }
        }
    }
}
