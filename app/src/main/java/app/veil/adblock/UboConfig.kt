package app.veil.adblock

import app.veil.core.Engine
import app.veil.core.Prefs
import app.veil.browser.awaitValue
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.net.URI

/** Portable user configuration only: no compiled assets, counters or request history. */
object UboConfig {
    private val mutex = Mutex()
    private suspend fun <T> available(prefs: Prefs,block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            val temporary = !prefs.adblock
            var extension: org.mozilla.geckoview.WebExtension? = null
            try {
                withTimeout(90000) { while (Engine.ublock == null) delay(25) }
                if (temporary) {
                    extension = Engine.runtime.webExtensionController.enable(checkNotNull(Engine.ublock),
                        org.mozilla.geckoview.WebExtensionController.EnableSource.USER).awaitValue()
                    UboBridge.attach(checkNotNull(extension))
                }
                withTimeout(90000) { while (!UboBridge.connected || UboBridge.listOverrides.isNotEmpty()) delay(25) }
                block()
            } finally {
                if (temporary && extension != null) withContext(NonCancellable) {
                    val disabled = withTimeout(15000) { Engine.runtime.webExtensionController.disable(extension,
                        org.mozilla.geckoview.WebExtensionController.EnableSource.USER).awaitValue() }
                    UboBridge.attach(disabled)
                }
            }
        }
    }
    suspend fun capture(prefs: Prefs): JSONObject = available(prefs) { UboBridge.command("backupConfig").also(::validate) }
    suspend fun restore(prefs: Prefs,config: JSONObject,merge: Boolean) {
        validate(config)
        available(prefs) { UboBridge.command("restoreConfig",JSONObject().put("config",config).put("merge",merge)) }
    }
    fun validate(config: JSONObject) {
        require(config.getInt("v") == 1)
        require(config.keys().asSequence().toSet() == setOf("v","userSettings","hiddenSettings","importedLists","selectedFilterLists","whitelist","userFilters","permanentRules"))
        require(config.toString().length <= 4*1024*1024)
        for (key in listOf("importedLists","selectedFilterLists","whitelist","permanentRules")) {
            val array = config.getJSONArray(key)
            require(array.length() <= if (key.endsWith("Lists")) 2048 else 10000)
            for (i in 0 until array.length()) {
                require(array.get(i) is String)
                val text = array.getString(i)
                require(text.length <= 8192 && text.none { it == '\n' || it == '\r' || it == '\u0000' })
                if (key == "importedLists") {
                    val uri = URI(text)
                    require(uri.scheme in listOf("http","https") && uri.host != null && uri.rawUserInfo == null && uri.rawFragment == null)
                }
            }
        }
        require(config.get("userFilters") is String && config.getString("userFilters").length <= 2*1024*1024)
        for (key in listOf("userSettings","hiddenSettings")) {
            val values = config.getJSONObject(key); require(values.length() <= 256)
            values.keys().forEach {
                require(it.matches(Regex("[a-zA-Z][a-zA-Z0-9]{0,127}")))
                val v = values.get(it)
                require(v is Boolean || v is Number && v.toDouble().isFinite() || v is String && v.length <= 8192 && v.none { c -> c == '\n' || c == '\r' || c == '\u0000' })
            }
        }
    }
}
