package app.veil.core

import app.veil.R
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.veil.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * Owns the single GeckoRuntime. All privacy settings are applied here, once, at start.
 * Created lazily from the Activity: GeckoView child processes also run Application.onCreate.
 */
object Engine {
    var onCookieSaveRequested: ((String) -> Unit)? = null
    private lateinit var appContext: Context
    private const val TAG = "VeilEngine"
    private var retentionPrefs: Prefs? = null
    private var siteClearing = GeckoResult.fromValue<Void>(null)
    const val UBO_ID = "uBlock0@raymondhill.net"
    private const val UBO_URI = "resource://android/assets/extensions/ublock/"

    data class Doh(val name: String, val uri: String)

    val DOH_PROVIDERS get() = listOf(
        Doh(tr(R.string.ui_off), ""),
        Doh(tr(R.string.ui_alidns), "https://dns.alidns.com/dns-query"),
        Doh("DNSPod", "https://doh.pub/dns-query"),
        Doh("Cloudflare", "https://mozilla.cloudflare-dns.com/dns-query"),
    )

    lateinit var runtime: GeckoRuntime
        private set

    /** The built-in uBlock Origin, once installed. */
    var ublock by mutableStateOf<WebExtension?>(null)
        private set
    private val uboListeners = mutableListOf<(WebExtension) -> Unit>()

    val isReady get() = ::runtime.isInitialized

    /** Native configuration only; never waits for a network response. */
    fun networkReady(): GeckoResult<Void> = ConnectionPolicy.ready().then { DnsPolicy.ready() }.then { webAuthnReady }

    private var playServicesEnabled: Boolean? = null
    private var webAuthnReady = GeckoResult.fromValue<Void>(null)

    // GeckoView 161 calls Play Services FIDO2 even for a site's capability check.
    // With GMS disabled that check can post a repair notification and remain pending.
    // Only change Gecko's in-memory default. Android password autofill is independent.
    @androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
    fun refreshWebAuthn() {
        val enabled = try {
            val info = appContext.packageManager.getApplicationInfo("com.google.android.gms",0)
            info.enabled && info.flags and ApplicationInfo.FLAG_SUSPENDED == 0
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (enabled == playServicesEnabled) return
        val initial = playServicesEnabled == null
        playServicesEnabled = enabled
        if (initial && enabled) return
        webAuthnReady = GeckoPreferenceController.setGeckoPref(
            "security.webauth.webauthn",enabled,GeckoPreferenceController.PREF_BRANCH_DEFAULT
        ).then({ GeckoResult.fromValue<Void>(null) }, {
            playServicesEnabled = null
            Log.w(TAG,"Could not configure WebAuthn availability")
            GeckoResult.fromValue<Void>(null)
        })
    }

    fun init(context: Context, prefs: Prefs) {
        if (isReady) return
        retentionPrefs = prefs
        appContext = context.applicationContext
        // Cleanup must never interpret a public suffix as a whole website while the list loads.
        PublicSuffix.load(appContext)
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(contentBlocking(prefs))
            .preferredColorScheme(colorScheme(prefs.theme))
            .allowInsecureConnections(
                if (prefs.httpsStrict) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL,
            )
            .globalPrivacyControlEnabled(true)
            .loginAutofillEnabled(false)
            // Keep uBO in the main process. Tested 2026-11-20: with a separate extensions process
            // adblock-tester.com dropped from 100 to 65 points (some requests went unblocked).
            .extensionsProcessEnabled(false)
            .translationsOfferPopup(false)
            .webManifest(false)
            .remoteDebuggingEnabled(false)
            .aboutConfigEnabled(false)
            .extensionsWebAPIEnabled(false)
            .consoleOutput(BuildConfig.DEBUG)
            .inputAutoZoomEnabled(false)
            // Install Android's confirmation policy before starting the chosen resolver.
            .trustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_OFF)
            .build()
        runtime = GeckoRuntime.create(context.applicationContext, settings)
        refreshWebAuthn()
        ConnectionPolicy.install()
        applyDoh(prefs.doh)
        runtime.warmUp()
        applyHardeningPrefs()
        applyAppearance(prefs)
        if (prefs.translationMode > 0) enableTranslationDetection()
        clearLeftovers(cookies = prefs.cookieMode != CookieMode.ALL || prefs.clearUnretainedOnLeave)
        installHelper()
        updateSniffDepth(prefs)
        if (!prefs.adblock) toHelper(JSONObject().put("cmd", "adblock").put("on", false)) { }
        if (prefs.clearSearchCookies) clearSearchCookies(prefs)
        installUblock(prefs)
    }

