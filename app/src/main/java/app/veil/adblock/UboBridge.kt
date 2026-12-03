package app.veil.adblock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension

/** Background-only port. Never evaluates JavaScript in a tab or exposes a website message handler. */
object UboBridge {
    class Failure(val code: String) : Exception(code)
    private var port: WebExtension.Port? = null
    private var nextId = 1
    private val pending = mutableMapOf<Int,(Result<JSONObject>) -> Unit>()
    private val changes = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
    val events = changes.asSharedFlow()
    var connected by mutableStateOf(false)
        private set
    fun attach(extension: WebExtension) {
        extension.setMessageDelegate(object : WebExtension.MessageDelegate {
            override fun onConnect(value: WebExtension.Port) {
                port = value; connected = true
                value.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any,port: WebExtension.Port) {
                        if (this@UboBridge.port !== port) return
                        val reply = message as? JSONObject ?: return
                        if (reply.has("event")) { changes.tryEmit(reply); return }
                        val callback = pending.remove(reply.optInt("id")) ?: return
                        callback(if (reply.optBoolean("ok")) Result.success(reply.optJSONObject("data") ?: JSONObject())
                            else Result.failure(Failure(reply.optString("code","operation"))))
                    }
                    override fun onDisconnect(port: WebExtension.Port) {
                        if (this@UboBridge.port === port) {
                            this@UboBridge.port = null; connected = false
                            val callbacks = pending.values.toList(); pending.clear()
                            callbacks.forEach { it(Result.failure(Failure("disconnected"))) }
                        }
                    }
                })
            }
        },"veil_ubo")
    }
    suspend fun command(name: String,arguments: JSONObject = JSONObject()): JSONObject = withContext(Dispatchers.Main.immediate) {
        withTimeoutOrNull<JSONObject>(90000) {
            suspendCancellableCoroutine { continuation ->
                val connection = port
                if (connection == null) { continuation.resumeWith(Result.failure(Failure("disconnected"))); return@suspendCancellableCoroutine }
                val id = nextId++
                pending[id] = { if (continuation.isActive) continuation.resumeWith(it) }
                continuation.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { pending.remove(id) } }
                try { connection.postMessage(arguments.put("id",id).put("command",name)) }
                catch (_: Exception) { pending.remove(id); continuation.resumeWith(Result.failure(Failure("disconnected"))) }
            }
        } ?: throw Failure("timeout")
    }
}
