package app.veil.download

import android.content.res.AssetManager
import java.io.Closeable
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FixtureServer(assets: AssetManager) : Closeable {
    data class Request(val path: String, val headers: Map<String, String>)
    val requests = CopyOnWriteArrayList<Request>()
    private val server = ServerSocket(0)
    private val pool = Executors.newCachedThreadPool()
    private val data = mutableMapOf<String, ByteArray>()
    private val files = java.util.concurrent.ConcurrentHashMap<String, java.io.File>()
    private val types = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val pages = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    private val redirects = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val statuses = java.util.concurrent.ConcurrentHashMap<String, Int>()
    val ignoreRanges = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val base = "http://127.0.0.1:${server.localPort}"
    val forbiddenCookie = "forbidden_download_cookie_${java.util.UUID.randomUUID().toString().replace("-", "")}"
    val inFlight = AtomicInteger()
    val peak = AtomicInteger()
    @Volatile var throttle = false
    @Volatile var throttleMs = 2L
    @Volatile var mediaLatencyMs = 0L
    private val pattern = ByteArray(65536) { (it * 17 % 251).toByte() }

    init {
        fun load(directory: String) {
            for (name in assets.list(directory).orEmpty()) {
                val path = "$directory/$name"
                if (assets.list(path).orEmpty().isNotEmpty()) load(path)
                else data[path.removePrefix("download/")] = assets.open(path).use { it.readBytes() }
            }
        }
        load("download")
        data["dash/live.mpd"] = data.getValue("dash/index.mpd").toString(Charsets.UTF_8)
            .replace("type=\"static\"", "type=\"dynamic\" availabilityStartTime=\"1970-01-01T00:00:00Z\" minimumUpdatePeriod=\"PT1S\"").toByteArray()
        data["separate/live.m3u8"] = data.getValue("separate/master.m3u8").toString(Charsets.UTF_8)
            .replace("video.m3u8", "live-video.m3u8").replace("audio.m3u8", "live-audio.m3u8").toByteArray()
        data["separate/live-video.m3u8"] = data.getValue("separate/video.m3u8").toString(Charsets.UTF_8).replace("#EXT-X-ENDLIST", "").toByteArray()
        data["separate/live-audio.m3u8"] = data.getValue("separate/audio.m3u8").toString(Charsets.UTF_8).replace("#EXT-X-ENDLIST", "").toByteArray()
        thread(isDaemon = true) {
            while (!server.isClosed) try {
                val socket = server.accept()
                pool.execute {
                    socket.use { s ->
                        try {
                            s.soTimeout = 5000
                            val input = s.getInputStream().bufferedReader()
                            val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                            val headers = mutableMapOf<String, String>()
                            while (true) {
                                val line = input.readLine() ?: break
                                if (line.isEmpty()) break
                                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                            }
                            requests += Request(path, headers)
                            val clean = path.substringBefore('?').removePrefix("/")
                            redirects[clean]?.let { target ->
                                s.getOutputStream().apply { write("HTTP/1.1 302 Found\r\nLocation: $target\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
                                return@use
                            }
                            val generated = clean.startsWith("bytes/")
                            val size = if (generated) clean.substringAfter("bytes/").substringBefore('/').toLong() else files[clean]?.length() ?: data[clean]?.size?.toLong() ?: 0L
                            val range = headers["range"]?.takeUnless { clean in ignoreRanges }?.let { Regex("bytes=(\\d+)-(\\d*)").matchEntire(it) }
                            val start = range?.groupValues?.get(1)?.toLong() ?: 0L
                            val end = range?.groupValues?.get(2)?.toLongOrNull()?.coerceAtMost(size - 1) ?: size - 1
                            val browser = path.startsWith("/cookiecheck") || path.startsWith("/page")
                            val authenticated = browser || clean.startsWith("public-video/") || headers["cookie"]?.contains("fixture=source") == true
                            val status = statuses[path]?.let { "$it Fixture" } ?: if (!authenticated) "403 Forbidden" else if (range != null) "206 Partial Content" else "200 OK"
                            val type = types[clean] ?: when { clean.endsWith("m3u8") -> "application/vnd.apple.mpegurl"; clean.endsWith("mpd") -> "application/dash+xml"; browser -> "text/html"; else -> "application/octet-stream" }
                            val html = pages[clean] ?: "<!doctype html><title>fixture</title><img src='/ts/segment000.ts'>".toByteArray()
                            val length = if (!authenticated) 0L else if (browser) html.size.toLong() else (end - start + 1).coerceAtLeast(0)
                            val response = buildString {
                                append("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: $length\r\nETag: \"fixture-v1\"\r\n")
                                append("Set-Cookie: $forbiddenCookie=yes; Path=/\r\nCache-Control: no-store\r\nConnection: close\r\n")
                                if (range != null) append("Content-Range: bytes $start-$end/$size\r\n")
                                append("\r\n")
                            }
                            val output = s.getOutputStream()
                            output.write(response.toByteArray())
                            if (authenticated) {
                                val active = inFlight.incrementAndGet(); peak.updateAndGet { maxOf(it, active) }
                                try {
                                    if (mediaLatencyMs > 0 && (clean.endsWith(".ts") || clean.endsWith(".m4s"))) Thread.sleep(mediaLatencyMs)
                                    if (browser) output.write(html)
                                    else if (generated) {
                                        var at = start
                                        while (at <= end) {
                                            val within = (at % pattern.size).toInt()
                                            val n = minOf((end - at + 1).toInt().coerceAtLeast(0), pattern.size - within)
                                            if (n <= 0) break
                                            output.write(pattern, within, n); at += n
                                            if (throttle) Thread.sleep(throttleMs)
                                        }
                                    } else if (files[clean] != null) {
                                        java.io.RandomAccessFile(files.getValue(clean), "r").use { file ->
                                            file.seek(start)
                                            val buffer = ByteArray(65536)
                                            var remaining = length
                                            while (remaining > 0) { val n = file.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt()); if (n < 0) break; output.write(buffer, 0, n); remaining -= n }
                                        }
                                    } else data[clean]?.let { output.write(it, start.toInt(), length.toInt()) }
                                    output.flush()
                                } finally { inFlight.decrementAndGet() }
                            }
                        } catch (_: Exception) { }
                    }
                }
            } catch (_: Exception) { if (server.isClosed) break }
        }
    }
    fun bytes(path: String) = data.getValue(path)
    fun add(path: String, bytes: ByteArray) { synchronized(data) { data[path] = bytes } }
    fun addPage(path: String, html: String) { pages[path] = html.toByteArray() }
    fun type(path: String, mime: String) { types[path] = mime }
    fun redirect(path: String, destination: String) { redirects[path] = destination }
    fun status(path: String,value: Int) { statuses[path] = value }
    fun addFolder(path: String, folder: java.io.File) {
        folder.walkTopDown().filter { it.isFile }.forEach { files["$path/${it.relativeTo(folder).invariantSeparatorsPath}"] = it }
    }
    fun expected(position: Long, count: Int) = ByteArray(count) { pattern[((position + it) % pattern.size).toInt()] }
    override fun close() { server.close(); pool.shutdownNow() }
}
