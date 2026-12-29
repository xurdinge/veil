package app.veil.browser

import app.veil.R
import app.veil.core.tr
import androidx.compose.runtime.*
import app.veil.core.Prefs
import app.veil.core.AppLanguage
import java.util.Locale
import app.veil.scan.OfflineTextTranslation
import app.veil.scan.TranslationPacks
import app.veil.download.links.evaluate
import org.json.JSONArray
import kotlinx.coroutines.*

class PageTranslation {
    var source by mutableStateOf("")
    var target by mutableStateOf("")
    var busy by mutableStateOf(false)
    var translated by mutableStateOf(false)
    var offered by mutableStateOf(false)
    var suppressAuto by mutableStateOf(false)
    var request = 0
    var nodeKey = ""
    private var pageUrl = ""
    var error by mutableStateOf<String?>(null)
    fun reset(url: String = "") { request++; nodeKey = ""; if (url != pageUrl) suppressAuto = false; pageUrl = url; source = ""; target = ""; busy = false; translated = false; offered = false; error = null }
    fun detect(value: String,prefs: Prefs) {
        val code = value.replace('_','-').lowercase(Locale.ROOT)
        if (code.matches(Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]+)*"))) {
            source = if (code.startsWith("zh")) if (code.split('-').any { it in setOf("tw","hk","mo","hant") }) "zh-Hant" else "zh-Hans" else code.substringBefore('-')
            offered = prefs.translationMode > 0 && source != prefs.translationTarget
        }
    }
    companion object {
        // Only a language tag leaves the page. Fall back to a bounded local sample.
        const val DETECT = """(() => {
            const language = document.documentElement.lang ||
                document.querySelector('meta[http-equiv="content-language" i]')?.content ||
                document.querySelector('meta[property="og:locale"]')?.content || '';
            if (language.trim() && language !== 'und') return language.trim().split(',')[0];
            if (!document.body) return '';
            const walker = document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);
            let text = '';
            for (let i=0;i<160 && text.length<2000 && walker.nextNode();i++) {
                const n=walker.currentNode;
                if(!n.parentElement.closest('script,style,noscript,code,textarea,[contenteditable]')) text += ' '+n.data.slice(0,500);
            }
            for (const [code,re] of [['ja',/[ぁ-ヿ]/g],['ko',/[가-힣]/g],['zh-Hans',/[一-鿿]/g],
                ['ru',/[А-Яа-яЁё]/g],['ar',/[ء-ي]/g],['en',/\b(the|this|is|it|that|a|you|are|and|of|to|in)\b/gi]]) {
                if ((text.match(re)||[]).length >= 4) return code;
            }
            return '';
        })()"""
    }
}