    private fun contentBlocking(prefs: Prefs): ContentBlocking.Settings =
        ContentBlocking.Settings.Builder()
            // Standard tracking protection: uBO already blocks ads/trackers, and the strict
            // level is known to break embedded video players.
            .antiTracking(ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.STP)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
            // Total Cookie Protection: third-party cookies are partitioned per site.
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .safeBrowsing(if (prefs.safeBrowsing) ContentBlocking.SafeBrowsing.DEFAULT else ContentBlocking.SafeBrowsing.NONE)
            .build()

    @androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
    fun enableTranslationDetection() {
        setPref("browser.translations.enable",true) {
            GeckoPreferenceController.setGeckoPref("browser.translations.enable",true,GeckoPreferenceController.PREF_BRANCH_USER)
        }
    }

    /**
     * Gecko prefs with no public API. Each one stops a background connection or a leak.
     * Unknown prefs are logged and skipped.
     */
    @androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
    private fun applyHardeningPrefs() {
        val bools = mapOf(
            "network.captive-portal-service.enabled" to false,   // detectportal.firefox.com
            "network.connectivity-service.enabled" to false,
            "network.prefetch-next" to false,
            "network.dns.disablePrefetch" to true,
            "network.dns.disablePrefetchFromHTTPS" to true,
            "network.predictor.enabled" to false,
            "browser.send_pings" to false,
            "beacon.enabled" to false,
            "media.peerconnection.ice.default_address_only" to true, // WebRTC: no local IPs
            "media.peerconnection.ice.no_host" to true,
            "dom.security.https_first" to true,
            "dom.security.https_first_pbm" to true,
            "dom.push.enabled" to false,                         // no Mozilla push server connection
            "dom.webnotifications.enabled" to false,
            "dom.disable_open_during_load" to true,              // block popups without a click
            "toolkit.telemetry.enabled" to false,
            "datareporting.healthreport.uploadEnabled" to false,
            "browser.safebrowsing.downloads.remote.enabled" to false,
            "browser.region.update.enabled" to false,
            "extensions.update.enabled" to false,
            "extensions.getAddons.cache.enabled" to false,
            "app.normandy.enabled" to false,
            "browser.cache.disk.enable" to false,
        )
        val ints = mapOf(
            "network.http.speculative-parallel-limit" to 0,
            "security.OCSP.enabled" to 0,                        // OCSP tells the CA which sites you visit
            "security.pki.crlite_mode" to 2,                     // revocation via local CRLite lists instead
            "network.http.referer.XOriginPolicy" to 0,
            "network.http.referer.XOriginTrimmingPolicy" to 2,  // cross-site referer: origin only
        )
        val strings = mapOf(
            "browser.region.network.url" to "",
            "geo.provider.network.url" to "",
        )
        val branch = GeckoPreferenceController.PREF_BRANCH_DEFAULT
        bools.forEach { (k, v) -> setPref(k, v) { GeckoPreferenceController.setGeckoPref(k, v, branch) } }
        ints.forEach { (k, v) -> setPref(k, v) { GeckoPreferenceController.setGeckoPref(k, v, branch) } }
        strings.forEach { (k, v) -> setPref(k, v) { GeckoPreferenceController.setGeckoPref(k, v, branch) } }
    }

    @androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
    private inline fun setPref(name: String, expected: Any, block: () -> org.mozilla.geckoview.GeckoResult<Void>) {
        runCatching {
            block().accept({
                // Debug builds read each pref back so a renamed/ignored pref shows up in logcat.
                if (BuildConfig.DEBUG) {
                    GeckoPreferenceController.getGeckoPref(name).accept({ p ->
                        val actual = p?.value
                        if (actual != expected) Log.w(TAG, "pref $name = $actual, expected $expected")
                        else Log.d(TAG, "pref $name ok")
                    }, { e -> Log.w(TAG, "pref $name read: ${e?.message}") })
                }
            }, { e -> Log.w(TAG, "pref $name: ${e?.message}") })
        }.onFailure { Log.w(TAG, "pref $name: ${it.message}") }
    }

