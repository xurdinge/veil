package app.veil.scan

import android.content.Context
import androidx.compose.runtime.*
import app.veil.R
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal data class OcrPack(val code: String, val bytes: Long, val sha256: String)

/** Only the signed APK supplies the model version, sizes and expected digests. */
internal class OcrFiles(
    private val context: Context,
    val root: File = File(context.noBackupFilesDir, "ocr"),
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    private val directory = File(root, "tessdata")
    private val manifest by lazy {
        context.assets.open("ocr/sources.json").bufferedReader().use { JSONObject(it.readText()) }
    }
    val packs by lazy {
        val models = manifest.getJSONArray("models")
        (0 until models.length()).associate { i ->
            val row = models.getJSONObject(i)
            val code = row.getString("code")
            code to OcrPack(code, row.getLong("bytes"), row.getString("sha256"))
        }
    }
    private fun file(pack: OcrPack) = File(directory, "${pack.code}.traineddata")
    private fun partial(pack: OcrPack) = File(directory, "${pack.code}.tmp")
    fun remove(pack: OcrPack) = file(pack).let { !it.exists() || it.delete() }

    fun verified(pack: OcrPack): Boolean {
        val local = file(pack)
        if (!local.isFile || local.length() != pack.bytes) return false
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            local.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.matches(pack)
        } catch (_: IOException) { false }
    }

    private fun MessageDigest.matches(pack: OcrPack) =
        digest().joinToString("") { "%02x".format(it) } == pack.sha256

    fun inventory(): Set<String> = packs.values.filter { pack ->
        partial(pack).delete() // An interrupted process may leave an incomplete file.
        verified(pack)
    }.mapTo(mutableSetOf()) { it.code }

    @OptIn(InternalCoroutinesApi::class)
    suspend fun download(pack: OcrPack, progress: (Float) -> Unit) {
        val revision = manifest.getString("source").substringAfterLast('/')
        require(revision.matches(Regex("[0-9a-f]{40}")) && packs[pack.code] == pack)
        val name = file(pack).name
        val sources = listOf(
            "https://cdn.jsdelivr.net/gh/tesseract-ocr/tessdata_fast@$revision/$name",
            "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/$revision/$name",
        )
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
        val temp = partial(pack)
        val job = currentCoroutineContext().job
        for (url in sources) {
            job.ensureActive()
            progress(0f)
            val connection = open(URL(url))
            val stop = job.invokeOnCompletion(onCancelling = true) { cause ->
                if (cause is CancellationException) connection.disconnect()
            }
            try {
                connection.apply {
                    instanceFollowRedirects = false
                    useCaches = false
                    connectTimeout = 6000
                    readTimeout = 15000
                    setRequestProperty("Cookie", "")
                    setRequestProperty("User-Agent", "Veil-OCR")
                    setRequestProperty("Accept-Encoding", "identity")
                }
                if (connection.responseCode != 200 || connection.contentLengthLong.let { it >= 0 && it != pack.bytes })
                    throw IOException()
                val hash = MessageDigest.getInstance("SHA-256")
                var total = 0L
                connection.inputStream.use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            job.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > pack.bytes) throw IOException()
                            output.write(buffer, 0, n)
                            hash.update(buffer, 0, n)
                            progress(total.toFloat() / pack.bytes)
                        }
                    }
                }
                if (total != pack.bytes || !hash.matches(pack)) throw IOException()
                job.ensureActive()
                check(temp.renameTo(file(pack)))
                return
            } catch (e: IOException) {
                job.ensureActive()
                if (url == sources.last()) throw e
            } finally {
                stop.dispose()
                connection.disconnect()
                temp.delete()
            }
        }
    }
}

/** Scanner and settings share one transfer. Opening either surface only inspects local files. */
internal class OcrPacks(private val files: OcrFiles, private val scope: CoroutineScope) {
    private val lock = Mutex()
    private var task: Job? = null
    var catalog by mutableStateOf<Map<String, OcrPack>>(emptyMap())
        private set
    var installed by mutableStateOf<Set<String>>(emptySet())
        private set
    var active by mutableStateOf<String?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    val errors = mutableStateMapOf<String, Int>()

    suspend fun refresh() = lock.withLock {
        installed = withContext(Dispatchers.IO) { files.inventory() }
        catalog = files.packs
    }

    fun cancel() { task?.cancel() }

    fun change(pack: OcrPack, deleting: Boolean = false) {
        val code = pack.code
        if (active != null || deleting != (code in installed)) return
        active = code
        progress = 0f
        errors.remove(code)
        task = scope.launch {
            try {
                lock.withLock {
                    withContext(Dispatchers.IO) {
                        if (deleting) check(files.remove(pack))
                        else files.download(pack) { progress = it }
                    }
                    installed = if (deleting) installed - code else installed + code
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) { refresh() }
                throw e
            } catch (_: Exception) {
                errors[code] = if (deleting) R.string.ui_could_not_delete_language_pack else R.string.ui_download_failed
            } finally { active = null }
        }
    }
}
