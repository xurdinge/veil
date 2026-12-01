package app.veil.download

import app.veil.R
import app.veil.core.tr
import app.veil.core.Engine
import app.veil.core.Prefs
import android.annotation.SuppressLint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.Closeable
import java.io.InputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class DownloadFailure(message: String, val status: Int = 0, val drm: Boolean = false) : Exception(message)

/** Anonymous Gecko channels never read a cookie jar or accept Set-Cookie into one. */
class Fetcher(private val prefs: Prefs) {
    private val open = ConcurrentHashMap<String, MutableSet<Response>>()
    class Response(val response: WebResponse, val body: InputStream) : Closeable {
        val status get() = response.statusCode
        fun header(name: String): String? = response.headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun close() { runCatching { body.close() } }
    }

    // Gecko documents these as combinable flags but its Java IntDef omits flag=true.
    @SuppressLint("WrongConstant")
    suspend fun get(owner: String, url: String, headers: Map<String, String>, start: Long? = null,
        end: Long? = null, validator: String = ""): Response {
        var current = url
        var captured = headers
        repeat(10) {
            val uri = URI(current)
            require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true))
            if (prefs.httpsStrict && uri.scheme.equals("http", true)) current = "https" + current.substring(4)
            // A timeout is a failed attempt, not a cancellation: the caller retries and then reports it.
            val reply = withTimeoutOrNull(30_000) { withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<WebResponse> { continuation ->
                    val request = WebRequest.Builder(current).cacheMode(WebRequest.CACHE_MODE_NO_STORE)
                    // Gecko overwrites a raw Referer header. Use its dedicated channel property.
                    captured.entries.firstOrNull { it.key.equals("referer", true) }?.value?.takeIf { !it.contains('\r') && !it.contains('\n') }?.let { request.referrer(it) }
                    captured.forEach { (key, value) ->
                        if (key.lowercase() !in OMIT && !key.contains('\r') && !key.contains('\n') && !value.contains('\r') && !value.contains('\n')) request.header(key, value)
                    }
                    request.header("Accept-Encoding", "identity")
                    if (start != null) request.header("Range", "bytes=$start-${end ?: ""}")
                    if (validator.isNotEmpty()) request.header("If-Range", validator)
                    GeckoWebExecutor(Engine.runtime).fetch(request.build(), GeckoWebExecutor.FETCH_FLAGS_ANONYMOUS or
                        GeckoWebExecutor.FETCH_FLAGS_NO_REDIRECTS or GeckoWebExecutor.FETCH_FLAGS_PRIVATE).accept({ response ->
                        if (continuation.isActive && response != null) continuation.resume(response)
                        else runCatching { response?.body?.close() }
                    }, { error -> if (continuation.isActive) continuation.resumeWithException(error ?: DownloadFailure(tr(R.string.ui_connection_failed))) })
                }
            } } ?: throw DownloadFailure(tr(R.string.ui_connection_timed_out))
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
        private val OMIT = setOf("host", "connection", "content-length", "transfer-encoding", "range", "if-range", "accept-encoding", "proxy-connection", "referer")
        private val CREDENTIALS = setOf("cookie", "authorization", "proxy-authorization")
        fun sameOrigin(a: String, b: String): Boolean = runCatching {
            val x = URI(a); val y = URI(b)
            x.scheme.equals(y.scheme, true) && x.host.equals(y.host, true) && x.port == y.port
        }.getOrDefault(false)
    }
}
