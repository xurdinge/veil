package app.veil.browser

import app.veil.R
import app.veil.core.tr
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.veil.core.Engine
import app.veil.core.Prefs
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

/**
 * Tabs and everything Gecko asks of the embedder. Every session runs in private mode, so
 * history, cache and cookies stay in memory and vanish with the process.
 */
class Browser(private val context: Context, val prefs: Prefs,private val privateContext: () -> String = { VAULT_CONTEXT }) {
    var onPageTurn: (() -> Unit)? = null
    var onDocumentChange: ((Tab) -> Unit)? = null
    var host: Host? = null
    var onDownload: ((Tab, WebResponse) -> Unit)? = null
    var onCapture: ((Tab,org.json.JSONObject,(org.json.JSONObject) -> Unit) -> Unit)? = null

    val tabs = mutableStateListOf<Tab>()
    var currentId by mutableStateOf<Long?>(null)
        private set
    val current: Tab? get() = tabs.firstOrNull { it.id == currentId }

    /** Page is in DOM fullscreen (usually a video). */
    var fullscreen by mutableStateOf(false)
        private set
    /** Requested orientation while a fullscreen video plays, or null. */
    var videoOrientation by mutableStateOf<Int?>(null)
        private set
    var videoAspect = 16f/9f
        private set

    val requests = mutableStateListOf<UiRequest>()

    /** uBO's popup panel, shown in a sheet. */
    var popup by mutableStateOf<GeckoSession?>(null)
        private set
    private var defaultUboAction: WebExtension.Action? = null

    private var view: VeilGeckoView? = null
    private var nextTabId = 1L
    private var nextReqId = 1L
    private val main = Handler(Looper.getMainLooper())

    init {
        Engine.onHelper { ext ->
            Engine.updateBrowserIdentity(prefs)
            tabs.forEach { it.images.attach(it.session, ext); it.sniffer.attach(it.session, ext); it.identityBridge.attach(it.session, ext); it.reader.attach(it.session,ext) }
        }
        Engine.onUblock { ext ->
            wireGlobalExtension(ext)
            tabs.forEach { wireExtension(it, ext) }
        }
    }

    // ---- view & tabs --------------------------------------------------------------------

    fun attach(v: VeilGeckoView) {
        view = v
        current?.let { show(it) }
    }

    fun detach(v: GeckoView) {
        if (view === v) {
            view?.allowSystemAutofill(false)
            v.releaseSession()
            view = null
        }
    }

    fun syncAutofill() {
        val v = view ?: return
        val tab = current
        v.allowSystemAutofill(tab != null && v.session === tab.session && !tab.vault && prefs.systemAutofill)
    }

    private fun show(tab: Tab) {
        val v = view ?: return
        if (v.session !== tab.session) {
            v.allowSystemAutofill(false)
            v.releaseSession()
            v.allowSystemAutofill(!tab.vault && prefs.systemAutofill)
            v.setSession(tab.session)
        }
    }

    private var goAt = 0L

    /** Debug timing: when the address bar's Go was pressed. */
    fun markGo(at: Long) {
        goAt = at
    }

    private fun perf(what: String) {
        if (app.veil.BuildConfig.DEBUG && goAt > 0) {
            android.util.Log.d("VeilPerf", "$what ${android.os.SystemClock.elapsedRealtime() - goAt} ms")
        }
    }

    /** Snapshot of the visible page, for the background blur. */
    fun capture() = view?.capturePixels()

