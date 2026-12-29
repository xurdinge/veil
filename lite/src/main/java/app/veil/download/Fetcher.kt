package app.veil.download

import app.veil.R
import app.veil.core.tr
import app.veil.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.veil.browser.IncomingResponse
import java.net.HttpURLConnection
import java.io.Closeable
import java.io.InputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

class DownloadFailure(message: String, val status: Int = 0, val drm: Boolean = false) : Exception(message)

/** HTTP transfers never populate the WebView cookie store. */
class Fetcher(private val prefs: Prefs) {
    private val open = ConcurrentHashMap<String, MutableSet<Response>>()
    class Response(val response: IncomingResponse, val body: InputStream) : Closeable {
        val status get() = response.statusCode
        fun header(name: String): String? = response.headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun close() { runCatching { body.close() } }
    }

    suspend fun get(owner: String, url: String, headers: Map<String, String>, start: Long? = null,
        end: Long? = null, validator: String = ""): Response {
        var current = url
        var captured = headers
        repeat(10) {
            val uri = URI(current)
            require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true))
            if (prefs.httpsStrict && uri.scheme.equals("http", true)) current = "https" + current.substring(4)
            val reply = withContext(Dispatchers.IO) {
                val connection = URI(current).toURL().openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 20000
                    connection.readTimeout = 30000
                    connection.useCaches = false
                    captured.forEach { (name,value) ->
                        if (name.lowercase() !in OMIT && (name+value).none { it == '\r' || it == '\n' }) connection.setRequestProperty(name,value)
                    }
                    connection.setRequestProperty("Accept-Encoding","identity")
                    if (start != null) connection.setRequestProperty("Range","bytes=$start-${end ?: ""}")
                    if (validator.isNotEmpty()) connection.setRequestProperty("If-Range",validator)
                    val status = connection.responseCode
                    val fields = connection.headerFields.entries.filter { it.key != null }.associate { it.key to it.value.first() }
                    val body = if (status in 200..299) object : java.io.FilterInputStream(connection.inputStream) {
                        override fun close() { try { super.close() } finally { connection.disconnect() } }
                    } else null
                    if (body == null) connection.disconnect()
                    IncomingResponse(current,fields,body,status) { connection.readTimeout = it.toInt() }
                } catch (e: Throwable) { connection.disconnect(); throw e }
            }
            val response = Response(reply, reply.body ?: java.io.ByteArrayInputStream(byteArrayOf()))
            if (app.veil.BuildConfig.DEBUG) android.util.Log.d("VeilMedia", "response=${response.status} range=${start != null} origin=${uri.scheme}://${uri.host}")
            if (response.status in listOf(301, 302, 303, 307, 308)) {
                val location = response.header("Location") ?: throw DownloadFailure(tr(R.string.ui_redirect_failed))
                response.close()
                val next = URI(current).resolve(location).toString()
                if (!sameOrigin(current, next)) captured = captured.filterKeys { it.lowercase() !in CREDENTIALS }
                current = next
            } else {
                if (response.status !in 200..299) {
                    response.close()
                    throw DownloadFailure(if (response.status in listOf(401, 403, 404, 410)) tr(R.string.ui_the_link_expired_return_to_the_page_and_scan_again ,(response.status).toString()) else tr(R.string.ui_request_failed ,(response.status).toString()),response.status)
                }
                open.computeIfAbsent(owner) { ConcurrentHashMap.newKeySet() }.add(response)
                return response
            }
        }
        throw DownloadFailure(tr(R.string.ui_too_many_redirects))
    }

    suspend fun text(owner: String, url: String, headers: Map<String, String>): String = bytes(owner, url, headers, 4 * 1024 * 1024).toString(Charsets.UTF_8)
    data class Document(val url: String, val text: String)
    suspend fun document(owner: String, url: String, headers: Map<String, String>): Document = withContext(Dispatchers.IO) {
        val response = get(owner, url, headers)
        try {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) { val n = response.body.read(buffer); if (n < 0) break; if (output.size() + n > 4 * 1024 * 1024) throw DownloadFailure(tr(R.string.ui_resource_is_too_large)); output.write(buffer, 0, n) }
            Document(response.response.uri, output.toString("UTF-8"))
        } finally { release(owner, response) }
    }
    suspend fun bytes(owner: String, url: String, headers: Map<String, String>, limit: Int): ByteArray = withContext(Dispatchers.IO) {
        val response = get(owner, url, headers)
        try {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) { val n = response.body.read(buffer); if (n < 0) break; if (output.size() + n > limit) throw DownloadFailure(tr(R.string.ui_resource_is_too_large)); output.write(buffer, 0, n) }
            output.toByteArray()
        } finally { release(owner, response) }
    }
    fun release(owner: String, response: Response) { response.close(); open[owner]?.remove(response) }
    fun cancel(owner: String) { open.remove(owner)?.forEach { it.close() } }
    companion object {
        private val OMIT = setOf("host", "connection", "content-length", "transfer-encoding", "range", "if-range", "accept-encoding", "proxy-connection")
        private val CREDENTIALS = setOf("cookie", "authorization", "proxy-authorization")
        fun sameOrigin(a: String, b: String): Boolean = runCatching {
            val x = URI(a); val y = URI(b)
            x.scheme.equals(y.scheme, true) && x.host.equals(y.host, true) && x.port == y.port
        }.getOrDefault(false)
    }
}
