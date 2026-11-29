package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.AppState
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.core.Engine
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/** Run by itself in a fresh instrumentation process, before any Gecko runtime is created. */
class ColdPageThemeTest {
    @Test fun firstAndSecondDocumentsUseTheSelectedTheme() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        assumeFalse("Run this cold-process regression in its own instrumentation invocation",Engine.isReady)
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        fun shell(command: String) = instrument.uiAutomation.executeShellCommand(command).use {
            FileInputStream(it.fileDescriptor).use { stream -> stream.readBytes().toString(Charsets.UTF_8).trim() }
        }
        val previousNight = shell("cmd uimode night").substringAfter(": ").trim()
        val app: AppState = (instrument.targetContext.applicationContext as VeilApp).state
        val oldTheme = app.prefs.theme; val oldAutoClear = app.prefs.autoClear; val oldCookies = app.prefs.keepCookies
        val oldIdentity = app.prefs.browserIdentity; val oldSites = app.prefs.identitySites
        val server = FixtureServer(instrument.context.assets)
        val expectedDark = args.getString("theme_dark") != "false"
        server.addPage("page/theme","""<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{background:white;color:black}@media(prefers-color-scheme:dark){body{background:#181818;color:white}}</style>
            <script>window.initialDark=matchMedia('(prefers-color-scheme:dark)').matches;document.title='THEME:'+JSON.stringify({initialDark:window.initialDark})</script><h1>Theme fixture</h1>""")
        val samples = JSONArray()
        var activity: MainActivity? = null
        try {
            shell("cmd uimode night ${if (args.getString("theme_system_dark") == "true") "yes" else "no"}")
            withContext(Dispatchers.Main) {
                app.prefs.theme = if (args.getString("theme_follow_system") == "true") 0 else if (expectedDark) 2 else 1
                app.prefs.autoClear = false
                if (args.getString("theme_live_bing") == "true") app.prefs.keepCookies = true
                app.prefs.browserIdentity = if (args.getString("theme_chrome") == "true") AgentChoice("chrome_android",enhanced = true).json().toString() else "{}"
                app.prefs.identitySites = "{}"
            }
            activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            if (args.getString("theme_live_bing") == "true") withContext(Dispatchers.Main) {
                Engine.runtime.storageController.clearDataFromBaseDomain("bing.com",org.mozilla.geckoview.StorageController.ClearFlags.COOKIES).awaitValue()
            }
            for (index in 0..1) {
                val live = args.getString("theme_live_bing") == "true"
                val marker = if (live) "veil_theme_test=$index" else "run=$index"
                withContext(Dispatchers.Main) {
                    val url = if (live) "https://cn.bing.com/search?q=Veil+browser&veil_theme_test=$index" else "${server.base}/page/theme?run=$index"
                    if (args.getString("theme_vault") == "true") app.browser.open(url,vault = true) else app.submit(url)
                }
                withTimeout(60000) { while (withContext(Dispatchers.Main) {
                    app.browser.current?.let { it.home || !it.url.contains(marker) || it.loading || it.covering || !live && !it.title.startsWith("THEME:") } != false
                }) delay(50) }
                if (live) {
                    withContext(Dispatchers.Main) {
                        app.browser.current!!.session.loadUri("javascript:void(document.title='THEME:'+JSON.stringify({dark:matchMedia('(prefers-color-scheme:dark)').matches,host:location.hostname,results:!!document.querySelector('#b_results'),html:document.documentElement.className,body:document.body.className,bg:getComputedStyle(document.body).backgroundColor,themeCookie:(document.cookie.match(/(?:^|; )SRCHHPGUSR=([^;]*)/)||[])[1]?.match(/(?:^|&)(?:THEME|PREFCOL)=[^&;]*/g)}))")
                    }
                    withTimeout(10000) { while (withContext(Dispatchers.Main) { app.browser.current?.title?.startsWith("THEME:") != true }) delay(50) }
                }
                val sample = withContext(Dispatchers.Main) { JSONObject(app.browser.current!!.title.removePrefix("THEME:")) }
                samples.put(sample)
                println("Theme sample $index: $sample")
                assertEquals("First document must see the selected theme: $samples",expectedDark,sample.getBoolean(if (live) "dark" else "initialDark"))
                if (live) {
                    assertTrue("Must inspect actual Bing results, not an initial blank page: $sample",sample.getBoolean("results") && sample.getString("host").endsWith(".bing.com"))
                    val rgb = Regex("\\d+").findAll(sample.getString("bg")).take(3).map { it.value.toInt() }.toList()
                    assertEquals("Bing must render the selected theme on visit $index: $samples",expectedDark,rgb.average() < 128)
                }
            }
        } finally {
            File(instrument.targetContext.getExternalFilesDir(null),"cold-page-theme.json").writeText(samples.toString(2))
            withContext(Dispatchers.Main) {
                app.prefs.theme = oldTheme; app.prefs.autoClear = oldAutoClear; app.prefs.keepCookies = oldCookies
                app.prefs.browserIdentity = oldIdentity; app.prefs.identitySites = oldSites
                app.browser.closeVaultTabs(); app.browser.closeAll(); app.applyAppearance(); activity?.finish()
            }
            shell("cmd uimode night $previousNight")
            server.close()
        }
    }
}
