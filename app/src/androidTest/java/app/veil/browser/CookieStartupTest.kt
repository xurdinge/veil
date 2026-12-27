package app.veil.browser

import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.*
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run phases in separate instrumentation processes; regular suites skip these two phase fixtures. */
class CookieStartupTest {
    private val retainAll get()=InstrumentationRegistry.getArguments().getString("cookie_startup_all")=="true"
    private val instrument=InstrumentationRegistry.getInstrumentation()
    private val snapshot get()=instrument.targetContext.getSharedPreferences("cookie-startup-fixture",Context.MODE_PRIVATE)
    private fun phase(name:String){
        assumeTrue(InstrumentationRegistry.getArguments().getString("cookie_startup_phase")==name)
        assertTrue(android.os.Build.MODEL.contains("sdk",true))
    }
    private fun start():Pair<MainActivity,AppState>{
        val activity=TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        return activity to (activity.application as VeilApp).state
    }
    @Test fun prepareStartupData()=runBlocking<Unit>{
        phase("prepare")
        val (activity,app)=start();val server=FixtureServer(instrument.context.assets)
        server.addPage("page/startup","<!doctype html><title>Startup fixture</title>")
        var prepared=false
        try {
            withContext(Dispatchers.Main){
                check(snapshot.edit().putString("original",app.prefs.backupSettings(true).toString()).commit())
                app.prefs.autoClear=false;app.prefs.clearSearchCookies=false;app.prefs.cookieMode=CookieMode.ALL
                app.browser.closeAll();LoginSites.write(app.prefs,listOf("127.0.0.1"))
                Engine.awaitSiteClearing()
            }
            for(host in listOf("127.0.0.1","localhost")){
                val tab=withContext(Dispatchers.Main){app.browser.newTab(server.base.replace("127.0.0.1",host)+"/page/startup")}
                withTimeout(15000){while(withContext(Dispatchers.Main){tab.loading || tab.covering})delay(50)}
                withContext(Dispatchers.Main){tab.session.loadUri("javascript:void(localStorage.setItem('veil_startup','yes'),document.cookie='veil_startup=yes; Max-Age=3600; Path=/',document.title='Fixture saved')")}
                withTimeout(10000){while(withContext(Dispatchers.Main){tab.title!="Fixture saved"})delay(50)}
            }
            val sites=withContext(Dispatchers.Main){Engine.siteData()}
            assertTrue(sites.cookieSites.containsAll(listOf("127.0.0.1","localhost")))
            withContext(Dispatchers.Main){
                app.prefs.clearUnretainedOnLeave=true
                app.prefs.cookieMode=if(retainAll)CookieMode.ALL else CookieMode.SELECTED
            }
            // Wait for the ordinary cookie database's asynchronous writer before process termination.
            delay(3000);prepared=true
        } finally {
            withContext(Dispatchers.Main){
                if(!prepared)app.prefs.restoreSettings(JSONObject(snapshot.getString("original","{}")!!))
                app.browser.closeAll();activity.finish()
            };server.close()
        }
    }
    @Test fun verifyColdStartupCleanup()=runBlocking<Unit>{
        phase("verify")
        val (activity,app)=start()
        try {
            assertEquals(if(retainAll)CookieMode.ALL else CookieMode.SELECTED,app.prefs.cookieMode)
            val data=withContext(Dispatchers.Main){Engine.awaitSiteClearing();Engine.siteData()}
            assertTrue(data.sites.contains("127.0.0.1"));assertTrue(data.cookieSites.contains("127.0.0.1"))
            assertEquals(retainAll,data.sites.contains("localhost"))
            assertEquals(retainAll,data.cookieSites.contains("localhost"))
        } finally {
            withContext(Dispatchers.Main){
                val original=JSONObject(checkNotNull(snapshot.getString("original",null)))
                app.prefs.restoreSettings(original);Engine.updateLoginSites(app.prefs);app.browser.closeAll();activity.finish()
                check(instrument.targetContext.deleteSharedPreferences("cookie-startup-fixture"))
            }
        }
    }
}
