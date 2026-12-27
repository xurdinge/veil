package app.veil.update

import androidx.compose.runtime.*
import app.veil.core.Prefs
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.net.URI

data class UpdateMirror internal constructor(val id: String,val prefix: String?) {
    val host: String get() = prefix?.let { URI(it).host } ?: "github.com"
    internal fun url(original: String): String {
        require(github(URI(original)))
        return if (prefix == null) original else prefix+original
    }
    internal fun allows(uri: URI): Boolean = https(uri) && (github(uri) || prefix != null &&
        (uri.host == host || uri.host?.endsWith(".$host") == true))
    internal fun redirect(uri: URI): String = if (prefix != null && github(uri)) url(uri.toString()) else uri.toString()
    companion object {
        const val AUTO = "auto"
        val DIRECT = UpdateMirror("direct",null)
        val DEFAULTS = listOf(
            DIRECT,
            UpdateMirror("gh-proxy","https://gh-proxy.com/"),
            UpdateMirror("ghfast","https://ghfast.top/"),
            UpdateMirror("gh-proxy-org","https://gh-proxy.org/"),
            UpdateMirror("gh-noki","https://gh.noki.icu/"),
            UpdateMirror("ghproxy-net","https://ghproxy.net/"),
            UpdateMirror("gh-dpik","https://gh.dpik.top/"),
        )
        private fun https(uri: URI) = uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.port in listOf(-1,443) && uri.fragment == null
        private fun github(uri: URI) = https(uri) && (uri.host in setOf("github.com","api.github.com") || uri.host.endsWith(".githubusercontent.com"))
        fun custom(value: String): UpdateMirror {
            val uri = URI(value.trim()); require(https(uri) && uri.query == null)
            return UpdateMirror("custom",uri.toString().trimEnd('/')+"/")
        }
    }
}

data class MirrorMeasurement(val delayMillis: Long,val bytesPerSecond: Long)

internal interface UpdateTransport {
    suspend fun text(url: String,mirror: UpdateMirror = UpdateMirror.DIRECT): String
    suspend fun probe(release: UpdateRelease,mirror: UpdateMirror): MirrorMeasurement
    suspend fun download(release: UpdateRelease,target: File,mirror: UpdateMirror,progress: suspend (Long) -> Unit)
}

/** Selection is saved; speed samples and release metadata stay in memory. */
class UpdateMirrors internal constructor(private val prefs: Prefs?,private val http: UpdateTransport) {
    private var transientSelection by mutableStateOf(UpdateMirror.AUTO)
    private var transientCustom by mutableStateOf("")
    var measurements by mutableStateOf<Map<String,MirrorMeasurement?>>(emptyMap()); private set
    var testing by mutableStateOf(false); private set
    var activeMirror by mutableStateOf<UpdateMirror?>(null); internal set
    internal var lastRelease: UpdateRelease? = null
    private val mutex = Mutex()
    val customPrefix get() = prefs?.updateMirrorCustom ?: transientCustom
    val entries: List<UpdateMirror> get() = UpdateMirror.DEFAULTS + listOfNotNull(
        customPrefix.takeIf { it.isNotBlank() }?.let { runCatching { UpdateMirror.custom(it) }.getOrNull() })
    val selectedId: String get() = (prefs?.updateMirror ?: transientSelection).takeIf { id ->
        id == UpdateMirror.AUTO || entries.any { it.id == id }
    } ?: UpdateMirror.AUTO
    fun select(id: String) {
        require(id == UpdateMirror.AUTO || entries.any { it.id == id })
        transientSelection = id; prefs?.updateMirror = id
    }
    fun setCustom(value: String) {
        if (value.isBlank()) {
            val selected = selectedId == "custom"
            transientCustom = ""; prefs?.updateMirrorCustom = ""; measurements = measurements - "custom"
            if (selected) select(UpdateMirror.AUTO)
            return
        }
        val mirror = UpdateMirror.custom(value)
        val normalized = mirror.prefix!!
        transientCustom = normalized; prefs?.updateMirrorCustom = normalized
        measurements = measurements - mirror.id; select(mirror.id)
    }
    internal suspend fun measure(release: UpdateRelease): Map<String,MirrorMeasurement?> = mutex.withLock {
        testing = true
        try {
            val samples = coroutineScope { entries.map { mirror -> async {
                mirror.id to try { withTimeoutOrNull(4500) { http.probe(release,mirror) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            } }.awaitAll().toMap() }
            measurements = samples; samples
        } finally { testing = false }
    }
    internal suspend fun ranked(release: UpdateRelease): List<UpdateMirror> {
        val selected = selectedId
        if (selected != UpdateMirror.AUTO) return entries.filter { it.id == selected }
        val samples = measure(release)
        val ranked = entries.sortedByDescending { samples[it.id]?.bytesPerSecond ?: 0 }
        if (selected == UpdateMirror.AUTO && samples.values.none { it != null }) throw IOException("No update source available")
        return ranked
    }
    internal fun failed(id: String) { measurements = measurements + (id to null) }
}
