package app.veil.browser

import android.content.Intent
import android.os.SystemClock
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.core.Engine
import app.veil.core.DnsPolicy
import app.veil.core.CookieMode
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.ProfilerController
import java.io.File

/** Opt-in live-site diagnostics. Never runs against the user's device or in offline regressions. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
class SiteLoadProbeTest {
    internal val snapshot = """JSON.stringify({url:location.origin+location.pathname,ready:document.readyState,bodyChars:document.body?.innerText.length,
        nav:performance.getEntriesByType('navigation')[0]?.toJSON(),paint:performance.getEntriesByType('paint').map(p=>p.toJSON()),
        imageCounts:(()=>{const all=[...document.images],visible=all.filter(i=>{const r=i.getBoundingClientRect();return r.width>0&&r.height>0&&r.bottom>0&&r.top<innerHeight});return {all:all.length,loaded:all.filter(i=>i.complete&&i.naturalWidth>0).length,visible:visible.length,visibleLoaded:visible.filter(i=>i.complete&&i.naturalWidth>0).length,visibleComplete:visible.filter(i=>i.complete).length,pending:visible.filter(i=>!i.complete).map(i=>{try{const u=new URL(i.currentSrc||i.src);return u.origin+u.pathname}catch(_){return 'unknown'}})}})(),
        images:[...document.images].slice(0,100).map(i=>({loaded:i.complete&&i.naturalWidth>0,width:i.naturalWidth,height:i.naturalHeight,visible:i.getBoundingClientRect().bottom>0&&i.getBoundingClientRect().top<innerHeight})),
        resources:performance.getEntriesByType('resource').map(p=>({url:new URL(p.name,location.href).origin+new URL(p.name,location.href).pathname,start:p.startTime,ms:p.duration,responseStart:p.responseStart,responseEnd:p.responseEnd,type:p.initiatorType}))})"""

    @Test fun geckoPageTiming() = runBlocking<Unit> {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("probe_url") ?: return@runBlocking
        val activityStart = SystemClock.elapsedRealtime()
        assertTrue("UI automation belongs on an emulator",android.os.Build.MODEL.contains("sdk",true))
        val activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val app = (activity.application as VeilApp).state
        val saved = withContext(Dispatchers.Main) { listOf(app.prefs.doh,app.prefs.adblock,app.prefs.sniffEnabled,app.prefs.autoClear,app.prefs.browserIdentity,app.prefs.cookieMode,app.prefs.sniffDepth) }
        val report = JSONObject().put("url",url).put("engine","gecko").put("activityMs",SystemClock.elapsedRealtime()-activityStart)
        val overrides = args.getString("probe_prefs")?.let(::JSONObject)
        var observedSession: GeckoSession? = null
        var policyProbe: NetworkPolicyProbe? = null
        try {
            withContext(Dispatchers.Main) {
                app.prefs.autoClear = false; app.browser.closeAll()
                args.getString("probe_doh")?.toIntOrNull()?.let { app.prefs.doh = it; Engine.applyDoh(it) }
                args.getString("probe_adblock")?.let { app.prefs.adblock = it == "true"; Engine.setAdblock(app.prefs.adblock) }
                args.getString("probe_sniff")?.let { app.prefs.sniffEnabled = it == "true" }
                args.getString("probe_depth")?.toIntOrNull()?.let { app.prefs.sniffDepth = it }
                Engine.updateSniffDepth(app.prefs)
                args.getString("probe_agent")?.let { app.prefs.browserIdentity = AgentChoice(it).json().toString() }
                args.getString("probe_cookies")?.let { app.prefs.cookieMode=CookieMode.valueOf(it) }
                report.put("doh",app.prefs.doh).put("adblock",app.prefs.adblock).put("sniff",app.prefs.sniffEnabled).put("depth",app.prefs.sniffDepth).put("cookies",app.prefs.cookieMode.name)
                app.settingsOpen=false; app.menuOpen=false; app.editing=false
            }
            withTimeout(15000) { while (Engine.helper == null) delay(50) }
            withContext(Dispatchers.Main) { DnsPolicy.ready().awaitValue() }
            run {
                val incremental=args.getString("probe_incremental")
                policyProbe=NetworkPolicyProbe.install(Engine.runtime,incremental?.let{it=="true"},args.getString("probe_trace")=="true")
                report.put("incrementalOverride",incremental)
            }
            if (args.getString("probe_reset_network") == "true") withContext(Dispatchers.Main) {
                for (name in listOf("network.http.http2.enabled","network.http.http3.enable","network.dns.disableIPv6","network.dns.echconfig.enabled"))
                    GeckoPreferenceController.clearGeckoUserPref(name).awaitValue()
            }
            withContext(Dispatchers.Main) {
                val names=listOf("network.trr.request_timeout_ms","network.trr.mode","network.trr.uri","dom.serviceWorkers.privateBrowsing.enabled","network.dns.native_https_query","network.dns.native_https_timeout_android","network.dns.echconfig.enabled","network.http.http3.enable","network.http.http2.enabled","network.http.http3.backup_timer_delay","network.http.fast-fallback-to-IPv4","network.dns.echconfig.fallback_to_origin_when_all_failed",
                    "network.http.happy_eyeballs_enabled","network.http.happy_eyeballs_upgrade_enabled","network.http.happy_eyeballs_connection_attempt_delay","network.http.happy_eyeballs_resolution_delay","network.http.happy_eyeballs_retry_without_trr","network.http.connection-retry-timeout","network.http.http3.inner_fallback_delay","network.http.http3.fallback_to_h2_on_error","network.http.http3.fallback_to_h2_on_protocol_error","network.dns.httpssvc.http3_fast_fallback_timeout")
                val values=JSONObject()
                val defaults=JSONObject()
                GeckoPreferenceController.getGeckoPrefs(names).awaitValue().forEach { values.put(it.pref,it.value); defaults.put(it.pref,it.defaultValue) }
                report.put("geckoPrefs",values)
                report.put("geckoDefaults",defaults)
                if (args.getString("probe_logging") == "true") {
                    for (name in listOf("logging.nsSocketTransport","logging.nsHostResolver","logging.pipnss"))
                        GeckoPreferenceController.setGeckoPref(name,5,GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                }
            }
            if (overrides != null) withContext(Dispatchers.Main) {
                for (name in overrides.keys()) when (val value = overrides.get(name)) {
                    is Boolean -> GeckoPreferenceController.setGeckoPref(name,value,GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                    is Int -> GeckoPreferenceController.setGeckoPref(name,value,GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                    is String -> GeckoPreferenceController.setGeckoPref(name,value,GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                }
                report.put("overrides",overrides)
            }
            if (args.getString("probe_profile") == "true") withContext(Dispatchers.Main) {
                ProfilerController.startProfiler(arrayOf("GeckoMain","Socket Thread","TRR Background","DNS Resolver"),arrayOf("js","stackwalk"))
            }
            args.getString("probe_pref")?.let { name ->
                withContext(Dispatchers.Main) {
                    val value=args.getString("probe_pref_value").orEmpty()
                    if (value.toIntOrNull() != null) GeckoPreferenceController.setGeckoPref(name,value.toInt(),GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                    else GeckoPreferenceController.setGeckoPref(name,value == "true",GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                }
                report.put("pref",name).put("prefValue",args.getString("probe_pref_value"))
            }
            delay(800)
            var painted = false
            var page: JSONObject? = null
            val started = SystemClock.elapsedRealtime()
            val events=JSONArray();report.put("events",events)
            val tab = withContext(Dispatchers.Main) {
                app.browser.newTab().also { tab ->
                    observedSession=tab.session
                    policyProbe!!.observe(tab.session){page=it}
                    val progress = tab.session.progressDelegate!!
                    val content = tab.session.contentDelegate!!
                    val navigation = tab.session.navigationDelegate!!
                    tab.session.progressDelegate = object : GeckoSession.ProgressDelegate by progress {
                        override fun onPageStart(session: GeckoSession,url: String) {
                            events.put(JSONObject().put("event","start").put("url",url).put("ms",SystemClock.elapsedRealtime()-started))
                            report.put("pageStartMs",SystemClock.elapsedRealtime()-started)
                            progress.onPageStart(session,url)
                        }
                        override fun onPageStop(session: GeckoSession,success: Boolean) {
                            events.put(JSONObject().put("event","stop").put("success",success).put("ms",SystemClock.elapsedRealtime()-started))
                            report.put("stopMs",SystemClock.elapsedRealtime()-started).put("success",success)
                            progress.onPageStop(session,success)
                        }
                    }
                    tab.session.navigationDelegate = object : GeckoSession.NavigationDelegate by navigation {
                        override fun onLoadError(session: GeckoSession,uri: String?,error: WebRequestError): GeckoResult<String>? {
                            report.put("errorCode",error.code).put("errorCategory",error.category)
                            return navigation.onLoadError(session,uri,error)
                        }
                    }
                    tab.session.contentDelegate = object : GeckoSession.ContentDelegate by content {
                        override fun onFirstContentfulPaint(session: GeckoSession) {
                            if (!painted) report.put("paintMs",SystemClock.elapsedRealtime()-started)
                            painted = true; content.onFirstContentfulPaint(session)
                        }
                        override fun onTitleChange(session: GeckoSession,title: String?) {
                            if (title?.startsWith("VEIL_SITE_PROBE:") == true) page = JSONObject(title.removePrefix("VEIL_SITE_PROBE:"))
                            else content.onTitleChange(session,title)
                        }
                    }
                    if (args.getString("probe_submit") == "true") app.submit(url) else app.browser.open(url)
                }
            }
            // A paint alone misses the reported symptom: the page can paint text long
            // before its first-screen images or its load event have completed.
            val samples=JSONArray();report.put("samples",samples)
            var visibleReadyAt: Long?=null
            withTimeoutOrNull(45000) {
                while(true) {
                    delay(500)
                    val elapsed=SystemClock.elapsedRealtime()-started
                    page?.let { current ->
                        val counts=current.optJSONObject("imageCounts")
                        val sample=JSONObject().put("ms",elapsed).put("ready",current.optString("ready")).put("images",counts).put("loading",tab.loading)
                        samples.put(sample)
                        val visibleReady=counts!=null&&counts.optInt("visible")>0&&counts.optInt("visibleComplete")==counts.optInt("visible")
                        if(visibleReady&&visibleReadyAt==null) { visibleReadyAt=elapsed;report.put("visibleImagesMs",elapsed) }
                        if(current.optString("ready")=="complete"&&(!tab.loading)&&visibleReady&&elapsed-(visibleReadyAt?:elapsed)>=1500) {
                            report.put("completeMs",elapsed)
                            return@withTimeoutOrNull
                        }
                    }
                }
            }
            report.put("page",page).put("observedMs",SystemClock.elapsedRealtime()-started).put("tabUrl",tab.url).put("loading",tab.loading)
            assertTrue("The website did not render successfully: $report",painted && !report.has("errorCode"))
            val budget=args.getString("probe_budget_ms")?.toLongOrNull()?:15000L
            assertTrue("Complete loading exceeded ${budget}ms; see site-load-probe.json",report.optLong("completeMs",Long.MAX_VALUE)<=budget)
        } finally {
            policyProbe?.let { probe ->
                runCatching { probe.report() }.onSuccess { report.put("network",it) }
                    .onFailure { report.put("probeReportError",it.javaClass.simpleName) }
            }
            if (args.getString("probe_profile") == "true") withContext(Dispatchers.Main) {
                observedSession?.stop()
                delay(150) // Flush cancelled-channel timing markers as well as completed responses.
                File(activity.getExternalFilesDir(null),"site-load-profile.json.gz").writeBytes(ProfilerController.stopProfiler().awaitValue())
            }
            File(activity.getExternalFilesDir(null),"site-load-probe.json").writeText(report.toString(2))
            android.util.Log.i("VeilSiteProbe",report.toString())
            withContext(Dispatchers.Main) {
                policyProbe?.close()
                if (args.getString("probe_logging") == "true") for (name in listOf("logging.nsSocketTransport","logging.nsHostResolver","logging.pipnss"))
                    GeckoPreferenceController.clearGeckoUserPref(name)
                args.getString("probe_pref")?.let { GeckoPreferenceController.clearGeckoUserPref(it).awaitValue() }
                overrides?.keys()?.forEach { GeckoPreferenceController.clearGeckoUserPref(it).awaitValue() }
                app.browser.closeAll();app.prefs.doh=saved[0] as Int;Engine.applyDoh(app.prefs.doh);DnsPolicy.ready().awaitValue()
                app.prefs.adblock=saved[1] as Boolean;Engine.setAdblock(app.prefs.adblock)
                app.prefs.sniffEnabled=saved[2] as Boolean;app.prefs.autoClear=saved[3] as Boolean
                app.prefs.browserIdentity=saved[4] as String;app.prefs.cookieMode=saved[5] as CookieMode
                app.prefs.sniffDepth=saved[6] as Int;Engine.updateSniffDepth(app.prefs);activity.finish()
            }
        }
    }

    @Test fun webViewPageTiming() = runBlocking<Unit> {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val url=InstrumentationRegistry.getArguments().getString("probe_url") ?: return@runBlocking
        assertTrue("UI automation belongs on an emulator",android.os.Build.MODEL.contains("sdk",true))
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val report=JSONObject().put("url",url).put("engine","webview")
        var complete=false
        val started=SystemClock.elapsedRealtime()
        val view=withContext(Dispatchers.Main) {
            WebView(activity).also { view ->
                view.settings.javaScriptEnabled=true; view.settings.domStorageEnabled=true
                view.webViewClient=object : WebViewClient() {
                    override fun onPageCommitVisible(view: WebView,url: String) { report.put("paintMs",SystemClock.elapsedRealtime()-started); complete=true }
                    override fun onPageFinished(view: WebView,url: String) { report.put("stopMs",SystemClock.elapsedRealtime()-started) }
                }
                activity.setContentView(view);view.loadUrl(url)
            }
        }
        try {
            withTimeoutOrNull(20000) { while (!complete) delay(50) };delay(4000)
            val json=CompletableDeferred<String?>()
            withContext(Dispatchers.Main) { view.evaluateJavascript(snapshot) { json.complete(it) } }
            val value=withTimeoutOrNull(3000) { json.await() }
            report.put("page",value?.let { runCatching { JSONObject(org.json.JSONTokener(it).nextValue() as String) }.getOrNull() })
            assertTrue("WebView did not paint: $report",complete)
        } finally {
            File(activity.getExternalFilesDir(null),"site-load-probe.json").writeText(report.toString(2))
            android.util.Log.i("VeilSiteProbe",report.toString())
            withContext(Dispatchers.Main) { view.destroy();activity.finish() }
        }
    }
}
