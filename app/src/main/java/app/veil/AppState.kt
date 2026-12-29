package app.veil

import app.veil.R
import app.veil.core.tr
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import app.veil.browser.Browser
import app.veil.browser.Tab
import app.veil.core.Bookmarks
import app.veil.core.Engine
import app.veil.core.Prefs
import app.veil.core.MenuLayoutStore
import app.veil.core.MenuSlot
import app.veil.core.Search
import app.veil.vault.Vault
import app.veil.scan.ScanRequest
import app.veil.download.DownloadManager
import app.veil.download.DownloadTask
import app.veil.download.DownloadService
import app.veil.download.ResourcePreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI-level state shared by all screens. One instance per process. */
class AppState(context: Context) {
    private val appContext = context.applicationContext
    val prefs = Prefs(context)
    val icons = app.veil.core.AppIcons(context,prefs)
    val menu = MenuLayoutStore(prefs)
    val bookmarks = Bookmarks(context)
    val vault = Vault(context)
    val browser = Browser(context, prefs,privateContext = { if (vault.inDecoy) "veil-v-cover" else Browser.VAULT_CONTEXT }).also { browser -> browser.onDocumentChange = { tab ->
        if (findOwner === tab) closeFind()
        tts.stop(tab.id)
    } }
    val playback = app.veil.browser.PlaybackCoordinator(context,prefs,browser)
    val tts = app.veil.browser.ReaderTts(context)
    val translations = app.veil.browser.PageTranslations(prefs)
    val downloads = DownloadManager(context, prefs, vault)
    /** Explicit "open webpage" continuation, memory only and cleared when locking/leaving. */
    var downloadSourceInput = ""
    var downloadSourceTabId:Long? = null
    val scope: CoroutineScope = MainScope()
    internal val ocrPacks by lazy { app.veil.scan.OcrPacks(app.veil.scan.OcrFiles(appContext),scope) }
    val updater = app.veil.update.AppUpdater(context,scope,prefs)
    val einkDevice = app.veil.core.EinkDevices.matches(android.os.Build.MANUFACTURER,android.os.Build.BRAND,android.os.Build.MODEL)
    /** Every screen above the browser, in the order it was opened; back pops the last one. */
    val nav = Navigator(::onLeave)
    private fun onLeave(screen: Screen) {
        when (screen) {
            Screen.Scan -> scan = null
            Screen.Qr -> qr = null
            Screen.Share -> share = null
            Screen.MenuEditor -> { menu.finish(); menuEditorFocus = null }
            Screen.Identity -> identityTarget = null
            Screen.Sniff -> sniffTab = null
            is Screen.Settings -> {
                if (screen.page == app.veil.ui.SettingsPage.UPDATE_MIRRORS) updater.cancelMirrorTest()
                if (settingsFocus?.page == screen.page) settingsFocus = null
            }
            else -> Unit
        }
    }
    private fun flag(screen: Screen, open: Boolean) { if (open) nav.open(screen) else nav.close(screen) }
    /** Back, as the system gesture does it. */
    fun back(): Boolean = nav.back()

    /** The single dispatch gate for system launches; future app-lock verification goes before it. */
    fun enterFromSystem(entry: app.veil.entry.SystemEntry) {
        nav.clear(); returnTab = null; editing = false; closeFind(); translations.tab = null
        browser.closePopup(); closePreview()
        when (entry) {
            app.veil.entry.SystemEntry.NewTab -> browser.newTab(vault = false)
            app.veil.entry.SystemEntry.Search -> { browser.newTab(vault = false); editing = true }
            app.veil.entry.SystemEntry.Scan -> startScan(browser.newTab(vault = false))
            app.veil.entry.SystemEntry.Downloads -> openDownloads(private = false)
            is app.veil.entry.SystemEntry.Link -> browser.newTab(entry.url,vault = false)
            is app.veil.entry.SystemEntry.Text -> browser.newTab(entry.url(Search.current(prefs)),vault = false)
        }
    }

