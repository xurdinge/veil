package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.*
import app.veil.*
import app.veil.R
import app.veil.core.*
import app.veil.adblock.*
import app.veil.scan.TranslationPacks
import app.veil.scan.OfflineTextTranslation
import app.veil.ui.SettingsPage
import app.veil.ui.dnsStatus
import app.veil.ui.settingsSearchCatalog
import app.veil.download.links.evaluate
import app.veil.download.DownloadState
import app.veil.download.ResourceSession
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class LiteIntegrationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val ctx = instrument.targetContext
    private val app get() = (ctx.applicationContext as VeilApp).state
    private val browser get() = app.browser
    private suspend fun ready(label:String,test:()->Boolean) {
        repeat(240) {
            if (withContext(Dispatchers.Main) { test() }) return
            delay(100)
        }
        fail("timeout: $label")
    }
    private fun start() {
        instrument.startActivitySync(Intent(ctx,BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    @Test fun index() {
        val i = FilterIndex()
        listOf("||ads.invalid^","@@||ads.invalid/ok.js$"+"script","||ads.invalid/forced.js$"+"important",
            "/video/*/ad^$"+"media,third-party,domain=site.example|~news.site.example","site.example##.sponsor",
            "news.site.example#@#.sponsor","||bad.example/foo^$"+"document","||ignored.invalid^$"+"unsupported",
            "||badfilter.example^","||badfilter.example^$"+"badfilter").forEach { i.add(it) }
        assertEquals(3,i.compile(sequenceOf("!#if env_firefox","||firefox.example^","!#else",
            "||android.example^","!#endif","127.0.0.1 hosts.example","@@||trusted.example^$"+"document")))
        val page = "https://site.example"
        val extra = FilterIndex()
        listOf("||open.example^$"+"popup,from=site.example",
            "/Banner.js$"+"script,match-case", "*$"+"xhr,to=ad.example|~good.ad.example",
            "*$"+"script,3p,denyallow=allow.example,from=media.example",
            "||cdn.site.example^$"+"strict3p,image", "||cdn.other^$"+"from=site.*,image").forEach { assertTrue(it,extra.add(it)) }
        assertTrue(extra.blocks("https://open.example/",page,"popup"))
        assertFalse(extra.blocks("https://open.example/",page,"document"))
        assertTrue(extra.blocks("https://cdn.test/Banner.js",page,"script"))
        assertFalse(extra.blocks("https://cdn.test/banner.js",page,"script"))
        assertTrue(extra.blocks("https://sub.ad.example/t",page,"xmlhttprequest"))
        assertFalse(extra.blocks("https://good.ad.example/t",page,"xmlhttprequest"))
        assertTrue(extra.blocks("https://bad.example/a","https://media.example","script"))
        assertFalse(extra.blocks("https://allow.example/a","https://media.example","script"))
        assertTrue(extra.blocks("https://cdn.site.example/a",page,"image"))
        assertFalse(extra.blocks("https://cdn.site.example/a","https://cdn.site.example","image"))
        assertTrue(extra.blocks("https://cdn.other/a","https://www.site.org","image"))
        assertFalse(extra.blocks("https://cdn.other/a","https://offsite.org","image"))
        assertTrue(i.blocks("https://android.example/",page,"script"))
        assertTrue(i.blocks("https://hosts.example/",page,"image"))
        assertFalse(i.blocks("https://firefox.example/",page,"script"))
        assertFalse(i.blocks("https://android.example/","https://trusted.example","script"))
        assertTrue(i.blocks("https://cdn.ads.invalid/x",page,"image"))
        assertFalse(i.blocks("https://notads.invalid/x",page,"script"))
        assertFalse(i.blocks("https://ads.invalid/ok.js",page,"script"))
        assertTrue(i.blocks("https://cdn.example/video/123/ad?1",page,"media"))
        assertFalse(i.blocks("https://cdn.example/video/123/ad?1","https://news.site.example","media"))
        assertFalse(i.blocks("https://ignored.invalid/",page,"image"))
        assertFalse(i.blocks("https://badfilter.example/",page,"image"))
        assertTrue(i.blocks("https://bad.example/foo",page,"document"))
        assertTrue(i.css("site.example").contains(".sponsor"))
        assertFalse(i.css("news.site.example").contains(".sponsor"))
    }

    private fun screenshot(name:String) {
        val snapshot = instrument.uiAutomation.takeScreenshot() ?: return
        java.io.File(ctx.cacheDir,"lite-$name.png").outputStream().use {
            snapshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        snapshot.recycle()
    }

    private suspend fun checkTranslation(tab:Tab) {
        val model = app.translations
        val route = TranslationPacks.route("en","zh-Hans")
        assertEquals(2,TranslationPacks.route("ja","zh-Hans").size)
        assertEquals(20,TranslationPacks.catalog.size)
        val assets = instrument.context.assets
        if ("fixture.json" !in assets.list("translation").orEmpty()) return
        val files = JSONObject(assets.open("translation/fixture.json").bufferedReader().use { it.readText() }).getJSONArray("models")
        val original = app.prefs.translationTarget
        withContext(Dispatchers.Main) {
            val web = tab.session.view
            web.evaluate("document.body.innerHTML='<p>これはテストです。</p>';void 0")
            assertEquals("ja",web.evaluate(PageTranslation.DETECT))
            web.evaluate("document.documentElement.lang='zh_HK';void 0")
            tab.translation.detect(web.evaluate(PageTranslation.DETECT),app.prefs)
            assertEquals("zh-Hant",tab.translation.source)
        }
        try {
            for (i in 0 until files.length()) {
                val item = files.getJSONObject(i)
                val part = route.single().parts.single { it.type == item.getString("fileType") }
                part.file.parentFile?.mkdirs()
                assets.open("translation/"+item.getString("id")+".bin").use { input ->
                    part.file.outputStream().use { out -> input.copyTo(out) }
                }
            }
            assertEquals(0L,TranslationPacks.missing(route))
            val service = OfflineTextTranslation()
            try {
                assertTrue(service.prepare("en","zh-Hans").getBoolean("ok"))
                val result = service.translate(listOf("How are you?", "Hello world!"))
                assertTrue(result.toString(),result.size == 2 && result.all { it.any { c -> c in '\u4e00'..'\u9fff' } })
            } finally { service.close() }
            withContext(Dispatchers.Main) {
                app.prefs.translationTarget = "zh-Hans"
                model.load()
                app.openSettings(SettingsPage.TRANSLATION)
                delay(850)
                screenshot("translation")
                app.backSettings()
                assertTrue(model.models.single { it.language.code == "en_zh-Hans" }.isDownloaded)
                val web = tab.session.view
                web.evaluate("document.body.innerHTML='<p>Hello world!</p><code>Code</code>';void 0")
                model.translate(tab,"en",false)
                assertTrue(tab.translation.error,tab.translation.translated)
                assertTrue(web.evaluate("document.querySelector('p').innerText").any { it in '\u4e00'..'\u9fff' })
                assertEquals("Code",web.evaluate("document.querySelector('code').innerText"))
                model.restore(tab)
                assertEquals("Hello world!",web.evaluate("document.querySelector('p').innerText"))
            }
        } finally {
            withContext(Dispatchers.Main) { app.prefs.translationTarget = original }
            TranslationPacks.remove(route.single().code)
        }
        assertTrue(TranslationPacks.missing(route) > 0)
    }
    /** Emulator only. Accept the first line, refuse the tunnel, forward no traffic.
     * This tests WebView routing, not a claim that the release already implements DoH. */
    private suspend fun checkDnsRoute() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val controller = ProxyController.getInstance()
        val executor = java.util.concurrent.Executor { it.run() }
        val server = ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))
        val observed = CopyOnWriteArrayList<String>()
        thread(isDaemon=true) {
            while (!server.isClosed) runCatching {
                server.accept().use { peer ->
                    peer.soTimeout = 1000
                    val line = peer.getInputStream().bufferedReader().readLine().orEmpty()
                    for (key in listOf("regular","isolated")) {
                        if (line.startsWith("CONNECT $key.example.invalid:443 ")) observed += key
                    }
                    peer.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
        }
        try {
            val applied = CompletableDeferred<Unit>()
            val config = ProxyConfig.Builder().addProxyRule("http://127.0.0.1:${server.localPort}").build()
            withContext(Dispatchers.Main) { controller.setProxyOverride(config,executor) { applied.complete(Unit) } }
            withTimeout(10000) { applied.await() }
            for (key in listOf("regular","isolated")) {
                if (key == "isolated" && !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) continue
                val view = withContext(Dispatchers.Main) {
                    android.webkit.WebView(ctx).apply {
                        if (key == "isolated") check(Engine.assign(this,"share-route-fixture"))
                        webViewClient = android.webkit.WebViewClient()
                        loadUrl("https://$key.example.invalid/")
                    }
                }
                try { ready("WebView CONNECT $key") { key in observed } }
                finally { withContext(Dispatchers.Main) {
                    view.stopLoading()
                    if (key == "isolated") Engine.release(view)
                    view.destroy()
                } }
            }
            android.util.Log.i("LiteTest","CONNECT received for "+observed.distinct())
        } finally {
            val cleared = CompletableDeferred<Unit>()
            withContext(Dispatchers.Main) { controller.clearProxyOverride(executor) { cleared.complete(Unit) } }
            server.close()
            withTimeout(10000) { cleared.await() }
        }
    }

    private suspend fun checkDns() {
        assertEquals(tr(R.string.lite_system_dns),dnsStatus(null,null))
        assertEquals(tr(R.string.lite_dns_inactive),dnsStatus(false,"unused.invalid"))
        assertEquals(tr(R.string.lite_dns_active),dnsStatus(true,null))
        assertEquals("resolver.example",dnsStatus(true,"resolver.example"))
        assertTrue(settingsSearchCatalog().any { it.page == SettingsPage.PRIVACY && it.titleId == R.string.ui_encrypted_dns })
        withContext(Dispatchers.Main) { app.openSettings(SettingsPage.PRIVACY) }
        delay(700)
        screenshot("dns")
        withContext(Dispatchers.Main) { app.backSettings() }
    }

    private suspend fun checkMedia(tab:Tab,base:String,requests:List<String>) {
        suspend fun run(script:String) = withContext(Dispatchers.Main) { tab.session.view.evaluate(script+";void 0") }
        run("fetch('/standard').then(r=>r.arrayBuffer())")
        ready("standard mode request") { "/standard" in requests }
        delay(250)
        assertFalse(tab.sniffer.resources.any { it.url.endsWith("/standard") })
        withContext(Dispatchers.Main) { tab.sniffer.setDeep(true,tab.url) }
        delay(250)
        run("""
            (async () => {
              const info = await (await fetch('/player.json')).json();
              window.playerIntact = info.player.sources[0].type;
              const extra = new XMLHttpRequest();
              extra.open('GET','/stream.json');extra.responseType='json';extra.send();
              const deferred = document.createElement('video');
              deferred.dataset.hls='/lazy';
              document.body.append(deferred);
              const inline = document.createElement('video');
              inline.preload='none';
              inline.src='data:application/vnd.apple.mpegurl;base64,'+btoa('#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\n/ts/segment000.ts\n#EXT-X-ENDLIST\n');
              document.body.append(inline);
              const response = await fetch('/opaque');
              window.bodyPreserved = (await response.text()).includes('#EXT-X-ENDLIST');
              for (const url of ['/movie','/fragment.mp4','/false.mp4','/fake.m3u8','/disguise.mp4']) await (await fetch(url)).arrayBuffer();
              const add = data => {
                const el=document.createElement('video');
                el.preload='none'; el.src=URL.createObjectURL(data); document.body.append(el);
              };
              add(await (await fetch('/blob-original')).blob());
              add(new Blob(['local'],{type:'video/mp4'}));
              const xhr = new XMLHttpRequest();
              xhr.open('GET','/xhr-stream'); xhr.responseType='arraybuffer';
              xhr.onload=()=>{
                xhr.open('GET','/xhr-original'); xhr.responseType='blob';
                xhr.onload=()=>add(xhr.response); xhr.send();
              };
              xhr.send();
              const host=document.createElement('section'); document.body.append(host);
              const shadow=host.attachShadow({mode:'open'});
              shadow.innerHTML='<video preload="none" src="/shadow"></video>';
            })()
        """.trimIndent())
        val expected = listOf("/opaque","/movie","/blob-original","/xhr-stream","/xhr-original","/shadow")
        delay(1200)
        val found = withContext(Dispatchers.Main) {
            assertEquals("true",tab.session.view.evaluate("String(window.bodyPreserved)"))
            tab.sniffer.resources.associateBy { it.url.removePrefix(base) }
        }
        val paths = found.mapValues { it.value.mime }
        assertEquals("application/vnd.apple.mpegurl",paths["/source"])
        assertEquals("application/dash+xml",paths["/dash-extra"])
        assertEquals("application/vnd.apple.mpegurl",paths["/lazy"])
        assertFalse(paths.keys.any { it.endsWith("/suggest.mp4") || it.endsWith("/hidden.mp4") })
        assertTrue(found.values.any { it.inlineManifest.startsWith("#EXTM3U") })
        assertFalse(requests.any { it in listOf("/source","/lazy","/dash-extra","/suggest.mp4") })
        withContext(Dispatchers.Main) { assertEquals("hls",tab.session.view.evaluate("window.playerIntact")) }
        assertTrue("$paths",found.keys.containsAll(expected))
        assertFalse("$paths",found.keys.any { it.startsWith("blob:") || it in listOf("/fragment.mp4","/fake.m3u8","/false.mp4","/disguise.mp4","/standard") })
        assertEquals("application/vnd.apple.mpegurl",paths["/opaque"])
        assertEquals("application/dash+xml",paths["/xhr-stream"])
        assertEquals("video/mp4",paths["/movie"])
        assertTrue(found.getValue("/opaque").headers.keys.none { it.lowercase() !in setOf("user-agent","referer","origin","accept") })
        for (url in expected - "/shadow") assertEquals(url,1,requests.count { it == url })
        assertTrue(app.downloads.planner.inspect("chunked",found.getValue("/opaque")).variants.isNotEmpty())
        assertTrue(app.downloads.planner.inspect("binary",found.getValue("/xhr-stream")).variants.isNotEmpty())
        withContext(Dispatchers.Main) { tab.sniffer.setDeep(false,tab.url) }
    }

    @Test fun browserFlow() = runBlocking<Unit> {
        start()
        withTimeout(90000) { UboBridge.ready.await() }
        checkDnsRoute()
        val server = ServerSocket(0,16,InetAddress.getByName("127.0.0.1"))
        val base = "http://127.0.0.1:${server.localPort}"
        val requests = CopyOnWriteArrayList<String>()
        val page = """<!doctype html><html lang="en"><head><title>Lite fixture</title>
            <script src="/lite-tracker.js"></script><script src="/lite-allow.js"></script></head>
            <body><div id="sponsor">ad</div><main>
            <article>${"This is a paragraph of readable content. ".repeat(90)}</article>
            <video preload="none" src="/clip.mp4"><track kind="subtitles" src="/en.vtt" srclang="en"></video>
            <script>fetch('/ts/index.m3u8');fetch('/dash/index.mpd');fetch('/live');fetch('/chunk.ts');fetch('/hidden.mp4');
            setTimeout(()=>{const i=new Image(); i.src='/photo.svg';document.querySelector('main').append(i)},100);</script>
            </main></body></html>"""
        thread(isDaemon=true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val input = socket.getInputStream().bufferedReader()
                    val path = input.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                    while (!input.readLine().isNullOrEmpty()) {}
                    requests += path
                    val (type,body) = when {
                        path == "/first" -> "text/html" to page
                        path == "/player.json" -> "application/json" to """{"player":{"sources":[{"type":"hls","src":"/source"},{"file":"/hidden.mp4"}]},"recommendations":[{"videoUrl":"/suggest.mp4"}]}"""
                        path == "/stream.json" -> "application/json" to """{"data":{"dash_url":"/dash-extra"}}"""
                        path == "/fake.m3u8" -> "application/json" to "{}"
                        path == "/disguise.mp4" -> "application/octet-stream" to "<!doctype html><title>Unavailable</title>"
                        path == "/movie" -> "application/octet-stream" to "\u0000\u0000\u0000\u0018ftypisom"+"0".repeat(80)
                        path == "/fragment.mp4" -> "video/mp4" to "\u0000\u0000\u0000\u0018moof"+"0".repeat(80)
                        path in listOf("/opaque","/xhr-stream","/standard","/blob-original","/xhr-original") -> "application/octet-stream" to "unknown bytes"
                        path.endsWith(".js") -> "application/javascript" to "window.scriptLoaded=true;"
                        path.endsWith(".m3u8") || path == "/live" -> "application/vnd.apple.mpegurl" to "#EXTM3U"
                        path.endsWith(".svg") -> "image/svg+xml" to """<svg xmlns="http://www.w3.org/2000/svg" width="400" height="400"><rect width="400" height="400"/></svg>"""
                        path.endsWith(".mpd") -> "application/dash+xml" to "<MPD/>"
                        else -> "text/html" to "<title>Second</title><p>Next</p>"
                    }
                    val asset = when (path) {
                        "/opaque","/standard" -> "/ts/index.m3u8"
                        "/xhr-stream" -> "/dash/index.mpd"
                        else -> path
                    }
                    val bytes = if (asset.startsWith("/ts/") || asset.startsWith("/dash/"))
                        instrument.context.assets.open("download$asset").use { it.readBytes() }
                    else body.toByteArray()
                    val out = socket.getOutputStream()
                    val chunked = path == "/opaque"
                    val length = if (chunked) "Transfer-Encoding: chunked" else "Content-Length: ${bytes.size}"
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: $type\r\n$length\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                    if (chunked) {
                        for (piece in bytes.toList().chunked(5)) {
                            out.write((piece.size.toString(16)+"\r\n").toByteArray())
                            out.write(piece.toByteArray()); out.write("\r\n".toByteArray())
                        }
                        out.write("0\r\n\r\n".toByteArray())
                    } else out.write(bytes)
                }
            }
        }
        val config = UboBridge.command("backupConfig")
        val originalLanguage = AppLanguage.tag
        val screenshots = app.prefs.noScreenshots
        try {
            val settings = UboSettings.read(UboBridge.command("snapshot"))
            assertTrue(settings.lists.any { it.key == "easylist" && it.enabled && it.count > 1000 })
            assertTrue(UboBridge.block("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js","https://example.org","script"))
            val filters = "##.hiddenFixture\n/lite-*.js$"+"script\n@@/lite-allow.js$"+"script\n/hidden.mp4\n127.0.0.1###sponsor"
            UboBridge.command("saveRules",JSONObject().put("expected",settings.rules.revision).put("content",filters))
            val tab = withContext(Dispatchers.Main) {
                app.prefs.noScreenshots = false
                app.prefs.adblock = true; Engine.setAdblock(true)
                app.prefs.sniffEnabled = true
                app.prefs.cookieMode = CookieMode.ALL
                browser.newTab("$base/first")
            }
            ready("page") { tab.title == "Lite fixture" && !tab.loading }
            assertTrue(requests.contains("/lite-allow.js"))
            assertFalse(requests.contains("/lite-tracker.js"))
            assertFalse(requests.contains("/hidden.mp4"))
            delay(1800)
            withContext(Dispatchers.Main) {
                val resources = tab.sniffer.resources
                val paths = resources.map { it.url.removePrefix(base) }
                assertTrue(paths.toString(),paths.containsAll(listOf("/dash/index.mpd","/ts/index.m3u8","/clip.mp4","/live","/en.vtt","/photo.svg")))
                assertFalse(paths.any { it.endsWith(".ts") || it.endsWith("hidden.mp4") })
                assertTrue(resources.single { it.url.endsWith("/clip.mp4") }.subtitles.any { it.language == "en" })
                assertEquals("none",tab.session.view.evaluate("getComputedStyle(document.getElementById('sponsor')).display"))
                assertTrue("blocked=${tab.blocked} received=$requests", tab.blocked >= 2)
                assertTrue("reader",tab.reader.available)
                assertTrue(browser.openUboPanel())
            }
            ready("ad panel") { browser.popup === tab }
            delay(650)
            screenshot("panel")
            withContext(Dispatchers.Main) {
                browser.closePopup()
                assertNull(browser.popup)
                tab.reader.toggle()
            }
            ready("reader entered") { tab.reader.active }
            withContext(Dispatchers.Main) { tab.reader.back() }
            ready("reader exited") { !tab.reader.active }
            withContext(Dispatchers.Main) {
                tab.session.view.evaluate("document.querySelector('article').className='hiddenFixture'")
            }
            delay(500)
            withContext(Dispatchers.Main) {
                assertEquals("none",tab.session.view.evaluate("getComputedStyle(document.querySelector('article')).display"))
            }
            checkDns()
            checkMedia(tab,base,requests)
            val hls = tab.sniffer.resources.single { it.url.endsWith("/ts/index.m3u8") }
            val dash = tab.sniffer.resources.single { it.url.endsWith("/dash/index.mpd") }
            val downloads = app.downloads
            assertTrue(downloads.planner.inspect("lite-dash",dash).variants.isNotEmpty())
            assertTrue(downloads.planner.inspect("lite-hls",hls).variants.isNotEmpty())
            ResourceSession(downloads.fetcher,hls).use { preview ->
                val reply = preview.response()
                reply.use { assertTrue(it.body.bufferedReader().readLine().startsWith("#EXTM3U")) }
            }
            val task = withContext(Dispatchers.Main) { downloads.enqueue(hls) }
            try {
                ready("encrypted HLS download") { !task.active }
                assertEquals(DownloadState.COMPLETE,task.state)
                assertTrue(task.received > 0)
                assertTrue(requests.contains("/ts/segment003.ts"))
            } finally { withContext(Dispatchers.Main) { downloads.delete(task) } }
            withContext(Dispatchers.Main) {
                tab.session.view.evaluate("document.querySelector('video').dispatchEvent(new Event('encrypted'))")
            }
            ready("protected media removed") { tab.sniffer.resources.none { it.kind == ResourceKind.VIDEO } }
            withContext(Dispatchers.Main) {
                tab.session.view.evaluate("history.pushState({}, '', '/route'); void 0")
            }
            ready("single page reset") { tab.url.endsWith("/route") && tab.sniffer.resources.none { it.page.endsWith("/first") } }
            withContext(Dispatchers.Main) { tab.session.view.evaluate("history.back();void 0") }
            ready("history restored") { tab.url.endsWith("/first") }
            withContext(Dispatchers.Main) { tab.session.view.evaluate("history.pushState({}, '', '#/episode');void 0") }
            ready("hash route") { tab.url.endsWith("#/episode") }
            withContext(Dispatchers.Main) { tab.session.view.evaluate("fetch('/live');void 0") }
            ready("new route media") { tab.sniffer.resources.any { it.url.endsWith("/live") } }
            withContext(Dispatchers.Main) { tab.session.view.evaluate("history.back();void 0") }
            ready("leave hash route") { tab.url == "$base/first" && tab.sniffer.resources.none { it.url.endsWith("/live") } }
            val generation = tab.sniffer.generation
            withContext(Dispatchers.Main) { tab.session.view.evaluate("history.pushState({}, '', '#paragraph');void 0") }
            ready("ordinary anchor") { tab.url.endsWith("#paragraph") }
            assertEquals(generation,tab.sniffer.generation)
            withContext(Dispatchers.Main) { tab.session.view.evaluate("history.back();void 0") }
            ready("leave ordinary anchor") { tab.url == "$base/first" }
            val session = tab.session
            for (tag in listOf("zh-Hans","zh-Hant","en","ja","ru","ko")) {
                withContext(Dispatchers.Main) { AppLanguage.select(ctx,tag) }
                delay(500)
                ready("locale $tag") { AppLanguage.tag == tag && browser.current?.session === session && tab.url == "$base/first" }
                assertEquals(tag,ctx.getSharedPreferences("veil",0).getString("app_language",""))
            }
            withContext(Dispatchers.Main) { browser.open("$base/second") }
            ready("navigation") { tab.title == "Second" && tab.sniffer.resources.isEmpty() }
            checkTranslation(tab)
            UboBridge.command("trust",JSONObject().put("site","127.0.0.1"))
            withContext(Dispatchers.Main) {
                tab.sniffer.setDefaultEnabled(false)
                browser.open("$base/first")
            }
            ready("trusted") { tab.title == "Lite fixture" && "/lite-tracker.js" in requests }
            delay(750)
            assertTrue(tab.sniffer.resources.isEmpty())
            withContext(Dispatchers.Main) { tab.sniffer.startManual(tab.url) { browser.reload(tab) } }
            ready("manual") { tab.sniffer.resources.any { it.url.endsWith("/index.m3u8") } }
            android.util.Log.i("LiteTest","profiles="+WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
            val privateTab = withContext(Dispatchers.Main) {
                session.view.evaluate("localStorage.setItem('scope','regular');document.cookie='testScope=regular;path=/'")
                browser.newTab("$base/second",vault=true)
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ready("private load") { privateTab.title == "Second" && !privateTab.loading }
            }
            withContext(Dispatchers.Main) {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    assertEquals("empty",privateTab.session.view.evaluate("localStorage.getItem('scope')||'empty'"))
                    assertEquals("false",privateTab.session.view.evaluate("String(document.cookie.includes('testScope=regular'))"))
                    privateTab.session.view.evaluate("localStorage.setItem('scope','private');document.cookie='testScope=private;path=/'")
                    assertEquals("true",privateTab.session.view.evaluate("String(document.cookie.includes('testScope=private'))"))
                    assertEquals("true",session.view.evaluate("String(document.cookie.includes('testScope=regular'))"))
                    assertEquals("regular",session.view.evaluate("localStorage.getItem('scope')"))
                    assertNotEquals(WebViewCompat.getProfile(session.view).name,WebViewCompat.getProfile(privateTab.session.view).name)
                } else assertTrue(privateTab.session.restricted)
                browser.closeVaultTabs()
                assertTrue(privateTab !in browser.tabs)
                assertTrue(session.isOpen)
                assertEquals("regular",session.view.evaluate("localStorage.getItem('scope')"))
                session.view.evaluate("localStorage.clear()")
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                val reopened = withContext(Dispatchers.Main) { browser.newTab("$base/second",vault=true) }
                ready("fresh vault") { reopened.title == "Second" && !reopened.loading }
                withContext(Dispatchers.Main) {
                    assertEquals("empty",reopened.session.view.evaluate("localStorage.getItem('scope')||'empty'"))
                    assertEquals("false",reopened.session.view.evaluate("String(document.cookie.includes('testScope='))"))
                    browser.closeVaultTabs()
                    app.prefs.cookieMode = CookieMode.NONE
                    browser.closeAll()
                    browser.open("$base/second")
                }
                ready("temporary tab") { browser.current?.title == "Second" && browser.current?.loading == false }
                val profile = withContext(Dispatchers.Main) {
                    val web = browser.current!!.session.view
                    assertEquals("false",web.evaluate("String(document.cookie.includes('testScope='))"))
                    web.evaluate("document.cookie='testScope=temporary;path=/'")
                    val name = WebViewCompat.getProfile(web).name
                    Engine.clearUnretainedSites()
                    Engine.awaitSiteClearing()
                    assertEquals("false",web.evaluate("String(document.cookie.includes('testScope='))"))
                    web.evaluate("document.cookie='testScope=another;path=/'")
                    browser.closeAll()
                    browser.open("$base/second")
                    name
                }
                ready("fresh temporary tab") { browser.current?.title == "Second" && browser.current?.loading == false }
                withContext(Dispatchers.Main) {
                    val web = browser.current!!.session.view
                    assertNotEquals(profile,WebViewCompat.getProfile(web).name)
                    assertEquals("false",web.evaluate("String(document.cookie.includes('testScope='))"))
                    assertTrue(Engine.storedSites().isEmpty())
                    Engine.clearLeftovers(cookies=true,preserveLogin=false)
                    Engine.awaitSiteClearing()
                }
            }
        } finally {
            server.close()
            withContext(Dispatchers.Main) {
                browser.closeAll(keepHome=false)
                app.prefs.cookieMode = CookieMode.NONE
                app.prefs.noScreenshots = screenshots
                AppLanguage.select(ctx,originalLanguage)
            }
            UboBridge.command("restoreConfig",JSONObject().put("config",config))
        }
    }
}