    fun newTab(
        url: String? = null,
        vault: Boolean = false,
        parent: Tab? = null,
        select: Boolean = true,
        open: Boolean = true,
    ): Tab {
        // A retained-site exception needs the ordinary persistent jar. Startup/exit clearing
        // removes all other cookies; vault tabs always use their separate private context.
        val ephemeral = prefs.cookieMode in listOf(app.veil.core.CookieMode.NONE,app.veil.core.CookieMode.ASK)
        val settings = GeckoSessionSettings.Builder()
            // Normal tabs keep cookies when you allow it. History is never recorded either way:
            // Veil installs no HistoryDelegate. Private-space tabs always stay in memory.
            .usePrivateMode(vault || ephemeral)
            .useTrackingProtection(true)
            .apply { if (vault) contextId(privateContext()) }
            .build()
        val session = GeckoSession(settings)
        val tab = Tab(nextTabId++, session, vault, parent?.id)
        tab.reader = PageTools(context,prefs).also { tools -> tools.onPageTurn = { onPageTurn?.invoke() }; tools.onError = { host?.toast(tr(R.string.reader_unavailable)) } }
        tab.sniffer.setDefaultDepth(app.veil.core.SniffDepth.from(prefs.sniffDepth),url.orEmpty())
        tab.sniffer.setDefaultEnabled(prefs.sniffEnabled)
        tab.sniffer.onCapture = { message,reply -> onCapture?.invoke(tab,message,reply) }
        applyIdentity(tab, url.orEmpty())
        wire(tab)
        Engine.helper?.let { tab.images.attach(session, it); tab.sniffer.attach(session, it); tab.identityBridge.attach(session, it) }
        Engine.helper?.let { tab.reader.attach(session,it) }
        Engine.ublock?.let { wireExtension(tab, it) }
        if (open) session.open(Engine.runtime)
        if (!vault && prefs.cookieMode == app.veil.core.CookieMode.ASK) Engine.seedPrivateCookies()
        val at = parent?.let { tabs.indexOf(it) + 1 }?.takeIf { it > 0 } ?: tabs.size
        tabs.add(at, tab)
        syncVaultTabs()
        if (url != null) {
            tab.home = false
            tab.covering = true
            tab.url = url
            tab.loading = true
            navigate(tab,url)
        }
        if (select) select(tab)
        return tab
    }

    /**
     * Home button: replaces the tab with a fresh one, so the old page is gone for good
     * (no back history; its video and sound stop).
     */
    fun goHome(tab: Tab) {
        val idx = tabs.indexOf(tab)
        if (idx < 0) return
        val fresh = newTab(select = false)
        tabs.remove(fresh)
        tabs.add(idx, fresh)
        select(fresh)
        close(tab)
    }

    fun select(tab: Tab) {
        if (tab !in tabs) return
        currentId = tab.id
        tabs.forEach {
            if (it !== tab) {
                it.reader.dropTransitionFrame()
                it.session.setActive(false)
                Engine.runtime.webExtensionController.setTabActive(it.session, false)
            }
        }
        tab.session.setActive(true)
        // Tells extensions (uBO) which tab is current; its popup acts on this tab.
        Engine.runtime.webExtensionController.setTabActive(tab.session, true)
        show(tab)
    }

    /** Dialogs raised by a page: request id -> (tab id, how to answer it when the tab goes away). */
    private val owned = HashMap<Long, Pair<Long, () -> Unit>>()

    /**
     * Shows [request] for [tab]. When the tab closes first (including when the private space locks),
     * the request is removed and answered with [cancel], so a private site's question never stays
     * on screen after its tab is gone.
     */
    private var vaultTabsOpen = false
    /** Keeps the helper's private-cookie copy off while any private-space tab exists. */
    private fun syncVaultTabs() {
        val open = tabs.any { it.vault }
        if (open != vaultTabsOpen) { vaultTabsOpen = open; Engine.setPrivateSync(!open) }
    }

    fun ask(tab: Tab, request: UiRequest, cancel: () -> Unit) {
        owned[request.id] = tab.id to cancel
        requests += request
    }

    /** Called when a request leaves the queue for any reason. */
    fun answered(id: Long) { owned.remove(id) }

    fun close(tab: Tab, keepHome: Boolean = true) {
        val idx = tabs.indexOf(tab)
        if (idx < 0) return
        tabs.removeAt(idx)
        requests.removeAll { it is UiRequest.Context && it.tab === tab }
        owned.entries.filter { it.value.first == tab.id }.map { it.key to it.value.second }.forEach { (id, cancel) ->
            owned.remove(id); requests.removeAll { it.id == id }; runCatching { cancel() }
        }
        if (currentId == tab.id) {
            if (fullscreen) fullscreen = false
            videoOrientation = null
            val next = tabs.firstOrNull { it.id == tab.parentId } ?: tabs.getOrNull(idx - 1) ?: tabs.getOrNull(idx)
            if (view?.session === tab.session) {
                view?.allowSystemAutofill(false)
                view?.releaseSession()
            }
            if (next != null) select(next) else currentId = null
        }
        tab.session.close()
        tab.images.close()
        tab.sniffer.close()
        tab.identityBridge.close()
        tab.reader.close()
        syncVaultTabs()
        if (keepHome) ensureTab()
    }

