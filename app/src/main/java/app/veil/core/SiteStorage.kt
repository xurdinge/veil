package app.veil.core

import java.io.File
import java.net.IDN
import java.net.URLDecoder
import java.nio.file.Files
import java.util.Locale

/** Read-only adapter for the disk layout verified by SiteStorageIntegrationTest. Never deletes files. */
object SiteStorage {
    const val CONTRACT = 1
    class Incompatible : IllegalStateException("Unsupported Gecko storage layout")

    fun scan(filesDir: File): Map<String, Long> {
        val mozilla = File(filesDir,"mozilla")
        val ini = File(mozilla,"profiles.ini")
        if (!ini.exists()) return emptyMap() // No profile on a fresh installation.
        val sections = ini.readText().split(Regex("(?m)^\\["))
            .filter { it.startsWith("Profile") }.map { section ->
                section.lineSequence().mapNotNull { line -> line.split('=',limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } }.toMap()
            }
        val profile = sections.singleOrNull { it["Default"] == "1" } ?: sections.singleOrNull() ?: throw Incompatible()
        if (profile["IsRelative"] != "1") throw Incompatible()
        val path = profile["Path"] ?: throw Incompatible()
        val root = checked(mozilla,File(mozilla,path))
        if (!root.isDirectory) throw Incompatible()
        val storage = checked(root,File(root,"storage/default"))
        if (!storage.exists()) return emptyMap()
        if (!storage.isDirectory) throw Incompatible()
        val sizes = mutableMapOf<String,Long>()
        for (origin in storage.listFiles() ?: throw Incompatible()) {
            checked(storage,origin)
            if (!origin.isDirectory) continue
            val site = siteFromDirectory(origin.name) ?: continue
            sizes[site] = Math.addExact(sizes[site] ?: 0,size(storage,origin))
        }
        return sizes.toSortedMap()
    }

    /** Null means a known non-public origin; malformed/unknown layouts fail closed. */
    fun siteFromDirectory(name: String): String? {
        if (name.startsWith("moz-extension+++") || name.startsWith("about+++") ||
            name.startsWith("moz-safe-about+++") || name.startsWith("file+++")) return null
        val pieces = name.split('^',limit = 2)
        val origin = Regex("https?\\+\\+\\+(\\[[0-9a-fA-F+]+]|[^+]+)(?:\\+(\\d+))?").matchEntire(pieces[0]) ?: throw Incompatible()
        val attrs = if (pieces.size == 1) emptyMap() else pieces[1].split('&').associate { part ->
            val pair = part.split('=',limit = 2)
            if (pair.size != 2) throw Incompatible()
            pair[0] to URLDecoder.decode(pair[1],"UTF-8")
        }
        val known = setOf("privateBrowsingId","userContextId","geckoViewSessionContextId","partitionKey","firstPartyDomain")
        if (attrs.keys.any { it !in known }) throw Incompatible()
        if (attrs["privateBrowsingId"].orEmpty().let { it.isNotEmpty() && it != "0" } ||
            attrs["userContextId"].orEmpty().let { it.isNotEmpty() && it != "0" } ||
            attrs["geckoViewSessionContextId"].orEmpty().isNotEmpty()) return null
        val partition = attrs["partitionKey"].orEmpty()
        val host = if (partition.isNotEmpty()) Regex("\\(https?,([^,)]+)(?:,[^)]*)?\\)").matchEntire(partition)?.groupValues?.get(1)
            ?: throw Incompatible() else attrs["firstPartyDomain"].orEmpty().ifEmpty { origin.groupValues[1].let { if (it.startsWith('[')) it.replace('+',':') else it } }
        return normalizeHost(host)
    }

    private fun normalizeHost(raw: String): String {
        if (':' in raw) {
            val host = raw.removePrefix("[").removeSuffix("]")
            if (!host.matches(Regex("[0-9a-fA-F:]+")) || runCatching { java.net.URI("http://[$host]").host }.getOrNull() == null) throw Incompatible()
            return host.lowercase(Locale.ROOT)
        }
        val host = try { IDN.toASCII(raw,IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) } catch (_: Exception) { throw Incompatible() }
        if (host.isBlank() || host.length > 253 || host.split('.').any { it.isEmpty() }) throw Incompatible()
        return if (host == "localhost") host else PublicSuffix.site(host) ?: throw Incompatible()
    }

    private fun checked(root: File, file: File): File {
        if (Files.isSymbolicLink(file.toPath()) || !file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) throw Incompatible()
        // Check intermediate directories too; canonical containment alone would permit an internal symlink.
        var current: File? = file.absoluteFile
        while (current != null && current != root.absoluteFile) {
            if (Files.isSymbolicLink(current.toPath())) throw Incompatible()
            current = current.parentFile
        }
        return file
    }
    private fun size(root: File,file: File): Long {
        checked(root,file)
        if (!file.exists()) return 0 // Gecko may remove an origin or SQLite sidecar during the scan.
        return if (file.isFile) file.length() else (file.listFiles() ?: throw Incompatible()).fold(0L) { total,child -> Math.addExact(total,size(root,child)) }
    }
}
