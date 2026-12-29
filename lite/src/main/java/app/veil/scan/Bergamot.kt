package app.veil.scan

import android.annotation.SuppressLint
import android.webkit.*
import android.net.Uri
import android.util.Base64
import androidx.webkit.WebMessageCompat
import java.io.InputStream
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.veil.core.Engine
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Disposable inference context. Has no browser tab, storage, filesystem access or network. */
internal class Bergamot {
    private var web:WebView? = null
    private var pending:CompletableDeferred<JSONObject>? = null

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun prepare(route:List<TranslationPacks.Pack>) = withContext(Dispatchers.Main.immediate) {
        check(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
        val ctx = Engine.context
        val view = WebView(ctx)
        web = view
        view.settings.apply {
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptEnabled = true
        }
        val parts = route.flatMap { it.parts }
        val models = JSONArray()
        for (pack in route) {
            val files = JSONObject()
            for (part in pack.parts) files.put(part.type,JSONObject().put("index",parts.indexOf(part)+1).put("raw",part.raw))
            models.put(JSONObject().put("from",pack.code.substringBefore('_')).put("to",pack.code.substringAfter('_')).put("files",files))
        }
        view.webViewClient = object:WebViewClient() {
            override fun onReceivedError(v:WebView,r:WebResourceRequest,e:WebResourceError) {
                if (r.isForMainFrame) pending?.completeExceptionally(IllegalStateException("Local page error ${r.url.scheme} ${e.errorCode}"))
            }
            override fun shouldOverrideUrlLoading(view:WebView,r:WebResourceRequest) = true
            override fun shouldInterceptRequest(view:WebView,r:WebResourceRequest) =
                if (r.isForMainFrame && r.url.scheme == "data") null
                else WebResourceResponse("text/plain","UTF-8",403,"Denied",emptyMap(),null)
            override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                pending?.completeExceptionally(IllegalStateException("Translation unavailable"))
                if (web === view) { web = null; view.destroy() }
                return true
            }
        }
        WebViewCompat.addWebMessageListener(view,"result",setOf("*")) { _,message,origin,top,_ ->
            if (top && origin.toString() == "null" && message.type == androidx.webkit.WebMessageCompat.TYPE_STRING) {
                pending?.complete(runCatching { JSONObject(message.data.orEmpty()) }.getOrElse { JSONObject() })
            }
        }
        val html = withContext(Dispatchers.IO) {
            fun asset(name:String) = ctx.assets.open("translate/$name").bufferedReader().use { it.readText() }
            val js = listOf("fzstd.js","bergamot-translator.js","worker.js").joinToString("\n;\n") { asset(it) }
            val nonce = UUID.randomUUID().toString()
            """<!doctype html><meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'nonce-$nonce' 'wasm-unsafe-eval'; worker-src blob:"><script type="text/plain" id="engine">$js</script><script nonce="$nonce">${asset("host.js")}</script>"""
        }
        val encoded = Base64.encodeToString(html.toByteArray(),Base64.NO_WRAP)
        command("page",10000) { it.loadData(encoded,"text/html","base64") }
        withContext(Dispatchers.IO) {
            ctx.assets.open("translate/bergamot.wasm.zst").use { sendFile(it,it.available()) }
            for (part in parts) part.file.inputStream().use { sendFile(it,part.bytes.toInt()) }
        }
        command { it.evaluateJavascript("initialize($models);void 0",null) }
        Unit
    }
    // Back-pressure keeps large models out of a single IPC message. No HTTP origin
    // can read these bytes, even if the device has a web cache or a service worker.
    private suspend fun sendFile(input:InputStream,size:Int) {
        val binary = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        withContext(Dispatchers.Main) { command { it.evaluateJavascript("allocate($size)",null) } }
        val block = ByteArray(256*1024)
        var remaining = size
        while (remaining > 0) {
            val count = input.read(block,0,minOf(block.size,remaining))
            check(count > 0)
            val bytes = block.copyOf(count)
            val encoded = if (binary) "" else Base64.encodeToString(bytes,Base64.NO_WRAP)
            withContext(Dispatchers.Main) {
                command("data",10000) {
                    if (binary) WebViewCompat.postWebMessage(it,WebMessageCompat(bytes),Uri.EMPTY)
                    else it.evaluateJavascript("append(Uint8Array.from(atob('$encoded'),c=>c.charCodeAt(0)))",null)
                }
            }
            remaining -= count
        }
    }
    private suspend fun command(stage:String="worker",timeout:Long=60000,send:(WebView)->Unit):JSONObject {
        val reply = CompletableDeferred<JSONObject>()
        check(pending == null)
        pending = reply
        try {
            send(checkNotNull(web))
            val data = withTimeoutOrNull(timeout) { reply.await() } ?: error("Translation timeout ($stage)")
            check(data.optBoolean("ok"))
            return data
        } finally { pending = null }
    }
    suspend fun translate(texts:List<String>) = withContext(Dispatchers.Main.immediate) {
        val output = mutableListOf<String>()
        for (part in texts.chunked(10)) {
            val data = command { it.evaluateJavascript("worker.postMessage({texts:${JSONArray(part)}})",null) }
            val entries = data.getJSONArray("texts")
            check(entries.length() == part.size)
            part.forEachIndexed { i,text -> output += entries.getString(i).ifBlank { text } }
        }
        output
    }
    suspend fun close() = withContext(NonCancellable+Dispatchers.Main.immediate) {
        pending?.cancel()
        web?.destroy()
        web = null
    }
}
