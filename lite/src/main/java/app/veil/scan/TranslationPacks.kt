package app.veil.scan

import app.veil.core.Engine
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Immutable model catalog shipped in the APK. The server never receives any input text. */
internal object TranslationPacks {
    data class Part(val type:String,val name:String,val bytes:Long,val hash:String,val raw:Int) {
        val file get() = File(root,hash)
    }
    data class Pack(val code:String,val parts:List<Part>) {
        val bytes = parts.sumOf { it.bytes }
    }
    private val root get() = File(Engine.context.noBackupFilesDir,"translation-v2")
    private val gate = Mutex()
    val catalog by lazy {
        val data = Engine.context.assets.open("translate/models.json").bufferedReader().use { JSONObject(it.readText()) }
        data.keys().asSequence().associateWith { code ->
            val items = data.getJSONObject(code)
            Pack(code,items.keys().asSequence().map { type ->
                val file = items.getJSONObject(type)
                Part(type,file.getString("file"),file.getLong("size"),file.getString("hash"),file.getInt("raw"))
            }.toList())
        }
    }
    fun route(from:String,to:String):List<Pack> {
        if (from == to) return emptyList()
        val codes = if (from == "en" || to == "en") listOf("${from}_$to") else listOf("${from}_en","en_$to")
        return codes.map { catalog[it] ?: return emptyList() }
    }

    private val verified = mutableMapOf<String,Long>()
    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }
    private suspend fun valid(part:Part):Boolean {
        val file = part.file
        if (!file.isFile || file.length() != part.bytes) return false
        if (verified[part.hash] == file.lastModified()) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer,0,n)
            }
        }
        if (digest.hex() != part.hash) return false
        verified[part.hash] = file.lastModified()
        return true
    }
    suspend fun installed() = withContext(Dispatchers.IO) {
        gate.withLock { catalog.values.filter { it.parts.all { p -> valid(p) } }.map { it.code }.toSet() }
    }
    suspend fun missing(route:List<Pack>):Long = withContext(Dispatchers.IO) {
        gate.withLock { route.flatMap { it.parts }.distinctBy { it.hash }.filterNot { valid(it) }.sumOf { it.bytes } }
    }
    suspend fun remove(code:String) = withContext(Dispatchers.IO) {
        gate.withLock {
            val pack = catalog.getValue(code)
            val keep = catalog.values.filter { it !== pack && it.parts.all { p -> valid(p) } }
                .flatMap { it.parts }.mapTo(hashSetOf()) { it.hash }
            for (part in pack.parts) if (part.hash !in keep) {
                verified.remove(part.hash)
                check(!part.file.exists() || part.file.delete())
            }
        }
    }

    suspend fun install(pack:Pack,progress:suspend (Long,Long)->Unit) = withContext(Dispatchers.IO) {
        gate.withLock {
            check(root.isDirectory || root.mkdirs())
            var done = 0L
            for (part in pack.parts) {
                ensureActive()
                if (!valid(part)) {
                    val connection = URL("https://firefox-settings-attachments.cdn.mozilla.net/main-workspace/translations-models-v2/"+part.name)
                        .openConnection() as HttpsURLConnection
                    val temp = File(root,"download.tmp")
                    try {
                        connection.apply {
                            connectTimeout = 10000; readTimeout = 30000
                            instanceFollowRedirects = false; useCaches = false
                            setRequestProperty("Accept-Encoding","identity")
                            setRequestProperty("Cookie","")
                        }
                        check(connection.responseCode == 200 && connection.contentLengthLong.let { it < 0 || it == part.bytes })
                        val hash = MessageDigest.getInstance("SHA-256")
                        var received = 0L
                        var last = 0L
                        connection.inputStream.use { input ->
                            temp.outputStream().use { out ->
                                val buffer = ByteArray(65536)
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    received += n
                                    check(received <= part.bytes)
                                    hash.update(buffer,0,n)
                                    out.write(buffer,0,n)
                                    if (received-last >= 262144) {
                                        progress(done+received,pack.bytes)
                                        last = received
                                    }
                                }
                            }
                        }
                        ensureActive()
                        check(received == part.bytes && hash.hex() == part.hash)
                        check(temp.renameTo(part.file))
                        verified[part.hash] = part.file.lastModified()
                    } finally { connection.disconnect(); temp.delete() }
                }
                done += part.bytes
                progress(done,pack.bytes)
            }
        }
    }
}
