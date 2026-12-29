package app.veil.core

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.webkit.*
import androidx.webkit.*
import app.veil.R
import app.veil.adblock.UboBridge
import app.veil.browser.RequestKind
import java.util.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

object Engine {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    lateinit var context: Context
        private set
    private lateinit var prefs: Prefs
    private lateinit var sites: SharedPreferences
    val isReady get() = ::context.isInitialized
    private val profiles get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    private val deletion get() = WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
    private val temporary = mutableMapOf<String,String>()
    private val views = WeakHashMap<WebView,Boolean>()
    private val owners = WeakHashMap<WebView,String>()
    private val asked = mutableSetOf<String>()
    private var pending: Deferred<Unit>? = null
    var onCookieSaveRequested: ((String)->Unit)? = null
    @Volatile var strict = false
        private set
    private var retained = emptySet<String>()
    data class Doh(val name: String)
    val DOH_PROVIDERS get() = listOf(Doh(tr(R.string.lite_system_dns)))
    data class StoredSite(val site: String,val cookies: Int,val bytes: Long)
    data class SiteData(val cookieSites: List<String>)

    fun init(context: Context,prefs: Prefs) {
        if (isReady) return
        this.context = context.applicationContext
        this.prefs = prefs
        sites = context.getSharedPreferences("webview-sites",Context.MODE_PRIVATE)
        PublicSuffix.load(context)
        updateLoginSites(prefs)
        strict = prefs.httpsStrict
        UboBridge.init(this.context,prefs)
        if (profiles) {
            val store = ProfileStore.getInstance()
            store.allProfileNames.filter { it.startsWith("temp-") }.forEach { runCatching { store.deleteProfile(it) } }
        }
        if (prefs.clearSearchCookies && prefs.cookieMode != CookieMode.NONE) clearSearchCookies(prefs)
        clearLeftovers(cookies = prefs.cookieMode != CookieMode.ALL)
    }

