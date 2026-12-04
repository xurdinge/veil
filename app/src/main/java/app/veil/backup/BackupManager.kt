package app.veil.backup

import app.veil.AppState
import app.veil.core.*
import app.veil.adblock.UboConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class BackupManager(private val app: AppState) {
    data class Options(val identitySites: Boolean = false,val privateBookmarks: Boolean = false,val credentials: Boolean = false)

    suspend fun create(options: Options,password: CharArray): ByteArray {
        var pub: ByteArray? = null; var priv: ByteArray? = null; var icon: ByteArray? = null
        val root = JSONObject()
        try {
            val source = app.vault.opened
            val restricted = app.vault.inDecoy
            val handle = if (restricted || options.privateBookmarks) checkNotNull(app.vault.opened) else null
            val privateItems = handle?.items?.toList()
            if (restricted) root.put("v",1).put("scope","private")
            else root.put("v",1).put("settings",app.prefs.backupSettings(options.identitySites))
                .put("language",AppLanguage.tag).put("bookmarks",BackupDocument.bookmarkArray(app.bookmarks.items.toList()))
                .put("credentialSites",JSONArray(if (options.credentials) LoginSites.read(app.prefs.loginSites) else emptyList<String>()))
            priv = privateItems?.let { JSONObject().put("bookmarks",BackupDocument.privateArray(it)).toString().toByteArray() }
            if (!restricted) {
                icon = withContext(Dispatchers.IO) { app.icons.backupCustom() }
                root.put("icon",icon?.let { java.util.Base64.getEncoder().encodeToString(it) } ?: JSONObject.NULL)
                root.put("cookies",Engine.backupCookies(options.credentials))
                root.put("ubo",UboConfig.capture(app.prefs))
            }
            check(app.vault.opened === source)
            BackupDocument(root,privateItems).validate(app.prefs)
            pub = root.toString().toByteArray(Charsets.UTF_8)
            val result = withContext(Dispatchers.Default) { BackupCodec.encode(pub,priv,password) }
            if (app.vault.opened !== source) { result.fill(0); error("Space changed") }
            return result
        } finally {
            pub?.fill(0); priv?.fill(0); icon?.fill(0); password.fill('\u0000')
            root.keys().asSequence().toList().forEach(root::remove)
        }
    }

    suspend fun read(bytes: ByteArray,password: CharArray): BackupDocument = withContext(Dispatchers.Default) {
        try {
            BackupCodec.decode(bytes,password).use { decoded ->
                BackupDocument.parse(decoded,app.prefs).also { doc ->
                    val icon = doc.customIcon
                    try { if (icon != null) app.icons.validateCustom(icon) }
                    catch (e: Exception) { doc.close(); throw e }
                    finally { icon?.fill(0) }
                }
            }
        } finally { password.fill('\u0000') }
    }

    /** Merge collections; backed-up scalar preferences take effect in either mode. */
    fun settingsFor(document: BackupDocument,merge: Boolean): JSONObject {
        val next = JSONObject(document.settings.toString())
        if (!merge) return next
        val current = JSONArray(app.prefs.customEngines)
        val incoming = JSONArray(next.getString("custom_engines"))
        val mapped = mutableMapOf<String,String>()
        for (i in 0 until incoming.length()) {
            val engine = incoming.getJSONObject(i); val oldId = engine.getString("id")
            val existing = (0 until current.length()).map { current.getJSONObject(it) }
            val equivalent = existing.firstOrNull { it.getString("template") == engine.getString("template") }
            val id = equivalent?.getString("id") ?: if (existing.any { it.getString("id") == oldId }) "c"+UUID.randomUUID().toString().replace("-","") else oldId
            mapped[oldId] = id
            if (equivalent == null) current.put(JSONObject(engine.toString()).put("id",id))
        }
        next.put("custom_engines",current.toString())
        mapped[next.getString("engine")]?.let { next.put("engine",it) }
        val shortcuts = JSONObject(app.prefs.searchShortcuts)
        val incomingShortcuts = JSONObject(next.getString("search_shortcuts"))
        incomingShortcuts.keys().forEach { key -> shortcuts.put(mapped[key] ?: key,incomingShortcuts.getString(key)) }
        // Persist unique explicit aliases, including preset defaults; never silently shadow one.
        val used = mutableSetOf<String>()
        val ids = Search.presets.map { it.id } + (0 until current.length()).map { current.getJSONObject(it).getString("id") }
        val priority = incomingShortcuts.keys().asSequence().map { mapped[it] ?: it }.toList()
        (priority+ids.filter { it !in priority }).forEach { id ->
            val value = shortcuts.optString(id,Search.defaultShortcuts[id] ?: "")
            shortcuts.put(id,if (value.isEmpty() || used.add(value)) value else "")
        }
        next.put("search_shortcuts",shortcuts.toString())
        next.put("login_sites",JSONArray((LoginSites.read(app.prefs.loginSites)+LoginSites.read(next.getString("login_sites"))).distinct()).toString())
        if (next.has("identity_sites")) {
            val rules = JSONObject(app.prefs.identitySites); val incomingRules = JSONObject(next.getString("identity_sites"))
            incomingRules.keys().forEach { rules.put(it,incomingRules.get(it)) }; next.put("identity_sites",rules.toString())
        }
        return next
    }

    suspend fun restore(document: BackupDocument,merge: Boolean,allowed: () -> Boolean) {
        document.validate(app.prefs)
        val source = app.vault.opened
        if (document.privateOnly || app.vault.inDecoy) {
            val handle = checkNotNull(app.vault.opened)
            val incoming = checkNotNull(document.privateBookmarks)
            check(allowed())
            app.vault.restoreBookmarks(handle,(if (merge) handle.items.toList()+incoming else incoming).distinctBy { it.url })
            return
        }
        val handle = if (document.privateBookmarks != null) checkNotNull(app.vault.opened) else null
        val incomingBookmarks = document.bookmarks
        val incomingPrivate = document.privateBookmarks
        val incomingCookies = JSONArray(document.cookies.toString())
        val credentialSites = document.credentialSites
        val beforeSettings = app.prefs.backupSettings(true)
        val beforeBookmarks = app.bookmarks.items.toList()
        val beforePrivate = handle?.items?.toList()
        val next = settingsFor(document,merge)
        BackupDocument(JSONObject(document.root.toString()).put("settings",next),null).use { it.validate(app.prefs) }
        val icon = document.customIcon
        // Folder grants belong to this installation. Restore export behavior only with a valid local directory.
        if (app.prefs.exportFolder.isBlank()) next.put("auto_export",false)
        val scope = (LoginSites.read(beforeSettings.getString("login_sites"))+credentialSites).distinct()
        var beforeIcon: ByteArray? = null
        var beforeUbo: JSONObject? = null
        var uboTouched = false
        try {
            beforeIcon = withContext(Dispatchers.IO) { app.icons.backupCustom() }
            val beforeCookies = Engine.backupCookies(true,scope)
            if (document.ubo != null) beforeUbo = UboConfig.capture(app.prefs)
            check(allowed() && app.vault.opened === source)
            try {
                document.ubo?.let {
                    uboTouched = true
                    UboConfig.restore(app.prefs,it,merge)
                    check(allowed() && app.vault.opened === source)
                }
                Engine.restoreCookies(incomingCookies,credentialSites,!merge)
                if (!merge || icon != null) withContext(Dispatchers.IO) { app.icons.restoreCustom(icon) }
                app.icons.select(AppIconPreset.entries.first { it.id == next.getString("app_icon") })
                check(allowed() && app.vault.opened === source)
                val bookmarks = (if (merge) beforeBookmarks + incomingBookmarks else incomingBookmarks).distinctBy { it.url }
                val privateItems = incomingPrivate?.let { (if (merge) beforePrivate.orEmpty()+it else it).distinctBy { item -> item.url } }
                // No suspension during the final writes: background locking cannot interleave
                // a private bookmark write with a rollback of the ordinary settings.
                if (privateItems != null) app.vault.restoreBookmarks(checkNotNull(handle),privateItems)
                app.bookmarks.restore(bookmarks)
                app.prefs.restoreSettings(next)
                refresh()
                if (app.prefs.extremePrivacy) app.clearExtremeSession(keepSettings = true)
                else if (beforeSettings.getInt("cookie_mode") != app.prefs.cookieMode.ordinal) {
                    if (app.prefs.cookieMode != CookieMode.ALL) Engine.clearUnretainedSites()
                    app.browser.refreshCookieSessions()
                }
            } catch (e: Exception) {
                // Best-effort rollback also covers a provider/helper failure during the restore.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { app.prefs.restoreSettings(beforeSettings) }
                    if (uboTouched && beforeUbo != null) runCatching { UboConfig.restore(app.prefs,beforeUbo,false) }
                    runCatching { app.bookmarks.restore(beforeBookmarks) }
                    if (handle != null && beforePrivate != null && app.vault.opened === handle) runCatching { app.vault.restoreBookmarks(handle,beforePrivate) }
                    runCatching { withContext(Dispatchers.IO) { app.icons.restoreCustom(beforeIcon) } }
                    val filtered = JSONArray().apply {
                        for (i in 0 until beforeCookies.length()) {
                            val c = beforeCookies.getJSONObject(i); val domain = c.getString("domain").removePrefix(".")
                            if (Search.SETTINGS_COOKIES.any { (d,n) -> (domain == d || domain.endsWith(".$d")) && c.getString("name") in n } || scope.any { domain == it || domain.endsWith(".$it") }) put(c)
                        }
                    }
                    runCatching { Engine.restoreCookies(filtered,scope,true) }
                    runCatching { refresh(); app.icons.select(app.icons.current) }
                }
                throw e
            }
        } finally { beforeIcon?.fill(0); icon?.fill(0); beforeUbo?.keys()?.asSequence()?.toList()?.forEach { beforeUbo.remove(it) } }
    }

    private fun refresh() {
        app.menu.reload(); app.applyAppearance()
        if (Engine.isReady) {
            Engine.updateBrowserIdentity(app.prefs); Engine.updateSniffDepth(app.prefs); Engine.updateLoginSites(app.prefs)
            Engine.setAdblock(app.prefs.adblock); Engine.applyHttps(app.prefs.httpsStrict)
            Engine.applySafeBrowsing(app.prefs.safeBrowsing); Engine.applyDoh(app.prefs.doh)
            if (app.prefs.translationMode > 0) Engine.enableTranslationDetection()
        }
    }
}
