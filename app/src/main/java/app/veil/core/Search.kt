package app.veil.core

import app.veil.R
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class SearchEngine(val id: String, val name: String, val template: String, val custom: Boolean = false) {
    fun urlFor(query: String): String = template.replace("%s", URLEncoder.encode(query, "UTF-8"))
}

data class ShortcutSearch(val engine: SearchEngine, val shortcut: String, val query: String, val prefix: String = "$shortcut ")

object Search {
    internal val defaultShortcuts = mapOf("yandex" to "y", "bing" to "b", "baidu" to "bd", "sogou" to "sg",
        "ddg" to "d", "google" to "g", "startpage" to "sp", "brave" to "br")
    val presets get() = listOf(
        SearchEngine("yandex", "Yandex", "https://yandex.tm/search/?text=%s"),
        SearchEngine("bing", "Bing", "https://cn.bing.com/search?q=%s"),
        SearchEngine("baidu", tr(R.string.ui_baidu), "https://www.baidu.com/s?wd=%s"),
        SearchEngine("sogou", tr(R.string.ui_sogou), "https://www.sogou.com/web?query=%s"),
        SearchEngine("ddg", "DuckDuckGo", "https://duckduckgo.com/?q=%s"),
        SearchEngine("google", "Google", "https://www.google.com/search?q=%s"),
        SearchEngine("startpage", "Startpage", "https://www.startpage.com/sp/search?query=%s"),
        SearchEngine("brave", "Brave Search", "https://search.brave.com/search?q=%s"),
    )

