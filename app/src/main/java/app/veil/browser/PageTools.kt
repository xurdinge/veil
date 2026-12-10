package app.veil.browser

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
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
    var transitioning by mutableStateOf(false); private set
    var transitionFrame by mutableStateOf<Bitmap?>(null); private set
    var imageOpen by mutableStateOf(false); private set
    var progress by mutableFloatStateOf(0f); private set
    var site by mutableStateOf(""); private set
    var collapsed by mutableStateOf(false); private set
    var scrollY by mutableFloatStateOf(0f); private set
    var zoomPercent by mutableIntStateOf(prefs.pageZoom.coerceIn(50,200)); private set
    var onPageTurn: (() -> Unit)? = null
    var onError: (() -> Unit)? = null
    var onExitReader: (() -> Unit)? = null
    var captureFrame: (((Bitmap?) -> Unit) -> Unit)? = null
    var isForeground: () -> Boolean = { true }
    private var textCallback: ((List<String>,String) -> Unit)? = null
    private var textRequest = 0L
    private var port: WebExtension.Port? = null
    private var followUrl: String? = null
    private var followPort: WebExtension.Port? = null
    private var minutes = 1
    private val main = Handler(Looper.getMainLooper())
    private var owner: GeckoSession? = null
    private var followGeneration = 0L
    private var frameGeneration = 0L
    private var followingStarted = false
    private var pendingNavigation: (() -> Unit)? = null
    private val abandonTransition: Runnable = Runnable {
        if (followUrl != null && !isForeground()) deadline(7000)
        else { cancelContinuation(); active = false; send("exit"); readerExited() }
    }

    fun attach(session: GeckoSession,extension: WebExtension) {
        owner = session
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
                                if (available && followUrl != null && followingStarted && source !== followPort) send("enter")
                            }
                            "follow" -> {
                                val url = msg.optString("url")
                                if (active && runCatching { android.net.Uri.parse(url).scheme in listOf("http","https") }.getOrDefault(false)) {
                                    follow(session,url)
                                }
                            }
                            "reader" -> {
                                val nextActive = msg.optBoolean("active")
                                if (!nextActive && followUrl != null && msg.optString("reason") != "user") return
                                active = nextActive; imageOpen = false; progress = 0f
                                site = msg.optString("site").take(200)
                                minutes = msg.optInt("minutes",1).coerceIn(1,10000)
                                if (active) {
                                    if (followUrl == null) collapsed = false
                                    configure()
                                    if (followUrl != null && followingStarted && source !== followPort && !isForeground()) cancelContinuation()
                                } else { cancelContinuation(); readerExited() }
                            }
                            "painted" -> if (active && followUrl != null && followingStarted && source !== followPort) cancelContinuation()
                            "followRejected" -> navigationRejected()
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
                            "error" -> { cancelContinuation(); active = false; imageOpen = false; readerExited(); onError?.invoke() }
                        }
                    }
                    override fun onDisconnect(source: WebExtension.Port) {
                        if (port === source) { port = null; if (followUrl == null) reset() }
                    }
                })
                configure()
            }
        },"veilPageTools")
    }
    private fun readerExited() { textCallback = null; textRequest++; onExitReader?.invoke() }
    private fun follow(session: GeckoSession,url: String) {
        val generation = ++followGeneration
        val frameEpoch = frameGeneration
        followUrl = url.substringBefore('#'); followPort = port
        followingStarted = false; main.removeCallbacks(abandonTransition)
        readerExited()
        var started = false
        fun navigate(bitmap: Bitmap?) {
            if (started || generation != followGeneration || followUrl == null || !session.isOpen) { bitmap?.recycle(); return }
            started = true
            transitionFrame = bitmap.takeIf { frameEpoch == frameGeneration }
            if (frameEpoch != frameGeneration) bitmap?.recycle()
            transitioning = true
            deadline(30000)
            pendingNavigation = {
                if (generation == followGeneration && session.isOpen) {
                    // Let the document navigate so its referrer policy and link context remain intact.
                    if (port != null && port === followPort) send("navigate",JSONObject().put("url",url))
                    else session.loadUri(url)
                }
            }
            // A hidden tab has no UI commit; navigation still proceeds without retaining a frame.
            main.postDelayed({ if (generation == followGeneration) transitionShown() },120)
        }
        // A cold compositor can take longer than a frame; unavailable captures must not block navigation.
        main.postDelayed({ navigate(null) },1000)
        captureFrame?.invoke { bitmap -> navigate(bitmap) } ?: navigate(null)
    }
    private fun deadline(milliseconds: Long) { main.removeCallbacks(abandonTransition); main.postDelayed(abandonTransition,milliseconds) }
    fun transitionShown() { val navigate = pendingNavigation; pendingNavigation = null; navigate?.invoke() }
    private fun cancelContinuation() {
        followGeneration++; followUrl = null; followPort = null; transitioning = false; followingStarted = false
        pendingNavigation = null
        main.removeCallbacks(abandonTransition); dropTransitionFrame()
    }
    /** A foreground display frame only; never retained after leaving this tab or the app. */
    fun dropTransitionFrame() { frameGeneration++; transitionFrame = null }
    fun navigationRequested(url: String,redirect: Boolean) {
        if (followUrl == null) return
        if (redirect || followUrl?.startsWith("http://") == true && url.substringBefore('#') == followUrl?.replaceFirst("http://","https://")) followUrl = url.substringBefore('#')
        else if (url.substringBefore('#') != followUrl) { cancelContinuation(); active = false; readerExited() }
    }
    fun navigationRejected() { if (followUrl != null) cancelContinuation() }
    fun documentLoaded(success: Boolean) {
        if (followUrl == null || !followingStarted) return
        if (success) deadline(7000) else { cancelContinuation(); active = false; readerExited() }
    }
    fun reset(url: String? = null) {
        if (followUrl != null) {
            followingStarted = true
            available = false; imageOpen = false; readerExited()
            return
        }
        available = false; active = false; imageOpen = false; progress = 0f; collapsed = false; scrollY = 0f; readerExited()
    }
    fun leaveForNavigation() { if (followUrl != null) exit() }
    fun requestText(cb: (List<String>,String) -> Unit) { if (!active || followUrl != null) return; textCallback = cb; send("extractText",JSONObject().put("request",++textRequest)) }
    fun toggle() { if (active) exit() else if (available) send("enter") else onError?.invoke() }
    fun exit() { val wasFollowing = followUrl != null; cancelContinuation(); readerExited(); if (active) send("exit"); if (wasFollowing) active = false }
    fun back() {
        if (followUrl != null) {
            val navigating = followingStarted
            cancelContinuation()
            if (navigating) { active = false; readerExited(); owner?.goBack() }
        }
        else if (imageOpen) send("closeImage") else exit()
    }
    fun expandChrome() { collapsed = false }
    fun setZoom(percent: Int) { zoomPercent = percent.coerceIn(50,200); configure() }
    fun page(direction: Int): Boolean = if (followUrl != null) true else if (port == null) false else { send("page",JSONObject().put("direction",direction.coerceIn(-1,1))); true }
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
    fun close() { cancelContinuation(); val old = port; port = null; runCatching { old?.disconnect() }; reset(); owner = null }
}
