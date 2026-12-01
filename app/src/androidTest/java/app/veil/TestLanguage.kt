package app.veil

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import app.veil.core.AppLanguage

/** Existing UI regressions use an explicit locale rather than the emulator's system language. */
object TestLanguage {
    fun startActivity(instrument: Instrumentation, intent: Intent): Activity {
        instrument.runOnMainSync { AppLanguage.select(instrument.targetContext,"zh-Hans") }
        val name = intent.component?.className ?: error("explicit intent required")
        val monitor = instrument.addMonitor(name, null, false)
        try {
            instrument.targetContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val deadline = android.os.SystemClock.uptimeMillis() + 60_000
            while (true) {
                var activity: Activity? = null
                instrument.runOnMainSync {
                    // A new instance, or the existing single-task one that received the intent.
                    activity = (monitor.lastActivity ?: androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).firstOrNull { it.javaClass.name == name })
                        ?.takeIf { (it as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) != false }
                }
                activity?.let { return it }
                check(android.os.SystemClock.uptimeMillis() < deadline) { "$name was not resumed within 60 s" }
                Thread.sleep(50)
            }
        } finally { instrument.removeMonitor(monitor) }
    }
}
