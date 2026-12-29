package app.veil.browser

import app.veil.R
import app.veil.core.tr
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.veil.core.Engine
import app.veil.core.Prefs
import android.webkit.*
import android.view.View
import android.graphics.Bitmap
import app.veil.adblock.UboBridge
import kotlinx.coroutines.*

class Browser(private val context: Context, val prefs: Prefs,private val privateContext: () -> String = { VAULT_CONTEXT }) {
    var onPageTurn: (() -> Unit)? = null
    var onDocumentChange: ((Tab) -> Unit)? = null
    var host: Host? = null
    var onCapture: ((Tab,org.json.JSONObject,(org.json.JSONObject) -> Unit) -> Unit)? = null
    var onDownload: ((Tab, IncomingResponse) -> Unit)? = null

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

    var popup by mutableStateOf<Tab?>(null)
        private set
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var view: WebSurface? = null
    private var nextTabId = 1L
    private var nextReqId = 1L
    private val main = Handler(Looper.getMainLooper())

    // ---- view & tabs --------------------------------------------------------------------

    fun attach(v: WebSurface) {
        view = v
        tabs.forEach { (it.session.view.context as? android.content.MutableContextWrapper)?.baseContext = v.context }
        current?.let { show(it) }
    }

    fun detach(v: WebSurface) {
        if (view === v) {
            view?.allowSystemAutofill(false)
            v.releaseSession()
            view = null
            tabs.forEach { (it.session.view.context as? android.content.MutableContextWrapper)?.baseContext = context.applicationContext }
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
        val web = WebView(android.content.MutableContextWrapper(host as? Context ?: context))
        val unavailable = !Engine.assign(web,if (vault) privateContext() else null)
        val session = WebSession(web,unavailable)
        val tab = Tab(nextTabId++, session, vault, parent?.id)
        tab.reader = PageTools(context,prefs).also { tools -> tools.onPageTurn = { onPageTurn?.invoke() }; tools.onError = { host?.toast(tr(R.string.reader_unavailable)) } }
        tab.sniffer.setDefaultDepth(app.veil.core.SniffDepth.from(prefs.sniffDepth),url.orEmpty())
        tab.sniffer.setDefaultEnabled(prefs.sniffEnabled)
        tab.sniffer.onCapture = { message,reply -> onCapture?.invoke(tab,message,reply) }
        applyIdentity(tab, url.orEmpty())
        wire(tab)
        tab.images.attach(session,DocumentExtension)
        tab.sniffer.attach(session,DocumentExtension)
        tab.identityBridge.attach(session,DocumentExtension)
        tab.reader.attach(session,DocumentExtension)
        tab.media = MediaObserver(tab)
        Engine.bind(tab)
        if (!unavailable) session.webExtensionController.install(tab,prefs)
        val at = parent?.let { tabs.indexOf(it) + 1 }?.takeIf { it > 0 } ?: tabs.size
        tabs.add(at, tab)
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
        val fresh = newTab(select = false,vault = tab.vault)
        tabs.remove(fresh)
        tabs.add(idx, fresh)
        select(fresh)
        close(tab)
    }

    fun select(tab: Tab) {
        if (tab !in tabs) return
        current?.takeIf { it !== tab }?.session?.exitFullScreen()
        currentId = tab.id
        tabs.forEach {
            if (it !== tab) {
                it.reader.dropTransitionFrame()
                it.session.setActive(false)
            }
        }
        tab.session.setActive(true)
        show(tab)
    }

    /** Dialogs raised by a page: request id -> (tab id, how to answer it when the tab goes away). */
    private val owned = HashMap<Long, Pair<Long, () -> Unit>>()

    /**
     * Shows [request] for [tab]. When the tab closes first (including when the private space locks),
     * the request is removed and answered with [cancel], so a private site's question never stays
     * on screen after its tab is gone.
     */
    fun ask(tab: Tab, request: UiRequest, cancel: () -> Unit) {
        owned[request.id] = tab.id to cancel
        requests += request
    }

    /** Called when a request leaves the queue for any reason. */
    fun answered(id: Long) { owned.remove(id) }

    fun close(tab: Tab, keepHome: Boolean = true) {
        val idx = tabs.indexOf(tab)
        if (idx < 0) return
        if (popup === tab) closePopup()
        tab.session.exitFullScreen()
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
        tab.translation.reset()
        tab.session.close()
        tab.images.close()
        tab.sniffer.close()
        tab.identityBridge.close()
        tab.reader.close()
        if (keepHome) ensureTab()
    }

    fun toggleTabJs(tab: Tab) {
        tab.jsDisabled = !tab.jsDisabled
        tab.session.view.settings.javaScriptEnabled = !tab.jsDisabled
        tab.session.reload()
    }

    fun toggleTabAutoplay(tab: Tab) {
        tab.allowAudibleAutoplay = !tab.allowAudibleAutoplay
        tab.session.view.settings.mediaPlaybackRequiresUserGesture = !tab.allowAudibleAutoplay
        tab.session.reload()
    }

    fun closeAll(keepHome: Boolean = true) {
        tabs.toList().forEach { close(it,keepHome=false) }
        closePopup()
        if (keepHome) ensureTab()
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
        if (prefs.cookieMode != app.veil.core.CookieMode.NONE) Engine.endTemporarySession()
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

    fun ensureTab() {
        if (tabs.isEmpty() && Engine.isReady) newTab()
    }

    /** Closes the private-space tabs and drops their cookie container. */
    fun closeVaultTabs() {
        tabs.filter { it.vault }.forEach { close(it) }
        Engine.clearPrivate()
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
        scope.launch {
            try {
                Engine.awaitSiteClearing()
                if (prefs.adblock) UboBridge.ready.await()
                if (tab !in tabs || tab.navigationGeneration != generation) return@launch
                if (tab.session.restricted) {
                    host?.toast(tr(R.string.lite_profile_required))
                    tab.home = true; tab.loading = false; tab.covering = false
                } else tab.session.loadUri(url)
            } catch (e: Exception) {
                tab.loading = false; tab.covering = false
                host?.toast(tr(R.string.site_data_clear_failed))
            }
        }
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
        val settings = tab.session.view.settings
        if (settings.userAgentString != (choice.userAgent ?: WebSettings.getDefaultUserAgent(context)))
            settings.userAgentString = choice.userAgent
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = choice.isDesktop
        tab.identityBridge.update()
    }

    fun setIdentity(tab: Tab, choice: AgentChoice, remember: Boolean = false) {
        require(choice.valid())
        val host = BrowserIdentity.host(tab.url)
        if (host.isBlank()) return
        tab.identityOverrides[host] = choice
        if (remember && !tab.vault) BrowserIdentity.remember(prefs, host, choice)
        applyIdentity(tab, tab.url)
        val address = tab.url
        tab.identityBridge.update { if (tab in tabs && tab.url == address) tab.session.reload() }
    }

    fun setGlobalIdentity(choice: AgentChoice) {
        require(choice.valid())
        prefs.browserIdentity = choice.json().toString()
        tabs.forEach { applyIdentity(it, it.url) }
        current?.takeIf { !it.home }?.let { tab -> tab.identityBridge.update { if (tab in tabs) tab.session.reload() } }
    }

    fun pick(tab: Tab) {
        val url = tab.url
        val web = tab.session.view
        val key = "v"+java.util.UUID.randomUUID().toString().replace("-","")
        web.evaluateJavascript("""
            (() => {
                const pick = e => {
                    if (!e.isTrusted) return;
                    e.preventDefault(); e.stopImmediatePropagation();
                    window.removeEventListener("click",pick,true);
                    const path = [];
                    let n = e.target;
                    while (n && n !== document.body && path.length < 8) {
                        if (n.id && /^[A-Za-z_][\w-]*${'$'}/.test(n.id)) { path.unshift("#"+n.id); break; }
                        const i = Array.from(n.parentNode.children).indexOf(n)+1;
                        path.unshift(n.localName+":nth-child("+i+")"); n = n.parentElement;
                    }
                    window.$key = path.join(">");
                };
                window.addEventListener("click",pick,true);
                setTimeout(()=>window.removeEventListener("click",pick,true),15000);
            })()
        """.trimIndent(),null)
        scope.launch {
            repeat(60) {
                delay(250)
                if (tab !== current || tab.url != url) return@launch
                val value = suspendCancellableCoroutine<String> { c ->
                    web.evaluateJavascript("window.$key") { c.resumeWith(Result.success(it.orEmpty().trim('"'))) }
                }
                if (value == "null" || value.isBlank() || !value.matches(Regex("[a-zA-Z0-9_#():>.-]{1,512}"))) return@repeat
                val rule = tab.host+"##"+value
                ask(tab,UiRequest.Message(nextId(),tr(R.string.lite_hide_element),rule,cancel=tr(R.string.ui_cancel)) { accepted ->
                    if (accepted && current === tab && tab.url == url) scope.launch {
                        try {
                            val user = UboBridge.command("snapshot").getJSONObject("user")
                            val reply = UboBridge.command("saveRules",org.json.JSONObject().put("expected",user.getString("revision"))
                                .put("content",user.getString("content")+"\n"+rule))
                            check(!reply.has("validation"))
                            reload(tab)
                        } catch (_: Exception) { host?.toast(tr(R.string.ubo_operation_failed)) }
                    }
                }) {}
                return@launch
            }
        }
    }
    fun openUboDashboard(): Tab? = null
    fun openUboPanel(): Boolean { popup = current; return popup != null }
    fun closePopup() { popup = null }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun wire(tab: Tab) {
        val session = tab.session
        val web = session.view
        tab.reader.isForeground = { current === tab && (host as? android.app.Activity)?.hasWindowFocus() == true }
        tab.reader.captureFrame = { reply ->
            if (tab.reader.isForeground() && view != null) capture()?.accept(reply,{ reply(null) }) else reply(null)
        }
        web.settings.apply {
            javaScriptEnabled = !session.restricted
            domStorageEnabled = !session.restricted
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(true)
            safeBrowsingEnabled = prefs.safeBrowsing
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = if (tab.vault || prefs.extremePrivacy || prefs.cookieMode == app.veil.core.CookieMode.NONE) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        }
        web.setDownloadListener { url,_,disposition,mime,length ->
            if (tab in tabs && Uri.parse(url).scheme in listOf("https","http")) {
                askDownload(tab,IncomingResponse(url,mapOf("Content-Type" to mime.orEmpty(),"Content-Disposition" to disposition.orEmpty(),"Content-Length" to length.toString()),null))
            }
        }
        web.setOnLongClickListener {
            val hit = web.hitTestResult ?: return@setOnLongClickListener false
            val image = hit.type == WebView.HitTestResult.IMAGE_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            if (!image && hit.type != WebView.HitTestResult.SRC_ANCHOR_TYPE) return@setOnLongClickListener false
            val msg = android.os.Message.obtain(Handler(Looper.getMainLooper()) { result ->
                if (tab in tabs) {
                    val link = (result.data.getString("url") ?: hit.extra.takeUnless { image })?.takeIf { Uri.parse(it).scheme in listOf("http","https") }
                    val src = if (image) result.data.getString("src") ?: hit.extra else null
                    if (link != null || src != null) requests += UiRequest.Context(nextId(),tab,link,result.data.getString("title"),src,false)
                }
                true
            })
            web.requestFocusNodeHref(msg)
            true
        }
        // Chromium may dispatch subresources before onPageStarted reaches the UI thread.
        // Tie the counter to the main-frame request so that early blocks are not erased.
        val count = java.util.concurrent.atomic.AtomicInteger()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView,r: WebResourceRequest): Boolean {
                val url = r.url.toString()
                if (r.url.scheme !in listOf("http","https","about","blob","data")) {
                    if (r.isForMainFrame && r.hasGesture() && r.url.scheme in listOf("intent","mailto","tel","sms","geo","market")) askExternal(tab,url)
                    return true
                }
                if (!r.isForMainFrame) return false
                if (r.url.scheme !in listOf("http","https")) return true
                if (prefs.adblock && !UboBridge.trusted(tab.host) && AD_REDIRECT.containsMatchIn(url)) {
                    tab.reader.navigationRejected()
                    return true
                }
                tab.reader.navigationRequested(url,r.isRedirect)
                applyIdentity(tab,url)
                if (Engine.strict && r.url.scheme == "http") {
                    if (r.method == "GET") session.loadUri(url)
                    return true
                }
                session.page = url
                return false
            }
            override fun shouldInterceptRequest(v: WebView,r: WebResourceRequest): WebResourceResponse? {
                if (r.url.scheme !in listOf("http","https")) return null
                val url = r.url.toString()
                if (r.isForMainFrame) count.set(0)
                val opener = if (r.isForMainFrame) tab.popupSource.getAndSet(null) else null
                if (opener != null && UboBridge.block(url,opener,"popup")) {
                    main.post { if (tab in tabs && (tab.url.isBlank() || tab.url == url)) close(tab) }
                    return WebResourceResponse("text/plain","UTF-8",403,"Blocked",mapOf("Cache-Control" to "no-store"),byteArrayOf().inputStream())
                }
                val page = if (r.isForMainFrame) url else session.page
                val type = RequestKind.of(r)
                if (Engine.strict && r.url.scheme == "http" || UboBridge.block(url,page,type)) {
                    if (!r.isForMainFrame) {
                        count.incrementAndGet()
                        main.post { if (tab in tabs && session.page == page) {
                            tab.blocked = count.get()
                            tab.media.deny(url)
                        } }
                    }
                    return WebResourceResponse("text/plain","UTF-8",403,"Blocked",mapOf("Cache-Control" to "no-store"),byteArrayOf().inputStream())
                }
                if (!tab.vault && !session.restricted) Engine.seen(web,r.url)
                if (!r.isForMainFrame && r.method == "GET" && type !in listOf("stylesheet","font","script","subdocument","image")) {
                    val headers = r.requestHeaders.filterKeys { it.lowercase() in listOf("user-agent","accept","referer","origin") }
                    main.post { if (tab in tabs && page == session.page) tab.media.request(url,headers) }
                }
                return null
            }
            override fun onPageStarted(v: WebView,url: String,icon: Bitmap?) {
                if (tab !in tabs || url == "about:blank") return
                session.page = url; tab.url = url; tab.home = false; tab.blocked = count.get()
                tab.title = ""; tab.secure = false
                tab.mediaControls = null; tab.mediaPlaying = false
                tab.media.reset(url)
                tab.reader.reset(url); tab.translation.reset(url)
                onDocumentChange?.invoke(tab)
                perf("pageStart")
                tab.loading = true; tab.progress = 5
            }
            override fun doUpdateVisitedHistory(v: WebView,url: String,reload: Boolean) {
                if (url == "about:blank" || tab !in tabs) return
                if (tab.sniffer.pageKey(url) != tab.sniffer.pageKey(tab.url)) {
                    tab.media.reset(url); tab.translation.reset(url); count.set(0); tab.blocked = 0
                    onDocumentChange?.invoke(tab)
                }
                session.page = url; tab.url = url
                tab.canBack = v.canGoBack(); tab.canForward = v.canGoForward()
            }
            override fun onPageCommitVisible(v: WebView,url: String) { if (session.page == url) tab.covering = false }
            override fun onPageFinished(v: WebView,url: String) {
                if (tab !in tabs || url != v.url || url == "about:blank") return
                perf("pageStop"); goAt = 0L
                tab.loading = false; tab.progress = 100; tab.covering = false
                tab.secure = url.startsWith("https://") && v.certificate != null
                tab.canBack = v.canGoBack(); tab.canForward = v.canGoForward()
                tab.reader.documentLoaded(true)
                if (!tab.vault) Engine.checkCookies(v,url)
                if (!tab.jsDisabled) v.evaluateJavascript(PageTranslation.DETECT) { result ->
                    if (url == session.page && tab in tabs) tab.translation.detect(result.orEmpty().trim('"'),prefs)
                }
            }
            override fun onReceivedHttpError(v: WebView,r: WebResourceRequest,error: WebResourceResponse) {
                if (!r.isForMainFrame && error.statusCode >= 400) tab.media.failed(r.url.toString())
            }
            override fun onReceivedError(v: WebView,r: WebResourceRequest,error: WebResourceError) {
                if (!r.isForMainFrame) { tab.media.failed(r.url.toString()); return }
                tab.reader.documentLoaded(false); tab.loading = false; tab.covering = false
            }
            override fun onReceivedHttpAuthRequest(v: WebView,handler: HttpAuthHandler,domain: String,realm: String) {
                ask(tab,UiRequest.Auth(nextId(),domain,realm,"",false) {
                    if (it == null) handler.cancel() else handler.proceed(it.first,it.second)
                }) { handler.cancel() }
            }
            override fun onRenderProcessGone(v: WebView,detail: RenderProcessGoneDetail): Boolean {
                if (tab in tabs) close(tab)
                return true
            }
        }
        web.webChromeClient = chrome(tab)
    }

