package app.veil.entry

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import app.veil.BrowserActivity
import app.veil.scan.ScanContent

/** Decode, consume and scrub at the boundary. All resulting actions share AppState.enterFromSystem. */
object SystemIntents {
    const val NEW_TAB = "app.veil.action.NEW_TAB"
    const val SCAN = "app.veil.action.SCAN"
    const val SEARCH = "app.veil.action.SEARCH"
    private const val DELIVER = "app.veil.action.CONSUME_TEXT"
    private const val TOKEN = "app.veil.entry.TOKEN"
    private const val MAX_TEXT = 256*1024
    private val pending = OneShotEntries()

    fun takeText(intent: Intent?): SystemEntry.Text? = try {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) null
        else {
            val key = when (intent.action) {
                Intent.ACTION_PROCESS_TEXT -> Intent.EXTRA_PROCESS_TEXT
                Intent.ACTION_SEND -> Intent.EXTRA_TEXT
                else -> null
            }
            if (key == null || intent.type?.substringBefore('/') != "text") null
            else intent.getCharSequenceExtra(key)?.takeIf { it.length <= MAX_TEXT }?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { SystemEntry.Text(it) }
        }
    } catch (_: Exception) { null }
    finally { forget(intent) }

    fun takeBrowser(intent: Intent?): SystemEntry? = try {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) null
        else when (intent.action) {
            NEW_TAB -> SystemEntry.NewTab
            SCAN -> SystemEntry.Scan
            SEARCH -> SystemEntry.Search
            DELIVER -> intent.getStringExtra(TOKEN)?.let(pending::take)
            Intent.ACTION_VIEW -> intent.dataString?.let { ScanContent.parse(it).url }?.let { SystemEntry.Link(it) }
            else -> if (intent.getBooleanExtra("veil_downloads",false)) SystemEntry.Downloads else null
        }
    } catch (_: Exception) { null }
    finally { forget(intent) }

    fun handOff(activity: Activity,entry: SystemEntry.Text) {
        val token = pending.put(entry)
        // Clear abandoned handoffs even when the browser could not resume. The timer holds no text.
        Handler(Looper.getMainLooper()).postDelayed({ pending.discard(token) },OneShotEntries.TTL)
        try {
            activity.startActivity(Intent(activity,BrowserActivity::class.java).setAction(DELIVER)
                .putExtra(TOKEN,token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        } catch (_: Exception) { pending.discard(token) }
    }

    fun forget(intent: Intent?) {
        intent ?: return
        intent.replaceExtras(null as Bundle?); intent.clipData = null; intent.selector = null
        intent.setDataAndType(null,null); intent.action = Intent.ACTION_MAIN
        intent.removeFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }
}
