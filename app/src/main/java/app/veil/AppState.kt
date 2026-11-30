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
    val browser = Browser(context, prefs).also { browser -> browser.onDocumentChange = { tab ->
        if (findOwner === tab) closeFind()
        tts.stop(tab.id)
    } }
    val playback = app.veil.browser.PlaybackCoordinator(context,prefs,browser)
    val tts = app.veil.browser.ReaderTts(context)
    val translations = app.veil.browser.PageTranslations(prefs)
    val downloads = DownloadManager(context, prefs, vault)
    val scope: CoroutineScope = MainScope()
    val updater = app.veil.update.AppUpdater(context,scope,prefs)
    val einkDevice = app.veil.core.EinkDevices.matches(android.os.Build.MANUFACTURER,android.os.Build.BRAND,android.os.Build.MODEL)
    var readerSettingsOpen by mutableStateOf(false)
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
    var zoomOpen by mutableStateOf(false)
    var siteInfoOpen by mutableStateOf(false)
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
        findOwner?.session?.finder?.displayFlags = org.mozilla.geckoview.GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL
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
        finder.find(query, org.mozilla.geckoview.GeckoSession.FINDER_FIND_FORWARD).accept { res ->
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
        val flags = if (backwards) org.mozilla.geckoview.GeckoSession.FINDER_FIND_BACKWARDS else org.mozilla.geckoview.GeckoSession.FINDER_FIND_FORWARD
        finder.find(null, flags).accept { res ->
            if (generation != findGeneration || tab !== browser.current || !finding) return@accept
            findCurrent = res?.current ?: 0
            findTotal = res?.total ?: 0
        }
    }
    var tabsOpen by mutableStateOf(false)
    var menuOpen by mutableStateOf(false)
    var menuEditorOpen by mutableStateOf(false)
    var menuEditorFocus by mutableStateOf<MenuSlot?>(null)
    private var menuEditorReturn = false
    fun openMenuEditor(fromMenu: Boolean = false, focus: MenuSlot? = null) {
        menu.begin(); menuEditorReturn = fromMenu; menuEditorFocus = focus; menuOpen = false; menuEditorOpen = true
    }
    fun closeMenuEditor(reopen: Boolean = true) {
        menu.finish(); menuEditorOpen = false; menuEditorFocus = null
        if (reopen && menuEditorReturn) menuOpen = true
        menuEditorReturn = false
    }
    var settingsOpen by mutableStateOf(false)
    var settingsPage by mutableStateOf<app.veil.ui.SettingsPage?>(null)
    fun backSettings() {
        if (settingsPage == app.veil.ui.SettingsPage.DOWNLOAD && downloadsOpen) { downloadSettingsOpen = false; return }
        if (settingsPage == app.veil.ui.SettingsPage.UPDATE_MIRRORS) { updater.cancelMirrorTest(); settingsPage = app.veil.ui.SettingsPage.UPDATE; return }
        if (settingsPage == app.veil.ui.SettingsPage.UPDATE) { settingsPage = app.veil.ui.SettingsPage.ABOUT; return }
        if (settingsPage == app.veil.ui.SettingsPage.TRANSLATION) settingsPage = app.veil.ui.SettingsPage.WEB
        else if (settingsPage == app.veil.ui.SettingsPage.SHORTCUTS) settingsPage = app.veil.ui.SettingsPage.SEARCH
        else if (settingsPage == app.veil.ui.SettingsPage.SNIFF) settingsPage = app.veil.ui.SettingsPage.DOWNLOAD
        else if (settingsPage == app.veil.ui.SettingsPage.ICONS || settingsPage == app.veil.ui.SettingsPage.EINK) settingsPage = app.veil.ui.SettingsPage.APPEARANCE
        else if (settingsPage != null) settingsPage = null else settingsOpen = false
    }
    var vaultOpen by mutableStateOf(false)
    var vaultSetupOpen by mutableStateOf(false)
    var unlocking by mutableStateOf(false)
    var sniffOpen by mutableStateOf(false)
    var sniffTab by mutableStateOf<Tab?>(null)
    var downloadsOpen by mutableStateOf(false)
    var downloadsPrivate by mutableStateOf(false)
    var downloadSettingsOpen: Boolean
        get() = settingsOpen && settingsPage == app.veil.ui.SettingsPage.DOWNLOAD
        set(value) { settingsPage = if (value) app.veil.ui.SettingsPage.DOWNLOAD else null; settingsOpen = value }
    var identitySettings by mutableStateOf(false)
    var identityTab by mutableStateOf<Tab?>(null)
    var pickExportFolder: (suspend (Boolean) -> android.net.Uri?)? = null
    var pickingExportFolder by mutableStateOf(false)
    var pickingAppIcon by mutableStateOf(false)
    var previewTask by mutableStateOf<DownloadTask?>(null)
    var previewResource by mutableStateOf<ResourcePreview?>(null)
    val previewing get() = previewTask != null || previewResource != null
    fun closePreview() { previewTask = null; previewResource = null; previewMini = false }
    var exportFiles: ((List<DownloadTask>, Boolean) -> Unit)? = null
    var cancelExports: (() -> Unit)? = null

    init {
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
                    "captureEnd","captureAbort" -> captures.remove(tab.id)?.let { downloads.finishCapture(it,
                        (message.optDouble("duration",1.0)*1_000_000).toLong(),message.optString("type") == "captureAbort") }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                tab.sniffer.recordingError = tr(R.string.ui_recording_failed_reload_the_page)
                captures.remove(tab.id)?.let { downloads.finishCapture(it,0,true) }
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
                        val body = response.body ?: error("body")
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

    fun openSniffer() {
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
        sniffOpen = false; downloadsPrivate = private; downloadsOpen = true
    }
    var scan by mutableStateOf<ScanRequest?>(null)
        private set

    fun startScan(tab: Tab? = browser.current, imageUrl: String? = null) {
        editing = false
        scan = ScanRequest(vaultOpen || tab?.vault == true, tab, imageUrl)
    }

    fun closeScan() { scan = null }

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
                !vaultSetupOpen && browser.popup == null && scan == null && !sniffOpen && !downloadsOpen && !downloadSettingsOpen && !previewing && !identitySettings && identityTab == null && !menuEditorOpen && !readerSettingsOpen
        }

    /**
     * Address-bar submit. The text is first checked against the private-space code, locally,
     * in the Keystore. Only if it is not the code does it become a URL or a search.
     */
    fun submit(text: String) {
        editing = false
        if (text.isBlank()) return
        val t0 = android.os.SystemClock.elapsedRealtime()
        val epoch = privateAccessEpoch
        scope.launch {
            val isCode = withContext(Dispatchers.IO) { vault.matches(text) }
            if (BuildConfig.DEBUG) android.util.Log.d("VeilPerf", "code check ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            if (isCode) {
                if (privateAccessEpoch != epoch || shield) return@launch
                if (vault.opened == null) {
                    unlocking = true
                    val ok = withContext(Dispatchers.Default) { vault.unlock(text) { privateAccessEpoch == epoch } }
                    unlocking = false
                    if (!ok || privateAccessEpoch != epoch) { vault.lock(); return@launch }
                    downloads.privateOpened()
                }
                vaultFrom = browser.current?.takeIf { !it.home && !it.vault && it.url.startsWith("http") }
                vaultOpen = true
                return@launch
            }
            val url = Search.resolve(text,prefs) ?: return@launch
            browser.markGo(t0)
            browser.open(url)
        }
    }

    fun openVaultBiometric(context: Context) {
        if (biometricBusy || !app.veil.vault.VaultBiometric.isEnrolled(context)) return
        if (vault.opened != null) {
            vaultFrom = browser.current?.takeIf { !it.home && !it.vault && it.url.startsWith("http") }
            editing = false
            vaultOpen = true
            return
        }
        biometricBusy = true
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

    fun lockVault() {
        privateAccessEpoch++; app.veil.vault.VaultBiometric.cancel()
        tts.owner?.let { id -> if (browser.tabs.any { it.id == id && it.vault }) tts.stop() }
        if (browser.current?.vault == true) readerSettingsOpen = false
        if (translations.tab?.vault == true) translations.tab = null
        if (identityTab?.vault == true) identityTab = null
        if (sniffTab?.vault == true) { sniffOpen = false; sniffTab = null }
        if (downloadsPrivate) downloadsOpen = false
        if (previewTask?.vault == true) previewTask = null
        if (previewResource?.resource?.vault == true) previewResource = null
        downloads.lockPrivate()
        if (scan?.vault == true && scan?.pickingPhoto != true) closeScan()
        vaultOpen = false
        vaultSetupOpen = false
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
        identitySettings = false; identityTab = null
        downloadSettingsOpen = false
        sniffOpen = false; sniffTab = null; downloadsOpen = false; closePreview()
        cancelExports?.invoke()
        downloads.wipe()
        closeScan()
        closeFind()
        tts.stop()
        zoomOpen = false
        siteInfoOpen = false
        editing = false
        tabsOpen = false
        menuOpen = false
        settingsOpen = false
        lockVault()
        browser.closeAll()
        Engine.clearLeftovers(cookies = true)
    }

    /** Leaving via back: close everything, but keep cookies if you chose to. */
    fun exit() {
        playback.pause(); playback.syncService(false); closeFind(); zoomOpen = false; siteInfoOpen = false
        readerSettingsOpen = false; refreshJob?.cancel(); einkFlash = 0
        tts.shutdown()
        updater.cancel()
        translations.tab = null
        if (menuEditorOpen) closeMenuEditor(reopen = false)
        identitySettings = false; identityTab = null
        downloadSettingsOpen = false
        sniffOpen = false; sniffTab = null; downloadsOpen = false; closePreview()
        cancelExports?.invoke()
        closeScan()
        if (prefs.clearSearchCookies) Engine.clearSearchCookies(prefs)
        if (!prefs.keepCookies) Engine.clearLeftovers(cookies = true)
        editing = false
        tabsOpen = false
        menuOpen = false
        settingsOpen = false
        lockVault()
        browser.closeAll(keepHome = false)
    }

    fun destroyVault() {
        scope.launch {
            try {
                downloads.destroyPrivate()
                lockVault()
                withContext(Dispatchers.IO) {
                    app.veil.vault.VaultBiometric.disable(appContext)
                    vault.destroy()
                }
            } catch (_: Exception) { browser.host?.toast(tr(R.string.ui_could_not_delete)) }
        }
    }
}