    // Service worker requests have no tab identifier. Use the browser-provided initiator
    // for party and trust checks and never publish these requests to a guessed tab.
    private val workerClient = object : ServiceWorkerClient() {
        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
            val address = request.url
            if (address.scheme !in setOf("https","http")) return null
            val origin = request.requestHeaders.entries.firstOrNull {
                it.key.equals("Origin",true) || it.key.equals("Referer",true)
            }?.value ?: address.toString()
            if (strict && address.scheme == "http" || UboBridge.block(address.toString(),origin,RequestKind.of(request))) {
                return WebResourceResponse("text/plain","UTF-8",403,"Blocked",mapOf("Cache-Control" to "no-store"),byteArrayOf().inputStream())
            }
            return null
        }
    }

    /** Must be the very first operation on a newly constructed WebView. */
    fun assign(view: WebView,vault: String?): Boolean {
        val temporaryKey = vault ?: "session".takeIf { prefs.cookieMode == CookieMode.NONE }
        if (temporaryKey != null) {
            // Never let a private, share or "keep none" tab use the persistent jar.
            if (!profiles) return false
            val name = temporary.getOrPut(temporaryKey) { "temp-"+UUID.randomUUID() }
            if (runCatching {
                    WebViewCompat.setProfile(view,name)
                    check(WebViewCompat.getProfile(view).name == name)
                }.isFailure) return false
            owners[view] = temporaryKey
        }
        views[view] = temporaryKey == null
        val profile = if (profiles) WebViewCompat.getProfile(view) else null
        val jar = profile?.cookieManager ?: CookieManager.getInstance()
        val workers = profile?.serviceWorkerController ?: ServiceWorkerController.getInstance()
        workers.serviceWorkerWebSettings.apply {
            allowContentAccess = false; allowFileAccess = false
            cacheMode = if (temporaryKey == null) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_NO_CACHE
        }
        workers.setServiceWorkerClient(workerClient)
        jar.setAcceptThirdPartyCookies(view,false)
        applyStyle(view,prefs.theme)
        return true
    }
    private fun discard(key: String) {
        val name = temporary.remove(key) ?: return
        val store = ProfileStore.getInstance()
        val p = store.getProfile(name) ?: return
        fun delete() { runCatching { store.deleteProfile(name) } }
        // A fresh session immediately gets a new profile, even if the underlying
        // Chromium profile cannot be deleted until the next process start.
        p.geolocationPermissions.clearAll()
        p.cookieManager.removeAllCookies {
            if (deletion) WebStorageCompat.deleteBrowsingData(p.webStorage) { delete() }
            else { p.webStorage.deleteAllData(); delete() }
        }
    }
    fun clearPrivate() {
        temporary.keys.toList().filter { it != "session" && !it.startsWith("share-") }.forEach(::discard)
    }
    fun release(view: WebView) {
        views.remove(view); tabs.remove(view)
        val key = owners.remove(view)
        if (key != null && key !in owners.values) discard(key)
        if (views.isEmpty()) view.clearCache(true)
    }
    fun endTemporarySession() = discard("session")

    // Never index private origins. Only registrable site names are needed for selective deletion.
    fun seen(view: WebView,url: Uri) {
        val host = url.host ?: return
        scope.launch {
            if (views[view] != true) return@launch
            val site = LoginSites.normalize(host) ?: return@launch
            if (!sites.contains(site)) sites.edit().putBoolean(site,true).apply()
        }
    }
    fun checkCookies(view: WebView,url: String) {
        if (views[view] != true || prefs.cookieMode != CookieMode.ASK) return
        val site = LoginSites.normalize(url) ?: return
        if (site !in retained && site !in asked && !CookieManager.getInstance().getCookie(url).isNullOrEmpty()) {
            asked += site; onCookieSaveRequested?.invoke(site)
        }
    }
    fun updateLoginSites(prefs: Prefs) { retained = LoginSites.read(prefs.loginSites).toSet() }
    private fun enqueue(block:suspend ()->Unit) {
        val last = pending
        pending = scope.async { last?.join(); block() }
    }
    suspend fun awaitSiteClearing() { pending?.await() }
    private suspend fun remove(targets: List<String>?) {
        val storage = WebStorage.getInstance()
        if (targets == null) {
            if (deletion) suspendCancellableCoroutine<Unit> { c -> WebStorageCompat.deleteBrowsingData(storage) { c.resume(Unit) } }
            else {
                storage.deleteAllData()
                suspendCancellableCoroutine<Unit> { c -> CookieManager.getInstance().removeAllCookies { c.resume(Unit) } }
            }
            sites.edit().clear().apply()
            asked.clear()
        } else if (targets.isNotEmpty()) {
            check(deletion) { tr(R.string.lite_profile_required) }
            for (site in targets.distinct()) {
                require(LoginSites.normalize(site) == site)
                val host = if (':' in site) "[$site]" else site
                suspendCancellableCoroutine<Unit> { c -> WebStorageCompat.deleteBrowsingDataForSite(storage,"https://$host") { c.resume(Unit) } }
                sites.edit().remove(site).apply()
                asked.remove(site)
            }
        }
    }
    fun clearLeftovers(cookies: Boolean,preserveLogin: Boolean = true) {
        views.keys.toList().firstOrNull()?.clearCache(true)
        WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
        GeolocationPermissions.getInstance().clearAll()
        if (cookies) {
            if ("session" !in owners.values) discard("session")
            if (preserveLogin) clearUnretainedSites() else enqueue { remove(null) }
        }
    }
    // Leaving without closing tabs must also clear the live "keep none" profile.
    // Capture the name at the time of the event so a later session isn't affected.
    fun clearUnretainedSites() {
        val ephemeral = temporary["session"]?.takeIf { prefs.cookieMode == CookieMode.NONE }
        enqueue {
            if (ephemeral != null && temporary["session"] == ephemeral) {
                ProfileStore.getInstance().getProfile(ephemeral)?.let { profile ->
                    profile.geolocationPermissions.clearAll()
                    suspendCancellableCoroutine<Unit> { c -> profile.cookieManager.removeAllCookies { c.resume(Unit) } }
                    if (deletion) suspendCancellableCoroutine<Unit> { c ->
                        WebStorageCompat.deleteBrowsingData(profile.webStorage) { c.resume(Unit) }
                    } else profile.webStorage.deleteAllData()
                }
            }
            clearPersistentSites()
        }
    }
    private suspend fun clearPersistentSites() {
        val keep = if (prefs.cookieMode == CookieMode.NONE) emptySet() else retained
        val settings = if (prefs.extremePrivacy) JSONArray() else backupCookies(false)
        if (keep.isEmpty()) remove(null) else {
            val known = sites.all.keys + origins().keys.filterNotNull()
            remove(known.filterNot { it in keep })
        }
        if (settings.length() > 0) restoreCookies(settings,emptyList(),false)
    }
    fun clearSearchCookies(prefs: Prefs) = enqueue {
        val settings = backupCookies(false)
        remove(Search.cookieDomains(prefs).intersect(sites.all.keys).toList())
        restoreCookies(settings,emptyList(),false)
    }
    suspend fun clearStoredSites(sites: List<String>) = withContext(Dispatchers.Main) { awaitSiteClearing(); remove(sites) }
    suspend fun siteData() = SiteData(storedSites().filter { it.cookies > 0 }.map { it.site })
    private suspend fun origins() =
        suspendCancellableCoroutine<Map<String,WebStorage.Origin>> { c ->
            WebStorage.getInstance().getOrigins { c.resume(it.orEmpty().values.filterIsInstance<WebStorage.Origin>().associateBy { entry -> entry.origin }) }
        }.values.groupBy { LoginSites.normalize(it.origin) }
    suspend fun storedSites(): List<StoredSite> = withContext(Dispatchers.Main) {
        awaitSiteClearing()
        if (prefs.cookieMode == CookieMode.NONE) return@withContext emptyList()
        val origins = origins()
        (sites.all.keys + origins.keys.filterNotNull()).sorted().mapNotNull { site ->
            val bytes = origins[site].orEmpty().sumOf { it.usage }
            val n = listOf("https://$site","https://www.$site").maxOf {
                CookieManager.getInstance().getCookie(it)?.split(';')?.size ?: 0
            }
            if (n > 0 || bytes > 0) StoredSite(site,n,bytes) else null
        }
    }

    // Only public search preferences can be transferred. WebView does not expose a portable
    // cookie jar, so never convert authentication cookies to weaker host/path attributes.
    suspend fun backupCookies(includeLogin: Boolean,sites: List<String>? = null) = withContext(Dispatchers.Main) {
        val array = JSONArray()
        for ((domain,names) in Search.SETTINGS_COOKIES) {
            for (entry in CookieManager.getInstance().getCookie("https://$domain").orEmpty().split(';')) {
                val name = entry.trim().substringBefore('=')
                if (name !in names) continue
                array.put(JSONObject().put("domain",domain).put("name",name).put("value",entry.substringAfter('='))
                    .put("path","/").put("hostOnly",true).put("secure",true).put("session",true)
                    .put("httpOnly",false).put("sameSite","lax"))
            }
        }
        array
    }
    suspend fun restoreCookies(cookies: JSONArray,sites: List<String>,replace: Boolean) = withContext(Dispatchers.Main) {
        val jar = CookieManager.getInstance()
        for (i in 0 until cookies.length()) {
            val entry = cookies.getJSONObject(i)
            val host = entry.getString("domain").removePrefix(".")
            val name = entry.getString("name")
            val value = entry.getString("value")
            if (name !in Search.SETTINGS_COOKIES[host].orEmpty() || value.any { it == ';' || it.code < 32 }) continue
            suspendCancellableCoroutine<Unit> { c -> jar.setCookie("https://$host","$name=$value; Secure; Path=/; SameSite=Lax") { c.resume(Unit) } }
        }
        jar.flush()
    }
    fun setAdblock(on: Boolean) { UboBridge.enabled = on }
    fun applyHttps(strict: Boolean) { this.strict = strict }
    fun applySafeBrowsing(on: Boolean) { views.keys.toList().forEach { it.settings.safeBrowsingEnabled = on } }
    fun applyTheme(theme: Int) { views.keys.toList().forEach { applyStyle(it,theme) } }
    private fun applyStyle(view: WebView,theme: Int) {
        val dark = theme == 2 || theme == 0 && context.resources.configuration.uiMode and 48 == 32
        view.setBackgroundColor(if (dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING))
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings,dark)
    }
    fun applyAppearance(prefs: Prefs) { applyTheme(prefs.theme) }
    private val tabs = WeakHashMap<WebView,app.veil.browser.Tab>()
    fun bind(tab: app.veil.browser.Tab) { tabs[tab.session.view] = tab }
    fun updateSniffDepth(prefs: Prefs) {
        for (tab in tabs.values.toList()) {
            val depth = SniffDepth.from(prefs.sniffDepth)
            if (tab.sniffer.depth != depth) tab.sniffer.setDefaultDepth(depth,tab.url)
        }
    }
    fun updateBrowserIdentity(prefs: Prefs) {
        val browser = (context as app.veil.VeilApp).state.browser
        browser.tabs.toList().forEach { browser.applyIdentity(it,it.url) }
    }
    // Preserve a restored Gecko preference for round-trip backups. WebView follows Android.
    fun applyDoh(index: Int) = Unit
    fun enableTranslationDetection() {
        tabs.values.toList().forEach { tab ->
            val page = tab.url
            if (!tab.home && !tab.jsDisabled) tab.session.view.evaluateJavascript(app.veil.browser.PageTranslation.DETECT) {
                if (tab.session.isOpen && page == tab.url) tab.translation.detect(it.orEmpty().trim('"'),prefs)
            }
        }
    }
    fun refreshWebAuthn() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION))
            views.filterValues { it }.keys.forEach { runCatching { WebSettingsCompat.setWebAuthenticationSupport(it.settings,WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP) } }
    }
}
