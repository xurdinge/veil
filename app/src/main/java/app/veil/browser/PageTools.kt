package app.veil.browser

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.*
import app.veil.R
import app.veil.core.*
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** One document port per tab. Text crosses to native memory only for requested offline speech. */
class PageTools(private val context: Context,private val prefs: Prefs) {
    var available by mutableStateOf(false); private set
    var active by mutableStateOf(false); private set
    var imageOpen by mutableStateOf(false); private set
    var progress by mutableFloatStateOf(0f); private set
    var site by mutableStateOf(""); private set
    var collapsed by mutableStateOf(false); private set
    var scrollY by mutableFloatStateOf(0f); private set
    var zoomPercent by mutableIntStateOf(prefs.pageZoom.coerceIn(50,200)); private set
    var onPageTurn: (() -> Unit)? = null
    var onError: (() -> Unit)? = null
    var onExitReader: (() -> Unit)? = null
    private var textCallback: ((List<String>,String) -> Unit)? = null
    private var textRequest = 0L
    private var port: WebExtension.Port? = null
    private var followUrl: String? = null
    private var followPort: WebExtension.Port? = null
    private var minutes = 1

    fun attach(session: GeckoSession,extension: WebExtension) {
        session.webExtensionController.setMessageDelegate(extension,object : WebExtension.MessageDelegate {
            override fun onConnect(connected: WebExtension.Port) {
                if (!connected.sender.isTopLevel) { connected.disconnect(); return }
                port = connected
                connected.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any,source: WebExtension.Port) {
                        if (source !== port) return
                        val msg = message as? JSONObject ?: return
                        when (msg.optString("type")) {
                            "available" -> {
                                available = msg.optBoolean("value")
                                if (available && followUrl != null && source !== followPort) { followUrl = null; followPort = null; send("enter") }
                            }
                            "follow" -> {
                                val url = msg.optString("url")
                                if (active && runCatching { android.net.Uri.parse(url).scheme in listOf("http","https") }.getOrDefault(false)) {
                                    followUrl = url.substringBefore('#'); followPort = source
                                }
                            }
                            "reader" -> {
                                active = msg.optBoolean("active"); imageOpen = false; progress = 0f
                                site = msg.optString("site").take(200)
                                minutes = msg.optInt("minutes",1).coerceIn(1,10000)
                                if (active) { collapsed = false; configure() } else readerExited()
                            }
                            "text" -> {
                                if (msg.optLong("request") != textRequest || !active) return
                                val arr = msg.optJSONArray("chunks")
                                val list = if (arr == null) emptyList() else List(arr.length()) { arr.optString(it) }
                                textCallback?.invoke(list,msg.optString("language"))
                                textCallback = null
                            }
                            "progress" -> progress = msg.optDouble("value",0.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0f,1f) ?: 0f
                            "image" -> imageOpen = msg.optBoolean("open")
                            "turned" -> onPageTurn?.invoke()
                            "scroll" -> {
                                val y = msg.optDouble("y",0.0).toFloat()
                                if (y.isFinite()) {
                                    if (y < 40 || y < scrollY-8) collapsed = false else if (y > 100 && y > scrollY+8) collapsed = true
                                    scrollY = y
                                }
                            }
                            "error" -> { active = false; imageOpen = false; readerExited(); onError?.invoke() }
                        }
                    }
                    override fun onDisconnect(source: WebExtension.Port) { if (port === source) { port = null; reset() } }
                })
                configure()
            }
        },"veilPageTools")
    }
    private fun readerExited() { textCallback = null; textRequest++; onExitReader?.invoke() }
    fun reset(url: String? = null) {
        if (url != null && url.substringBefore('#') != followUrl) { followUrl = null; followPort = null }
        available = false; active = false; imageOpen = false; progress = 0f; collapsed = false; scrollY = 0f; readerExited()
    }
    fun requestText(cb: (List<String>,String) -> Unit) { if (!active) return; textCallback = cb; send("extractText",JSONObject().put("request",++textRequest)) }
    fun toggle() { if (active) exit() else if (available) send("enter") else onError?.invoke() }
    fun exit() { followUrl = null; followPort = null; readerExited(); if (active) send("exit") }
    fun back() { if (imageOpen) send("closeImage") else exit() }
    fun expandChrome() { collapsed = false }
    fun setZoom(percent: Int) { zoomPercent = percent.coerceIn(50,200); configure() }
    fun page(direction: Int): Boolean = if (port == null) false else { send("page",JSONObject().put("direction",direction.coerceIn(-1,1))); true }
    private fun send(type: String,value: JSONObject = JSONObject()) { port?.let { runCatching { it.postMessage(value.put("type",type)) } } }
    fun configure() {
        val dark = prefs.theme == 2 || prefs.theme == 0 && context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val labels = JSONObject().put("previous",tr(R.string.reader_previous)).put("next",tr(R.string.reader_next))
            .put("image",tr(R.string.reader_image))
            .put("closeImage",tr(R.string.reader_close_image)).put("minutes",trQuantity(R.plurals.reader_minutes,minutes,minutes))
        send("config",JSONObject().put("dark",dark).put("eink",prefs.eink).put("glass",prefs.interfaceStyle == 1 && !prefs.eink).put("edgePaging",prefs.eink && prefs.einkPaging == 2)
            .put("size",prefs.readerFontSize.coerceIn(0,6)).put("line",prefs.readerLineHeight.coerceIn(0,2))
            .put("width",prefs.readerWidth.coerceIn(0,2)).put("font",prefs.readerFont.coerceIn(0,2))
            .put("justify",prefs.readerJustify).put("palette",prefs.readerPalette.coerceIn(0,4))
            .put("images",prefs.readerImages).put("paging",if (prefs.readerPaging < 0) prefs.eink else prefs.readerPaging == 1)
            .put("zoom",zoomPercent)
            .put("labels",labels))
    }
    fun close() { followUrl = null; followPort = null; val old = port; port = null; runCatching { old?.disconnect() }; reset() }
}