    fun toggleTabJs(tab: Tab) {
        tab.jsDisabled = !tab.jsDisabled
        tab.session.settings.allowJavascript = !tab.jsDisabled
        tab.session.reload()
    }

    fun toggleTabAutoplay(tab: Tab) {
        tab.allowAudibleAutoplay = !tab.allowAudibleAutoplay
        tab.session.reload()
    }

    fun closeAll(keepHome: Boolean = true) {
        tabs.toList().forEach { close(it,keepHome) }
        closePopup()
    }

    /** Rebuild ordinary sessions when changing persistent / in-memory cookie storage. */
    fun refreshCookieSessions() {
        val selected = current
        val ordinary = tabs.filter { !it.vault }.toList()
        var target: Tab? = null
        for (old in ordinary) {
            val fresh = newTab(old.url.takeUnless { old.home || it.isBlank() },select = false)
            if (old === selected) target = fresh
            close(old,keepHome = false)
        }
        (target ?: selected?.takeIf { it in tabs })?.let(::select)
    }

    fun closeOthers(keep: Tab) {
        tabs.filter { it !== keep && it.vault == keep.vault }.forEach { close(it, keepHome = false) }
        select(keep)
    }

    fun closeToRight(tab: Tab) {
        val idx = tabs.indexOf(tab)
        if (idx < 0 || idx >= tabs.lastIndex) return
        tabs.drop(idx + 1).filter { it.vault == tab.vault }.forEach { close(it, keepHome = false) }
    }

    fun closeGroup(private: Boolean) { tabs.filter { it.vault == private }.forEach { close(it,keepHome = false) }; ensureTab() }

    fun switchAdjacent(delta: Int): Boolean {
        val group = tabs.filter { it.vault == current?.vault }
        if (group.size <= 1) return false
        val idx = group.indexOfFirst { it.id == currentId }
        if (idx < 0) return false
        val next = (idx + delta).coerceIn(0, group.lastIndex)
        if (next == idx) return false
        select(group[next])
        return true
    }

    /**
     * Keeps one tab open at all times. A fresh Gecko session needs about a second to set itself
     * up (it loads about:blank first); a home tab that already exists makes the first search
     * start loading immediately.
     */
    fun ensureTab() {
        if (tabs.isEmpty() && Engine.isReady) newTab()
    }

    /** Closes the private-space tabs and drops their cookie container. */
    fun closeVaultTabs() {
        tabs.filter { it.vault }.forEach { close(it) }
        Engine.runtime.storageController.clearDataForSessionContext(VAULT_CONTEXT)
        Engine.runtime.storageController.clearDataForSessionContext("veil-v-cover")
    }

    /** Opens a URL in the current tab, or in a new one when on the empty home page. */
    fun open(url: String, vault: Boolean = false) {
        val tab = current
        if (tab == null || tab.vault != vault) {
            newTab(url, vault = vault)
        } else {
            if (tab.home) tab.covering = true
            tab.home = false
            tab.url = url
            tab.loading = true
            applyIdentity(tab, url)
            navigate(tab,url)
        }
    }

    fun stop(tab: Tab) {
        if (tab !in tabs) return
        tab.navigationGeneration++
        tab.reader.documentLoaded(false)
        tab.session.stop()
        tab.loading = false
        tab.progress = 0
    }

    fun reload(tab: Tab) {
        if (tab !in tabs) return
        if (tab.covering && tab.url.isNotBlank()) {
            tab.loading = true
            navigate(tab,tab.url)
        } else tab.session.reload()
    }

    private fun navigate(tab: Tab,url: String) {
        tab.reader.leaveForNavigation()
        val generation = ++tab.navigationGeneration
        val load = {
            Engine.networkReady().accept {
                Engine.afterSiteClearing({
                    Engine.preparePageTheme(url,prefs.theme) {
                        if (tab in tabs && tab.navigationGeneration == generation && tab.url == url && tab.session.isOpen) tab.session.loadUri(url)
                    }
                },{
                    if (tab in tabs && tab.navigationGeneration == generation) { tab.loading = false; tab.covering = false; host?.toast(tr(R.string.site_data_clear_failed)) }
                })
            }
        }
        // Right after a fresh install uBO may not be installed yet; the page waits for it briefly.
        if (prefs.adblock) Engine.afterUblock(5000) { load() } else load()
    }

