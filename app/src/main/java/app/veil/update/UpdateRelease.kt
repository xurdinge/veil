package app.veil.update

import org.json.JSONObject
import java.net.URI

/** Release identity and APK integrity come from the same tagged GitHub release. */
data class UpdateRelease(val versionCode: Long, val versionName: String, val url: String, val sha256: String,
    val size: Long, val minSdk: Int, val notes: String = "") {
    companion object {
        const val MAX_APK_SIZE = 512L*1024*1024
        fun parse(text: String, repository: String, tag: String, notes: String): UpdateRelease {
            val json = JSONObject(text)
            require(json.getInt("schema") == 1 && json.getString("packageName") == app.veil.BuildConfig.APPLICATION_ID)
            val release = UpdateRelease(json.getLong("versionCode"),json.getString("versionName"),json.getString("url"),
                json.getString("sha256").lowercase(),json.getLong("size"),json.getInt("minSdk"),notes.take(8000))
            require(release.versionCode > 0 && release.minSdk >= 26 && release.versionName.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
            require(tag == "v${release.versionName}" && release.sha256.matches(Regex("[a-f0-9]{64}")) && release.size in 1..MAX_APK_SIZE)
            requireAssetUrl(release.url,repository,tag)
            return release
        }
        fun requireAssetUrl(url: String, repository: String, tag: String) {
            val uri = URI(url)
            require(uri.scheme == "https" && uri.host == "github.com" && uri.userInfo == null && uri.port == -1 && uri.query == null && uri.fragment == null)
            require(uri.rawPath.startsWith("/$repository/releases/download/$tag/") && !uri.rawPath.contains("..") &&
                !uri.rawPath.contains('%') && uri.rawPath.substringAfterLast('/').isNotEmpty())
        }
    }
}
