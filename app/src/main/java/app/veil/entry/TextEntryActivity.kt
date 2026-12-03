package app.veil.entry

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** No UI or history entry; raw text never becomes the browser task's launch Intent. */
class TextEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val entry = if (savedInstanceState == null) SystemIntents.takeText(intent)
                else { SystemIntents.forget(intent); null }
            setIntent(Intent(Intent.ACTION_MAIN))
            if (entry != null) SystemIntents.handOff(this,entry)
        } finally { finish() }
    }
}
