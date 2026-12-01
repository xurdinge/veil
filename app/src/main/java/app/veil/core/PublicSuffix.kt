package app.veil.core

import android.content.Context
import java.net.IDN
import java.util.Locale

/**
 * The registrable domain ("site") of a host, using the Public Suffix List that ships with uBlock
 * Origin. `www.google.co.jp` -> `google.co.jp`, `user.github.io` -> `user.github.io`.
 */
object PublicSuffix {
    private const val LIST = "extensions/ublock/assets/thirdparties/publicsuffix.org/list/effective_tld_names.dat"

    internal class Rules(val exact: Set<String>, val wildcard: Set<String>, val exception: Set<String>)

    @Volatile private var rules: Rules? = null

    fun load(context: Context) {
        if (rules != null) return
        rules = runCatching { context.assets.open(LIST).bufferedReader().useLines { parse(it) } }.getOrNull()
    }

    internal fun parse(lines: Sequence<String>): Rules {
        val exact = HashSet<String>(); val wildcard = HashSet<String>(); val exception = HashSet<String>()
        lines.forEach { raw ->
            val line = raw.trim().substringBefore(' ')
            if (line.isEmpty() || line.startsWith("//")) return@forEach
            val rule = ascii(line.removePrefix("!").removePrefix("*.")) ?: return@forEach
            when {
                line.startsWith("!") -> exception += rule
                line.startsWith("*.") -> wildcard += rule
                else -> exact += rule
            }
        }
        return Rules(exact, wildcard, exception)
    }

    internal fun registrable(host: String, rules: Rules): String? {
        val h = ascii(host.trim('.')) ?: return null
        if (h.matches(Regex("[0-9.]+")) || ':' in h) return h // an IP address is its own site
        val labels = h.split('.')
        if (labels.size < 2) return null
        // Find the longest matching public suffix; the site is that suffix plus one more label.
        var suffixLabels = 1 // the implicit "*" rule
        for (i in labels.indices) {
            val candidate = labels.subList(i, labels.size).joinToString(".")
            val parent = labels.subList(minOf(i + 1, labels.size), labels.size).joinToString(".")
            val count = labels.size - i
            if (candidate in rules.exception) { suffixLabels = count - 1; break }
            if (candidate in rules.exact || (i + 1 < labels.size && parent in rules.wildcard)) { suffixLabels = maxOf(suffixLabels, count) }
        }
        if (suffixLabels >= labels.size) return null
        return labels.subList(labels.size - suffixLabels - 1, labels.size).joinToString(".")
    }

    /**
     * The site of [host], or null if [host] is itself a public suffix. Without the list (it could
     * not be read) the host itself is returned, which is narrower, never wider, than the real site.
     */
    fun site(host: String): String? {
        val r = rules ?: return ascii(host.trim('.').removePrefix("www."))
        return registrable(host, r)
    }

    private fun ascii(name: String): String? = runCatching { IDN.toASCII(name, IDN.ALLOW_UNASSIGNED).lowercase(Locale.ROOT) }
        .getOrNull()?.takeIf { it.isNotEmpty() }
}
