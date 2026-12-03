package app.veil.core

import org.json.JSONArray
import java.net.IDN
import java.net.URI
import java.util.Locale

/** Domain-only exceptions. Neither the list nor its backup contains credentials. */
object LoginSites {
    const val MAX_SITES = 5000
    fun normalize(input: String): String? = runCatching {
        val text = input.trim()
        val uri = URI(if (text.contains("://")) text else "https://$text")
        require(uri.scheme == "https" || uri.scheme == "http")
        require(uri.rawUserInfo == null)
        val raw = uri.rawAuthority?.substringBefore(':') ?: error("host")
        val host = IDN.toASCII(raw.trimEnd('.'),IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        require(host.length <= 253 && (host == "localhost" || host.contains('.')) && host.split('.').all { it.isNotEmpty() })
        if (host == "localhost") host else PublicSuffix.site(host)
    }.getOrNull()

    fun read(text: String): List<String> = runCatching {
        val a = JSONArray(text)
        (0 until minOf(a.length(),MAX_SITES)).mapNotNull { normalize(a.getString(it)) }.distinct()
    }.getOrDefault(emptyList())
    fun write(prefs: Prefs,sites: List<String>) {
        val normalized = sites.map { requireNotNull(normalize(it)) }.distinct()
        require(normalized.size <= MAX_SITES)
        prefs.loginSites = JSONArray(normalized).toString()
        if (Engine.isReady) Engine.updateLoginSites(prefs)
    }
    fun set(prefs: Prefs,site: String,keep: Boolean) = write(prefs,read(prefs.loginSites).let { if (keep) it+site else it-site })
}
