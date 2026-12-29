package app.veil

import app.veil.R
import app.veil.core.tr
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.app.ActivityManager
import android.net.Uri
import android.os.Bundle
import android.app.Activity
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import androidx.core.graphics.scale
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.veil.browser.Host
import app.veil.core.Engine
import app.veil.core.DefaultBrowser
import app.veil.core.AppLanguage
import app.veil.entry.SystemIntents
import app.veil.ui.BrowserScreen
import app.veil.ui.theme.VeilTheme
import app.veil.ui.theme.BinaryDisplay
import app.veil.ui.theme.isDark
import app.veil.ui.theme.resolveStyle
import app.veil.vault.VaultCrypto
import app.veil.vault.VaultBiometric
import app.veil.download.DownloadTask
import app.veil.download.OpenDownloads
import app.veil.download.DownloadService
import app.veil.download.Exporter
import app.veil.download.OriginalExportRequired
import app.veil.download.AudioExport
import app.veil.download.DownloadFailure
import kotlinx.coroutines.*

// Source compatibility for callers; the original component name now belongs to the default alias.
typealias MainActivity = BrowserActivity

class BrowserActivity : ComponentActivity(), Host {
    private var systemMotionScale by mutableFloatStateOf(1f)
    private val motionScale = object : MotionDurationScale {
        override val scaleFactor get() = if (app.prefs.eink) 0f else systemMotionScale
    }
    private val motionObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { readMotionScale() }
    }
    private fun readMotionScale() { systemMotionScale = Settings.Global.getFloat(contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f) }
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }
    private val app by lazy { (application as VeilApp).state }
    private var automaticUpdateDelay: Job? = null
    private fun nativeDarkMode() = app.prefs.theme == 2 || app.prefs.theme == 0 && resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
    private fun syncNativeTheme() {
        val p = app.prefs
        // OEM recents covers can read native theme attributes instead of TaskDescription.
        // Use fixed palettes: the system's -night qualifier may disagree with Veil's theme.
        setTheme(if (nativeDarkMode()) {
            if (p.eink || p.interfaceStyle == 1) R.style.Theme_Veil_NativeBlack else R.style.Theme_Veil_NativeDark
        } else when {
            p.eink -> R.style.Theme_Veil_NativeInkLight
            p.interfaceStyle == 1 -> R.style.Theme_Veil_NativeGlassLight
            else -> R.style.Theme_Veil_NativeLight
        })
    }
    @Suppress("DEPRECATION")
    private fun syncTaskAppearance() {
        syncNativeTheme()
        val p = app.prefs
        val dark = nativeDarkMode()
        val color = resolveStyle(dark,p.interfaceStyle,p.eink,p.glassTint/100f).colors.bg.toArgb()
        window.setBackgroundDrawable(ColorDrawable(color))
        val label = getString(R.string.app_name)
        setTaskDescription(if (android.os.Build.VERSION.SDK_INT >= 33) ActivityManager.TaskDescription.Builder()
            .setLabel(label).setIcon(app.icons.current.resource).setPrimaryColor(color).setBackgroundColor(color)
            .setStatusBarColor(color).setNavigationBarColor(color).build()
        else ActivityManager.TaskDescription(label,null as Bitmap?,color))
    }
    private val exporter by lazy { Exporter(this, app.downloads.store) }
    private var exportTickets = emptyList<DownloadTask>()
    private var deleteAfterExport = false
    private var exportOriginal = false
    private var exportJob: Job? = null
    private var folderResult: CompletableDeferred<Uri?>? = null
    private val folderMutex = kotlinx.coroutines.sync.Mutex()
    private val defaultExportFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        folderResult?.complete(uri); folderResult = null
    }
    private val saveExport = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }
        if (uri == null) releaseExports() else exportSingle(uri)
    }
    private val exportFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) releaseExports() else exportMany(uri)
    }

    private var permissionCallback: ((Boolean) -> Unit)? = null
    private val defaultBrowserRole = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { app.choosingDefaultBrowser = false }
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        permissionCallback?.invoke(r.isNotEmpty() && r.values.all { it })
        permissionCallback = null
    }

    private var filesCallback: ((Array<Uri>?) -> Unit)? = null
    private var allowMultipleFiles = false
    private val contentPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data?.takeIf { result.resultCode == Activity.RESULT_OK }
        val uris = buildList {
            data?.data?.let { add(it) }
            data?.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { add(it) }
            }
        }.filter { it.scheme == "content" }.distinct().take(if (allowMultipleFiles) Int.MAX_VALUE else 1)
        app.pickingFiles = false
        val callback = filesCallback
        filesCallback = null
        callback?.invoke(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
    }
    private val openDownloaded = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        app.openingDownload = false; app.downloads.openings.clear()
    }
    private val openOne = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        app.pickingFiles = false
        filesCallback?.invoke(uri?.let { arrayOf(it) })
        filesCallback = null
    }
    private val openMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        app.pickingFiles = false
        filesCallback?.invoke(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
        filesCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        syncNativeTheme()
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 29) window.decorView.isForceDarkAllowed = false
        app.scope.launch { runCatching { app.icons.restore() } }
        Engine.init(this, app.prefs)
        androidx.core.content.ContextCompat.registerReceiver(this,screenOffReceiver,android.content.IntentFilter(Intent.ACTION_SCREEN_OFF),androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        // The system grabs the recents thumbnail before our cover can draw, so on Android 13+
        // we opt out of live thumbnails entirely; recents then shows a plain Veil card.
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        syncTaskAppearance()
        // Keys exist on every install, so their presence says nothing about the private space.
        Thread { runCatching { VaultCrypto.ensureKeys() } }.start()
        app.browser.host = this
        app.enterPictureInPicture = ::enterPlaybackPip
        app.chooseDefaultBrowser = {
            app.choosingDefaultBrowser = true
            if (!DefaultBrowser.request(this) { defaultBrowserRole.launch(it) }) app.choosingDefaultBrowser = false
        }
        app.pickExportFolder = { remember ->
            folderMutex.lock()
            try {
                app.pickingExportFolder = true
                val result = CompletableDeferred<Uri?>().also { folderResult = it }
                defaultExportFolder.launch(app.prefs.exportFolder.takeIf { it.isNotBlank() }?.let(Uri::parse))
                result.await()?.let { uri ->
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    if (remember) {
                        val document = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
                        val name = withContext(Dispatchers.IO) {
                            contentResolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
                                if (it.moveToFirst()) it.getString(0) else null
                            }
                        }
                        app.prefs.exportFolder = uri.toString()
                        app.prefs.exportFolderName = name ?: DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':')
                    }
                    uri
                }
            } finally { app.pickingExportFolder = false; folderMutex.unlock() }
        }
        app.exportFiles = { tasks,remove -> beginExport(tasks,remove,false) }
        app.exportAudioFiles = { tasks,remove -> beginExport(tasks,remove,true) }
        app.cancelExports = { exportJob?.cancel(); releaseExports() }
        app.openDownloadedFile = { task ->
            try {
                val uri = app.downloads.openings.grant(task)
                app.openingDownload = true
                openDownloaded.launch(OpenDownloads.intent(uri,OpenDownloads.mime(task)))
            } catch (_: Exception) {
                app.openingDownload = false; app.downloads.openings.clear(); toast(tr(R.string.ui_no_app_can_open_this))
            }
        }

        readMotionScale()
        contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,motionObserver)
        val composition = window.decorView.createLifecycleAwareWindowRecomposer(motionScale,lifecycle)
        setContent(parent = composition) {
            val dark = isDark(app.prefs.theme)
            VeilTheme(dark,app.prefs.interfaceStyle,app.prefs.eink,app.prefs.glassTint/100f,app.prefs.einkBinary && BinaryDisplay.supported,grayscaleMedia = app.previewing) {
                LaunchedEffect(dark,app.prefs.interfaceStyle,app.prefs.eink,app.prefs.appIcon) { syncTaskAppearance() }
                LaunchedEffect(dark,app.prefs.eink,app.prefs.einkContrast,app.prefs.einkReducedMotion,AppLanguage.tag) { app.applyAppearance() }
                LaunchedEffect(dark, app.scan != null, app.previewing) {
                    val style = if (dark || app.scan != null || app.previewing) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }
                LaunchedEffect(app.browser.fullscreen) { applyFullscreen(app.browser.fullscreen) }
                LaunchedEffect(app.browser.videoOrientation) {
                    requestedOrientation = app.browser.videoOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                LaunchedEffect(app.prefs.noScreenshots, app.previewing) {
                    if (app.prefs.noScreenshots || app.previewing) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                BrowserScreen(app, onExit = { exit() })
            }
        }
        val originalCallback = window.callback
        window.callback = object : android.view.Window.Callback by originalCallback {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean = handlePagingKey(event) || originalCallback.dispatchKeyEvent(event)
        }
        if (savedInstanceState == null) handleIntent(intent)
        else { SystemIntents.forget(intent); setIntent(Intent(Intent.ACTION_MAIN)) }
        app.browser.ensureTab()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val request = SystemIntents.takeBrowser(intent)
        setIntent(Intent(Intent.ACTION_MAIN))
        if (request != null) app.enterFromSystem(request)
    }

    // ---- background blur ---------------------------------------------------------------

    override fun onPause() {
        app.browser.tabs.forEach { it.reader.dropTransitionFrame() }
        automaticUpdateDelay?.cancel(); app.updater.stopAutomaticCheck()
        syncTaskAppearance()
        super.onPause()
        app.tts.stop()
        app.playback.inBackground = true
        if (app.playback.canContinueAudio || app.inPip) app.playback.syncService()
        else app.playback.syncService(false)
        app.browser.tabs.filter { it.sniffer.recording }.forEach { it.sniffer.requestRecording(false) }
        // Cover first (synchronously), then swap in a blurred snapshot of the page if it
        // arrives in time. The system's recents thumbnail is taken after this frame.
        val showPage = app.pageVisible
        app.shield = !app.inPip
        if (showPage && !app.prefs.extremePrivacy && !app.prefs.eink && !app.inPip) {
            app.browser.capture()?.accept({ bmp ->
                if (bmp != null && app.shield) {
                    val small = bmp.scale((bmp.width / 4).coerceAtLeast(1), (bmp.height / 4).coerceAtLeast(1))
                    if (small !== bmp) bmp.recycle()
                    app.shieldImage = small.copy(Bitmap.Config.ARGB_8888, false).asImageBitmap()
                }
            }, { })
        }
    }

    override fun onResume() {
        super.onResume()
        Engine.refreshWebAuthn()
        app.shield = false
        app.choosingDefaultBrowser = false
        app.shieldImage = null
        app.playback.inBackground = false
        app.playback.syncService(false)
        app.browser.current?.session?.setActive(true)
        automaticUpdateDelay?.cancel()
        automaticUpdateDelay = lifecycleScope.launch {
            delay(2000)
            while (isActive) { app.updater.checkAutomatically(); delay(60000) }
        }
    }

    private var pagingKey = 0
    private fun handlePagingKey(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        if (code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN || code == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.action == android.view.KeyEvent.ACTION_UP && pagingKey == code) { pagingKey = 0; return true }
            val tab = app.browser.current
            val readerPaging = tab?.reader?.active == true && (app.prefs.readerPaging == 1 || app.prefs.readerPaging < 0 && app.prefs.eink)
            if (event.action == android.view.KeyEvent.ACTION_DOWN && app.pageVisible && !app.browser.fullscreen && tab?.reader?.imageOpen != true &&
                (readerPaging || app.prefs.eink && app.prefs.einkPaging == 1 || app.prefs.volumeKeyPaging)) {
                if (tab?.reader?.page(if (code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1) == true) { pagingKey = code; return true }
            }
        }
        return false
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val autoClear = Runnable {
        // Still in the background after the delay: close everything and leave.
        app.scope.launch {
            app.downloads.clearIncomplete()
            app.exit()
            finishAndRemoveTask()
        }
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(autoClear)
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        if (app.prefs.extremePrivacy && app.scan?.pickingPhoto != true && !app.pickingFiles && !app.pickingExportFolder && !app.pickingAppIcon && !app.choosingDefaultBrowser) {
            app.clearExtremeSession()
            return
        }
        VaultBiometric.cancel()
        if (!app.inPip && !app.playback.canContinueAudio) app.playback.stopBackground()
        if (!app.inPip && !app.playback.canContinueAudio) app.browser.current?.session?.setActive(false)
        // Leaving the app locks the private space and closes its tabs. Picking a file for a page's
        // upload field is not leaving: the private tab that asked must still be there to receive it.
        if (!app.pickingFiles || isFinishing) app.lockVault()
        clearUnretainedIfLeaving()
        if (!isFinishing && app.prefs.autoClear && !app.openingDownload && app.scan?.pickingPhoto != true && !app.pickingFiles && !app.pickingExportFolder && !app.pickingAppIcon && !app.choosingDefaultBrowser && exportTickets.isEmpty()) {
            handler.postDelayed(autoClear, app.prefs.autoClearDelay.coerceIn(0,60) * 1000L)
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        contentResolver.unregisterContentObserver(motionObserver)
        handler.removeCallbacks(autoClear)
        if (isFinishing) {
            // A fresh activity may already own these callbacks during a quick reopen.
            if (app.browser.host === this) {
                app.browser.host = null
                app.enterPictureInPicture = null
                app.chooseDefaultBrowser = null
                app.exportFiles = null; app.exportAudioFiles = null; app.cancelExports = null
                app.openDownloadedFile = null; app.openingDownload = false; app.downloads.openings.clear()
                app.pickExportFolder = null
            }
            folderResult?.complete(null); folderResult = null
            exportJob?.cancel(); releaseExports()
        }
        super.onDestroy()
    }

    private fun clearUnretainedIfLeaving() {
        if (!isFinishing && !app.inPip && !app.playback.canContinueAudio && !app.openingDownload &&
            app.scan?.pickingPhoto != true && !app.pickingFiles && !app.pickingExportFolder && !app.pickingAppIcon &&
            !app.choosingDefaultBrowser && exportTickets.isEmpty()) app.clearUnretainedAfterLeaving()
    }

    private var exiting = false
    private val screenOffReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?,intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF && app.prefs.clearOnScreenOff) {
                if (app.prefs.extremePrivacy) { app.clearExtremeSession(); return }
                app.panic()
                app.scope.launch {
                    try { Engine.awaitSiteClearing() }
                    catch (_: Exception) { android.util.Log.e("VeilEngine","Screen-off data clearing failed") }
                    finally { finishAndRemoveTask() }
                }
            }
        }
    }
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (app.prefs.pipEnabled) enterPlaybackPip()
    }
    private fun enterPlaybackPip(): Boolean {
        if (!app.previewMini && app.playback.canPip && (!app.previewing || app.playback.nativePlayer != null) && app.scan == null && !app.settingsOpen && !app.vaultOpen && !app.editing &&
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            app.inPip = true
            val ratio = app.playback.aspect.coerceIn(1f/2.39f,2.39f)
            val entered = runCatching { enterPictureInPictureMode(android.app.PictureInPictureParams.Builder()
                .setAspectRatio(android.util.Rational((ratio*1000).toInt(),1000)).build()) }.getOrDefault(false)
            if (!entered) app.inPip = false
            return entered
        }
        return false
    }
    override fun onPictureInPictureModeChanged(inPicture: Boolean,newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPicture,newConfig)
        app.inPip = inPicture
        if (inPicture) { app.shield = false; app.shieldImage = null }
        else if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            app.shield = true
            // Expansion leaves the Activity STARTED before RESUMED. Dismissal can
            // report PiP=false after onStop, so finish the background policy here too.
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && !app.playback.canContinueAudio) {
                app.playback.stopBackground()
                app.browser.current?.session?.setActive(false)
                clearUnretainedIfLeaving()
            }
        }
    }
    private fun exit() = exitBrowser()

    override fun exitBrowser() {
        if (exiting) return
        exiting = true
        handler.removeCallbacks(autoClear)
        app.browser.tabs.filter { it.sniffer.recording }.forEach { it.sniffer.requestRecording(false) }
        app.cancelExports?.invoke()
        app.scope.launch {
            try {
                app.downloads.stopForExit(clear = app.prefs.autoClear)
            } finally {
                app.exit()
                stopService(Intent(this@BrowserActivity,DownloadService::class.java))
                finishAndRemoveTask()
            }
        }
    }

    private fun beginExport(tasks: List<DownloadTask>,remove: Boolean,audio: Boolean) {
        if (exportTickets.isNotEmpty()) { toast(tr(R.string.ui_exporting)); return }
        exportTickets = tasks.map { exporter.reserve(it) }
        deleteAfterExport = remove; exportOriginal = false
        val choose = {
            val defaultFolder = app.prefs.exportFolder.takeIf { it.isNotBlank() }?.let(Uri::parse)
            if (defaultFolder != null && !app.prefs.askExportLocation) exportMany(defaultFolder)
            else if (exportTickets.size == 1 && (audio || exportTickets.single().subtitles.isEmpty())) launchSaveExport()
            else if (exportTickets.isNotEmpty()) exportFolder.launch(defaultFolder)
        }
        if (!audio) { choose(); return }
        app.scope.launch {
            try {
                for (ticket in exportTickets) ticket.audioExport = withContext(Dispatchers.IO) { AudioExport.inspect(app.downloads.store,ticket) }
                    ?: throw DownloadFailure(tr(R.string.audio_unavailable))
                choose()
            } catch (e: CancellationException) { releaseExports(); throw e }
            catch (_: Exception) { releaseExports(); toast(tr(R.string.ui_could_not_export_this_media)) }
        }
    }
    private fun launchSaveExport() {
        val task = exportTickets.firstOrNull() ?: return
        saveExport.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(exporter.mime(task, exportOriginal)).putExtra(Intent.EXTRA_TITLE, exporter.filename(task, exportOriginal)).apply {
                app.prefs.exportFolder.takeIf { it.isNotBlank() }?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(it)) }
            })
    }

    private fun exportSingle(uri: Uri) {
        val task = exportTickets.firstOrNull() ?: return
        exportJob = app.scope.launch {
            var retry = false
            try {
                app.downloads.exports.export(task, uri, exportOriginal)
                afterExport(task)
                toast(tr(R.string.ui_exported))
            } catch (_: OriginalExportRequired) {
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(contentResolver, uri) } }
                if (!exportOriginal && exporter.canExportOriginal(task)) {
                    exportOriginal = true; retry = true; launchSaveExport()
                } else toast(tr(R.string.ui_could_not_export_this_media))
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(contentResolver, uri) } }
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(contentResolver, uri) } }
                toast(tr(R.string.ui_export_failed))
            } finally { if (!retry) releaseExports() }
        }
    }

    private fun exportMany(tree: Uri) {
        val tickets = exportTickets.toList()
        exportJob = app.scope.launch {
            try {
                for (task in tickets) {
                    app.downloads.exports.toFolder(task, tree)
                    afterExport(task)
                }
                toast(tr(R.string.ui_exported))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { toast(tr(R.string.ui_export_failed)) }
            finally { releaseExports() }
        }
    }

    private suspend fun afterExport(ticket: DownloadTask) {
        if (!deleteAfterExport) return
        val original = app.downloads.tasks.firstOrNull { it.id == ticket.id }
        if (original != null) app.downloads.delete(original)
        else withContext(Dispatchers.IO) { app.downloads.store.destroyKey(ticket); app.downloads.store.removeForTask(ticket) }
    }

    private fun releaseExports() {
        exportTickets.forEach { it.authorized = false; it.key.fill(0) }
        exportTickets = emptyList()
    }

    private fun applyFullscreen(on: Boolean) {
        val ctl = WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ---- Host ------------------------------------------------------------------------------

    override fun requestAndroidPermissions(perms: Array<String>, done: (Boolean) -> Unit) {
        permissionCallback?.invoke(false)
        permissionCallback = done
        permissionLauncher.launch(perms)
    }

    override fun pickFiles(mimeTypes: Array<String>, multiple: Boolean, done: (Array<Uri>?) -> Unit) {
        filesCallback?.invoke(null)
        filesCallback = done
        val types = mimeTypes.map { if (it.startsWith(".")) "*/*" else it }
            .distinct().ifEmpty { listOf("*/*") }.toTypedArray()
        allowMultipleFiles = multiple
        app.pickingFiles = true
        try {
            if (multiple) openMany.launch(types) else openOne.launch(types)
        } catch (e: RuntimeException) {
            if (e !is ActivityNotFoundException && e !is SecurityException) throw e
            // Android-compatible HarmonyOS builds may provide Files without DocumentsUI.
            val fallback = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(types.singleOrNull() ?: "*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, types)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            if (runCatching { contentPicker.launch(fallback) }.isSuccess) return
            app.pickingFiles = false
            filesCallback = null
            done(null)
        }
    }

    override fun openExternal(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    override fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        runCatching { startActivity(Intent.createChooser(send, null)) }
    }

    override fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
