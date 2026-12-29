package app.veil.update

import app.veil.browser.SYSTEM_WEBVIEW
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import app.veil.BuildConfig
import app.veil.R
import app.veil.core.Prefs
import kotlinx.coroutines.*
import java.io.File

enum class UpdateStage { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, FAILED }

class AppUpdater internal constructor(private val context: Context, private val scope: CoroutineScope, private val source: UpdateSource,
    private val prefs: Prefs? = null,private val now: () -> Long = System::currentTimeMillis) {
    constructor(context: Context,scope: CoroutineScope,prefs: Prefs = Prefs(context)) : this(context,scope,GitHubUpdateSource(prefs),prefs)
    val automaticChecksEnabled get() = prefs?.autoUpdateCheck ?: false
    internal val hasAutomaticSettings get() = prefs != null
    var automaticPrompt by mutableStateOf<UpdateRelease?>(null); private set
    private var automaticChecking = false
    private var checkedThisProcess = false
    private var checkGeneration = 0L
    fun dismissAutomaticPrompt(snooze: Boolean = true) {
        if (snooze) automaticPrompt?.let { candidate ->
            prefs?.updateSnoozedVersion = candidate.versionCode
            prefs?.updateSnoozedUntil = now()+24*60*60*1000L
        }
        automaticPrompt = null
    }
    fun setAutomaticChecks(enabled: Boolean) {
        prefs?.autoUpdateCheck = enabled
        if (enabled) {
            prefs?.updateSnoozedVersion = 0L; prefs?.updateSnoozedUntil = 0L
            checkAutomatically(force = true)
        } else { dismissAutomaticPrompt(snooze = false); stopAutomaticCheck() }
    }
    fun stopAutomaticCheck() { if (automaticChecking) cancel() }
    fun checkAutomatically(force: Boolean = false) {
        val settings = prefs ?: return
        if (!settings.autoUpdateCheck || stage in listOf(UpdateStage.CHECKING,UpdateStage.DOWNLOADING,UpdateStage.READY) ||
            installing || testingMirrors || mirrors?.testing == true) return
        val last = settings.lastUpdateCheck; val time = now()
        val retry = settings.updateRetryAfter-time
        if (!force && retry in 1..60*60*1000L) return
        if (!force && checkedThisProcess && settings.updateCheckFailures == 0 && last > 0 && time >= last && time-last < 60*60*1000L) return
        check(automatic = true)
    }
    val mirrors: UpdateMirrors? get() = (source as? GitHubUpdateSource)?.mirrors
    var testingMirrors by mutableStateOf(false); private set
    var mirrorError by mutableStateOf<Int?>(null); private set
    private var mirrorJob: Job? = null
    private var mirrorGeneration = 0L
    var stage by mutableStateOf(UpdateStage.IDLE)
        private set
    var release by mutableStateOf<UpdateRelease?>(null)
        private set
    var received by mutableLongStateOf(0)
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    var installing by mutableStateOf(false)
        private set
    val progress get() = release?.let { (received.toFloat()/it.size).coerceIn(0f,1f) } ?: 0f
    private val folder = File(context.cacheDir,"updates")
    private val apk = File(folder,"veil-update.apk")
    private var job: Job? = null

    fun testMirrors() {
        val manager = mirrors ?: return
        if (testingMirrors || manager.testing || stage == UpdateStage.DOWNLOADING) return
        testingMirrors = true; mirrorError = null
        val generation = ++mirrorGeneration
        mirrorJob = scope.launch {
            try { manager.measure(manager.lastRelease ?: source.latest()) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { mirrorError = R.string.update_mirror_test_failed }
            finally { if (generation == mirrorGeneration) testingMirrors = false }
        }
    }
    fun cancelMirrorTest() { mirrorGeneration++; mirrorJob?.cancel(); mirrorJob = null; testingMirrors = false; mirrorError = null }

    fun check() = check(automatic = false)
    private fun check(automatic: Boolean) {
        if (stage == UpdateStage.CHECKING || stage == UpdateStage.DOWNLOADING || installing) return
        cancelMirrorTest()
        val generation = ++checkGeneration
        automaticChecking = automatic; automaticPrompt = null
        error = null; stage = UpdateStage.CHECKING; release = null; received = 0
        job = scope.launch {
            try {
                val candidate = source.latest()
                currentCoroutineContext().ensureActive()
                if (candidate.versionCode > BuildConfig.VERSION_CODE && candidate.minSdk > Build.VERSION.SDK_INT) throw UnsupportedOperationException()
                checkedThisProcess = true
                prefs?.lastUpdateCheck = now(); prefs?.updateRetryAfter = 0L; prefs?.updateCheckFailures = 0
                if (candidate.versionCode <= BuildConfig.VERSION_CODE) stage = UpdateStage.CURRENT
                else {
                    release = candidate; stage = UpdateStage.AVAILABLE
                    val snooze = (prefs?.updateSnoozedUntil ?: 0L)-now()
                    if (automatic && automaticChecksEnabled && !(prefs?.updateSnoozedVersion == candidate.versionCode && snooze in 1..24*60*60*1000L)) automaticPrompt = candidate
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val failures = (prefs?.updateCheckFailures ?: 0).coerceIn(0,2)+1
                prefs?.updateCheckFailures = failures
                prefs?.updateRetryAfter = now()+when (failures) { 1 -> 5; 2 -> 15; else -> 60 }*60*1000L
                if (automatic) { stage = UpdateStage.IDLE }
                else fail(when {
                e is UpdateHttpFailure && e.status == 404 -> R.string.update_no_release
                e is UpdateHttpFailure && e.status in listOf(403,429) -> R.string.update_rate_limit
                e is UnsupportedOperationException -> R.string.update_requires_newer_android
                else -> R.string.update_check_failed
                })
            } finally { if (generation == checkGeneration) automaticChecking = false }
        }
    }

    fun download() {
        val candidate = release ?: return
        if (stage != UpdateStage.AVAILABLE && stage != UpdateStage.FAILED) return
        cancelMirrorTest()
        automaticPrompt = null
        error = null; received = 0; stage = UpdateStage.DOWNLOADING
        job = scope.launch {
            val partial = File(folder,"${java.util.UUID.randomUUID()}.part")
            try {
                withContext(Dispatchers.IO) {
                    kotlin.check(folder.isDirectory || folder.mkdirs())
                    partial.delete(); apk.delete()
                    source.download(candidate,partial) { bytes -> withContext(Dispatchers.Main) { received = bytes } }
                    UpdateApk.verify(context,partial,candidate)
                    currentCoroutineContext().ensureActive()
                    kotlin.check(partial.renameTo(apk))
                }
                stage = UpdateStage.READY
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(if (e is UpdateIntegrityFailure) R.string.update_verification_failed else R.string.update_download_failed) }
            finally { withContext(NonCancellable+Dispatchers.IO) { partial.delete() } }
        }
    }

    fun cancel() {
        checkGeneration++
        automaticChecking = false; automaticPrompt = null
        job?.cancel(); job = null
        stage = if (release == null) UpdateStage.IDLE else UpdateStage.AVAILABLE
        error = null; received = 0
    }

    fun install(host: Context) {
        val candidate = release ?: return
        if (stage != UpdateStage.READY || installing) return
        installing = true
        job = scope.launch {
        try {
            withContext(Dispatchers.IO) { UpdateApk.verify(context,apk,candidate) }
            if (!context.packageManager.canRequestPackageInstalls()) {
                host.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:${context.packageName}")))
                return@launch
            }
            val uri = FileProvider.getUriForFile(context,"${context.packageName}.updates",apk)
            host.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { fail(if (e is UpdateIntegrityFailure) R.string.update_verification_failed else R.string.update_install_failed) }
        finally { installing = false }
        }
    }

    private fun fail(message: Int) { error = message; stage = UpdateStage.FAILED }
}

internal object UpdateApk {
    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, candidate: UpdateRelease) {
        if (!file.isFile || file.length() != candidate.size) throw UpdateIntegrityFailure()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64*1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer,0,count) }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != candidate.sha256) throw UpdateIntegrityFailure()
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath,flags) ?: throw UpdateIntegrityFailure()
        val current = context.packageManager.getPackageInfo(context.packageName,flags)
        val version = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val currentVersion = if (Build.VERSION.SDK_INT >= 28) current.longVersionCode else current.versionCode.toLong()
        val signers = if (Build.VERSION.SDK_INT >= 28) archive.signingInfo?.apkContentsSigners else archive.signatures
        val trusted = if (Build.VERSION.SDK_INT >= 28) current.signingInfo?.apkContentsSigners else current.signatures
        if (archive.packageName != context.packageName || version != candidate.versionCode || version <= currentVersion ||
            archive.versionName != candidate.versionName || archive.applicationInfo?.minSdkVersion != candidate.minSdk ||
            candidate.minSdk > Build.VERSION.SDK_INT || signers.isNullOrEmpty() || trusted.isNullOrEmpty() ||
            signers.toSet() != trusted.toSet()) throw UpdateIntegrityFailure()
        // The disk-layout proof applies only to builds that inspect Gecko profile directories.
        if (SYSTEM_WEBVIEW && context.packageName == "app.veil.lite") return
        try {
            java.util.zip.ZipFile(file).use { zip ->
                val entry = zip.getEntry("assets/site-storage-contract.json") ?: throw UpdateIntegrityFailure()
                if (entry.size !in 1..4096) throw UpdateIntegrityFailure()
                val proof = zip.getInputStream(entry).bufferedReader().use { org.json.JSONObject(it.readText()) }
                if (proof.getInt("contract") != app.veil.core.SiteStorage.CONTRACT || !proof.getBoolean("passed") ||
                    !proof.getString("gecko").matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) ||
                    !proof.getString("sourceSha256").matches(Regex("[a-f0-9]{64}"))) throw UpdateIntegrityFailure()
            }
            app.veil.core.SiteStorage.scan(context.filesDir)
        } catch (e: UpdateIntegrityFailure) { throw e }
        catch (_: Exception) { throw UpdateIntegrityFailure() }
    }

}
