package app.veil.update

import android.content.ContextWrapper
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.*
import app.veil.core.AppLanguage
import app.veil.core.Prefs
import app.veil.core.tr
import app.veil.ui.AutomaticUpdateDialog
import app.veil.ui.UpdateSettings
import app.veil.ui.theme.VeilTheme
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.io.IOException
import java.util.UUID

class AutomaticUpdateTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: MainActivity
    private lateinit var scope: CoroutineScope
    private lateinit var prefs: Prefs
    private lateinit var isolated: android.content.SharedPreferences
    private lateinit var model: AppUpdater
    private val day = 24*60*60*1000L
    private val hour = 60*60*1000L
    private var versionOffset = 1L
    private var clock = 10*day
    private val candidate get() = UpdateRelease(BuildConfig.VERSION_CODE+versionOffset,"1.2.0",
        "https://github.com/xurdinge/veil/releases/download/v1.2.0/veil.apk","0".repeat(64),1024*1024,26)
    private inner class Source : UpdateSource {
        var calls = 0; var downloads = 0; var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun latest(): UpdateRelease { calls++; gate?.await(); failure?.let { throw it }; return candidate }
        override suspend fun download(release: UpdateRelease,target: File,progress: suspend (Long) -> Unit) { downloads++ }
    }
    private lateinit var source: Source
    private var step = ""
    @Before fun setup() = runBlocking<Unit> {
        activity = TestLanguage.startActivity(instrument,Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        isolated = instrument.targetContext.getSharedPreferences("automatic-update-${UUID.randomUUID()}",0)
        prefs = Prefs(object : ContextWrapper(instrument.targetContext) {
            override fun getSharedPreferences(name: String,mode: Int) = isolated
        })
        source = Source()
        model = withContext(Dispatchers.Main) { AppUpdater(activity,scope,source,prefs) { clock } }
    }
    @After fun cleanup() = runBlocking<Unit> {
        scope.cancel(); isolated.edit().clear().commit()
        withContext(Dispatchers.Main) { AppLanguage.select(activity,"zh-Hans"); activity.finish() }
    }
    private suspend fun await(predicate: () -> Boolean) {
        try { withTimeout(15000) { while (!withContext(Dispatchers.Main) { predicate() }) delay(30) } }
        catch (error: TimeoutCancellationException) { throw AssertionError("Step=$step stage=${model.stage} enabled=${prefs.autoUpdateCheck} prompt=${model.automaticPrompt != null}",error) }
    }
    private fun find(label: String): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) instrument.uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) return node
            return (0 until node.childCount).firstNotNullOfOrNull { visit(node.getChild(it)) }
        }
        return visit(instrument.uiAutomation.rootInActiveWindow)
    }
    private suspend fun click(label: String) {
        try { withTimeout(10000) {
            while (true) {
                var node = find(label)
                while (node != null && !node.isClickable) node = node.parent
                if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { delay(250); return@withTimeout }
                delay(100)
            }
        } } catch (error: TimeoutCancellationException) { throw AssertionError("Cannot click $label in ${AppLanguage.tag}",error) }
    }
    @Test fun successfulChecksUseAnHourlyIntervalAndSnoozeOnlyTheSameVersion() = runBlocking<Unit> {
        assertTrue(prefs.autoUpdateCheck)
        withContext(Dispatchers.Main) { model.checkAutomatically() }
        await { model.automaticPrompt != null }
        assertEquals(1,source.calls); assertEquals(0,source.downloads); assertEquals(clock,prefs.lastUpdateCheck)
        withContext(Dispatchers.Main) { model.dismissAutomaticPrompt(); model.checkAutomatically() }
        assertNull(model.automaticPrompt); assertEquals(1,source.calls)
        clock += hour
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { source.calls == 2 && model.stage == UpdateStage.AVAILABLE }
        assertNull("The same snoozed version must not interrupt the user",model.automaticPrompt)
        clock += hour; versionOffset++
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { source.calls == 3 && model.automaticPrompt != null }
        assertEquals(0,source.downloads)
    }
    @Test fun disablingCancelsInFlightChecksWhileManualChecksStillWork() = runBlocking<Unit> {
        source.gate = CompletableDeferred()
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { source.calls == 1 }
        withContext(Dispatchers.Main) { model.setAutomaticChecks(false); source.gate!!.complete(Unit) }
        delay(100)
        assertFalse(Prefs(object : ContextWrapper(activity) { override fun getSharedPreferences(name: String,mode: Int) = isolated }).autoUpdateCheck)
        assertNull(model.automaticPrompt); assertEquals(0,prefs.lastUpdateCheck)
        withContext(Dispatchers.Main) { model.checkAutomatically() }; assertEquals(1,source.calls)
        withContext(Dispatchers.Main) { model.check() }; await { model.stage == UpdateStage.AVAILABLE }
        assertNull(model.automaticPrompt); assertEquals(2,source.calls)
    }
    @Test fun failuresAreQuietAndBackgroundCancellationDoesNotDelayTheNextForegroundCheck() = runBlocking<Unit> {
        source.failure = IOException("Offline")
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { model.stage == UpdateStage.IDLE }
        assertNull(model.error); assertNull(model.automaticPrompt)
        withContext(Dispatchers.Main) { model.check() }; await { model.stage == UpdateStage.FAILED }
        assertEquals(R.string.update_check_failed,model.error)
        withContext(Dispatchers.Main) {
            prefs.lastUpdateCheck = 0; prefs.updateRetryAfter = 0; prefs.updateCheckFailures = 0
            source.failure = null; source.gate = CompletableDeferred(); model.checkAutomatically()
        }
        await { model.stage == UpdateStage.CHECKING }
        withContext(Dispatchers.Main) { model.stopAutomaticCheck(); source.gate!!.complete(Unit) }
        delay(100); assertEquals(0,prefs.lastUpdateCheck)
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { model.automaticPrompt != null }
    }
    @Test fun aFailedAutomaticAttemptDoesNotConsumeTheSuccessfulCheckInterval() = runBlocking<Unit> {
        source.failure = IOException("Offline")
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { model.stage == UpdateStage.IDLE }
        assertEquals("An offline attempt must not count as a successful check",0L,prefs.lastUpdateCheck)
        source.failure = null; clock += 4*60*1000L
        withContext(Dispatchers.Main) { model.checkAutomatically() }; assertEquals(1,source.calls)
        clock += 60*1000L
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { model.automaticPrompt != null }
        assertEquals(2,source.calls)
    }
    @Test fun enablingAutomaticChecksImmediatelyRefreshesEvenAfterARecentCheck() = runBlocking<Unit> {
        prefs.autoUpdateCheck = false; prefs.lastUpdateCheck = clock
        withContext(Dispatchers.Main) { model.setAutomaticChecks(true) }
        await { model.automaticPrompt != null }
        assertEquals(1,source.calls)
    }
    @Test fun coldStartChecksAgainAfterARecentSuccessfulCheck() = runBlocking<Unit> {
        withContext(Dispatchers.Main) { model.checkAutomatically() }; await { model.automaticPrompt != null }
        withContext(Dispatchers.Main) {
            model = AppUpdater(activity,scope,source,prefs) { clock }
            model.checkAutomatically()
        }
        await { model.automaticPrompt != null }; assertEquals(2,source.calls)
    }
    @Test fun failuresBackOffAcrossRestartsAndManualSuccessResetsTheRetry() = runBlocking<Unit> {
        source.failure = IOException("Offline")
        for ((index,minutes) in listOf(5,15,60).withIndex()) {
            withContext(Dispatchers.Main) { model.checkAutomatically() }; await { model.stage == UpdateStage.IDLE }
            assertEquals(index+1,prefs.updateCheckFailures)
            assertEquals(clock+minutes*60*1000L,prefs.updateRetryAfter)
            withContext(Dispatchers.Main) {
                model = AppUpdater(activity,scope,source,prefs) { clock }
                model.checkAutomatically()
            }
            assertEquals(index+1,source.calls)
            clock += minutes*60*1000L
        }
        clock -= 59*60*1000L
        assertTrue(prefs.updateRetryAfter > clock)
        source.failure = null
        withContext(Dispatchers.Main) { model.check() }; await { model.stage == UpdateStage.AVAILABLE }
        assertEquals(0,prefs.updateCheckFailures); assertEquals(0L,prefs.updateRetryAfter)
        assertEquals(clock,prefs.lastUpdateCheck); assertNull(model.automaticPrompt)
    }
    @Test fun promptAndToggleFollowAllSixLanguagesAndStyles() = runBlocking<Unit> {
        var viewed = 0
        for (language in listOf("zh-Hans","zh-Hant","en","ja","ru","ko")) for (style in 0..2) {
            step = "$language/$style/initial prompt"
            withContext(Dispatchers.Main) {
                AppLanguage.select(activity,language); prefs.lastUpdateCheck = 0
                activity.setContent { VeilTheme(false,if (style == 1) 1 else 0,style == 2) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { UpdateSettings(model) }
                    AutomaticUpdateDialog(model) { viewed++ }
                } }
                model.checkAutomatically()
            }
            await { find(tr(R.string.update_available_message,"1.2.0")) != null }
            click(tr(R.string.update_later)); await { model.automaticPrompt == null }
            step = "$language/$style/disable"
            click(tr(R.string.update_auto_check)); await { !prefs.autoUpdateCheck }
            step = "$language/$style/enable"
            click(tr(R.string.update_auto_check)); await { prefs.autoUpdateCheck }
            withContext(Dispatchers.Main) { prefs.lastUpdateCheck = 0; model.checkAutomatically() }
            step = "$language/$style/view update"
            await { find(tr(R.string.update_view)) != null }
            click(tr(R.string.update_view)); assertEquals(0,source.downloads)
        }
        await { viewed == 18 }
    }
}
