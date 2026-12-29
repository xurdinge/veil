package app.veil.browser

import android.content.Context
import android.graphics.*
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import app.veil.core.Engine
import org.json.JSONObject
import java.io.InputStream

class IncomingResponse(val uri: String,val headers: Map<String,String>,val body: InputStream?,val statusCode: Int = 200,
    private val timeout: ((Long)->Unit)? = null) {
    fun setReadTimeoutMillis(value: Long) { timeout?.invoke(value) }
}
object DateKind { const val DATE=1; const val TIME=2; const val DATETIME_LOCAL=3; const val MONTH=4 }
object DocumentExtension
interface DocumentListener { fun onConnect(port: DocumentPort) }
interface PortListener {
    fun onPortMessage(message: Any,port: DocumentPort)
    fun onDisconnect(port: DocumentPort)
}
class DocumentPort(top: Boolean,private val send: (JSONObject)->Unit) {
    class Sender(val isTopLevel: Boolean)
    val sender = Sender(top)
    private var delegate: PortListener? = null
    private var closed = false
    fun setDelegate(value: PortListener) { delegate = value }
    fun postMessage(message: JSONObject) { if (!closed) send(message) }
    fun receive(message: JSONObject) { if (!closed) delegate?.onPortMessage(message,this) }
    fun disconnect() {
        if (closed) return
        closed = true
        delegate?.onDisconnect(this)
        delegate = null
    }
}

class WebSession(val view: WebView, val restricted: Boolean) {
    val webExtensionController = DocumentController()
    var isOpen = true
        private set
    var onExit: (() -> Unit)? = null
    @Volatile var page = ""
        internal set
    val finder = Finder(view)
    fun loadUri(url: String) {
        if (!isOpen || restricted) return
        val uri = android.net.Uri.parse(url)
        if (uri.scheme !in listOf("https","http") || uri.host.isNullOrEmpty()) return
        page = if (Engine.strict && uri.scheme == "http") "https"+url.drop(4) else url
        view.loadUrl(page)
    }
    fun reload() { if (isOpen) view.reload() }
    fun stop() = view.stopLoading()
    fun goBack() = view.goBack()
    fun goForward() = view.goForward()
    fun exitFullScreen() = onExit?.invoke()
    fun setActive(active: Boolean) { if (active) view.onResume() else view.onPause() }
    fun pause() = view.evaluateJavascript("document.querySelectorAll('video,audio').forEach(e=>e.pause())",null)
    fun play() = view.evaluateJavascript("document.querySelector('video,audio')?.play()",null)
    fun close() {
        isOpen = false
        webExtensionController.clear()
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        Engine.release(view)
        view.destroy()
    }
    companion object {
        const val FINDER_DISPLAY_HIGHLIGHT_ALL = 1
        const val FINDER_FIND_FORWARD = 1
        const val FINDER_FIND_BACKWARDS = 2
    }
}
class Finder(private val view: WebView) {
    data class Match(val current: Int,val total: Int)
    var displayFlags = 0
    fun clear() { view.setFindListener(null); view.clearMatches() }
    fun find(text: String?,flags: Int) = SearchResult { callback ->
        view.setFindListener { index,count,done -> if (done) callback(Match(if (count == 0) 0 else index+1,count)) }
        if (text == null) view.findNext(flags == WebSession.FINDER_FIND_FORWARD) else view.findAllAsync(text)
    }
    class SearchResult(val start: ((Match?)->Unit)->Unit) { fun accept(reply:(Match?)->Unit) = start(reply) }
}

class WebSurface(context: Context): FrameLayout(context) {
    var session: WebSession? = null
        private set
    private var autofill = false
    fun allowSystemAutofill(enabled: Boolean) {
        autofill = enabled
        importantForAutofill = if (enabled) IMPORTANT_FOR_AUTOFILL_AUTO else IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }
    fun releaseSession() { removeAllViews(); session = null }
    fun setSession(value: WebSession) {
        session = value
        (value.view.parent as? ViewGroup)?.removeView(value.view)
        addView(value.view, LayoutParams(-1,-1))
    }
    fun coverUntilFirstPaint(color: Int) = setBackgroundColor(color)
    fun setInkDisplay(contrast: Boolean,binary: Boolean) {
        if (!contrast && !binary) { setLayerType(LAYER_TYPE_NONE,null); return }
        val matrix = ColorMatrix().apply { setSaturation(0f) }
        val gain = if (binary) 256f else 1.4f
        val offset = 128f*(1-gain)
        matrix.postConcat(ColorMatrix(floatArrayOf(gain,0f,0f,0f,offset,0f,gain,0f,0f,offset,0f,0f,gain,0f,offset,0f,0f,0f,1f,0f)))
        setLayerType(LAYER_TYPE_HARDWARE,Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
    }
    fun capturePixels() = Frame(this)
    class Frame(private val view: View) {
        fun accept(success:(Bitmap?)->Unit, failed:(Throwable)->Unit) {
            runCatching {
                require(view.width > 0 && view.height > 0)
                Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }.fold(success,failed)
        }
    }
}

const val SYSTEM_WEBVIEW = true
