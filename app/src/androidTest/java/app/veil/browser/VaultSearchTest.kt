package app.veil.browser

import app.veil.TestLanguage
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.MainActivity
import app.veil.VeilApp
import app.veil.AppState
import app.veil.download.FixtureServer
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VaultSearchTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var normal: Tab
    private lateinit var previous: Triple<String,String,Boolean>

    @Before fun setup() = runBlocking {
        server = FixtureServer(instrument.context.assets)
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            previous = Triple(app.prefs.engineId,app.prefs.customEngines,app.prefs.autoClear)
            app.prefs.autoClear = true
            app.prefs.customEngines = org.json.JSONArray().put(org.json.JSONObject().put("id","vault-fixture").put("name","Fixture").put("template","${server.base}/page/search?q=%s")).toString()
            app.prefs.engineId = "vault-fixture"
            app.lockVault(); app.vault.destroy()
        }
        withContext(Dispatchers.Default) {
            check(app.vault.setCode("","vault-search-fixture")); check(app.vault.unlock("vault-search-fixture"))
        }
        withContext(Dispatchers.Main) { normal = app.browser.newTab("${server.base}/page/normal"); app.vaultOpen = true }
    }
    @After fun cleanup() = runBlocking {
        withContext(Dispatchers.Main) {
            app.lockVault(); app.vault.destroy(); app.browser.closeAll()
            app.prefs.engineId = previous.first; app.prefs.customEngines = previous.second; app.prefs.autoClear = previous.third
            activity.finish()
        }
        server.close()
    }
    private fun find(node: AccessibilityNodeInfo?, test: (AccessibilityNodeInfo)->Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        if (test(node)) return node
        for (i in 0 until node.childCount) find(node.getChild(i),test)?.let { return it }
        return null
    }
    private suspend fun node(test:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo = withTimeout(10000) {
        while (true) { find(instrument.uiAutomation.rootInActiveWindow,test)?.let { return@withTimeout it }; delay(50) }
        @Suppress("UNREACHABLE_CODE") error("node")
    }
    private suspend fun submit(text:String) {
        val target = if (text.startsWith("http")) java.net.URI(text).rawPath else "/page/search?q="
        val before = server.requests.count { it.path.startsWith(target) }
        val field = node { it.className?.toString() == "android.widget.EditText" }
        val args = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text) }
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))
        delay(250)
        assertEquals("Input was sent before submitting",before,server.requests.count { it.path.startsWith(target) })
        if (InstrumentationRegistry.getArguments().getString("capture_vault") == "true") {
            val bitmap = instrument.uiAutomation.takeScreenshot()!!
            java.io.File(activity.getExternalFilesDir(null),"vault-search.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            bitmap.recycle()
        }
        val go = node { it.contentDescription?.toString() == "前往" }
        if (!go.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val box = android.graphics.Rect().also { go.getBoundsInScreen(it) }
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(now,android.os.SystemClock.uptimeMillis(),action,box.exactCenterX(),box.exactCenterY(),0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrument.uiAutomation.injectInputEvent(event,true)) } finally { event.recycle() }
            }
        }
    }
    @Test fun privateAddressAndSearchOpenInThePrivateContainerOnlyAfterGo() = runBlocking<Unit> {
        submit("${server.base}/page/private-target")
        withTimeout(10000) { while (withContext(Dispatchers.Main) { app.vaultOpen || app.browser.current?.url?.contains("private-target") != true }) delay(50) }
        withContext(Dispatchers.Main) {
            val tab = app.browser.current!!
            assertTrue(tab.vault); assertTrue(tab.session.settings.usePrivateMode)
            assertEquals(Browser.VAULT_CONTEXT,tab.session.settings.contextId)
            assertEquals("${server.base}/page/normal",normal.url)
            app.vaultOpen = true
        }
        server.requests.clear()
        submit("veil private search")
        withTimeout(10000) { while (withContext(Dispatchers.Main) { app.browser.current?.url?.contains("q=veil+private+search") != true }) delay(50) }
        assertTrue(withContext(Dispatchers.Main) { app.browser.current!!.vault })
        assertFalse(withContext(Dispatchers.Main) { app.vaultOpen })
        withContext(Dispatchers.Main) { app.lockVault(); assertFalse(app.openVaultAddress("locked.example")) }
    }
    @Test fun lockingWhileCodeCheckIsPendingCannotReopenPrivateSpace() = runBlocking<Unit> {
        val pending = withContext(Dispatchers.Main) {
            app.lockVault()
            val parent = app.scope.coroutineContext[Job]!!
            val before = parent.children.toSet()
            app.submit("vault-search-fixture")
            val submission = parent.children.first { it !in before }
            app.shield = true; app.lockVault()
            submission
        }
        try {
            withTimeout(15000) { pending.join() }
            withContext(Dispatchers.Main) { assertNull(app.vault.opened); assertFalse(app.vaultOpen) }
            assertTrue("The code must never become a search request",server.requests.none { it.path.contains("vault-search-fixture") })
        } finally { withContext(Dispatchers.Main) { app.shield = false } }
    }
}
