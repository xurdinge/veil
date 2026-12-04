package app.veil.backup

import app.veil.core.*
import app.veil.vault.VaultItem
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Validated in full before any restore operation is allowed. */
class BackupDocument(val root: JSONObject, privateItems: List<VaultItem>?) : AutoCloseable {
    var privateBookmarks: List<VaultItem>? = privateItems
        private set
    val privateOnly: Boolean get() = root.optString("scope") == "private"
    val settings: JSONObject get() = if (privateOnly) JSONObject() else root.getJSONObject("settings")
    val bookmarks: List<Bookmark> get() = if (privateOnly) emptyList() else readBookmarks(root.getJSONArray("bookmarks"))
    val cookies: JSONArray get() = if (privateOnly) JSONArray() else root.getJSONArray("cookies")
    val credentialSites: List<String> get() = if (privateOnly) emptyList() else strings(root.getJSONArray("credentialSites"))
    val language: String get() = if (privateOnly) "" else root.getString("language")
    val ubo: JSONObject? get() = if (privateOnly || !root.has("ubo")) null else root.getJSONObject("ubo")
    val customIcon: ByteArray? get() = if (root.isNull("icon")) null else java.util.Base64.getDecoder().decode(root.getString("icon"))
    fun omitPrivate() { require(!privateOnly); privateBookmarks = null }
    override fun close() { privateBookmarks = null; root.keys().asSequence().toList().forEach(root::remove) }

    companion object {
        fun parse(decoded: BackupCodec.Decoded, prefs: Prefs): BackupDocument {
            val root = parseJson(decoded.publicJson)
            val private = decoded.privateJson?.let { bytes ->
                val array = parseJson(bytes).getJSONArray("bookmarks")
                require(array.length() <= 20000)
                (0 until array.length()).map { i -> array.getJSONObject(i).let {
                    VaultItem(text(it,"t",4096),text(it,"u",32768),it.getLong("a").also { a -> require(a >= 0) })
                } }
            }
            return BackupDocument(root,private).also { it.validate(prefs) }
        }

        private fun parseJson(bytes: ByteArray): JSONObject {
            var depth = 0; var quoted = false; var escaped = false
            for (byte in bytes) {
                val c = byte.toInt().toChar()
                if (quoted) { if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false }
                else when (c) { '"' -> quoted = true; '{','[' -> { depth++; require(depth <= 32) }; '}',']' -> { depth--; require(depth >= 0) } }
            }
            require(depth == 0 && !quoted)
            return JSONObject(bytes.toString(Charsets.UTF_8))
        }

        fun bookmarkArray(items: List<Bookmark>) = JSONArray().apply { items.forEach {
            put(JSONObject().put("t",it.title).put("u",it.url).put("f",it.folder))
        } }
        fun privateArray(items: List<VaultItem>) = JSONArray().apply { items.forEach {
            put(JSONObject().put("t",it.title).put("u",it.url).put("a",it.added))
        } }
        fun readBookmarks(a: JSONArray): List<Bookmark> {
            require(a.length() <= 20000)
            return (0 until a.length()).map { a.getJSONObject(it).let { o ->
                Bookmark(text(o,"t",4096),text(o,"u",32768),text(o,"f",512))
            } }
        }
        fun strings(a: JSONArray): List<String> { require(a.length() <= LoginSites.MAX_SITES); return (0 until a.length()).map { a.getString(it) } }
        private fun text(o: JSONObject,key: String,max: Int): String = o.getString(key).also { require(it.length <= max) }
    }

