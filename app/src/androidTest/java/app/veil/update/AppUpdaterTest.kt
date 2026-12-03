package app.veil.update

import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.activity.compose.setContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.R
import app.veil.BuildConfig
import app.veil.TestLanguage
import app.veil.VeilApp
import app.veil.core.AppLanguage
import app.veil.core.tr
import app.veil.ui.UpdateSettings
import app.veil.ui.SettingsPage
import app.veil.ui.theme.VeilTheme
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AppUpdaterTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private lateinit var activity: MainActivity
    private lateinit var scope: CoroutineScope
    private val fixtureFolder get() = File(context.cacheDir,"update-test")
    @Before fun setup() {
        activity = TestLanguage.startActivity(instrument,Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        instrument.runOnMainSync {
            activity.requestedOrientation = if (InstrumentationRegistry.getArguments().getString("test_rotation") == "1")
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
    @After fun cleanup() {
        scope.cancel()
        fixtureFolder.listFiles()?.forEach { it.delete() }; fixtureFolder.delete()
        instrument.runOnMainSync { AppLanguage.select(activity,"zh-Hans"); activity.finish() }
    }
    private fun fixture(name: String): Pair<File,UpdateRelease> {
        fixtureFolder.mkdirs()
        val file = File(fixtureFolder,"$name.apk")
        instrument.context.assets.open("update/$name.apk").use { input -> file.outputStream().use { input.copyTo(it) } }
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val version = if (name == "old-version") 1 else BuildConfig.VERSION_CODE+1
        return file to UpdateRelease(version.toLong(),"1.0.$version","https://github.com/xurdinge/veil/releases/download/v1.0.$version/veil.apk",hash,file.length(),26)
    }
    private suspend fun await(test: () -> Boolean) = withTimeout(15000) { while (!withContext(Dispatchers.Main) { test() }) delay(30) }
    @Test fun manifestsRejectUntrustedPathsAndMismatchedVersions() {
        val (_,fixture) = fixture("valid")
        val release = fixture.copy(versionCode = 3,versionName = "1.0.3",url = "https://github.com/xurdinge/veil/releases/download/v1.0.3/veil.apk")
        fun manifest(url: String = release.url, code: Long = 3) = JSONObject().put("schema",1).put("packageName","app.veil")
            .put("versionCode",code).put("versionName","1.0.3").put("url",url).put("sha256",release.sha256).put("size",release.size).put("minSdk",26).toString()
        assertEquals(release,UpdateRelease.parse(manifest(),"xurdinge/veil","v1.0.3",""))
        for (url in listOf("http://github.com/xurdinge/veil/releases/download/v1.0.3/a.apk",
            "https://github.com/attacker/veil/releases/download/v1.0.3/a.apk","https://github.com.evil.test/xurdinge/veil/releases/download/v1.0.3/a.apk",
            "https://github.com/xurdinge/veil/releases/download/v1.0.3/../a.apk","https://github.com/xurdinge/veil/releases/download/v1.0.3/a.apk?token=secret")) {
            assertThrows(IllegalArgumentException::class.java) { UpdateRelease.parse(manifest(url),"xurdinge/veil","v1.0.3","") }
        }
        assertThrows(IllegalArgumentException::class.java) { UpdateRelease.parse(manifest(),"xurdinge/veil","v1.0.2","") }
        assertThrows(IllegalArgumentException::class.java) { UpdateRelease.parse(manifest(code = 0),"xurdinge/veil","v1.0.3","") }
    }
    @Test fun apkVerificationRejectsForeignSignaturesPackagesDowngradesAndTampering() {
        val (valid,release) = fixture("valid")
        UpdateApk.verify(context,valid,release)
        for (name in listOf("wrong-signer","wrong-package","old-version","no-storage-contract")) {
            val (file,candidate) = fixture(name)
            assertThrows(UpdateIntegrityFailure::class.java) { UpdateApk.verify(context,file,candidate) }
        }
        assertThrows(UpdateIntegrityFailure::class.java) { UpdateApk.verify(context,valid,release.copy(versionCode = release.versionCode+1)) }
        val bytes = valid.readBytes(); bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte(); valid.writeBytes(bytes)
        assertThrows(UpdateIntegrityFailure::class.java) { UpdateApk.verify(context,valid,release) }
    }
    private class Source(val file: File,val release: UpdateRelease) : UpdateSource {
        var gate: CompletableDeferred<Unit>? = null
        var checks = 0
        var status: Int? = null
        override suspend fun latest(): UpdateRelease {
            checks++; status?.let { throw UpdateHttpFailure(it) }; return release
        }
        override suspend fun download(release: UpdateRelease,target: File,progress: suspend (Long) -> Unit) {
            target.writeBytes(file.readBytes().take(100).toByteArray()); progress(100)
            gate?.await()
            target.writeBytes(file.readBytes()); progress(file.length())
        }
    }
    @Test fun checkingIsExplicitAndDownloadsCanCancelRetryAndReachVerifiedReadyState() = runBlocking<Unit> {
        val (file,release) = fixture("valid"); val source = Source(file,release)
        val updater = withContext(Dispatchers.Main) { AppUpdater(context,scope,source) }
        delay(100); assertEquals(0,source.checks)
        withContext(Dispatchers.Main) { updater.check() }; await { updater.stage == UpdateStage.AVAILABLE }
        source.gate = CompletableDeferred()
        withContext(Dispatchers.Main) { updater.download() }; await { updater.received == 100L }
        withContext(Dispatchers.Main) { updater.cancel() }; await { updater.stage == UpdateStage.AVAILABLE }
        source.gate = null
        withContext(Dispatchers.Main) { updater.download() }; await { updater.stage == UpdateStage.READY }
        assertEquals(1f,updater.progress)
        var launched: Intent? = null
        val host = object : android.content.ContextWrapper(activity) {
            override fun startActivity(intent: Intent) { launched = intent }
        }
        withContext(Dispatchers.Main) { updater.install(host) }
        await { !updater.installing }
        assertEquals(if (context.packageManager.canRequestPackageInstalls()) Intent.ACTION_VIEW
            else android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,launched?.action)
        assertTrue(File(context.cacheDir,"updates").listFiles().orEmpty().none { it.extension == "part" })
        source.status = 404
        withContext(Dispatchers.Main) { updater.check() }; await { updater.stage == UpdateStage.FAILED }
        assertEquals(R.string.update_no_release,updater.error)
        source.status = 429
        withContext(Dispatchers.Main) { updater.check() }; await { updater.stage == UpdateStage.FAILED }
        assertEquals(R.string.update_rate_limit,updater.error)
    }
    @Test fun updateControlsFitAllLocalesAndKeepTheExistingButtonStyle() = runBlocking<Unit> {
        val (file,release) = fixture("valid"); val source = Source(file,release)
        val updater = withContext(Dispatchers.Main) { AppUpdater(context,scope,source) }
        val folder = File(activity.getExternalFilesDir(null),"update-validation").apply { mkdirs() }
        for (language in listOf("zh-Hans","zh-Hant","en","ja","ru","ko")) {
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,language)
                activity.setContent { VeilTheme(InstrumentationRegistry.getArguments().getString("test_dark") == "true") {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { UpdateSettings(updater) }
                } }
                updater.check()
            }
            await { updater.stage == UpdateStage.AVAILABLE }; delay(300)
            val label = tr(R.string.update_download)
            fun find(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if (node == null) return false
                if (node.text?.toString() == label && node.isVisibleToUser) return true
                return (0 until node.childCount).any { find(node.getChild(it)) }
            }
            withTimeout(15000) {
                while (true) {
                    instrument.uiAutomation.clearCache()
                    if (find(instrument.uiAutomation.rootInActiveWindow)) break
                    delay(100)
                }
            }
            if (InstrumentationRegistry.getArguments().getString("capture_updates") == "true") {
                instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
                    File(folder,"$language-update.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
                }
            }
        }
    }

    @Test fun publishedReleaseCanBeCheckedAndDownloadedWithoutGitHubCredentials() = runBlocking<Unit> {
        if (InstrumentationRegistry.getArguments().getString("live_update") != "true") return@runBlocking
        val app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            app.settingsOpen = true; app.settingsPage = SettingsPage.UPDATE
            app.updater.check()
        }
        withTimeout(60000) { while (withContext(Dispatchers.Main) { app.updater.stage == UpdateStage.CHECKING }) delay(100) }
        assertEquals("Live check error=${app.updater.error}",UpdateStage.CURRENT,app.updater.stage)
        val source = GitHubUpdateSource()
        val latest = source.latest()
        assertEquals(BuildConfig.VERSION_CODE.toLong(),latest.versionCode)
        fixtureFolder.mkdirs()
        val downloaded = File(fixtureFolder,"published.apk")
        var received = 0L
        withTimeout(180000) { source.download(latest,downloaded) { received = it } }
        assertEquals(latest.size,received)
        assertEquals(latest.size,downloaded.length())
    }
}