data class TranslationLanguage(val code: String, val localizedDisplayName: String)
data class TranslationModel(val language: TranslationLanguage, val isDownloaded: Boolean, val size: Long)
data class TranslationDownload(val code: String, val completed: Long = 0, val total: Long = 0) {
    val fraction get() = if (total > 0) (completed.toFloat()/total).coerceIn(0f,1f) else 0f
}
class PageTranslations(private val prefs: Prefs) {
    val commonLanguages = listOf("en","zh-Hans","zh-Hant","ja","ko","ru","fr","de","es","pt","ar")
    var tab by mutableStateOf<Tab?>(null)
    var languages by mutableStateOf<List<TranslationLanguage>>(emptyList())
    var targets by mutableStateOf<List<TranslationLanguage>>(emptyList())
    var models by mutableStateOf<List<TranslationModel>>(emptyList())
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var download by mutableStateOf<TranslationDownload?>(null)
        private set
    val downloadErrors = mutableStateMapOf<String,String>()
    val targetLabel get() = label(prefs.translationTarget)
    fun label(code: String):String = when (code) {
        "zh-Hans" -> tr(R.string.ui_simplified_chinese); "zh-Hant" -> tr(R.string.ui_traditional_chinese); "en" -> tr(R.string.ui_english); "ja" -> tr(R.string.ui_japanese); "ko" -> tr(R.string.ui_korean)
        "fr" -> tr(R.string.ui_french); "de" -> tr(R.string.ui_german); "es" -> tr(R.string.ui_spanish); "ru" -> tr(R.string.ui_russian); "pt" -> tr(R.string.ui_portuguese); "ar" -> tr(R.string.ui_arabic)
        else -> if ('_' in code) label(code.substringBefore('_'))+" → "+label(code.substringAfter('_')) else Locale.forLanguageTag(code).getDisplayName(AppLanguage.locale).ifBlank { code }
    }
    suspend fun load() {
        busy = true; error = null
        try {
            val installed = TranslationPacks.installed()
            languages = commonLanguages.map { TranslationLanguage(it,label(it)) }
            targets = languages
            models = commonLanguages.drop(1).flatMap { listOf("en_$it","${it}_en") }.map { code ->
                TranslationModel(TranslationLanguage(code,label(code)),code in installed,TranslationPacks.catalog.getValue(code).bytes)
            }
        } finally { busy = false }
    }
    suspend fun downloadSize(source: String):Long {
        val to = prefs.translationTarget
        val route = TranslationPacks.route(source,to)
        val bytes = TranslationPacks.missing(route)
        if (route.isNotEmpty() && bytes == 0L || OfflineTextTranslation.supported(source,to)) return 0
        check(route.isNotEmpty())
        return bytes
    }
    suspend fun translate(selected: Tab,source: String,allowDownload: Boolean) {
        val state = selected.translation
        if (state.busy || !selected.session.isOpen) return
        if (state.nodeKey.isNotEmpty()) restore(selected)
        val request = ++state.request
        state.busy = true; state.error = null; state.suppressAuto = false
        val service = OfflineTextTranslation()
        val target = prefs.translationTarget
        val web = selected.session.view
        val key = "v"+java.util.UUID.randomUUID().toString().replace("-","")
        fun active() = selected.session.isOpen && state.request == request
        var reporting = false
        service.progress = { code,done,total -> withContext(Dispatchers.Main.immediate) {
            if (active() && (download == null || reporting)) {
                reporting = true
                download = TranslationDownload(code,done,total)
            }
        } }
        try {
            val result = service.prepare(source,target,allowDownload)
            if (!active()) return
            if (!result.optBoolean("ok")) {
                state.error = tr(if (result.optString("reason") == "missing") R.string.ui_download_language_pack else R.string.ui_translation_unavailable)
                return
            }
            state.nodeKey = key
            val count = web.evaluate("""
                (() => {
                    if(!document.body) return 0;
                    const walker = document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);
                    const nodes = [];
                    while (walker.nextNode() && nodes.length < 3000) {
                        const n = walker.currentNode;
                        if (!n.data.trim() || n.data.length > 8000 ||
                            n.parentElement.closest('script,style,code,textarea,pre,noscript,[contenteditable],[translate=no]')) continue;
                        nodes.push([n,n.data]);
                    }
                    window.$key = nodes;
                    return nodes.length;
                })()
            """.trimIndent()).toIntOrNull() ?: 0
            check(count > 0)
            var changed = 0
            for (start in 0 until count step 10) {
                if (!active()) return
                val batch = JSONArray(web.evaluate("JSON.stringify(window.$key?.slice($start,$start+10).map(e=>e[1]))"))
                val texts = List(batch.length()) { batch.getString(it) }
                val translated = service.translate(texts.map(String::trim))
                if (!active()) return
                val replaced = web.evaluate("""(() => {
                    const nodes = window.$key;
                    let changed = 0;
                    ${JSONArray(translated)}.forEach((t,i) => {
                        const entry = nodes?.[i+$start];
                        if (entry && entry[0].isConnected && entry[0].data === entry[1]) {
                            entry[2] = entry[1].replace(entry[1].trim(),()=>t);
                            entry[0].data = entry[2];
                            changed++;
                        }
                    });
                    return changed;
                })()""")
                changed += replaced.toIntOrNull() ?: 0
            }
            check(changed > 0)
            if (active()) { state.translated = true; state.target = target }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (active()) state.error = tr(R.string.ui_translation_failed_try_again) }
        finally {
            if (reporting) download = null
            if (active()) {
                state.busy = false
                if (!state.translated && state.nodeKey.isNotEmpty()) restore(selected)
            }
            service.close()
            if (reporting && currentCoroutineContext().isActive) load()
        }
    }
    suspend fun restore(selected: Tab) {
        val state = selected.translation
        state.request++; state.suppressAuto = true
        state.busy = false; state.translated = false
        val key = state.nodeKey
        state.nodeKey = ""
        if (key.isNotEmpty() && selected.session.isOpen)
            selected.session.view.evaluateJavascript("window.$key?.forEach(([n,t,v])=>{ if(n.data===v)n.data=t });delete window.$key",null)
    }
    suspend fun deleteModel(code: String) {
        if (download != null) return
        try { TranslationPacks.remove(code); load() }
        catch (e:CancellationException) { throw e }
        catch (_:Exception) { error = tr(R.string.ui_could_not_delete_language_pack) }
    }
    suspend fun installModel(code: String) {
        if (download != null) return
        downloadErrors.remove(code)
        download = TranslationDownload(code)
        try {
            TranslationPacks.install(TranslationPacks.catalog.getValue(code)) { done,total ->
                withContext(Dispatchers.Main) { download = TranslationDownload(code,done,total) }
            }
            load()
        } catch (e:CancellationException) { throw e }
        catch (_:Exception) { downloadErrors[code] = tr(R.string.ui_download_failed) }
        finally { download = null }
    }
}