    /** Back press. Returns false when there is nothing left to go back to. */
    fun back(): Boolean {
        val tab = current ?: return false
        if (tab.reader.active) { tab.reader.back(); return true }
        if (fullscreen) {
            tab.session.exitFullScreen()
            return true
        }
        if (tab.canBack && !tab.home) {
            tab.session.goBack()
            return true
        }
        // The last, empty tab: nothing to go back to (the caller then offers to exit).
        if (tab.home && tabs.size == 1) return false
        close(tab)
        return true
    }

    fun setDesktop(tab: Tab, on: Boolean) {
        setIdentity(tab, AgentChoice(if (on) "firefox_windows" else "default"))
    }

    fun applyIdentity(tab: Tab, url: String) {
        val host = BrowserIdentity.host(url)
        val choice = tab.identityOverrides[host] ?: (if (!tab.vault) BrowserIdentity.remembered(prefs, host) else null) ?: BrowserIdentity.global(prefs)
        tab.identity = choice; tab.desktop = choice.isDesktop
        tab.session.settings.userAgentOverride = choice.userAgent
        tab.session.settings.userAgentMode = if (choice.isDesktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        tab.session.settings.viewportMode = if (choice.isDesktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        tab.identityBridge.update()
    }

    fun setIdentity(tab: Tab, choice: AgentChoice, remember: Boolean = false) {
        require(choice.valid())
        val host = BrowserIdentity.host(tab.url)
        if (host.isBlank()) return
        tab.identityOverrides[host] = choice
        if (remember && !tab.vault) BrowserIdentity.remember(prefs, host, choice)
        Engine.updateBrowserIdentity(prefs)
        applyIdentity(tab, tab.url)
        val address = tab.url
        tab.identityBridge.update { if (tab in tabs && tab.url == address) tab.session.reload() }
    }

    fun setGlobalIdentity(choice: AgentChoice) {
        require(choice.valid())
        prefs.browserIdentity = choice.json().toString()
        Engine.updateBrowserIdentity(prefs)
        tabs.forEach { applyIdentity(it, it.url) }
        current?.takeIf { !it.home }?.let { tab -> tab.identityBridge.update { if (tab in tabs) tab.session.reload() } }
    }

    // ---- uBO -----------------------------------------------------------------------------

    fun openUboPanel(): Boolean {
        val action = current?.uboAction ?: defaultUboAction ?: return false
        action.click()
        return true
    }

    fun openUboDashboard(): Tab? {
        val url = Engine.ublock?.metaData?.optionsPageUrl ?: return null
        return newTab(url)
    }

    fun closePopup() {
        popup?.close()
        popup = null
    }

    private fun popupSession(): GeckoResult<GeckoSession> {
        closePopup()
        val s = GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).build())
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) = closePopup()
        }
        s.open(Engine.runtime)
        popup = s
        return GeckoResult.fromValue(s)
    }

    /** uBO's toolbar button. [onAction] receives the action for its tab (null = default). */
    private inner class UboActions(private val onAction: (WebExtension.Action) -> Unit) : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) =
            onAction(action)

        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action) = popupSession()

        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? {
            if (popup != null) {
                closePopup()
                return null
            }
            return popupSession()
        }
    }

    private fun wireGlobalExtension(ext: WebExtension) {
        ext.setActionDelegate(UboActions { defaultUboAction = it })
        ext.setTabDelegate(object : WebExtension.TabDelegate {
            override fun onNewTab(source: WebExtension, createDetails: WebExtension.CreateTabDetails): GeckoResult<GeckoSession> {
                val parent = current
                val tab = newTab(parent = parent, select = createDetails.active != false, open = false)
                tab.home = false
                tab.covering = true
                return GeckoResult.fromValue(tab.session)
            }

            override fun onOpenOptionsPage(source: WebExtension) {
                source.metaData.optionsPageUrl?.let { newTab(it) }
            }
        })
    }

    private fun wireExtension(tab: Tab, ext: WebExtension) {
        val c = tab.session.webExtensionController
        c.setActionDelegate(ext, UboActions { tab.uboAction = it })
        // Lets uBO close pop-unders and switch tabs.
        c.setTabDelegate(ext, object : WebExtension.SessionTabDelegate {
            override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny> {
                tabs.of(session)?.let { close(it) }
                return GeckoResult.allow()
            }

            override fun onUpdateTab(
                extension: WebExtension,
                session: GeckoSession,
                details: WebExtension.UpdateTabDetails,
            ): GeckoResult<AllowOrDeny> {
                if (details.active == true) tabs.of(session)?.let { select(it) }
                return GeckoResult.allow()
            }
        })
    }

    // ---- delegates -----------------------------------------------------------------------

    private fun wire(tab: Tab) {
        val s = tab.session
        tab.reader.isForeground = { current === tab && (host as? android.app.Activity)?.hasWindowFocus() == true }
        tab.reader.captureFrame = { reply ->
            if (tab.reader.isForeground()) {
                capture()?.accept({ reply(it) },{ reply(null) }) ?: reply(null)
            } else reply(null)
        }
        s.navigationDelegate = Navigation(tab)
        s.progressDelegate = Progress(tab)
        s.contentDelegate = Content(tab)
        s.promptDelegate = Prompts(this, tab)
        s.permissionDelegate = Permissions(this, tab)
        s.mediaSessionDelegate = object : MediaSession.Delegate {
            override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaControls = mediaSession
                tab.mediaPlaying = true
            }
            override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaPlaying = false
            }
            override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaPlaying = false
            }
            override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
                tab.mediaControls = null
                tab.mediaPlaying = false
            }
            override fun onFullscreen(
                session: GeckoSession,
                mediaSession: MediaSession,
                enabled: Boolean,
                meta: MediaSession.ElementMetadata?,
            ) {
                if (currentId != tab.id) return
                if (enabled && meta != null && meta.width > 0 && meta.height > 0) videoAspect = meta.width.toFloat()/meta.height
                videoOrientation = when {
                    !enabled || meta == null -> null
                    meta.width >= meta.height -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            }
        }
    }

    private inner class Navigation(private val tab: Tab) : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            // The initial about:blank of a fresh session is not worth showing in the address bar.
            if (url == "about:blank" && tab.covering) return
            tab.url = url.orEmpty()
            applyIdentity(tab, tab.url)
            if (url != null && url != "about:blank") tab.home = false
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            tab.canBack = canGoBack
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            tab.canForward = canGoForward
        }

        override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            // Ad landing pages some sites push the whole tab to (see the helper extension).
            if (prefs.adblock && AD_REDIRECT.containsMatchIn(request.uri)) { tab.reader.navigationRejected(); return GeckoResult.deny() }
            val scheme = request.uri.substringBefore(':', "").lowercase()
            if (scheme in WEB_SCHEMES) {
                // A link that opens a new window loads in the new tab; this tab keeps its page and identity.
                if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT) {
                    tab.reader.navigationRequested(request.uri,request.isRedirect)
                    applyIdentity(tab, request.uri)
                }
                // Links and extension-created tabs use the same installed resolver policy.
                return Engine.networkReady().then { GeckoResult.allow() }
            }
            // Another app. Never without a tap: click-jacking redirects to app stores are common.
            if (request.hasUserGesture || request.isDirectNavigation) askExternal(tab, request.uri)
            return GeckoResult.deny()
        }

        override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
            val scheme = request.uri.substringBefore(':', "").lowercase()
            return if (scheme in WEB_SCHEMES) null else GeckoResult.deny()
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
            val child = newTab(vault = tab.vault, parent = tab, open = false)
            child.home = false
            child.covering = true
            applyIdentity(child, uri)
            return GeckoResult.fromValue(child.session)
        }

        override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String> {
            tab.reader.documentLoaded(false)
            return GeckoResult.fromValue(ErrorPage.uri(context, error, uri, prefs.httpsStrict))
        }
    }

    private inner class Progress(private val tab: Tab) : GeckoSession.ProgressDelegate {
        private var initialBlank = false
        override fun onPageStart(session: GeckoSession, url: String) {
            initialBlank = url == "about:blank" && tab.url != "about:blank"
            if (initialBlank) return
            onDocumentChange?.invoke(tab)
            tab.mediaControls = null; tab.mediaPlaying = false
            tab.reader.reset(url)
            tab.translation.reset(url)
            perf("pageStart $url")
            tab.loading = true
            tab.progress = 5
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (initialBlank) { initialBlank = false; return }
            tab.loading = false
            tab.progress = 100
            tab.covering = false
            // A transport retry cancels the old connection before starting the replacement.
            // Actual failures are handled by onLoadError; an aborted request is not a reader exit.
            if (success) tab.reader.documentLoaded(true)
            perf("pageStop")
            goAt = 0
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            tab.progress = progress
        }

        override fun onSecurityChange(session: GeckoSession, securityInfo: GeckoSession.ProgressDelegate.SecurityInformation) {
            tab.secure = securityInfo.isSecure
        }
    }

    private inner class Content(private val tab: Tab) : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            tab.title = title.orEmpty()
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            if (currentId == tab.id) {
                fullscreen = fullScreen
                if (!fullScreen) videoOrientation = null
            }
        }

        override fun onCloseRequest(session: GeckoSession) = close(tab)

        override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) {
            val image = element.srcUri.takeIf { element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE }
            val media = element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO ||
                element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO
            if (element.linkUri == null && image == null) return
            requests += UiRequest.Context(nextId(), tab, element.linkUri, element.linkText, image, media)
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            askDownload(tab, response)
        }

        override fun onFirstContentfulPaint(session: GeckoSession) {
            perf("firstPaint")
            tab.covering = false
        }

        override fun onCrash(session: GeckoSession) = recover()
        override fun onKill(session: GeckoSession) = recover()

        private fun recover() {
            val s = tab.session
            if (!s.isOpen) s.open(Engine.runtime)
            if (tab.url.isNotBlank() && !tab.home) s.loadUri(tab.url)
        }
    }

    // ---- helpers used by delegates --------------------------------------------------------

    fun nextId() = nextReqId++

    internal fun contextForFiles(): Context = context

    internal fun post(block: () -> Unit) {
        main.post(block)
    }

    private fun askExternal(tab: Tab, uri: String) {
        val intent = runCatching {
            if (uri.startsWith("intent:", ignoreCase = true)) Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
            else Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        }.getOrNull() ?: return
        // Only let pages reach exported, browsable activities.
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        val fallback = intent.getStringExtra("browser_fallback_url")
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val target = intent.`package` ?: intent.scheme ?: tr(R.string.ui_external_app)
        ask(tab, UiRequest.Message(
            id = nextId(),
            title = tr(R.string.ui_open_an_external_app),
            message = tr(R.string.ui_wants_to_open ,(tab.host).toString(), (target).toString()),
            confirm = tr(R.string.ui_open),
            cancel = tr(R.string.ui_cancel),
        ) { ok ->
            if (ok) {
                val launched = host?.openExternal(intent) == true
                if (!launched) {
                    if (fallback != null) tab.session.loadUri(fallback) else host?.toast(tr(R.string.ui_no_app_can_open_this))
                }
            }
        }) { }
    }

    private fun askDownload(tab: Tab, response: WebResponse) {
        val name = Downloads.fileName(response)
        ask(tab, UiRequest.Message(
            id = nextId(),
            title = tr(R.string.ui_download_file),
            message = name,
            confirm = tr(R.string.ui_download_action),
            cancel = tr(R.string.ui_cancel),
        ) { ok ->
            if (!ok) {
                runCatching { response.body?.close() }
                return@Message
            }
            val receive = onDownload
            if (receive != null) receive(tab, response) else runCatching { response.body?.close() }
        }) { runCatching { response.body?.close() } }
    }

    companion object {
        const val VAULT_CONTEXT = "veil-v"
        private val AD_REDIRECT = Regex(
            "^https://([a-z0-9]{9,10}\\.com/(a\\?akey=[^&]+&wkey=|back_flow\\?wkey=)" +
                "|[0-9a-z]{4,20}\\.[0-9a-z]{5,10}\\.com:\\d{4,5}/(cc/\\d{3,6}|tg\\.htm\\?channel=))",
        )
        private val WEB_SCHEMES = setOf(
            "http", "https", "about", "data", "blob", "javascript", "moz-extension", "resource", "view-source", "",
        )
    }
}