    var readerSettingsOpen: Boolean get() = nav.has(Screen.ReaderSettings); set(v) = flag(Screen.ReaderSettings, v)
    var einkFlash by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    private var pageTurns = 0
    private var refreshJob: kotlinx.coroutines.Job? = null
    fun updateReaders() { browser.tabs.forEach { it.reader.configure() } }
    fun applyAppearance() {
        if (!prefs.eink) { refreshJob?.cancel(); einkFlash = 0; pageTurns = 0 }
        if (Engine.isReady) { Engine.applyTheme(prefs.theme); Engine.applyAppearance(prefs) }
        updateReaders()
    }
    private fun onPageTurn() {
        val interval = when (prefs.einkRefresh) { 1 -> 5; 2 -> 10; else -> return }
        if (!prefs.eink || ++pageTurns % interval != 0 || refreshJob?.isActive == true || shield) return
        refreshJob = scope.launch {
            try { einkFlash = 1; kotlinx.coroutines.delay(120); einkFlash = 2; kotlinx.coroutines.delay(120) }
            finally { einkFlash = 0 }
        }
    }
    private val captures = mutableMapOf<Long,DownloadTask>()
    private val captureLock = kotlinx.coroutines.sync.Mutex()

    var editing by mutableStateOf(false)
    var zoomOpen: Boolean get() = nav.has(Screen.Zoom); set(v) = flag(Screen.Zoom, v)
    var siteInfoOpen: Boolean get() = nav.has(Screen.SiteInfo); set(v) = flag(Screen.SiteInfo, v)
    var inPip by mutableStateOf(false)
    var previewMini by mutableStateOf(false)
    var enterPictureInPicture: (() -> Boolean)? = null
    var chooseDefaultBrowser: (() -> Unit)? = null
    var choosingDefaultBrowser = false
    @Volatile private var privateAccessEpoch = 0L
    private var biometricBusy = false
    fun toggleReaderTts(tab: Tab) {
        if (tts.speaking) {
            tts.stop()
            return
        }
        tab.reader.onExitReader = { tts.stop(tab.id) }
        tab.reader.requestText { chunks,language ->
            if (browser.current !== tab || !tab.reader.active || shield) return@requestText
            tts.start(chunks,language,tab.id) { browser.host?.toast(tr(R.string.ui_offline_voice_required)) }
        }
    }
    var finding by mutableStateOf(false)
    var findQuery by mutableStateOf("")
    var findCurrent by mutableIntStateOf(0)
    var findTotal by mutableIntStateOf(0)
    private var findOwner: Tab? = null
    private var findGeneration = 0L
    fun startFind() {
        findOwner = browser.current?.takeUnless { it.home }; finding = findOwner != null
        findOwner?.session?.finder?.displayFlags = app.veil.browser.WebSession.FINDER_DISPLAY_HIGHLIGHT_ALL
        if (findQuery.isNotEmpty()) updateFind(findQuery)
    }
    fun closeFind() {
        finding = false
        findQuery = ""
        findCurrent = 0
        findTotal = 0
        findGeneration++; findOwner?.session?.finder?.clear(); findOwner = null
    }
    fun updateFind(query: String) {
        findQuery = query
        val tab = findOwner?.takeIf { it === browser.current && finding } ?: return
        val finder = tab.session.finder
        val generation = ++findGeneration
        if (query.isEmpty()) {
            findCurrent = 0; findTotal = 0; finder.clear(); return
        }
        finder.find(query, app.veil.browser.WebSession.FINDER_FIND_FORWARD).accept { res ->
            if (generation != findGeneration || tab !== browser.current || !finding) return@accept
            findCurrent = res?.current ?: 0
            findTotal = res?.total ?: 0
        }
    }
    fun stepFind(backwards: Boolean) {
        val tab = findOwner?.takeIf { it === browser.current && finding } ?: return
        val finder = tab.session.finder
        val generation = ++findGeneration
        if (findQuery.isEmpty()) return
        val flags = if (backwards) app.veil.browser.WebSession.FINDER_FIND_BACKWARDS else app.veil.browser.WebSession.FINDER_FIND_FORWARD
        finder.find(null, flags).accept { res ->
            if (generation != findGeneration || tab !== browser.current || !finding) return@accept
            findCurrent = res?.current ?: 0
            findTotal = res?.total ?: 0
        }
    }
    var tabsOpen: Boolean get() = nav.has(Screen.Tabs); set(v) = flag(Screen.Tabs, v)
    var menuOpen: Boolean get() = nav.has(Screen.Menu); set(v) = flag(Screen.Menu, v)
    var menuEditorOpen: Boolean
        get() = nav.has(Screen.MenuEditor)
        set(v) { if (v) openMenuEditor() else closeMenuEditor() }
    var menuEditorFocus by mutableStateOf<MenuSlot?>(null)
    /** Opened above whatever is showing (the menu or settings), and back returns there. */
    fun openMenuEditor(fromMenu: Boolean = false, focus: MenuSlot? = null) {
        if (menuEditorOpen) return
        menu.begin(); menuEditorFocus = focus; nav.open(Screen.MenuEditor)
    }
    fun closeMenuEditor(reopen: Boolean = true) {
        nav.close(Screen.MenuEditor)
        if (!reopen) nav.close(Screen.Menu)
    }
    /** Setting it true opens the settings home page unless settings are already open. */
    var settingsOpen: Boolean
        get() = nav.any { it is Screen.Settings }
        set(v) { if (!v) closeSettings() else if (!settingsOpen) openSettings() }
    /**
     * The settings page currently on top, or null for the settings home page. Setting a page opens
     * it above the current one; setting null returns to the settings home page.
     */
    var settingsPage: app.veil.ui.SettingsPage?
        get() = (nav.entries.lastOrNull { it.screen is Screen.Settings }?.screen as? Screen.Settings)?.page
        set(v) {
            if (v != null) { if (settingsPage != v || !settingsOpen) openSettings(v); return }
            nav.closeIf { it is Screen.Settings && it.page != null }
            if (!settingsOpen) openSettings()
        }
    var downloadSettingsOpen: Boolean
        get() = settingsPage == app.veil.ui.SettingsPage.DOWNLOAD
        set(v) { if (v) openSettings(app.veil.ui.SettingsPage.DOWNLOAD) else nav.closeIf { it == Screen.Settings(app.veil.ui.SettingsPage.DOWNLOAD) } }
    var settingsFocus by mutableStateOf<app.veil.ui.SettingsFocus?>(null)
    fun openSettings(page: app.veil.ui.SettingsPage? = null) = nav.open(Screen.Settings(page))
    fun closeSettings() = nav.closeIf { it is Screen.Settings }
    fun backSettings() { back() }
    var vaultOpen: Boolean get() = nav.has(Screen.Vault); set(v) = flag(Screen.Vault, v)
    var vaultSetupOpen: Boolean get() = nav.has(Screen.VaultSetup); set(v) = flag(Screen.VaultSetup, v)
    /** One-shot continuation of a user-requested backup import into a newly created space. */
    @Volatile var backupVaultReady: (() -> Unit)? = null
    var unlocking by mutableStateOf(false)
    var sniffOpen: Boolean get() = nav.has(Screen.Sniff); set(v) = flag(Screen.Sniff, v)
    var sniffTab by mutableStateOf<Tab?>(null)
    var downloadsOpen: Boolean get() = nav.has(Screen.Downloads); set(v) = flag(Screen.Downloads, v)
    var downloadsPrivate by mutableStateOf(false)
    private var identityTarget by mutableStateOf<Tab?>(null)
    /** The browser-identity sheet for the global default... */
    var identitySettings: Boolean
        get() = nav.has(Screen.Identity) && identityTarget == null
        set(v) { if (v) { identityTarget = null; nav.open(Screen.Identity) } else if (identityTarget == null) nav.close(Screen.Identity) }
    /** ...or for one tab. */
    var identityTab: Tab?
        get() = identityTarget.takeIf { nav.has(Screen.Identity) }
        set(v) { if (v != null) { identityTarget = v; nav.open(Screen.Identity) } else if (identityTarget != null) nav.close(Screen.Identity) }

