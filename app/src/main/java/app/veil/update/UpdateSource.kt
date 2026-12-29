package app.veil.update

import app.veil.BuildConfig
import org.json.JSONObject
import java.io.File
import app.veil.core.Prefs
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.IOException

internal interface UpdateSource {
    suspend fun latest(): UpdateRelease
    suspend fun download(release: UpdateRelease, target: File, progress: suspend (Long) -> Unit)
}

internal class GitHubUpdateSource(prefs: Prefs? = null,private val http: UpdateTransport = UpdateHttp()) : UpdateSource {
    private val manifestName = if (app.veil.browser.SYSTEM_WEBVIEW) "update-lite.json" else "update.json"
    val mirrors = UpdateMirrors(prefs,http)
    private suspend fun official(): UpdateRelease {
        val repository = BuildConfig.UPDATE_REPOSITORY
        val latest = JSONObject(http.text("https://api.github.com/repos/$repository/releases/latest"))
        require(!latest.getBoolean("draft") && !latest.getBoolean("prerelease"))
        val tag = latest.getString("tag_name")
        require(tag.matches(Regex("v[0-9]+\\.[0-9]+\\.[0-9]+")))
        val assets = latest.getJSONArray("assets")
        val manifests = (0 until assets.length()).map { assets.getJSONObject(it) }.filter { it.getString("name") == manifestName }
        if (manifests.isEmpty()) throw UpdateHttpFailure(404)
        val manifest = manifests.single()
        val url = manifest.getString("browser_download_url")
        UpdateRelease.requireAssetUrl(url,repository,tag)
        val release = UpdateRelease.parse(http.text(url),repository,tag,latest.optString("body"))
        require((0 until assets.length()).map { assets.getJSONObject(it) }.any {
            it.getString("browser_download_url") == release.url && it.getLong("size") == release.size
        })
        return release
    }
    override suspend fun latest(): UpdateRelease {
        var original: Exception = IOException("GitHub unavailable")
        val direct = try { withTimeoutOrNull(3000) { official() } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { original = e; null }
        val release = direct ?: coroutineScope {
            val replies = Channel<Result<UpdateRelease>>(Channel.UNLIMITED)
            val selected = mirrors.selectedId
            val choices = mirrors.entries.filter { selected == UpdateMirror.AUTO || selected == it.id }
            val jobs = choices.map { mirror -> launch {
                try {
                    val text = http.text("https://github.com/${BuildConfig.UPDATE_REPOSITORY}/releases/latest/download/$manifestName",mirror)
                    val version = JSONObject(text).getString("versionName")
                    replies.send(Result.success(UpdateRelease.parse(text,BuildConfig.UPDATE_REPOSITORY,"v$version","")))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { replies.send(Result.failure(e)) }
            } }
            try {
                repeat(jobs.size) { replies.receive().getOrNull()?.let { return@coroutineScope it } }
                throw original
            } finally { jobs.forEach { it.cancel() }; replies.cancel() }
        }
        mirrors.lastRelease = release
        return release
    }
    override suspend fun download(release: UpdateRelease,target: File,progress: suspend (Long) -> Unit) {
        var last: Exception = IOException("Update unavailable"); var integrity = false
        for (mirror in mirrors.ranked(release)) {
            try {
                currentCoroutineContext().ensureActive()
                target.delete(); progress(0); mirrors.activeMirror = mirror
                http.download(release,target,mirror,progress)
                return
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { last = e; integrity = integrity || e is UpdateIntegrityFailure; mirrors.failed(mirror.id); target.delete() }
        }
        throw if (integrity) UpdateIntegrityFailure() else last
    }
}
