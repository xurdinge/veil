package app.veil.download

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*

class AutomaticExportTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: Triple<String,Boolean,Boolean>
    private var previousClear = false
    private val tree = DocumentsContract.buildTreeDocumentUri("app.veil.test.documents","root")
    private var before = emptySet<Uri>()
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        server = FixtureServer(instrument.context.assets)
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            saved = Triple(app.prefs.exportFolder,app.prefs.autoExport,app.prefs.askExportLocation)
            previousClear = app.prefs.autoClear; app.prefs.autoClear = false
            app.downloads.wipe(); app.prefs.exportFolder = tree.toString(); app.prefs.autoExport = true; app.prefs.askExportLocation = false
        }
        await { !app.downloads.loading }; before = documents()
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.downloads.wipe(); app.prefs.exportFolder = saved.first; app.prefs.autoExport = saved.second; app.prefs.askExportLocation = saved.third
            app.prefs.autoClear = previousClear; activity.finish()
        }
        (documents()-before).forEach { DocumentsContract.deleteDocument(activity.contentResolver,it) }
        server.close()
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(60000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private fun documents(): Set<Uri> = activity.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,"root"),
        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)!!.use { rows -> buildSet {
        while (rows.moveToNext()) add(DocumentsContract.buildDocumentUriUsingTree(tree,rows.getString(0)))
    } }
    private fun resource(path: String) = Resource("${server.base}/$path","application/octet-stream",-1,ResourceKind.OTHER,
        mapOf("Cookie" to "fixture=source"),"${server.base}/page","Fixture",false)
    private suspend fun enqueue(path: String): DownloadTask = withContext(Dispatchers.Main) { app.downloads.enqueue(resource(path)) }
    private suspend fun completed(task: DownloadTask) { await { task.state == DownloadState.COMPLETE || task.state == DownloadState.FAILED }; assertEquals(task.error,DownloadState.COMPLETE,task.state) }
    @Test fun simultaneousCompletionsExportEveryFileWithTheFullContent() = runBlocking<Unit> {
        val first = enqueue("bytes/262144/one.bin"); val second = enqueue("bytes/524288/two.bin")
        completed(first); completed(second); await { !app.downloads.working }
        val exported = documents()-before; assertEquals(2,exported.size)
        val contents = exported.map { activity.contentResolver.openInputStream(it)!!.use { input -> input.readBytes() } }.sortedBy { it.size }
        assertArrayEquals(server.expected(0,262144),contents[0]); assertArrayEquals(server.expected(0,524288),contents[1])
        assertNull(app.downloads.exports.progress); assertFalse(app.downloads.automaticExports.hasFailures)
        assertTrue(first.authorized && second.authorized)
    }
    @Test fun askLocationAndPrivateTasksNeverStartAutomaticExport() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.askExportLocation = true }
        val task = enqueue("bytes/1024/manual.bin"); completed(task); await { !app.downloads.working }
        assertEquals(before,documents())
        withContext(Dispatchers.Main) {
            app.prefs.askExportLocation = false
            val private = DownloadTask("private-probe",true,CryptoFile.key(),System.currentTimeMillis(),resource("private.bin").copy(vault = true))
            private.state = DownloadState.COMPLETE
            app.downloads.automaticExports.enqueue(private); private.key.fill(0)
            assertFalse(app.downloads.automaticExports.running)
        }
        assertEquals(before,documents())
    }
    @Test fun unavailableDestinationShowsFailureAndCanRetryWithoutRedownloading() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { app.prefs.exportFolder = "content://app.veil.test.missing/tree/root" }
        val task = enqueue("bytes/16384/retry.bin"); completed(task)
        await { app.downloads.automaticExports.hasFailures && !app.downloads.automaticExports.running }
        val requests = server.requests.size
        withContext(Dispatchers.Main) { app.prefs.exportFolder = tree.toString(); app.downloads.automaticExports.retry(app.downloads.tasks.toList()) }
        await { !app.downloads.working }
        assertFalse(app.downloads.automaticExports.hasFailures); assertEquals(1,(documents()-before).size); assertEquals(requests,server.requests.size)
        val output = (documents()-before).single()
        assertArrayEquals(server.expected(0,16384),activity.contentResolver.openInputStream(output)!!.use { it.readBytes() })
    }
}
