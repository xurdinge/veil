package app.veil.browser

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.adblock.UboBridge
import app.veil.core.*
import app.veil.download.FixtureServer
import app.veil.ui.SettingsPage
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class CookiePolicyTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var app: AppState
    private lateinit var activity: MainActivity
    private lateinit var server: FixtureServer
    private lateinit var saved: JSONObject
    private var seen = false
    private var language = ""
    private var serial=0
    private val fixturePages = mutableMapOf<Long,String>()
    @Before fun setup() = runBlocking<Unit> {
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
        language=AppLanguage.tag
        activity=TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app=(activity.application as VeilApp).state; server=FixtureServer(instrument.context.assets)
        server.addPage("page/storage","""<!doctype html><title>Cookie fixture</title>Storage fixture<script>
            (async()=>{const p=new URL(location.href).searchParams;if(!p.has('command'))return;
                let stage='start';const value=p.get('value');const disk=p.get('disk')==='true';const prefix='COOKIE_FIXTURE_'+p.get('id')+':';
                const progress=value=>{stage=value;document.title=prefix+'stage:'+value};
                try {
                    if(p.get('command')==='eraseCookies') {
                        for(const c of document.cookie.split(';'))document.cookie=c.split('=')[0].trim()+'=; Max-Age=0; Path=/';
                        document.title=prefix+JSON.stringify({ok:true});return;
                    }
                    if(p.get('command')==='seed') {
                        progress('localStorage');localStorage.setItem('veil_test',value);sessionStorage.setItem('veil_test',value);
                        document.cookie='veil_test='+value+'; Path=/; Max-Age=3600';
                        if(disk) {
                            progress('cache');const cache=await caches.open('veil_test');await cache.put('/page/cached',new Response(value));
                            progress('indexedDB');await new Promise((resolve,reject)=>{const r=indexedDB.open('veil_test',1);
                                r.onupgradeneeded=()=>r.result.createObjectStore('values');r.onerror=()=>reject(r.error);
                                r.onsuccess=()=>{const db=r.result;const tx=db.transaction('values','readwrite');tx.objectStore('values').put(value,'id');
                                    tx.oncomplete=()=>{db.close();resolve()};tx.onerror=()=>reject(tx.error)};});
                            progress('worker');await navigator.serviceWorker.register('/page/sw.js');await navigator.serviceWorker.ready;
                        }
                        document.title=prefix+JSON.stringify({ok:true});
                    } else {
                        const result={local:localStorage.getItem('veil_test'),session:sessionStorage.getItem('veil_test'),cookies:document.cookie};
                        if(disk){result.caches=await caches.keys();result.databases=await indexedDB.databases();result.workers=(await navigator.serviceWorker.getRegistrations()).length}
                        document.title=prefix+JSON.stringify(result);
                    }
                } catch(e) {document.title=prefix+JSON.stringify({error:String(e),stage,secure:isSecureContext})}
            })();</script>""")
        server.addPage("page/sw.js","self.addEventListener('install',()=>self.skipWaiting());")
        server.type("page/sw.js","application/javascript")
        withContext(Dispatchers.Main) {
            saved=app.prefs.backupSettings(true)
            seen=app.prefs.cookieSelectionPromptSeen
            app.prefs.autoClear=false; app.prefs.clearSearchCookies=false; app.prefs.noScreenshots=false
        }
        if(app.prefs.adblock){
            val started=android.os.SystemClock.elapsedRealtime()
            withTimeout(60000){while(!UboBridge.connected)delay(50)}
            UboBridge.command("stats")
            println("Storage fixture: filter engine ready in ${android.os.SystemClock.elapsedRealtime()-started} ms")
        }
        withContext(Dispatchers.Main) {
            app.prefs.cookieMode=CookieMode.ALL
            app.nav.clear(); app.browser.closeAll(); LoginSites.write(app.prefs,emptyList())
            Engine.awaitSiteClearing()
        }
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            app.nav.clear(); app.browser.closeAll(); app.prefs.restoreSettings(saved); Engine.updateLoginSites(app.prefs)
            app.prefs.cookieSelectionPromptSeen=seen; app.applyAppearance(); AppLanguage.select(activity,language)
            activity.finish()
        }; server.close()
    }
    private suspend fun ready(message:String="state",check:()->Boolean) {
        try { withTimeout(20000) { while(!withContext(Dispatchers.Main){check()}) delay(50) } }
        catch(e:TimeoutCancellationException){
            val folder=java.io.File(activity.getExternalFilesDir(null),"cookie-validation").apply{mkdirs()}
            instrument.uiAutomation.takeScreenshot()?.let{bitmap->
                java.io.File(folder,"failure.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
            }
            throw AssertionError("Cookie fixture timed out: $message",e)
        }
    }
    private suspend fun open(host:String="127.0.0.1",private:Boolean=false):Tab {
        val address=server.base.replace("127.0.0.1",host)+"/page/storage"
        val tab=withContext(Dispatchers.Main){app.browser.newTab(address,vault=private)}
        var dataReady=false;var uboReady=false
        withContext(Dispatchers.Main){
            Engine.afterSiteClearing({dataReady=true},{dataReady=true})
            Engine.afterUblock(5000){uboReady=true}
        }
        fixturePages[tab.id] = address
        // Initial about:blank can finish before the requested page: wait for the fixture itself.
        try { ready("load $host (private=$private)"){tab.url==address && tab.title=="Cookie fixture" && !tab.loading && !tab.covering} }
        catch(e:AssertionError){
            val details=withContext(Dispatchers.Main){"Fixture open: url=${tab.url}, title=${tab.title}, loading=${tab.loading}, covering=${tab.covering}, dataReady=$dataReady, uboReady=$uboReady, sessionOpen=${tab.session.isOpen}, requests=${server.requests.map{it.path}}"}
            throw AssertionError(details,e)
        }
        return tab
    }
    private suspend fun seed(tab:Tab,value:String) {
        val result=command(tab,"seed",value)
        assertTrue(result.toString(),result.optBoolean("ok"))
    }
    private suspend fun command(tab:Tab,command:String,value:String=""):JSONObject {
        val id=++serial;val prefix="COOKIE_FIXTURE_$id:"
        // Attaching an inactive Gecko session may briefly report about:blank. The fixture URL
        // is stable and must not be reconstructed from that transient browser presentation state.
        val target=fixturePages.getValue(tab.id)+"?command=$command&value=$value&disk=${!tab.vault}&id=$id"
        loadActive(tab,target)
        try { ready("page $command"){tab.title.startsWith(prefix+"{")} }
        catch(e:AssertionError){throw AssertionError("Fixture command=$command, private=${tab.vault}, url=${tab.url}, loading=${tab.loading}, title=${tab.title}, requests=${server.requests.map{it.path}}",e)}
        return JSONObject(withContext(Dispatchers.Main){tab.title.removePrefix(prefix)})
    }
    private suspend fun loadActive(tab: Tab,url: String) {
        withContext(Dispatchers.Main) { app.browser.select(tab) }
        // Follow normal navigation so a pending load from the previous attachment cannot
        // overwrite the fixture command, and site clearing completes before scripts run.
        instrument.waitForIdleSync()
        withContext(Dispatchers.Main) { app.browser.open(url,vault=tab.vault) }
    }
    private suspend fun clear(force:Boolean=false) = withContext(Dispatchers.Main) {
        Engine.clearLeftovers(true,preserveLogin=!force); Engine.awaitSiteClearing()
    }
    @Test fun selectedModeClearsUnlistedStorageAndKeepsPrivateAndExtensionStorage()=runBlocking<Unit>{
        val normal=open(); val unlisted=open("localhost"); val private=open(private=true)
        seed(normal,"kept"); seed(unlisted,"removed"); seed(private,"private")
        command(unlisted,"eraseCookies")
        withContext(Dispatchers.Main){app.prefs.cookieMode=CookieMode.SELECTED;LoginSites.write(app.prefs,listOf("127.0.0.1"))}
        val sites=withContext(Dispatchers.Main){Engine.siteData()}
        assertTrue(sites.sites.contains("127.0.0.1")); assertTrue(sites.cookieSites.contains("127.0.0.1"))
        assertTrue(sites.sites.contains("localhost")); assertFalse(sites.cookieSites.contains("localhost"))
        clear()
        assertEquals("kept",command(normal,"report").getString("local"))
        val storage=command(unlisted,"report")
        assertTrue(storage.toString(),storage.isNull("local"));assertTrue(storage.isNull("session"))
        assertEquals(0,storage.getJSONArray("caches").length());assertEquals(0,storage.getJSONArray("databases").length());assertEquals(0,storage.getInt("workers"))
        val privateData=command(private,"report")
        assertEquals("private",privateData.getString("local"));assertEquals("private",privateData.getString("session"))
        assertTrue(privateData.getString("cookies").contains("veil_test=private"))
        assertNotNull(Engine.ublock)
        clear(force=true)
        assertTrue("127.0.0.1" in LoginSites.read(app.prefs.loginSites))
        val cleared=command(normal,"report")
        assertTrue(cleared.isNull("local"));assertFalse(cleared.getString("cookies").contains("veil_test="))
        assertEquals("private",command(private,"report").getString("local"))
    }
    @Test fun allThreeModesAndOldBackupsKeepTheirMeaning()=runBlocking<Unit>{
        withContext(Dispatchers.Main){
            app.prefs.cookieMode=CookieMode.SELECTED; LoginSites.write(app.prefs,emptyList())
            assertFalse(app.browser.newTab("about:blank").session.settings.usePrivateMode)
            app.prefs.cookieMode=CookieMode.NONE; LoginSites.write(app.prefs,listOf("example.com"))
            assertTrue(app.browser.newTab("about:blank").session.settings.usePrivateMode)
            val none=app.prefs.backupSettings(true); app.prefs.cookieMode=CookieMode.ALL; app.prefs.restoreSettings(none)
            assertEquals(CookieMode.NONE,app.prefs.cookieMode)
            val legacy=JSONObject(none.toString()).apply{remove("cookie_mode")}
            app.prefs.restoreSettings(legacy); assertEquals(CookieMode.SELECTED,app.prefs.cookieMode)
            legacy.put("login_sites","[]"); app.prefs.restoreSettings(legacy); assertEquals(CookieMode.NONE,app.prefs.cookieMode)
            legacy.put("keep_cookies",true); app.prefs.restoreSettings(legacy); assertEquals(CookieMode.ALL,app.prefs.cookieMode)
            assertFalse(app.browser.newTab("about:blank").session.settings.usePrivateMode)
            assertTrue(app.browser.newTab("about:blank",vault=true).session.settings.usePrivateMode)
        }
    }
    @Test fun exitingClearsAccordingToModeAndDoesNotForgetTheList()=runBlocking<Unit>{
        val normal=open(); seed(normal,"selected")
        withContext(Dispatchers.Main){app.prefs.cookieMode=CookieMode.SELECTED;LoginSites.write(app.prefs,listOf("127.0.0.1"));app.exit()}
        val restored=open()
        assertEquals("selected",command(restored,"report").getString("local"))
        withContext(Dispatchers.Main){LoginSites.write(app.prefs,emptyList());app.exit()}
        val cleared=open()
        assertTrue(command(cleared,"report").isNull("local"))
    }
    private fun find(label:String):AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun walk(n:AccessibilityNodeInfo?):AccessibilityNodeInfo? {
            if(n==null || !n.isVisibleToUser)return null
            if(n.text?.toString()==label || n.contentDescription?.toString()==label)return n
            return (0 until n.childCount).firstNotNullOfOrNull{walk(n.getChild(it))}
        }
        return walk(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun node(label:String):AccessibilityNodeInfo=try { withTimeout(10000){
        var forward=true
        while(true){
            find(label)?.let{return@withTimeout it}
            fun scroll(n:AccessibilityNodeInfo?):Boolean{
                if(n==null)return false
                if(n.isScrollable && n.performAction(if(forward)AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))return true
                return (0 until n.childCount).any{scroll(n.getChild(it))}
            }
            if(!scroll(instrument.uiAutomation.rootInActiveWindow))forward=!forward
            delay(80)
        }
        @Suppress("UNREACHABLE_CODE") error(label)
    } } catch(e:TimeoutCancellationException) {
        val folder=java.io.File(activity.getExternalFilesDir(null),"cookie-validation").apply{mkdirs()}
        instrument.uiAutomation.takeScreenshot()?.let{b->java.io.File(folder,"failure.png").outputStream().use{b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
        throw AssertionError("Missing cookie UI label: $label",e)
    }
    private suspend fun tap(label:String){var n=node(label);while(!n.isClickable)n=n.parent!!;assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_CLICK));delay(150)}
    @Test fun firstSelectedPromptAndBothSiteSwitchesWork()=runBlocking<Unit>{
        val normal=open();seed(normal,"existing")
        val private=open(private=true)
        withContext(Dispatchers.Main){app.prefs.cookieSelectionPromptSeen=false;app.openSettings(SettingsPage.DATA)}
        tap(tr(R.string.ui_keep_cookies));tap(CookieMode.SELECTED.label);node(tr(R.string.cookies_first_selected_title))
        assertEquals(CookieMode.ALL,app.prefs.cookieMode)
        tap(tr(R.string.cookies_add_existing));ready{app.prefs.cookieMode==CookieMode.SELECTED}
        assertTrue(LoginSites.read(app.prefs.loginSites).contains("127.0.0.1"));assertTrue(app.prefs.cookieSelectionPromptSeen)
        tap(tr(R.string.site_data_title));tap(tr(R.string.site_data_keep,"127.0.0.1"))
        ready{"127.0.0.1" !in LoginSites.read(app.prefs.loginSites)}
        withContext(Dispatchers.Main){app.nav.clear();app.browser.select(normal)}
        tap(tr(R.string.ui_site_info))
        tap(tr(R.string.cookies_stay_signed_in));assertTrue("127.0.0.1" in LoginSites.read(app.prefs.loginSites))
        withContext(Dispatchers.Main){app.siteInfoOpen=false;app.browser.select(private)}
        tap(tr(R.string.ui_site_info))
        delay(300);assertNull(find(tr(R.string.cookies_stay_signed_in)))
    }
    @Test fun decliningTheInitialImportDoesNotSilentlyAddSites()=runBlocking<Unit>{
        val normal=open();seed(normal,"existing")
        withContext(Dispatchers.Main){app.prefs.cookieSelectionPromptSeen=false;app.openSettings(SettingsPage.DATA)}
        tap(tr(R.string.ui_keep_cookies));tap(CookieMode.SELECTED.label);tap(tr(R.string.ui_cancel))
        assertEquals(CookieMode.ALL,app.prefs.cookieMode);assertFalse(app.prefs.cookieSelectionPromptSeen)
        tap(tr(R.string.ui_keep_cookies));tap(CookieMode.SELECTED.label);tap(tr(R.string.cookies_use_current))
        assertEquals(CookieMode.SELECTED,app.prefs.cookieMode);assertTrue(LoginSites.read(app.prefs.loginSites).isEmpty())
        tap(tr(R.string.ui_keep_cookies));tap(CookieMode.ALL.label)
        tap(tr(R.string.ui_keep_cookies));tap(CookieMode.SELECTED.label)
        assertEquals(CookieMode.SELECTED,app.prefs.cookieMode);assertNull(find(tr(R.string.cookies_first_selected_title)))
    }
    @Test fun sixLanguagesAndStylesPreserveTheModeAndBothSessions()=runBlocking<Unit>{
        val normal=open();val private=open(private=true)
        withContext(Dispatchers.Main){app.prefs.cookieSelectionPromptSeen=true}
        for(tag in listOf("zh-Hans","zh-Hant","en","ja","ru","ko"))for(style in 0..2){
            withContext(Dispatchers.Main){
                AppLanguage.select(activity,tag);app.prefs.interfaceStyle=if(style==1)1 else 0
                app.prefs.eink=style==2;app.prefs.theme=if(style==1)2 else 1;app.applyAppearance()
                app.nav.clear();app.openSettings(SettingsPage.DATA)
            }
            tap(tr(R.string.ui_keep_cookies)); CookieMode.entries.forEach{node(it.label)}; tap(CookieMode.SELECTED.label)
            withContext(Dispatchers.Main){
                assertEquals(CookieMode.SELECTED,Prefs(activity).cookieMode)
                assertSame(normal.session,app.browser.tabs.first{it.id==normal.id}.session)
                assertSame(private.session,app.browser.tabs.first{it.id==private.id}.session)
            }
        }
    }
    @Test fun oldInstallMigrationIsPersistedEvenWithAnEmptySelectedList() {
        val name="cookie-mode-fixture-"+java.util.UUID.randomUUID()
        val data=activity.getSharedPreferences(name,android.content.Context.MODE_PRIVATE)
        val context=object:android.content.ContextWrapper(activity){
            override fun getSharedPreferences(ignored:String,mode:Int)=data
        }
        try {
            check(data.edit().putBoolean("keep_cookies",false).putString("login_sites","[\"example.com\"]").commit())
            val first=Prefs(context);assertEquals(CookieMode.SELECTED,first.cookieMode)
            first.loginSites="[]";assertEquals(CookieMode.SELECTED,Prefs(context).cookieMode)
            first.cookieMode=CookieMode.NONE;first.loginSites="[\"example.com\"]"
            assertEquals(CookieMode.NONE,Prefs(context).cookieMode)
        } finally { activity.deleteSharedPreferences(name) }
    }
    @Test fun largeTextAndBothOrientationsKeepAllChoicesReachable()=runBlocking<Unit>{
        val original=android.provider.Settings.System.getString(activity.contentResolver,"font_scale") ?: "1.0"
        fun font(value:String){instrument.uiAutomation.executeShellCommand("settings put system font_scale $value").close()}
        try {
            font("1.4")
            withContext(Dispatchers.Main){AppLanguage.select(activity,"ru");app.prefs.cookieSelectionPromptSeen=true}
            for(orientation in listOf(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)){
                withContext(Dispatchers.Main){activity.requestedOrientation=orientation};delay(500)
                for(style in 0..2)for(theme in 1..2){
                    withContext(Dispatchers.Main){
                        app.prefs.interfaceStyle=if(style==1)1 else 0;app.prefs.eink=style==2;app.prefs.theme=theme
                        app.applyAppearance();app.nav.clear();app.openSettings(SettingsPage.DATA)
                    }
                    tap(tr(R.string.ui_keep_cookies));CookieMode.entries.forEach{node(it.label)};tap(CookieMode.SELECTED.label)
                }
            }
        } finally {
            font(original)
            withContext(Dispatchers.Main){activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}
        }
    }
    @Test fun clearingOrdinaryWebsitesPreservesActualExtensionStorage()=runBlocking<Unit>{
        assertExtensionStorageSurvives { clear(force=true) }
    }
    private suspend fun assertExtensionStorageSurvives(clearAction: suspend () -> Unit) {
        ready{Engine.ublock!=null}
        val extension=Engine.ublock!!
        assertTrue("uBlock is disabled in the emulator profile",extension.metaData.enabled)
        val root=checkNotNull(extension.metaData.optionsPageUrl).substringBeforeLast('/')
        val probe=withContext(Dispatchers.Main){org.mozilla.geckoview.GeckoSession().also{session->
            session.contentDelegate=object:org.mozilla.geckoview.GeckoSession.ContentDelegate{
                override fun onTitleChange(session:org.mozilla.geckoview.GeckoSession,title:String?){probeTitle=title ?: ""}
            };session.open(Engine.runtime)
        }}
        suspend fun probe(op:String,value:String=""):JSONObject{
            withContext(Dispatchers.Main){probeTitle="";probe.loadUri("$root/veil-cookie-fixture.html?op=$op&value=$value")}
            ready("extension $op"){probeTitle.startsWith("COOKIE_EXTENSION:")}
            return JSONObject(probeTitle.removePrefix("COOKIE_EXTENSION:"))
        }
        try{
            val token=java.util.UUID.randomUUID().toString()
            val before=probe("set",token)
            assertEquals(before.toString(),token,before.optString("sentinel"))
            clearAction()
            val after=probe("read")
            assertEquals(after.toString(),token,after.optString("sentinel"))
            assertEquals(before.getInt("filters"),after.getInt("filters"))
        }finally{probe("remove");withContext(Dispatchers.Main){probe.close()}}
    }
    private var probeTitle=""

    @Test fun websiteDataAndDownloadRulesAdaptToSixLocalesAndKeepSessions()=runBlocking<Unit>{
        val normal=open(); val private=open(private=true); seed(normal,"ui")
        val languages=listOf("zh-Hans","zh-Hant","en","ja","ru","ko")
        val font=android.provider.Settings.System.getString(activity.contentResolver,"font_scale") ?: "1.0"
        try {
            for((i,tag) in languages.withIndex()) {
                if(i==3) instrument.uiAutomation.executeShellCommand("settings put system font_scale 1.4").close()
                withContext(Dispatchers.Main){
                    AppLanguage.select(activity,tag);app.prefs.interfaceStyle=if(i%3==1)1 else 0;app.prefs.eink=i%3==2
                    app.prefs.theme=if(i%2==0)1 else 2;app.applyAppearance()
                    activity.requestedOrientation=if(i%2==0)android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    app.nav.clear();app.openSettings(SettingsPage.SITE_DATA)
                }
                node(tr(R.string.site_data_search));node(tr(R.string.site_data_clear_all));node(tr(R.string.site_data_keep,"127.0.0.1"))
                withContext(Dispatchers.Main){app.openSettings(SettingsPage.DOWNLOAD_RULES)}
                tap(tr(R.string.download_wifi_only));assertTrue(Prefs(activity).downloadWifiOnly)
                tap(tr(R.string.download_wifi_only));assertFalse(Prefs(activity).downloadWifiOnly)
                node(tr(R.string.download_connections));tap(tr(R.string.download_speed_limit));tap(tr(R.string.download_megabytes,2))
                assertEquals(2,Prefs(activity).downloadMegabytes)
                if(i==0 || i==1 || i==2) {
                    val folder=java.io.File(activity.getExternalFilesDir(null),"rules-validation").apply{mkdirs()}
                    instrument.uiAutomation.takeScreenshot()?.let{bitmap->java.io.File(folder,"rules-$i.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
                }
                withContext(Dispatchers.Main){
                    assertSame(normal.session,app.browser.tabs.first{it.id==normal.id}.session)
                    assertSame(private.session,app.browser.tabs.first{it.id==private.id}.session)
                    app.prefs.downloadMegabytes=0
                }
            }
            withContext(Dispatchers.Main){
                val legacy=JSONObject(app.prefs.backupSettings(false).toString())
                Prefs.DOWNLOAD_RULE_KEYS.forEach(legacy::remove)
                app.prefs.validateBackup(legacy)
                assertThrows(IllegalArgumentException::class.java){app.prefs.validateBackup(JSONObject(legacy.toString()).put("download_connections",9))}
            }
        }finally{
            instrument.uiAutomation.executeShellCommand("settings put system font_scale $font").close()
            withContext(Dispatchers.Main){activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}
        }
    }

    /** Release gate: uses Gecko's actual profile, ordinary/private jars and extension storage. */
    @Test fun diskInventoryAndTargetedClearPassTheStorageContract()=runBlocking<Unit>{
        val normal=open(); val other=open("localhost"); val private=open(private=true)
        seed(normal,"disk");seed(other,"other");seed(private,"private")
        // A memory-only cookie must not contribute to the disk count.
        val before=withContext(Dispatchers.Main){Engine.siteData().diskCookies["127.0.0.1"] ?: 0}
        server.addPage("page/session","""<script>document.cookie='session_only=memory; Path=/';document.title='session-ready'</script>""")
        loadActive(normal,server.base+"/page/session")
        ready("session cookie fixture"){normal.title=="session-ready"}
        assertEquals(before,withContext(Dispatchers.Main){Engine.siteData().diskCookies["127.0.0.1"] ?: 0})
        val inventory=withContext(Dispatchers.Main){Engine.storedSites()}
        assertTrue(inventory.toString(),inventory.any{it.site=="127.0.0.1" && it.cookies>0 && it.bytes>0})
        assertTrue(inventory.any{it.site=="localhost" && it.bytes>0})
        assertFalse(inventory.any{it.site.contains("moz-extension")})
        loadActive(normal,server.base+"/page/storage")
        ready("storage fixture after inventory"){normal.title=="Cookie fixture" && !normal.loading}
        withContext(Dispatchers.Main){Engine.clearStoredSites(listOf("127.0.0.1"))}
        assertTrue(command(normal,"report").isNull("local"))
        assertFalse(command(normal,"report").getString("cookies").contains("veil_test="))
        assertEquals("other",command(other,"report").getString("local"))
        assertEquals("private",command(private,"report").getString("local"))
        assertTrue(command(private,"report").getString("cookies").contains("veil_test=private"))
        // Exercise the native base-domain branch too, on a site with no private counterpart.
        withContext(Dispatchers.Main){Engine.clearStoredSites(listOf("localhost"))}
        assertTrue(command(other,"report").isNull("local"))
        assertExtensionStorageSurvives { withContext(Dispatchers.Main){Engine.clearStoredSites(listOf("127.0.0.1","localhost"))} }
        val proof=JSONObject().put("contract",SiteStorage.CONTRACT).put("gecko",BuildConfig.GECKO_VERSION).put("passed",true)
            .put("sourceSha256",BuildConfig.STORAGE_CONTRACT_SHA256)
        java.io.File(instrument.targetContext.filesDir,"site-storage-probe.json").writeText(proof.toString())
    }
}
