package app.veil.diagnostics

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.io.File

/** Emulator diagnostics only. Never part of the release manifest or APK. */
class NetworkProbeActivity : Activity() {
    private companion object { var sharedRuntime:GeckoRuntime?=null }
    var runtime: GeckoRuntime? = null
    var session: GeckoSession? = null
    var geckoView: GeckoView? = null
    var webView: WebView? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(android.os.Build.MODEL.contains("sdk",true))
        if (intent.getBooleanExtra("webview",false)) {
            webView=WebView(this).also { view ->
                view.settings.javaScriptEnabled=true;view.settings.domStorageEnabled=true
                setContentView(view)
            }
        } else {
            val profile=File(cacheDir,"raw-gecko-probe").apply { mkdirs() }
            runtime=sharedRuntime?:GeckoRuntime.create(this,GeckoRuntimeSettings.Builder()
                .arguments(arrayOf("-profile",profile.absolutePath))
                .consoleOutput(true).build()).also{sharedRuntime=it}
            session=GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(intent.getBooleanExtra("private",true)).build()).also { it.open(runtime!!) }
            session!!.setActive(true)
            geckoView=GeckoView(this).also { it.setSession(session!!);setContentView(it) }
        }
    }
    override fun onDestroy() {
        geckoView?.releaseSession();session?.close();webView?.destroy()
        super.onDestroy()
    }
}
