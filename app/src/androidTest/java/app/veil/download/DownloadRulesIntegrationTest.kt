package app.veil.download

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class DownloadRulesIntegrationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: AppState
    private lateinit var activity: MainActivity
    private lateinit var server: FixtureServer
    private lateinit var saved: JSONObject
    private val added = mutableListOf<DownloadTask>()
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state; server = FixtureServer(instrument.context.assets)
        withContext(Dispatchers.Main) {
            saved = app.prefs.backupSettings(true); app.prefs.autoClear = true; app.prefs.autoExport = false
            app.prefs.downloadWifiOnly = false; app.prefs.downloadSimultaneous = 2; app.prefs.downloadConnections = 4; app.prefs.downloadMegabytes = 0
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            for (task in added) app.downloads.delete(task)
            app.prefs.restoreSettings(saved); app.downloads.confirmRecording = app::confirmRecordingStart
            activity.finish()
        }; server.close()
    }
    private suspend fun ready(check: () -> Boolean) = withTimeout(20000) { while (!withContext(Dispatchers.Main) { check() }) delay(30) }
    private suspend fun enqueue(path: String): DownloadTask = withContext(Dispatchers.Main) {
        app.downloads.enqueue(Resource(server.base+"/"+path,if (path.endsWith("m3u8")) "application/vnd.apple.mpegurl" else "application/octet-stream",-1,
            ResourceKind.VIDEO,mapOf("Cookie" to "fixture=source"),server.base,"Rules fixture",false)).also { added += it }
    }
    @Test fun aggregateLimitIsAppliedBeforeEncryptedWritesAndCanBeRemoved() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.downloadMegabytes = 1; app.prefs.downloadConnections = 2 }
        delay(100)
        val began = android.os.SystemClock.elapsedRealtime()
        val first = enqueue("bytes/2097152/one.bin"); val second = enqueue("bytes/2097152/two.bin")
        ready { first.state == DownloadState.COMPLETE && second.state == DownloadState.COMPLETE }
        val elapsed = android.os.SystemClock.elapsedRealtime()-began
        assertTrue("4 MiB crossed the shared 1 MiB/s budget in $elapsed ms",elapsed >= 3600)
        assertEquals(2097152L,first.received); assertEquals(2097152L,second.received)
        withContext(Dispatchers.Main) { app.prefs.downloadMegabytes = 0 }
        val last = enqueue("bytes/1048576/unlimited.bin")
        ready { last.state == DownloadState.COMPLETE }
    }
    @Test fun configuredConnectionCountsControlRealMediaRequests() = runBlocking<Unit> {
        server.mediaLatencyMs = 150
        for (connections in listOf(1,8)) {
            val path = "parallel-$connections.m3u8"
            server.add(path,("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n"+
                (0 until 16).joinToString("") { "#EXTINF:1.0,\n/ts/segment000.ts?n=$it\n" }+"#EXT-X-ENDLIST\n").toByteArray())
            withContext(Dispatchers.Main) { app.prefs.downloadConnections = connections }
            delay(100); ready { server.inFlight.get() == 0 }; server.peak.set(0)
            val task = enqueue(path)
            ready { task.state == DownloadState.COMPLETE }
            assertTrue("Connection limit $connections reached ${server.peak.get()} concurrent requests",server.peak.get() in 1..connections)
            if (connections > 1) assertTrue("Media remained sequential",server.peak.get() > 1)
        }
    }
    @Test fun meteredTasksWaitAndResumeAutomaticallyOnAnUnmeteredNetwork() = runBlocking<Unit> {
        val enabled = android.provider.Settings.Global.getInt(activity.contentResolver,android.provider.Settings.Global.WIFI_ON,0) != 0
        fun shell(command: String) { instrument.uiAutomation.executeShellCommand(command).close() }
        val cm = activity.getSystemService(ConnectivityManager::class.java)
        fun unmetered() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        try {
            shell("svc wifi disable"); ready { !unmetered() }
            withContext(Dispatchers.Main) { app.prefs.downloadWifiOnly = true }; delay(100)
            val task = enqueue("bytes/1048576/wifi.bin")
            ready { task.state == DownloadState.WAITING_WIFI }
            assertEquals(0L,task.received); assertTrue(server.requests.isEmpty())
            shell("svc wifi enable"); shell("cmd wifi connect-network AndroidWifi open")
            ready { unmetered() }; ready { task.state == DownloadState.COMPLETE }
            assertEquals(1048576L,task.received)
        } finally { if (!enabled) shell("svc wifi disable") }
    }
    @Test fun liveRecordingRequestsConfirmationAndBypassesWifiWaiting() = runBlocking<Unit> {
        var requested = false
        withContext(Dispatchers.Main) {
            app.prefs.downloadWifiOnly = true
            app.downloads.confirmRecording = { requested = true; true }
        }
        val task = enqueue("separate/live.m3u8")
        ready { requested && task.state == DownloadState.RECORDING && task.received > 0 }
        withContext(Dispatchers.Main) { app.downloads.stopRecording(task) }
        ready { task.state == DownloadState.COMPLETE }
        assertTrue(task.tracks.isNotEmpty())
    }
}