    /**
     * Wipes caches, HTTP auth and site permissions at every start. Cookies and site storage are
     * wiped too unless you chose to keep them.
     */
    fun clearLeftovers(cookies: Boolean,preserveLogin: Boolean = true) {
        val flags = StorageController.ClearFlags.ALL_CACHES or
            StorageController.ClearFlags.AUTH_SESSIONS or
            StorageController.ClearFlags.PERMISSIONS
        // The helper clears website storage by ordinary principal, preserving extension storage.
        runtime.storageController.clearData(flags)
        // Cookies go through the helper so search settings cookies survive.
        if (cookies) clearSiteData(preserveLogin)
    }

    /** Ordinary website data only; retained sites, search preferences and extensions survive. */
    fun clearUnretainedSites() = clearSiteData(true)

    private fun clearSiteData(preserveLogin: Boolean) {
        val result = GeckoResult<Void>(); siteClearing = result
        toHelper(JSONObject().put("cmd", "clearAll").put("preserveLogin",preserveLogin).put("clearPrivate",retentionPrefs?.extremePrivacy == true),reply = { reply ->
            if (reply.optBoolean("ok")) result.complete(null)
            else result.completeExceptionally(IllegalStateException("Site clearing failed"))
        },fallback = { result.completeExceptionally(IllegalStateException("Site helper unavailable")) })
    }

    /** A new request cannot re-create data while a startup/panic cleanup is still running. */
    fun afterSiteClearing(ready: () -> Unit,failed: () -> Unit) { siteClearing.accept({ ready() }, { failed() }) }

    /** The helper processes commands serially, so this barrier also waits for search cleanup. */
    suspend fun awaitSiteClearing() { cookieCommand(JSONObject().put("cmd","retention")) }

    data class SiteData(val sites: List<String>,val cookieSites: List<String>,val diskCookies: Map<String,Int> = emptyMap())
    suspend fun siteData(): SiteData {
        val reply = cookieCommand(JSONObject().put("cmd","siteData"))
        fun sites(key: String): List<String> {
            val array = reply.getJSONArray(key)
            return (0 until array.length()).mapNotNull { LoginSites.normalize(array.getString(it)) }.distinct().sorted()
        }
        val counts = reply.optJSONObject("diskCookies") ?: JSONObject()
        return SiteData(sites("sites"),sites("cookieSites"),counts.keys().asSequence().associateWith { counts.getInt(it) })
    }