    private fun chrome(tab: Tab) = object : WebChromeClient() {
        override fun onProgressChanged(v: WebView,n: Int) { tab.progress = n }
        override fun onReceivedTitle(v: WebView,title: String?) { tab.title = title.orEmpty() }
        override fun onCloseWindow(v: WebView) { close(tab) }
        override fun onCreateWindow(v: WebView,dialog: Boolean,user: Boolean,msg: android.os.Message): Boolean {
            if (!user || tab !== current) return false
            val child = newTab(vault = tab.vault,parent = tab)
            if (child.session.restricted) { close(child); return false }
            child.popupSource.set(tab.url)
            (msg.obj as WebView.WebViewTransport).webView = child.session.view
            msg.sendToTarget()
            return true
        }
        override fun onJsAlert(v: WebView,url: String,message: String,result: JsResult): Boolean {
            ask(tab,UiRequest.Message(nextId(),Uri.parse(url).host,message) { result.confirm() }) { result.cancel() }
            return true
        }
        override fun onJsConfirm(v: WebView,url: String,message: String,result: JsResult): Boolean {
            ask(tab,UiRequest.Message(nextId(),Uri.parse(url).host,message,cancel=tr(R.string.ui_cancel)) {
                if (it) result.confirm() else result.cancel()
            }) { result.cancel() }
            return true
        }
        override fun onJsPrompt(v: WebView,url: String,message: String,initial: String?,result: JsPromptResult): Boolean {
            ask(tab,UiRequest.TextInput(nextId(),Uri.parse(url).host,message,initial.orEmpty()) {
                if (it == null) result.cancel() else result.confirm(it)
            }) { result.cancel() }
            return true
        }
        override fun onShowFileChooser(v: WebView,reply: ValueCallback<Array<Uri>>,params: FileChooserParams): Boolean {
            val activity = host ?: return false
            activity.pickFiles(params.acceptTypes,params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) { reply.onReceiveValue(it.takeIf { tab in tabs && tab === current }) }
            return true
        }
        override fun onShowCustomView(custom: View,callback: CustomViewCallback) {
            val surface = view
            if (surface == null || tab !== current || fullscreen) { callback.onCustomViewHidden(); return }
            fullscreen = true
            val ratio = tab.media.aspect
            if (ratio > 0f) {
                videoAspect = ratio
                videoOrientation = if (ratio >= 1f) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
            surface.addView(custom,android.widget.FrameLayout.LayoutParams(-1,-1))
            tab.session.onExit = {
                surface.removeView(custom); fullscreen = false; videoOrientation = null
                tab.session.onExit = null
                callback.onCustomViewHidden()
            }
        }
        override fun onHideCustomView() { tab.session.exitFullScreen() }
        override fun onPermissionRequest(request: PermissionRequest) {
            val perms = request.resources.mapNotNull { when (it) {
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> android.Manifest.permission.RECORD_AUDIO
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> android.Manifest.permission.CAMERA
                else -> null
            } }
            if (tab !== current || request.origin.scheme != "https" || perms.size != request.resources.size || perms.isEmpty()) { request.deny(); return }
            requestPermission(tab,request.origin.toString(),perms.toTypedArray()) { ok ->
                if (ok) request.grant(request.resources) else request.deny()
            }
        }
        override fun onGeolocationPermissionsShowPrompt(origin: String,callback: GeolocationPermissions.Callback) {
            requestPermission(tab,origin,arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION)) { callback.invoke(origin,it,false) }
        }
    }

    private fun requestPermission(tab: Tab,origin: String,perms: Array<String>,answer: (Boolean)->Unit) {
        val activity = host
        if (activity == null || tab !== current || !origin.startsWith("https://")) { answer(false); return }
        val label = perms.joinToString(", ") { context.packageManager.getPermissionInfo(it,0).loadLabel(context.packageManager) }
        val page = tab.url
        ask(tab,UiRequest.Message(nextId(),origin,label,cancel=tr(R.string.ui_cancel)) {
            if (!it || tab !== current || tab.url != page) answer(false)
            else activity.requestAndroidPermissions(perms) { allowed -> answer(allowed && tab === current && page == tab.url) }
        }) { answer(false) }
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

    private fun askDownload(tab: Tab, response: IncomingResponse) {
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
    }
}