    /** A tab opened from a screen (uBO's dashboard from settings): leaving it returns to that screen. */
    private var returnTab: Pair<Long, List<Screen>>? = null
    fun openProjectPage(contact: Boolean) {
        val saved = nav.snapshot()
        val repository = "https://github.com/${BuildConfig.UPDATE_REPOSITORY}"
        val tab = browser.newTab(if (contact) "$repository/issues" else repository, vault = browser.current?.vault == true)
        returnTab = tab.id to saved
        nav.clear()
    }
    fun openUboDashboard() {
        val saved = nav.snapshot()
        val tab = browser.openUboDashboard() ?: return
        returnTab = tab.id to saved
        nav.clear()
    }
    /** Back on that tab, when it has nothing left to go back to. */
    fun returnFromTab(): Boolean {
        val (id, screens) = returnTab ?: return false
        val tab = browser.current
        if (tab == null || tab.id != id) { if (browser.tabs.none { it.id == id }) returnTab = null; return false }
        if (tab.canBack || tab.reader.active || browser.fullscreen) return false
        returnTab = null
        browser.close(tab)
        nav.restore(screens)
        return true
    }
    var pickExportFolder: (suspend (Boolean) -> android.net.Uri?)? = null
    var pickingExportFolder by mutableStateOf(false)
    var pickingAppIcon by mutableStateOf(false)
    /** A page's file input has the system picker open; Veil is still in use. */
    var pickingFiles by mutableStateOf(false)
    var openingDownload by mutableStateOf(false)
    var openDownloadedFile: ((DownloadTask) -> Unit)? = null
    var previewTask by mutableStateOf<DownloadTask?>(null)
    var previewResource by mutableStateOf<ResourcePreview?>(null)
    val previewing get() = previewTask != null || previewResource != null
    fun closePreview() { previewTask = null; previewResource = null; previewMini = false }
    var exportFiles: ((List<DownloadTask>, Boolean) -> Unit)? = null
    var exportAudioFiles: ((List<DownloadTask>, Boolean) -> Unit)? = null
    var cancelExports: (() -> Unit)? = null

