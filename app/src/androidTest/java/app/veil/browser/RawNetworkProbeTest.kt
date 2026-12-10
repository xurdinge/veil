package app.veil.browser

import android.content.Intent
import android.os.SystemClock
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.diagnostics.NetworkProbeActivity
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoSession
import java.io.File

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
class RawNetworkProbeTest {
    @Test fun compareUnmodifiedEngine() = runBlocking<Unit> {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val args=InstrumentationRegistry.getArguments()
        val url=args.getString("probe_url") ?: return@runBlocking
        val isWebView=args.getString("probe_webview")=="true"
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,NetworkProbeActivity::class.java)
            .putExtra("webview",isWebView).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as NetworkProbeActivity
        val report=JSONObject().put("engine",if(isWebView)"webview" else "raw-gecko").put("url",url)
        var page:JSONObject?=null;var painted=false
        var probe:NetworkPolicyProbe?=null
        var started=SystemClock.elapsedRealtime()
        val capture=SiteLoadProbeTest().snapshot
        try {
            withContext(Dispatchers.Main) {
                if(isWebView) {
                    activity.webView!!.webViewClient=object:WebViewClient(){
                        override fun onPageCommitVisible(view:WebView,url:String){ if(!painted)report.put("paintMs",SystemClock.elapsedRealtime()-started);painted=true }
                    }
                    activity.webView!!.loadUrl(url)
                } else {
                    probe=NetworkPolicyProbe.install(activity.runtime!!,null)
                    probe!!.observe(activity.session!!){page=it}
                    args.getString("probe_pref")?.let { name ->
                        GeckoPreferenceController.setGeckoPref(name,args.getString("probe_pref_value")=="true",GeckoPreferenceController.PREF_BRANCH_USER).awaitValue()
                    }
                    activity.session!!.contentDelegate=object:GeckoSession.ContentDelegate{
                        override fun onFirstContentfulPaint(session:GeckoSession){ if(!painted)report.put("paintMs",SystemClock.elapsedRealtime()-started);painted=true }
                        override fun onTitleChange(session:GeckoSession,title:String?){ if(title?.startsWith("RAW_NETWORK:")==true)page=JSONObject(title.removePrefix("RAW_NETWORK:")) }
                    }
                    started=SystemClock.elapsedRealtime();activity.session!!.loadUri(url)
                }
            }
            withTimeoutOrNull(45000){
                var firstReady:Long?=null
                while(true){
                    withContext(Dispatchers.Main){
                        if(isWebView)activity.webView!!.evaluateJavascript(capture){ value -> page=runCatching{JSONObject(org.json.JSONTokener(value).nextValue() as String)}.getOrNull() }
                    }
                    delay(500)
                    val elapsed=SystemClock.elapsedRealtime()-started
                    page?.let { current ->
                        val counts=current.optJSONObject("imageCounts")
                        if(counts!=null&&counts.optInt("visible")>0&&counts.optInt("visible")==counts.optInt("visibleComplete")){
                            if(firstReady==null){firstReady=elapsed;report.put("visibleImagesMs",elapsed)}
                            if(current.optString("ready")=="complete"&&elapsed-firstReady!!>=1500){report.put("completeMs",elapsed);return@withTimeoutOrNull}
                        }
                    }
                }
            }
            report.put("page",page)
            assertTrue("Complete loading exceeded 15 seconds; see raw-network-probe.json",painted&&report.optLong("completeMs",Long.MAX_VALUE)<=15000)
        } finally {
            File(activity.getExternalFilesDir(null),"raw-network-probe.json").writeText(report.toString(2))
            withContext(Dispatchers.Main){
                args.getString("probe_pref")?.takeUnless{isWebView}?.let{GeckoPreferenceController.clearGeckoUserPref(it).awaitValue()}
                probe?.close()
                activity.finish()
            }
        }
    }
}