    data class StoredSite(val site: String,val cookies: Int,val bytes: Long)
    suspend fun storedSites(): List<StoredSite> {
        val sizes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SiteStorage.scan(appContext.filesDir) }
        val cookies = siteData().diskCookies
        return (sizes.keys+cookies.keys).sorted().map { StoredSite(it,cookies[it] ?: 0,sizes[it] ?: 0) }
    }

    /** Explicit site deletion, including that site's search preference cookies. */
    suspend fun clearStoredSites(sites: List<String>) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        // Refuse to operate against an unrecognised disk layout.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SiteStorage.scan(appContext.filesDir) }
        val normalized = sites.distinct().onEach { require(LoginSites.normalize(it) == it) }
        for (site in normalized) {
            val plan = cookieCommand(JSONObject().put("cmd","prepareSiteClear").put("site",site))
            if (plan.getBoolean("native")) kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                runtime.storageController.clearDataFromBaseDomain(site,StorageController.ClearFlags.DOM_STORAGES).accept(
                    { if (continuation.isActive) continuation.resumeWith(Result.success(Unit)) },
                    { error -> if (continuation.isActive) continuation.resumeWith(Result.failure(error ?: IllegalStateException("Site clearing failed"))) })
            }
        }
        cookieCommand(JSONObject().put("cmd","clearSiteCookies").put("sites",JSONArray(normalized)))
        Unit
    }

    /**
     * Search engines tie queries together (and to you) through their cookies. Dropping them
     * at every start and exit limits that to one session. Signed-in search accounts get signed out.
     */
    fun clearSearchCookies(prefs: Prefs) {
        val domains = Search.cookieDomains(prefs)
        // Cookies go through the helper extension: GeckoView itself can only drop all of a site's
        // cookies, which would also erase the engine's own settings (e.g. Yandex's family filter).
        toHelper(JSONObject().put("cmd", "clearSearch").put("domains", JSONArray(domains))) { Log.e(TAG,"Search data helper unavailable") }
    }

    /** A new ASK tab waits for saved cookies before sending its first request. */
    fun seedPrivateCookies() {
        val previous = siteClearing
        val seeded = GeckoResult<Void>(); siteClearing = seeded
        previous.accept({
            toHelper(JSONObject().put("cmd","seedPrivate"),reply = { reply ->
                if (reply.optBoolean("ok")) seeded.complete(null)
                else seeded.completeExceptionally(IllegalStateException("Cookie seeding failed"))
            },fallback = { seeded.completeExceptionally(IllegalStateException("Cookie helper unavailable")) })
        },{ error -> seeded.completeExceptionally(error ?: IllegalStateException("Site clearing failed")) })
    }

    fun updateLoginSites(prefs: Prefs) {
        retentionPrefs = prefs
        toHelper(JSONObject().put("cmd","retention")) { }
    }

    /** Only ordinary first-party cookies explicitly selected by the backup policy. */
    suspend fun backupCookies(includeLogin: Boolean,sites: List<String>? = null): JSONArray = cookieCommand(
        JSONObject().put("cmd","backupCookies").put("includeLogin",includeLogin).apply {
            if (sites != null) put("credentialSites",JSONArray(sites))
        }).getJSONArray("cookies")

    suspend fun restoreCookies(cookies: JSONArray, sites: List<String>, replace: Boolean) {
        cookieCommand(JSONObject().put("cmd","restoreCookies").put("cookies",cookies)
            .put("credentialSites",JSONArray(sites)).put("replace",replace))
    }

    private suspend fun cookieCommand(message: JSONObject): JSONObject = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        kotlinx.coroutines.withTimeout(15000) {
            kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                toHelper(message,reply = { reply ->
                    if (continuation.isActive) {
                        if (reply.optBoolean("ok")) continuation.resumeWith(Result.success(reply))
                        else continuation.resumeWith(Result.failure(IllegalStateException("Cookie operation failed")))
                    }
                },fallback = { if (continuation.isActive) continuation.resumeWith(Result.failure(IllegalStateException("Cookie helper unavailable"))) })
                continuation.invokeOnCancellation {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { helperPending.remove(message.optInt("id")) }
                }
            }
        }
    }

    fun updateBrowserIdentity(prefs: Prefs) {
        toHelper(JSONObject().put("cmd","identitySettings")
            .put("defaultChoice",app.veil.browser.BrowserIdentity.global(prefs).json())
            .put("sites",runCatching { JSONObject(prefs.identitySites) }.getOrDefault(JSONObject()))) { }
    }

    fun updateSniffDepth(prefs: Prefs) {
        toHelper(JSONObject().put("cmd","sniffDepth").put("depth",SniffDepth.from(prefs.sniffDepth).ordinal).put("enabled",prefs.sniffEnabled)) { }
    }

    // ---- helper extension (assets/extensions/veil) ----------------------------------------

    private const val HELPER_ID = "helper@veil.app"
    private const val HELPER_URI = "resource://android/assets/extensions/veil/"
    private var helperPort: WebExtension.Port? = null
    var helper: WebExtension? = null
        private set
    private val helperListeners = mutableListOf<(WebExtension) -> Unit>()

    fun onHelper(ready: (WebExtension) -> Unit) {
        helperListeners += ready
        helper?.let(ready)
    }
    private var helperFailed = false
    private var nextHelperId = 1

    /** Sent but not answered yet. Re-sent if the helper restarts; every command is idempotent. */
    private data class HelperCommand(val message: JSONObject,val fallback: () -> Unit,val complete: () -> Unit,val reply: ((JSONObject) -> Unit)?)
    private val helperPending = sortedMapOf<Int, HelperCommand>()

    private fun installHelper() {
        val c = runtime.webExtensionController
        c.ensureBuiltIn(HELPER_URI, HELPER_ID)
            // Needed to reach the private (in-memory) cookie jar. Changing it reloads the
            // extension, so only once.
            .then { ext ->
                if (ext!!.metaData.allowedInPrivateBrowsing) GeckoResult.fromValue(ext)
                else c.setAllowedInPrivateBrowsing(ext, true)
            }
            .accept({ ext ->
                if (ext == null) return@accept helperUnavailable()
                helper = ext
                helperListeners.forEach { it(ext) }
                ext.setMessageDelegate(object : WebExtension.MessageDelegate {
                    override fun onConnect(port: WebExtension.Port) {
                        helperPort = port
                        port.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                if ((message as? JSONObject)?.optString("event") == "saveCookie") {
                                    LoginSites.normalize(message.optString("site"))?.let { onCookieSaveRequested?.invoke(it) }
                                    return
                                }
                                // Replies may contain credentials. Never log their payloads, even in debug.
                                (message as? JSONObject)?.let { reply -> helperPending.remove(reply.optInt("id"))?.let {
                                    it.reply?.invoke(reply); it.complete()
                                } }
                            }

                            override fun onDisconnect(port: WebExtension.Port) {
                                if (helperPort === port) helperPort = null
                            }
                        })
                        helperPending.values.forEach { port.postMessage(it.message) }
                    }
                }, "veil")
            }, { e ->
                Log.e(TAG, "helper install failed", e)
                helperUnavailable()
            })
    }

    /** Without the helper, fall back to GeckoView's coarser clearing (settings cookies go too). */
    private fun helperUnavailable() {
        helperFailed = true
        helperPending.values.toList().forEach { it.fallback() }
        helperPending.clear()
    }

    /** Sends now, or as soon as the helper has started. [fallback] runs if the helper is missing. */
    private fun toHelper(msg: JSONObject, complete: () -> Unit = {}, reply: ((JSONObject) -> Unit)? = null, fallback: () -> Unit) {
        if (helperFailed) return fallback()
        val keep = JSONObject()
        if (retentionPrefs?.cookieMode in listOf(CookieMode.ALL,CookieMode.SELECTED)) Search.SETTINGS_COOKIES.forEach { (d, names) -> keep.put(d, JSONArray(names)) }
        val id = nextHelperId++
        msg.put("id", id).put("keep", keep).put("consentMode",retentionPrefs?.cookieMode == CookieMode.ASK).put("keepSites",JSONArray(retentionPrefs?.let {
            if (it.cookieMode == CookieMode.NONE) emptyList() else LoginSites.read(it.loginSites)
        } ?: emptyList<String>()))
        helperPending[id] = HelperCommand(msg,fallback,complete,reply)
        helperPort?.postMessage(msg)
    }

    private fun installUblock(prefs: Prefs) {
        val controller = runtime.webExtensionController
        controller.ensureBuiltIn(UBO_URI, UBO_ID)
            // Changing this permission reloads the extension, so only do it once.
            .then { ext ->
                if (ext!!.metaData.allowedInPrivateBrowsing) org.mozilla.geckoview.GeckoResult.fromValue(ext)
                else controller.setAllowedInPrivateBrowsing(ext, true)
            }
            .then { ext ->
                if (ext != null && !prefs.adblock && ext.metaData.enabled) {
                    controller.disable(ext, WebExtensionController.EnableSource.USER)
                } else if (ext != null && prefs.adblock && !ext.metaData.enabled) {
                    controller.enable(ext, WebExtensionController.EnableSource.USER)
                } else {
                    org.mozilla.geckoview.GeckoResult.fromValue(ext)
                }
            }
            .accept({ ext ->
                if (ext != null) {
                    app.veil.adblock.UboBridge.attach(ext)
                    ublock = ext
                    uboListeners.forEach { it(ext) }
                }
                settleUblock()
            }, { e -> Log.e(TAG, "uBO install failed", e); settleUblock() })
    }

    private var ublockSettled = false
    private val afterUblock = mutableListOf<() -> Unit>()
    private fun settleUblock() {
        ublockSettled = true
        afterUblock.toList().forEach { it() }; afterUblock.clear()
    }

    /**
     * Runs [block] once uBO is installed (or failed to install), but after [timeoutMs] at most.
     * A page that starts loading before uBO registers its listeners would load unfiltered.
     */
    fun afterUblock(timeoutMs: Long, block: () -> Unit) {
        if (ublockSettled) return block()
        var done = false
        val run = { if (!done) { done = true; block() } }
        afterUblock += run
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ afterUblock.remove(run); run() }, timeoutMs)
    }

    fun onUblock(listener: (WebExtension) -> Unit) {
        ublock?.let(listener)
        uboListeners += listener
    }

    /** False while a private-space tab is open: its settings cookies must not reach the saved store. */
    fun setPrivateSync(on: Boolean) {
        if (!isReady) return
        toHelper(JSONObject().put("cmd", "privateSync").put("on", on)) { }
    }

    fun setAdblock(enabled: Boolean) {
        toHelper(JSONObject().put("cmd", "adblock").put("on", enabled)) { }
        val ext = ublock ?: return
        val c = runtime.webExtensionController
        val r = if (enabled) c.enable(ext, WebExtensionController.EnableSource.USER)
        else c.disable(ext, WebExtensionController.EnableSource.USER)
        r.accept { updated -> if (updated != null) { app.veil.adblock.UboBridge.attach(updated); ublock = updated } }
    }

    fun colorScheme(theme: Int) = when (theme) {
        1 -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
        2 -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
        else -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
    }

    fun applyTheme(theme: Int) {
        runtime.settings.setPreferredColorScheme(colorScheme(theme))
        toHelper(JSONObject().put("cmd","searchTheme").put("dark",searchDark(theme))) { }
    }

    private fun searchDark(theme: Int) = theme == 2 || theme == 0 && appContext.resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Wait for startup cookie clearing and the Bing listener before the first search request. */
    fun preparePageTheme(url: String,theme: Int,ready: () -> Unit) {
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull()
        val host = uri?.host?.lowercase(java.util.Locale.ROOT).orEmpty()
        val path = uri?.path.orEmpty().trimEnd('/').lowercase(java.util.Locale.ROOT)
        if ((host != "bing.com" && !host.endsWith(".bing.com")) || path !in listOf("","/search")) { ready(); return }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var completed = false
        val timeout = Runnable { if (!completed) { completed = true; ready() } }
        val complete = { if (!completed) { completed = true; handler.removeCallbacks(timeout); ready() } }
        handler.postDelayed(timeout,2000)
        toHelper(JSONObject().put("cmd","searchTheme").put("dark",searchDark(theme)),complete = complete,fallback = complete)
    }

    @androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
    fun applyAppearance(prefs: Prefs) {
        fun pref(name: String,value: Any?) {
            if (value == null) { GeckoPreferenceController.clearGeckoUserPref(name); return }
            when (value) {
                is Boolean -> setPref(name,value) { GeckoPreferenceController.setGeckoPref(name,value,GeckoPreferenceController.PREF_BRANCH_USER) }
                is Int -> setPref(name,value) { GeckoPreferenceController.setGeckoPref(name,value,GeckoPreferenceController.PREF_BRANCH_USER) }
                is String -> setPref(name,value) { GeckoPreferenceController.setGeckoPref(name,value,GeckoPreferenceController.PREF_BRANCH_USER) }
            }
        }
        val contrast = prefs.eink && prefs.einkContrast
        // Keep site styles and hit targets intact; grayscale/contrast belongs to the view layer.
        // Clear the previous forced palette on existing installations as well.
        pref("browser.display.document_color_use",if (contrast) 1 else null)
        for (name in listOf("browser.display.use_system_colors","browser.display.foreground_color",
            "browser.display.background_color","browser.anchor_color","browser.visited_color")) pref(name,null)
        pref("ui.prefersReducedMotion",if (prefs.eink && prefs.einkReducedMotion) 1 else null)
        pref("general.smoothScroll",if (prefs.eink && prefs.einkReducedMotion) false else null)
    }

    fun applyHttps(strict: Boolean) {
        runtime.settings.setAllowInsecureConnections(
            if (strict) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL,
        )
    }

    fun applySafeBrowsing(on: Boolean) {
        runtime.settings.contentBlocking.setSafeBrowsing(
            if (on) ContentBlocking.SafeBrowsing.DEFAULT else ContentBlocking.SafeBrowsing.NONE,
        )
    }

    fun applyDoh(index: Int) {
        val doh = DOH_PROVIDERS.getOrNull(index) ?: DOH_PROVIDERS[0]
        DnsPolicy.configure(runtime,doh.uri).accept({ },{ error -> Log.w(TAG,"DNS setup failed",error) })
    }
}
