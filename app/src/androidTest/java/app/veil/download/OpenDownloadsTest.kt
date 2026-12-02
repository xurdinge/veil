package app.veil.download

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*

class OpenDownloadsTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private var autoClear = false
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java)) as MainActivity
        app = (activity.application as VeilApp).state; server = FixtureServer(instrument.context.assets)
        withContext(Dispatchers.Main) { autoClear = app.prefs.autoClear; app.prefs.autoClear = false; app.downloads.wipe() }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.downloads.wipe(); app.prefs.autoClear = autoClear; activity.finish() }; server.close()
    }
    private suspend fun download(name: String,bytes: ByteArray): DownloadTask {
        server.add(name,bytes)
        val task = withContext(Dispatchers.Main) { app.downloads.enqueue(Resource("${server.base}/$name","application/octet-stream",bytes.size.toLong(),ResourceKind.OTHER,
            mapOf("Cookie" to "fixture=source"),server.base,"Fixture",false)) }
        withTimeout(15000) { while (task.state != DownloadState.COMPLETE) { assertNotEquals(task.error,DownloadState.FAILED,task.state); delay(40) } }
        return task
    }
    @Test fun apkGetsASeekableReadGrantWithoutCleartextFilesAndRevokesOnDelete() = runBlocking<Unit> {
        val bytes = instrument.context.assets.open("update/valid.apk").use { it.readBytes() }+ByteArray(160000) { (it*17%251).toByte() }
        val task = download("fixture.APK",bytes)
        val before = activity.noBackupFilesDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(activity.noBackupFilesDir).path }.toSet()
        val uri = app.downloads.openings.grant(task)
        val resolver = activity.contentResolver
        assertEquals("application/vnd.android.package-archive",resolver.getType(uri))
        resolver.query(uri,null,null,null,null)!!.use {
            assertTrue(it.moveToFirst()); assertEquals(task.name,it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(bytes.size.toLong(),it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        withContext(Dispatchers.IO) {
            resolver.openFileDescriptor(uri,"r")!!.use { descriptor ->
                for (offset in listOf(bytes.size-31,0,65530)) {
                    Os.lseek(descriptor.fileDescriptor,offset.toLong(),OsConstants.SEEK_SET)
                    val expected = bytes.copyOfRange(offset,minOf(bytes.size,offset+31)); val actual = ByteArray(expected.size)
                    assertEquals(actual.size,Os.read(descriptor.fileDescriptor,actual,0,actual.size)); assertArrayEquals(expected,actual)
                }
            }
        }
        val intent = OpenDownloads.intent(uri,OpenDownloads.mime(task))
        assertEquals(Intent.ACTION_VIEW,intent.action); assertEquals(uri,intent.data)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertEquals(before,activity.noBackupFilesDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(activity.noBackupFilesDir).path }.toSet())
        withContext(Dispatchers.Main) { app.downloads.delete(task) }
        assertThrows(java.io.FileNotFoundException::class.java) { resolver.openFileDescriptor(uri,"r") }
        assertThrows(java.io.FileNotFoundException::class.java) { resolver.openFileDescriptor(Uri.parse("content://${activity.packageName}.downloads/unknown/file.apk"),"r") }
    }
    @Test fun openingFromDownloadsInvokesTheSystemInstallerAndReturnsToTheList() = runBlocking<Unit> {
        val bytes = instrument.context.assets.open("update/valid.apk").use { it.readBytes() }
        val task = download("installer-fixture.apk",bytes)
        withContext(Dispatchers.Main) { app.nav.clear(); app.openDownloads() }; delay(500)
        withContext(Dispatchers.Main) { app.openDownloadedFile!!.invoke(task) }
        try { withTimeout(10000) {
            while (instrument.uiAutomation.rootInActiveWindow?.packageName?.toString()?.let { it != activity.packageName && it.contains("packageinstaller") } != true) delay(80)
        } } catch (e: TimeoutCancellationException) { throw AssertionError("Installer did not appear: package=${instrument.uiAutomation.rootInActiveWindow?.packageName} opening=${app.openingDownload}",e) }
        assertTrue(app.openingDownload)
        instrument.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        try { withTimeout(10000) { while (app.openingDownload || app.shield) delay(80) } }
        catch (e: TimeoutCancellationException) { throw AssertionError("Installer did not return: package=${instrument.uiAutomation.rootInActiveWindow?.packageName} opening=${app.openingDownload} shield=${app.shield}",e) }
        assertTrue(app.downloadsOpen)
    }
}
