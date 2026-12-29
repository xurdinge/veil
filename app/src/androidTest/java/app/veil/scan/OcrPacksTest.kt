package app.veil.scan

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal fun seedOcrFixture(code: String) {
    check(android.os.Build.MODEL.contains("sdk", true))
    val instrument = InstrumentationRegistry.getInstrumentation()
    val files = OcrFiles(instrument.targetContext)
    val pack = files.packs.getValue(code)
    if (!files.verified(pack)) {
        val folder = File(files.root, "tessdata").apply { mkdirs() }
        instrument.context.assets.open("ocr/$code.traineddata").use { input ->
            File(folder, "$code.traineddata").outputStream().use { input.copyTo(it) }
        }
        check(files.verified(pack))
    }
}

class OcrPacksTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext
    private val root = File(context.cacheDir, "ocr-pack-test")
    private val model = File(root, "tessdata/kor.traineddata")
    private val valid get() = instrument.context.assets.open("ocr/kor.traineddata").use { it.readBytes() }
    private class Response(url: URL, val bytes: ByteArray) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getContentLengthLong() = -1L
        override fun getInputStream() = bytes.inputStream()
    }

    @Test fun onlySelectedPackIsInstalledAndReusedOffline() = runBlocking<Unit> {
        assertFalse(context.assets.list("ocr").orEmpty().any { it.endsWith(".traineddata") })
        val bytes = valid
        val requests = mutableListOf<Response>()
        val files = OcrFiles(context,root) { url ->
            Response(url, if (requests.isEmpty()) bytes.copyOf(24) else bytes).also { requests += it }
        }
        val packs = OcrPacks(files, this)
        try {
            packs.refresh()
            assertEquals(TextRecognition.models.values.toSet(), packs.catalog.keys)
            assertTrue(packs.installed.isEmpty() && requests.isEmpty())
            val pack = packs.catalog.getValue("kor")
            packs.change(pack)
            withTimeout(15000) { while (packs.active != null) delay(30) }
            assertEquals(listOf("cdn.jsdelivr.net","raw.githubusercontent.com"), requests.map { it.url.host })
            assertTrue(requests.all { it.url.protocol=="https" && it.url.path.endsWith("/kor.traineddata") &&
                it.getRequestProperty("Cookie")=="" && !it.instanceFollowRedirects })
            assertEquals(setOf("kor"), packs.installed)
            assertArrayEquals(bytes,model.readBytes())
            val offline = OcrFiles(context,root) { error("No network on reopen") }
            assertEquals(setOf("kor"), offline.inventory())
            packs.change(pack, deleting = true)
            withTimeout(5000) { while (packs.active != null) delay(30) }
            assertTrue(packs.installed.isEmpty() && !model.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun damagedOversizeAndCancelledTransfersNeverBecomeModels() = runBlocking<Unit> {
        val bad = valid.apply { this[48] = (this[48]+1).toByte() }
        try {
            model.parentFile!!.mkdirs()
            model.writeBytes(bad)
            for (bytes in listOf(bad, bad.copyOf(bad.size+1))) {
                val files = OcrFiles(context, root) { Response(it,bytes) }
                assertTrue(files.inventory().isEmpty())
                assertTrue(model.delete() || !model.exists())
                try { files.download(files.packs.getValue("kor")) {}; fail("Must reject invalid bytes") }
                catch (_: IOException) {}
                assertTrue(model.parentFile!!.list().orEmpty().isEmpty())
            }
            val files = OcrFiles(context, root) { Response(it,bad) }
            val job = launch { files.download(files.packs.getValue("kor")) { if (it>0) cancel() } }
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(model.parentFile!!.list().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }
}
