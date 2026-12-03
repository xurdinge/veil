package app.veil.core

import org.json.JSONArray
import java.net.IDN
import java.net.URI
import java.util.Locale

/** Domain-only exceptions. Neither the list nor its backup contains credentials. */
object LoginSites {
    fun normalize(input: String): String? = runCatching {
        val text = input.trim()
        val uri = URI(if (text.contains("://")) text else "https://$text")
        require(uri.scheme == "https" || uri.scheme == "http")
        require(uri.rawUserInfo == null)
        val raw = uri.rawAuthority?.substringBefore(':') ?: error("host")
        val host = IDN.toASCII(raw.trimEnd('.'),IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        require(host.length <= 253 && host.contains('.') && host.split('.').all { it.isNotEmpty() })
        PublicSuffix.site(host)
    }.getOrNull()

    fun read(text: String): List<String> = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).mapNotNull { normalize(a.getString(it)) }.distinct().take(500)
    }.getOrDefault(emptyList())
    fun write(prefs: Prefs,sites: List<String>) {
        prefs.loginSites = JSONArray(sites.distinct()).toString()
        if (Engine.isReady) Engine.updateLoginSites(prefs)
    }
}
