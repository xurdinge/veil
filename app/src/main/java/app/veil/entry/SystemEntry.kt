package app.veil.entry

import app.veil.core.Search as BrowserSearch
import app.veil.core.SearchEngine
import app.veil.scan.ScanContent
import java.util.UUID

/** All system entry points use the ordinary browser, independently of its previous container. */
sealed interface SystemEntry {
    data object NewTab : SystemEntry
    data object Scan : SystemEntry
    data object Search : SystemEntry
    data object Downloads : SystemEntry
    data class Link(val url: String) : SystemEntry
    data class Text(val value: String) : SystemEntry {
        fun url(engine: SearchEngine): String {
            // Address-bar aliases and private-space codes are not commands in external text.
            val resolved = BrowserSearch.resolve(value,engine).orEmpty()
            return ScanContent.parse(resolved).url ?: engine.urlFor(value)
        }
    }
}

/** Only opaque tokens cross activities. Nothing here is serialized, logged or saved to disk. */
internal class OneShotEntries(private val now: () -> Long = { System.nanoTime()/1_000_000 }) {
    private data class Pending(val entry: SystemEntry.Text,val expires: Long)
    private val entries = linkedMapOf<String,Pending>()
    @Synchronized fun put(entry: SystemEntry.Text): String {
        prune()
        while (entries.size >= 4) entries.remove(entries.keys.first())
        return UUID.randomUUID().toString().also { entries[it] = Pending(entry,now()+TTL) }
    }
    @Synchronized fun take(token: String): SystemEntry.Text? { prune(); return entries.remove(token)?.entry }
    @Synchronized fun discard(token: String) { entries.remove(token) }
    private fun prune() { val time = now(); entries.entries.removeAll { it.value.expires <= time } }
    companion object { const val TTL = 60000L }
}