    fun custom(prefs: Prefs): List<SearchEngine> = runCatching {
        val arr = JSONArray(prefs.customEngines)
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            SearchEngine(o.getString("id"), o.getString("name"), o.getString("template"), custom = true)
        }
    }.getOrDefault(emptyList())

    fun all(prefs: Prefs) = presets + custom(prefs)

    val YANDEX_DOMAINS = setOf(
        "yandex.tm", "yandex.ru", "yandex.com", "yandex.com.tr", "yandex.tr", "yandex.by", "yandex.kz",
        "yandex.uz", "yandex.az", "ya.ru",
    )

    /**
     * Cookies a search engine keeps your own search settings in (Yandex: family filter, region,
     * language). These survive "clear search engine cookies"; tracking cookies do not.
     */
    val SETTINGS_COOKIES: Map<String, List<String>> =
        YANDEX_DOMAINS.associateWith { listOf("my", "yp", "yandex_gid") }

    /** Sites (registrable domains) of every known engine, for wiping their cookies. */
    fun cookieDomains(prefs: Prefs): Set<String> {
        // Yandex redirects between its country domains, so all of them are listed.
        val fixed = YANDEX_DOMAINS + setOf(
            "bing.com", "baidu.com", "sogou.com", "duckduckgo.com", "google.com", "startpage.com", "brave.com",
        )
        // The real site (google.co.jp), not the last two labels (co.jp, which is every Japanese site).
        val custom = custom(prefs).mapNotNull { e ->
            runCatching { java.net.URI(e.template.replace("%s", "x")).host }.getOrNull()?.let(PublicSuffix::site)
        }
        return fixed + custom
    }

    fun current(prefs: Prefs) = all(prefs).firstOrNull { it.id == prefs.engineId } ?: presets[0]

    fun shortcuts(prefs: Prefs): Map<String,String> {
        val custom = runCatching { JSONObject(prefs.searchShortcuts) }.getOrDefault(JSONObject())
        val used = mutableSetOf<String>()
        return all(prefs).associate { engine ->
            val proposed = if (custom.has(engine.id)) custom.optString(engine.id).lowercase(Locale.ROOT)
                else defaultShortcuts[engine.id] ?: engine.name.filter { it in 'a'..'z' || it in 'A'..'Z' }.take(2).lowercase(Locale.ROOT).ifBlank { "s${used.size+1}" }
            engine.id to if (proposed.isNotEmpty() && proposed.matches(Regex("[a-z0-9]{1,12}")) && used.add(proposed)) proposed else ""
        }
    }

    fun setShortcut(prefs: Prefs, engine: SearchEngine, input: String): String? {
        val value = input.trim().lowercase(Locale.ROOT)
        if (value.isNotEmpty() && !value.matches(Regex("[a-z0-9]{1,12}"))) return tr(R.string.ui_use_1_12_letters_or_digits)
        if (value.isNotEmpty() && shortcuts(prefs).any { it.key != engine.id && it.value == value }) return tr(R.string.ui_this_shortcut_is_already_in_use)
        val stored = runCatching { JSONObject(prefs.searchShortcuts) }.getOrDefault(JSONObject())
        stored.put(engine.id,value); prefs.searchShortcuts = stored.toString()
        return null
    }

    fun shortcut(input: String, engines: List<SearchEngine>, shortcuts: Map<String,String>): ShortcutSearch? {
        val split = input.indexOfFirst { it.isWhitespace() }
        if (split <= 0) return null
        val prefix = input.substring(0,split).lowercase(Locale.ROOT)
        val engine = engines.firstOrNull { shortcuts[it.id]?.takeIf(String::isNotEmpty) == prefix } ?: return null
        val query = input.substring(split).trimStart()
        return ShortcutSearch(engine,prefix,query,input.substring(0,input.length-query.length))
    }
    fun shortcut(input: String,prefs: Prefs) = shortcut(input,all(prefs),shortcuts(prefs))
    fun resolve(input: String,prefs: Prefs): String? {
        val quick = shortcut(input,prefs)
        return if (quick != null) quick.query.trim().takeIf { it.isNotEmpty() }?.let(quick.engine::urlFor) else resolve(input,current(prefs))
    }

    /** Returns an error message, or null on success. */
    fun addCustom(prefs: Prefs, name: String, template: String): String? {
        val n = name.trim()
        val t = template.trim()
        if (n.isEmpty()) return tr(R.string.ui_enter_a_name)
        if (!t.startsWith("https://") && !t.startsWith("http://")) return tr(R.string.ui_the_address_must_start_with_https)
        if (!t.contains("%s")) return tr(R.string.ui_the_address_must_contain_s_for_the_search_terms)
        val list = custom(prefs).toMutableList()
        val id = "c" + System.currentTimeMillis()
        list += SearchEngine(id, n, t, custom = true)
        save(prefs, list)
        prefs.engineId = id
        return null
    }

    /** Returns an error message, or null on success. */
    fun updateCustom(prefs: Prefs, id: String, name: String, template: String): String? {
        val n = name.trim()
        val t = template.trim()
        if (n.isEmpty()) return tr(R.string.ui_enter_a_name)
        if (!t.startsWith("https://") && !t.startsWith("http://")) return tr(R.string.ui_the_address_must_start_with_https)
        if (!t.contains("%s")) return tr(R.string.ui_the_address_must_contain_s_for_the_search_terms)
        save(prefs, custom(prefs).map { if (it.id == id) it.copy(name = n, template = t) else it })
        return null
    }

    fun removeCustom(prefs: Prefs, id: String) {
        save(prefs, custom(prefs).filter { it.id != id })
        if (prefs.engineId == id) prefs.engineId = presets[0].id
        val aliases = runCatching { JSONObject(prefs.searchShortcuts) }.getOrDefault(JSONObject())
        aliases.remove(id); prefs.searchShortcuts = aliases.toString()
    }

    private fun save(prefs: Prefs, list: List<SearchEngine>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("template", it.template)) }
        prefs.customEngines = arr.toString()
    }

    private val schemeAllowed = Regex("^(https?|about|view-source|moz-extension|data):", RegexOption.IGNORE_CASE)
    private val hostLike = Regex(
        "^([\\p{L}\\p{N}-]+\\.)+[\\p{L}]{2,}(:\\d{1,5})?([/?#].*)?$",
    )
    private val localLike = Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d{1,5})?([/?#].*)?$")

    /** Turns address-bar text into a URL: a link if it looks like one, otherwise a search. */
    fun resolve(input: String, engine: SearchEngine): String? {
        val t = input.trim()
        if (t.isEmpty()) return null
        if (schemeAllowed.containsMatchIn(t)) return t
        if (!t.contains(' ')) {
            if (localLike.matches(t)) return "http://$t"
            if (hostLike.matches(t)) return "https://$t"
        }
        return engine.urlFor(t)
    }

    fun host(url: String): String = runCatching {
        val u = android.net.Uri.parse(url)
        when {
            u.scheme == "moz-extension" -> "uBlock Origin"
            else -> u.host?.removePrefix("www.")
        }
    }.getOrNull().takeUnless { it.isNullOrBlank() } ?: url
}
