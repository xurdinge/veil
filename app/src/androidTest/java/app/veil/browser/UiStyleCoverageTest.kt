package app.veil.browser

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.R
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import app.veil.core.*
import app.veil.download.*
import app.veil.ui.SettingsPage
import app.veil.ui.theme.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Exercises the shared control contracts and captures actual pages with synthetic data. */
@RunWith(AndroidJUnit4::class)
class UiStyleCoverageTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var app: AppState
    private lateinit var server: FixtureServer
    private lateinit var saved: Map<String,*>
    private var language = ""
    private var createdVault = false
    private val capture get() = InstrumentationRegistry.getArguments().getString("capture_all_ui") == "true"

    @Before fun setup() = runBlocking<Unit> {
        assertTrue("Only a dedicated emulator may run these tests",android.os.Build.MODEL.contains("sdk",true))
        saved = instrument.targetContext.getSharedPreferences("veil",0).all
        language = AppLanguage.tag
        server = FixtureServer(instrument.context.assets)
        activity = instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        app = (activity.application as VeilApp).state
        withContext(Dispatchers.Main) {
            app.prefs.autoClear = false; app.prefs.noScreenshots = false
            AppLanguage.select(activity,InstrumentationRegistry.getArguments().getString("test_language") ?: "zh-Hans"); clearSurfaces()
            if (InstrumentationRegistry.getArguments().getString("test_rotation") == "1")
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        await { Engine.helper != null && !app.downloads.loading }
        delay(700)
    }
    @After fun cleanup() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            clearSurfaces(); app.downloads.wipe(); app.browser.closeAll()
            app.prefs.theme = saved["theme"] as? Int ?: 0
            app.prefs.interfaceStyle = saved["interface_style"] as? Int ?: 0
            app.prefs.glassTint = saved["glass_tint"] as? Int ?: 75
            app.prefs.eink = saved["eink"] as? Boolean ?: false
            app.prefs.readerPaging = saved["reader_paging"] as? Int ?: -1
            app.prefs.autoClear = saved["auto_clear"] as? Boolean ?: false
            app.prefs.noScreenshots = saved["no_screenshots"] as? Boolean ?: false
            if (createdVault) app.vault.destroy()
            AppLanguage.select(activity,language); app.applyAppearance(); activity.finish()
        }
        server.close()
    }
    private fun clearSurfaces() {
        app.settingsOpen = false; app.settingsPage = null; app.menuOpen = false; app.tabsOpen = false
        app.sniffOpen = false; app.downloadsOpen = false; app.editing = false; app.readerSettingsOpen = false
        app.identitySettings = false; app.identityTab = null; app.translations.tab = null
        app.vaultOpen = false; app.vaultSetupOpen = false
        if (app.menuEditorOpen) app.closeMenuEditor(false)
        app.closeScan(); app.closePreview(); app.browser.requests.clear(); app.downloads.notice = null
    }
    private suspend fun await(check: () -> Boolean) = withTimeout(30000) { while (!withContext(Dispatchers.Main) { check() }) delay(50) }
    private suspend fun shot(name: String) {
        delay(800); instrument.waitForIdleSync()
        if (!capture) return
        val folder = File(activity.getExternalFilesDir(null),"ui-style-coverage").apply { mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(folder,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
        }
    }
    private fun find(label: String): AccessibilityNodeInfo? {
        instrument.uiAutomation.clearCache()
        fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && (node.contentDescription?.toString() == label || node.text?.toString() == label)) return node
            for (i in 0 until node.childCount) walk(node.getChild(i))?.let { return it }
            return null
        }
        return walk(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun node(label: String): AccessibilityNodeInfo = withTimeout(5000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) { found = find(label); if (found == null) delay(100) }
        found
    }
    private fun mode(kind: Int,theme: Int) {
        app.prefs.theme = theme; app.prefs.interfaceStyle = if (kind == 0) 0 else 1
        app.prefs.eink = kind == 2; app.prefs.glassTint = 10; app.applyAppearance()
    }

    @Test fun extraVersionTapsKeepPassphraseSheetOpen() = runBlocking<Unit> {
        for (kind in 0..2) {
            withContext(Dispatchers.Main) {
                app.nav.clear()
                mode(kind,1 + kind % 2)
                app.openSettings(SettingsPage.ABOUT)
            }
            delay(400)
            val version = android.graphics.Rect().also(node(tr(R.string.ui_version))::getBoundsInScreen)
            // Keep tapping the same screen coordinates even after the dialog takes focus.
            suspend fun tapVersion() {
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,version.exactCenterX(),version.exactCenterY(),0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(instrument.uiAutomation.injectInputEvent(event,true)) } finally { event.recycle() }
                }
                delay(110)
            }
            repeat(6) { tapVersion() }
            assertFalse(withContext(Dispatchers.Main) { app.vaultSetupOpen })
            tapVersion()
            val opened = withContext(Dispatchers.Main) {
                assertEquals(Screen.VaultSetup,app.nav.top)
                app.nav.entries.last().id
            }
            repeat(4) { tapVersion() }
            delay(600)
            assertEquals("Extra taps dismissed the passphrase sheet in style $kind",opened,
                withContext(Dispatchers.Main) { app.nav.entries.lastOrNull()?.id })
            node(tr(R.string.ui_passphrase))
            if (kind == 1) {
                var cancel = node(tr(R.string.ui_cancel))
                while (!cancel.isClickable) cancel = cancel.parent ?: error("Missing cancel action")
                assertTrue(cancel.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            } else instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await { app.nav.top == Screen.Settings(SettingsPage.ABOUT) }
        }
    }

    @Test fun controlsKeepTheirActionsAndTouchTargetsAcrossStyles() = runBlocking<Unit> {
        var toggle by mutableStateOf(false); var checked by mutableStateOf(false)
        var radio by mutableStateOf(false); var position by mutableFloatStateOf(.3f)
        withContext(Dispatchers.Main) { activity.setContent {
            VeilTheme(app.prefs.theme == 2,app.prefs.interfaceStyle,app.prefs.eink,.1f) {
                NativeStylePage { Column(Modifier.fillMaxSize().background(if (S.current.material.glass) androidx.compose.ui.graphics.Color.Transparent else C.c.bg).statusBarsPadding().padding(D.s4)) {
                    VeilSwitch(toggle,{ toggle = it },Modifier.semantics { contentDescription = "toggle" })
                    VeilCheckbox(checked,{ checked = it },Modifier.semantics { contentDescription = "check" })
                    VeilRadioButton(radio,{ radio = true },Modifier.semantics { contentDescription = "choice" })
                    VeilSlider(position,{ position = it },Modifier.semantics { contentDescription = "range" })
                    VeilButton({},enabled = false) { Text("Disabled") }
                    VeilOutlinedButton({}) { Text("Action") }
                } }
            }
        } }
        for (kind in 0..2) for (theme in 1..2) {
            withContext(Dispatchers.Main) { mode(kind,theme); toggle = false; checked = false; radio = false; position = .3f }
            delay(500)
            shot("$kind-$theme-controls-before")
            for (label in listOf("toggle","check","choice","range")) {
                val action = if (label == "range") AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id else AccessibilityNodeInfo.ACTION_CLICK
                // Compose may expose the description as a text-only child of the control.
                var element = node(label)
                while (element.actionList.none { it.id == action }) element = element.parent ?: error("No action for $label in $kind-$theme")
                val bounds = android.graphics.Rect().also(element::getBoundsInScreen)
                val minimum = 48*activity.resources.displayMetrics.density-1
                assertTrue("Touch target is too small: $label $bounds",bounds.width() >= minimum && bounds.height() >= minimum)
                if (label != "range") assertTrue("Cannot activate $label in $kind-$theme",element.performAction(action))
                else {
                    // Check the 48dp outer edge with real input as well as accessibility.
                    val x = bounds.left+bounds.width()*.85f; val y = bounds.exactCenterY()+minimum/2-1
                    val now = android.os.SystemClock.uptimeMillis()
                    for (event in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                        android.view.MotionEvent.obtain(now,android.os.SystemClock.uptimeMillis(),event,x,y,0).let { motion ->
                            motion.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue(instrument.uiAutomation.injectInputEvent(motion,true)); motion.recycle()
                        }
                    }
                    await { position > .8f }
                    assertTrue(element.performAction(action,Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,.75f) }))
                }
            }
            await { toggle && checked && radio && kotlin.math.abs(position-.75f) < .01f }
            shot("$kind-$theme-controls")
        }
    }

    @Test fun everyNativePageUsesTheSharedStyleWithoutReplacingSessions() = runBlocking<Unit> {
        val paragraphs = "<p>Local articles should remain readable while native controls follow the selected appearance. Preferences belong to the device and sessions remain isolated.</p>".repeat(30)
        server.addPage("page/article","<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>Veil sample</title><article>$paragraphs</article>")
        server.add("sample.png",instrument.context.assets.open("scan/single.png").use { it.readBytes() }); server.type("sample.png","image/png")
        fun resource(path: String,kind: ResourceKind,mime: String) = Resource("${server.base}/$path",mime,-1,kind,
            mapOf("Cookie" to "fixture=source"),"${server.base}/page/article","Veil sample",false)
        val image = resource("sample.png",ResourceKind.IMAGE,"image/png")
        val video = resource("separate/master.m3u8",ResourceKind.VIDEO,"application/vnd.apple.mpegurl")
        val home = withContext(Dispatchers.Main) { app.browser.newTab() }
        val article = withContext(Dispatchers.Main) { app.browser.newTab("${server.base}/page/article") }
        await { article.reader.available }
        val completed = withContext(Dispatchers.Main) { app.downloads.enqueue(image) }
        await { completed.state == DownloadState.COMPLETE }
        val paused = DownloadTask(UUID.randomUUID().toString(),false,CryptoFile.key(),System.currentTimeMillis(),
            resource("sample.mp4",ResourceKind.VIDEO,"video/mp4")).apply { state = DownloadState.PAUSED; total = 104857600; received = 36700160 }
        withContext(Dispatchers.Main) {
            app.downloads.tasks.add(paused); article.sniffer.resources.addAll(listOf(image,video)); app.browser.select(home)
        }
        val fixtureCode = UUID.randomUUID().toString()
        withContext(Dispatchers.IO) {
            app.vault.destroy(); assertTrue(app.vault.setCode("",fixtureCode)); assertTrue(app.vault.unlock(fixtureCode))
        }
        createdVault = true
        withContext(Dispatchers.Main) { app.vault.add("Veil sample","${server.base}/page/article") }
        for (kind in 0..2) for (theme in 1..2) {
            withContext(Dispatchers.Main) { clearSurfaces(); mode(kind,theme); app.browser.select(home) }
            delay(800)
            shot("$kind-$theme-home")
            for (page in listOf<SettingsPage?>(null)+SettingsPage.entries) {
                if (page == SettingsPage.EINK && kind != 2) continue
                withContext(Dispatchers.Main) { clearSurfaces(); app.settingsOpen = true; app.settingsPage = page }
                shot("$kind-$theme-settings-${page?.name ?: "root"}")
            }
            suspend fun surface(name: String,open: () -> Unit) {
                withContext(Dispatchers.Main) { clearSurfaces(); app.browser.select(home); open() }
                shot("$kind-$theme-$name")
            }
            surface("menu") { app.menuOpen = true }
            surface("tabs") { app.tabsOpen = true }
            surface("sniff-empty") { app.openSniffer() }
            surface("downloads") { app.openDownloads() }
            surface("identity") { app.identitySettings = true }
            surface("menu-editor") { app.openMenuEditor() }
            surface("address") { app.editing = true }
            surface("vault-setup") { app.vaultSetupOpen = true }
            surface("vault") { app.vaultOpen = true }
            surface("message") { app.browser.requests += UiRequest.Message(app.browser.nextId(),"Veil sample","Local sample",onResult = {}) }
            surface("date") { app.browser.requests += UiRequest.DateTime(app.browser.nextId(),
                org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt.Type.DATE,"2026-11-29",null,null,{}) }
            surface("time") { app.browser.requests += UiRequest.DateTime(app.browser.nextId(),
                org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt.Type.TIME,"12:34",null,null,{}) }
            withContext(Dispatchers.Main) {
                clearSurfaces(); app.browser.select(article)
                article.sniffer.resources.clear(); article.sniffer.resources.addAll(listOf(image,video))
                app.openSniffer()
            }
            shot("$kind-$theme-sniff-resources")
            withContext(Dispatchers.Main) { clearSurfaces(); app.translations.tab = article }
            shot("$kind-$theme-translate")
            withContext(Dispatchers.Main) { clearSurfaces(); app.prefs.readerPaging = 1; app.updateReaders(); article.reader.toggle() }
            await { article.reader.active }
            shot("$kind-$theme-reader")
            withContext(Dispatchers.Main) { app.readerSettingsOpen = true }
            shot("$kind-$theme-reader-format")
            withContext(Dispatchers.Main) { app.readerSettingsOpen = false; article.reader.exit() }
            await { !article.reader.active }
            withContext(Dispatchers.Main) { clearSurfaces(); app.previewTask = completed }
            await { activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 }
            // Preview contents remain protected; never override FLAG_SECURE to capture them.
            withContext(Dispatchers.Main) { app.closePreview() }
            await { activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE == 0 }
            surface("scanner") { app.startScan() }
            withContext(Dispatchers.Main) { app.closeScan() }
            withContext(Dispatchers.Main) { assertTrue(home.session.isOpen); assertTrue(article.session.isOpen) }
            val persisted = Prefs(instrument.targetContext)
            assertEquals(theme,persisted.theme); assertEquals(kind != 0,persisted.interfaceStyle == 1); assertEquals(kind == 2,persisted.eink)
        }
    }

    @Test fun dateAndTimePromptsKeepTheirInitialValuesAndProtocolFormats() = runBlocking<Unit> {
        for (kind in 0..2) {
            withContext(Dispatchers.Main) { mode(kind,1) }
            for ((inputType,initial) in listOf(DateTimePrompt.Type.DATE to "2026-11-29",DateTimePrompt.Type.TIME to "12:34",DateTimePrompt.Type.DATETIME_LOCAL to "2026-11-29T12:34")) {
                var reply: String? = null
                withContext(Dispatchers.Main) { app.browser.requests += UiRequest.DateTime(app.browser.nextId(),inputType,initial,null,null,{ reply = it }) }
                shot("prompt-$kind-$inputType")
                suspend fun confirm() {
                    var element: AccessibilityNodeInfo? = node(tr(R.string.ui_ok))
                    while (element != null && !element.isClickable) element = element.parent
                    assertTrue(element?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
                    delay(300)
                }
                confirm()
                if (inputType == DateTimePrompt.Type.DATETIME_LOCAL) confirm()
                await { reply != null }
                assertEquals(initial,reply)
            }
        }
    }
}