    init {
        Engine.onCookieSaveRequested = { site ->
            val tab = browser.current
            if (prefs.cookieMode == app.veil.core.CookieMode.ASK && !shield && tab != null && !tab.vault &&
                app.veil.core.LoginSites.normalize(tab.url) == site) {
                val request = app.veil.browser.UiRequest.Message(browser.nextId(),tr(R.string.cookies_save_title),
                    tr(R.string.cookies_save_site,site),confirm = tr(R.string.ui_save),cancel = tr(R.string.cookies_session_only)) { save ->
                    if (save && prefs.cookieMode == app.veil.core.CookieMode.ASK) {
                        try { app.veil.core.LoginSites.set(prefs,site,true) }
                        catch (_: IllegalArgumentException) { browser.host?.toast(tr(R.string.login_site_invalid)) }
                    }
                }
                browser.ask(tab,request) {}
            }
        }
        downloads.confirmRecording = ::confirmRecordingStart
        browser.onPageTurn = ::onPageTurn
        downloads.onStopCapture = { task -> captures.entries.firstOrNull { it.value === task }?.key?.let { id ->
            browser.tabs.firstOrNull { it.id == id }?.sniffer?.requestRecording(false)
        } }
        browser.onCapture = { tab,message,reply -> scope.launch {
            captureLock.lock()
            try {
                when (message.optString("type")) {
                    "captureChunk" -> {
                        if ((!tab.sniffer.recording && captures[tab.id] == null) || tab !in browser.tabs) return@launch
                        val encoded = message.getString("data"); require(encoded.length <= 360000)
                        val mime = message.optString("mime"); val track = if (mime.startsWith("audio/")) "a" else "v"
                        val task = captures[tab.id] ?: downloads.beginCapture(app.veil.browser.Resource(
                            tab.url.substringBefore('#')+"#veil-capture-${java.util.UUID.randomUUID()}",mime.substringBefore(';'),-1,
                            app.veil.browser.ResourceKind.VIDEO,emptyMap(),tab.url,tab.label,tab.vault)).also { captures[tab.id] = it }
                        if (tab !in browser.tabs) { captures.remove(tab.id); downloads.finishCapture(task,0,true); return@launch }
                        downloads.appendCapture(task,track,mime,android.util.Base64.decode(encoded,android.util.Base64.NO_WRAP))
                        reply(org.json.JSONObject().put("type","captureAck").put("seq",message.optInt("seq")))
                    }
                    "captureEnd" -> captures.remove(tab.id)?.let { downloads.finishCapture(it,(message.optDouble("duration",1.0)*1_000_000).toLong()) }
                    "captureAbort" -> captures.remove(tab.id)?.let { downloads.finishInterruptedCapture(it) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                tab.sniffer.recordingError = tr(R.string.ui_recording_failed_reload_the_page)
                captures.remove(tab.id)?.let { downloads.finishInterruptedCapture(it) }
                tab.sniffer.requestRecording(false)
                reply(org.json.JSONObject().put("type","captureAck").put("seq",message.optInt("seq")).put("error",true))
            } finally { captureLock.unlock() }
        } }
        downloads.onChanged = { DownloadService.update(context, !prefs.autoClear && downloads.working) }
        browser.onDownload = { tab, response ->
            scope.launch {
                var accepted = false
                val epoch = downloads.store.currentEpoch()
                try {
                    if (epoch == downloads.store.currentEpoch()) {
                        val mime = app.veil.browser.Downloads.mime(response)
                        val captured = tab.sniffer.resources.firstOrNull { it.url == response.uri }
                        val resource = app.veil.browser.Resource(response.uri, mime,
                            response.headers.entries.firstOrNull { it.key.equals("Content-Length", true) }?.value?.toLongOrNull() ?: -1,
                            when { mime.startsWith("image/") -> app.veil.browser.ResourceKind.IMAGE; mime.startsWith("video/") -> app.veil.browser.ResourceKind.VIDEO
                                mime.startsWith("audio/") -> app.veil.browser.ResourceKind.AUDIO; else -> app.veil.browser.ResourceKind.OTHER },
                            captured?.headers.orEmpty(), tab.url, tab.label, tab.vault)
                        val body = response.body
                        downloads.enqueue(resource, incoming = body, filename = app.veil.browser.Downloads.fileName(response))
                        accepted = true
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { browser.host?.toast(tr(R.string.ui_download_failed)) }
                finally { if (!accepted) runCatching { response.body?.close() } }
            }
        }
    }

    suspend fun startDownloads(items: List<Pair<app.veil.browser.Resource, String>>) {
        if (items.isEmpty()) return
        val epoch = downloads.store.currentEpoch()
        val private = items.first().first.vault
        require(items.all { it.first.vault == private })
        if (epoch != downloads.store.currentEpoch()) return
        for ((resource, selection) in items) {
            val existing = downloads.find(resource)
            if (existing != null && existing.state == app.veil.download.DownloadState.FAILED) downloads.resume(existing)
            else downloads.enqueue(resource, selection)
        }
    }

    suspend fun confirmRecordingStart(): Boolean = withContext(Dispatchers.Main.immediate) {
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val id = browser.nextId()
            browser.requests += app.veil.browser.UiRequest.Message(id,tr(R.string.ui_record_playback),tr(R.string.download_recording_warning),
                confirm = tr(R.string.download_recording_start),cancel = tr(R.string.ui_cancel)) { yes ->
                if (continuation.isActive) continuation.resumeWith(Result.success(yes))
            }
            continuation.invokeOnCancellation { scope.launch { browser.requests.removeAll { it.id == id } } }
        }
    }

    fun openSniffer() {
        if (sniffOpen) return
        sniffTab = browser.current
        sniffTab?.takeIf { !it.home && !it.sniffer.enabled }?.let { tab ->
            val url = tab.url
            tab.sniffer.startManual(url) { if (tab in browser.tabs && tab.url == url) tab.session.reload() }
        }
        sniffOpen = true
    }

    fun setSniffEnabled(enabled: Boolean) {
        if (prefs.sniffEnabled == enabled) return
        prefs.sniffEnabled = enabled
        Engine.updateSniffDepth(prefs)
        browser.tabs.forEach { it.sniffer.setDefaultEnabled(enabled) }
        if (enabled) browser.current?.takeIf { !it.home }?.session?.reload()
    }

    fun setSniffDepth(depth: app.veil.core.SniffDepth) {
        if (app.veil.core.SniffDepth.from(prefs.sniffDepth) == depth) return
        prefs.sniffDepth = depth.ordinal
        Engine.updateSniffDepth(prefs)
        browser.tabs.forEach { it.sniffer.setDefaultDepth(depth,it.url) }
        browser.current?.takeIf { !it.home && it.sniffer.enabled }?.let { tab ->
            if (prefs.sniffEnabled) tab.session.reload()
            else {
                val url = tab.url
                tab.sniffer.startManual(url) { if (tab in browser.tabs && tab.url == url) tab.session.reload() }
            }
        }
    }
    fun openDownloads(private: Boolean = false) {
        if (private && vault.opened == null) return
        downloadsPrivate = private; nav.open(Screen.Downloads)
    }
    var scan by mutableStateOf<ScanRequest?>(null)
        private set

    fun startScan(tab: Tab? = browser.current, imageUrl: String? = null, translate: Boolean = false) {
        editing = false
        scan = ScanRequest(vaultOpen || tab?.vault == true, tab, imageUrl, translate)
        nav.open(Screen.Scan)
    }

    fun closeScan() { nav.close(Screen.Scan); scan = null }

    var qr by mutableStateOf<app.veil.qr.UrlPanel?>(null)
        private set
    var share by mutableStateOf<app.veil.qr.UrlPanel?>(null)
        private set
    fun showQr(url: String, private: Boolean = browser.current?.vault == true) {
        if (url.isBlank() || private && vault.opened == null) return
        editing = false; qr = app.veil.qr.UrlPanel(url,private); nav.open(Screen.Qr)
    }
    fun showShare(url: String, private: Boolean = browser.current?.vault == true) {
        if (url.isBlank() || private && vault.opened == null) return
        share = app.veil.qr.UrlPanel(url,private); nav.open(Screen.Share)
    }

    fun openScanResult(request: ScanRequest, url: String) {
        if (scan !== request) return
        closeScan()
        vaultOpen = false
        browser.newTab(url, vault = request.vault, parent = request.tab?.takeIf { it in browser.tabs })
    }

    /** The page you were on when the private space opened, offered as "save this page". */
    var vaultFrom by mutableStateOf<Tab?>(null)

    /** Cover shown while the app is in the background / app switcher. */
    var shield by mutableStateOf(false)
    var shieldImage by mutableStateOf<ImageBitmap?>(null)

    /** True when only the web page is on screen (used to decide whether a blurred snapshot is safe). */
    val pageVisible: Boolean
        get() {
            val t = browser.current
            return t != null && !t.home && !editing && !tabsOpen && !menuOpen && !settingsOpen && !vaultOpen &&
                browser.popup == null && nav.isEmpty && !previewing
        }

    /**
     * Address-bar submit. The text is first checked against the private-space code, locally,
     * in the Keystore. Only if it is not the code does it become a URL or a search.
     */
    fun submit(text: String) {
        if (unlocking) return
        editing = false
        if (text.isBlank()) return
        val t0 = android.os.SystemClock.elapsedRealtime()
        val epoch = privateAccessEpoch
        scope.launch {
            val isCode = withContext(Dispatchers.IO) { vault.matches(text) }
            if (BuildConfig.DEBUG) android.util.Log.d("VeilPerf", "code check ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            if (isCode) {
                if (privateAccessEpoch != epoch || shield) return@launch
                val from = browser.current?.takeIf { !it.home && !it.vault && it.url.startsWith("http") }
                prepareVaultSwitch()
                val access = privateAccessEpoch
                unlocking = true
                val ok = try { withContext(Dispatchers.Default) { vault.unlock(text) { privateAccessEpoch == access } } }
                    catch (_: Exception) { false } finally { unlocking = false }
                if (!ok || privateAccessEpoch != access) { vault.lock(); return@launch }
                downloads.reapRevokedPrivate()
                if (privateAccessEpoch != access) return@launch
                downloads.privateOpened()
                vaultFrom = from
                vaultOpen = true
                return@launch
            }
            val url = Search.resolve(text,prefs) ?: return@launch
            browser.markGo(t0)
            browser.open(url, vault = browser.current?.vault == true)
        }
    }

    fun openVaultBiometric(context: Context) {
        if (biometricBusy || !app.veil.vault.VaultBiometric.isEnrolled(context)) return
        if (vault.opened != null && !vault.inDecoy) {
            vaultFrom = browser.current?.takeIf { !it.home && !it.vault && it.url.startsWith("http") }
            editing = false
            vaultOpen = true
            return
        }
        biometricBusy = true
        prepareVaultSwitch()
        val epoch = privateAccessEpoch
        app.veil.vault.VaultBiometric.unlock(context, tr(R.string.ui_biometric_unlock), tr(R.string.ui_cancel)) { dek ->
            if (dek == null) { biometricBusy = false; return@unlock }
            scope.launch {
                val ok = try { withContext(Dispatchers.Default) { vault.unlockWithDek(dek) { epoch == privateAccessEpoch } } }
                    finally { dek.fill(0); biometricBusy = false }
                if (epoch != privateAccessEpoch) return@launch
                if (!ok) {
                    app.veil.vault.VaultBiometric.disable(appContext)
                    browser.host?.toast(tr(R.string.ui_biometric_failed))
                    return@launch
                }
                downloads.privateOpened()
                vaultFrom = browser.current?.takeIf { !it.home && !it.vault && it.url.startsWith("http") }
                editing = false
                vaultOpen = true
            }
        }
    }

    fun openVaultAddress(text: String): Boolean {
        if (vault.opened == null) return false
        val url = Search.resolve(text,prefs) ?: return false
        vaultOpen = false
        browser.newTab(url, vault = true)
        return true
    }

    fun lockVault(keepSetup: Boolean = false) {
        downloadSourceInput="";downloadSourceTabId=null
        privateAccessEpoch++; app.veil.vault.VaultBiometric.cancel()
        if (qr?.vault == true) nav.close(Screen.Qr)
        if (share?.vault == true) nav.close(Screen.Share)
        tts.owner?.let { id -> if (browser.tabs.any { it.id == id && it.vault }) tts.stop() }
        if (browser.current?.vault == true) readerSettingsOpen = false
        if (translations.tab?.vault == true) translations.tab = null
        if (identityTab?.vault == true) identityTab = null
        if (sniffTab?.vault == true) { sniffOpen = false; sniffTab = null }
        if (downloadsPrivate) downloadsOpen = false
        if (previewTask?.vault == true) previewTask = null
        if (previewResource?.resource?.vault == true) previewResource = null
        captures.entries.removeAll { it.value.vault }
        downloads.lockPrivate()
        if (scan?.vault == true && scan?.pickingPhoto != true) closeScan()
        vaultOpen = false
        if (!keepSetup) vaultSetupOpen = false
        vaultFrom = null
        if (vault.opened != null || browser.tabs.any { it.vault }) browser.closeVaultTabs()
        vault.lock()
    }

    /** One tap: close every tab, wipe site data, lock the private space. */
    fun panic() {
        playback.pause(); playback.syncService(false); inPip = false
        readerSettingsOpen = false; refreshJob?.cancel(); einkFlash = 0
        translations.tab = null
        if (menuEditorOpen) closeMenuEditor(reopen = false)
        prefs.identitySites = "{}"
        Engine.updateBrowserIdentity(prefs)
        nav.clear(); returnTab = null
        sniffTab = null; closePreview()
        cancelExports?.invoke()
        downloads.wipe()
        closeScan()
        closeFind()
        tts.stop()
        zoomOpen = false
        siteInfoOpen = false
        editing = false
        lockVault()
        browser.closeAll()
        Engine.clearLeftovers(cookies = true,preserveLogin = false)
    }

    /** Leaving via back: close everything, but keep cookies if you chose to. */
    suspend fun exit() {
        playback.pause(); playback.syncService(false); closeFind(); zoomOpen = false; siteInfoOpen = false
        readerSettingsOpen = false; refreshJob?.cancel(); einkFlash = 0
        tts.shutdown()
        updater.cancel()
        translations.tab = null
        if (menuEditorOpen) closeMenuEditor(reopen = false)
        nav.clear(); returnTab = null
        sniffTab = null; closePreview()
        cancelExports?.invoke()
        closeScan()
        editing = false
        lockVault()
        browser.closeAll(keepHome = false)
        if (prefs.clearSearchCookies) Engine.clearSearchCookies(prefs)
        Engine.clearLeftovers(cookies = prefs.cookieMode != app.veil.core.CookieMode.ALL || prefs.clearUnretainedOnLeave)
        try { Engine.awaitSiteClearing() }
        catch (_: Exception) { android.util.Log.e("VeilEngine","Exit data clearing failed") }
    }

    fun destroyVault() {
        scope.launch {
            try {
                val slot = vault.opened?.slot ?: return@launch
                prepareVaultSwitch()
                withContext(Dispatchers.IO) {
                    vault.destroy(slot)
                }
                downloads.reapRevokedPrivate()
            } catch (_: Exception) { browser.host?.toast(tr(R.string.ui_could_not_delete)) }
        }
    }

    /** Authorize the real code, finish legacy download-key migration, then configure slot two. */
    suspend fun configureDecoy(current: String,code: String?,mode: Vault.DecoyMode): Boolean {
        prepareVaultSwitch(keepSetup = true); vaultSetupOpen = true
        val epoch = privateAccessEpoch
        return try {
            if (!withContext(Dispatchers.Default) { vault.unlockPrimary(current) { privateAccessEpoch == epoch } }) return false
            downloads.privateOpened(); downloads.awaitPrivateReady()
            val ok = withContext(Dispatchers.Default) { vault.configureDecoy(current,code,mode) { privateAccessEpoch == epoch } }
            downloads.reapRevokedPrivate()
            ok && privateAccessEpoch == epoch
        } catch (_: Exception) { false }
    }

    private fun prepareVaultSwitch(keepSetup: Boolean = false) {
        cancelExports?.invoke()
        downloads.openings.revokePrivate()
        lockVault(keepSetup)
    }

    fun clearUnretainedAfterLeaving() {
        if (!prefs.clearUnretainedOnLeave || !Engine.isReady) return
        Engine.clearUnretainedSites()
    }

    private var privacyCleanup: kotlinx.coroutines.Job? = null
    fun setExtremePrivacy(enabled: Boolean) {
        prefs.extremePrivacy = enabled
        if (Engine.isReady) Engine.updateLoginSites(prefs)
        if (enabled) clearExtremeSession(keepSettings = true)
    }
    /** Keeps user-created collections and completed encrypted downloads; clears browsing work. */
    fun clearExtremeSession(keepSettings: Boolean = false): kotlinx.coroutines.Job {
        val previous = privacyCleanup
        playback.pause(); playback.syncService(false); inPip = false
        translations.tab = null; readerSettingsOpen = false; closePreview(); closeScan(); closeFind()
        cancelExports?.invoke(); downloads.openings.clear(); lockVault(); tts.stop()
        editing = false
        if (keepSettings) nav.closeIf { it !is Screen.Settings } else nav.clear()
        returnTab = null; shieldImage = null
        prefs.identitySites = "{}"; Engine.updateBrowserIdentity(prefs)
        browser.closeAll(keepHome = false)
        return scope.launch {
            try {
                previous?.join()
                downloads.clearIncomplete()
                Engine.clearLeftovers(cookies = true,preserveLogin = false)
                Engine.awaitSiteClearing()
            } catch (_: Exception) { android.util.Log.e("VeilEngine","Private session cleanup failed") }
        }.also { privacyCleanup = it }
    }
}