    fun validate(prefs: Prefs) {
        require(root.getInt("v") == 1)
        privateBookmarks?.let { items ->
            require(items.size <= 20000)
            require(items.all { it.title.length <= 4096 && it.url.length <= 32768 && it.added >= 0 })
        }
        if (privateOnly) {
            require(root.keys().asSequence().toSet() == setOf("v","scope"))
            require(privateBookmarks != null)
            return
        }
        require(!root.has("scope"))
        ubo?.let(app.veil.adblock.UboConfig::validate)
        prefs.validateBackup(settings)
        require(Prefs.BACKUP_KEYS.all(settings::has))
        require(language in setOf("","en","zh-Hans","zh-Hant","ja","ru","ko"))
        bookmarks
        privateBookmarks?.let { items ->
            require(items.size <= 20000)
            require(items.all { it.title.length <= 4096 && it.url.length <= 32768 && it.added >= 0 })
        }
        val ranges = mapOf("theme" to 0..2,"interface_style" to 0..1,"glass_tint" to 0..100,
            "eink_paging" to 0..2,"eink_refresh" to 0..2,"reader_font_size" to 0..6,"reader_line_height" to 0..2,
            "reader_width" to 0..2,"reader_font" to 0..2,"reader_palette" to 0..4,"reader_paging" to -1..1,
            "page_zoom" to 50..200,"sniff_depth" to 0..2,"doh" to 0..3,"preview_volume" to 0..100,
            "translation_mode" to 0..2,"auto_clear_delay" to 0..86400)
        ranges.forEach { (key,range) -> require(settings.getInt(key) in range) }
        require(settings.getString("app_icon") in AppIconPreset.entries.map { it.id })
        require(root.isNull("icon") || root.getString("icon").length <= 2800000)
        val icon = customIcon
        try { if (icon != null) require(icon.size <= 2*1024*1024) } finally { icon?.fill(0) }
        val sites = strings(JSONArray(settings.getString("login_sites")))
        require(sites.distinct().size == sites.size && sites.all { LoginSites.normalize(it) == it })
        require(credentialSites.all { it in sites })
        val engines = JSONArray(settings.getString("custom_engines")); require(engines.length() <= 500)
        val ids = mutableSetOf<String>()
        for (i in 0 until engines.length()) {
            val e = engines.getJSONObject(i)
            require(text(e,"id",128).matches(Regex("[a-zA-Z0-9_-]+")) && ids.add(e.getString("id")))
            require(e.getString("id") !in Search.presets.map { it.id })
            require(text(e,"name",256).isNotBlank())
            val template = text(e,"template",8192); val uri = URI(template.replace("%s","x"))
            require(template.contains("%s") && uri.scheme in listOf("https","http") && uri.host != null && uri.rawUserInfo == null)
        }
        require(settings.getString("engine") in ids + Search.presets.map { it.id })
        val shortcuts = JSONObject(settings.getString("search_shortcuts"))
        shortcuts.keys().forEach { require(it in ids + Search.presets.map { p -> p.id }); require(shortcuts.getString(it).matches(Regex("[a-z0-9]{0,12}"))) }
        val layout = JSONObject(settings.getString("menu_layout")); require(layout.getInt("v") == 1)
        require(layout.getJSONArray("pages").length() in 1..3 && layout.getJSONArray("fixed").length() == 4)
        JSONObject(settings.getString("browser_identity"))
        if (settings.has("identity_sites")) {
            val rules = JSONObject(settings.getString("identity_sites")); require(rules.length() <= 5000)
            rules.keys().forEach { require(it.length <= 253 && app.veil.browser.BrowserIdentity.host("https://$it") == it); rules.getJSONObject(it) }
        }
        require(cookies.length() <= 5000)
        for (i in 0 until cookies.length()) {
            val c = cookies.getJSONObject(i)
            val domain = text(c,"domain",254).removePrefix(".")
            require(domain.matches(Regex("[a-z0-9.-]+")) && LoginSites.normalize(domain) != null)
            val name = text(c,"name",4096); text(c,"value",65536)
            require(name.none { it.code < 32 || it == ';' || it == '=' })
            val path = text(c,"path",4096); require(path.startsWith('/') && path.none { it == '\r' || it == '\n' })
            require(c.keys().asSequence().all { it in setOf("domain","name","value","path","secure","httpOnly","hostOnly","sameSite","session","expirationDate") })
            listOf("secure","httpOnly","hostOnly","session").forEach { require(c.get(it) is Boolean) }
            require(c.getString("sameSite") in setOf("no_restriction","lax","strict","unspecified"))
            if (c.has("expirationDate")) require(c.getDouble("expirationDate").let { it.isFinite() && it > 0 })
            val setting = Search.SETTINGS_COOKIES.any { (d,names) -> (domain == d || domain.endsWith(".$d")) && name in names }
            require(setting || credentialSites.any { domain == it || domain.endsWith(".$it") })
        }
    }
}
