package app.veil.download.links

import android.webkit.*
import app.veil.browser.WebSession
import app.veil.core.Engine
import kotlinx.coroutines.*
import org.json.JSONArray
import kotlin.coroutines.resume

object SharePage {
    suspend fun douyin(address:String,private:Boolean,existing:WebSession?=null):List<LinkMedia> = withContext(Dispatchers.Main) {
        if (DownloadLink.platform(address) != SharePlatform.DOUYIN) throw LinkFailure(LinkError.INVALID)
        val own = existing == null
        val web = existing?.view ?: WebView(Engine.context)
        try {
            if (own) {
                if (!Engine.assign(web,"share-"+java.util.UUID.randomUUID())) throw LinkFailure(LinkError.UNSUPPORTED)
                web.settings.apply {
                    allowFileAccess = false; allowContentAccess = false
                    javaScriptEnabled = true; domStorageEnabled = true; userAgentString = ShareResolver.MOBILE_UA
                }
                web.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest) =
                        r.isForMainFrame && DownloadLink.platform(r.url.toString()) != SharePlatform.DOUYIN
                }
                web.loadUrl(address)
            }
            withTimeoutOrNull(20000) {
                while (isActive) {
                    if (own) delay(450)
                    val url = web.url.orEmpty()
                    if (DownloadLink.platform(url) == SharePlatform.DOUYIN &&
                        (ShareMedia.douyinId(address) == null || ShareMedia.douyinId(address) == ShareMedia.douyinId(url))) {
                        val html = web.evaluate("document.documentElement?.outerHTML.slice(0,4000000)")
                        val items = withContext(Dispatchers.Default) {
                            ShareMedia.documents(html).flatMap { ShareMedia.douyin(it,url,private) }.distinctBy { it.resource.url }
                        }
                        if (items.isNotEmpty()) return@withTimeoutOrNull items
                    }
                    if (!own) break
                }
                null
            } ?: throw LinkFailure(LinkError.NO_MEDIA)
        } finally {
            if (own) { Engine.release(web); web.destroy() }
        }
    }
}

internal suspend fun WebView.evaluate(script:String):String = suspendCancellableCoroutine { c ->
    evaluateJavascript(script) { raw ->
        if (c.isActive) c.resume(runCatching { JSONArray("[$raw]").optString(0) }.getOrDefault(""))
    }
}
