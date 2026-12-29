package app.veil.browser

import android.webkit.URLUtil

internal object Downloads {
    private fun header(r: IncomingResponse, name: String): String? =
        r.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun mime(r: IncomingResponse): String =
        header(r, "Content-Type")?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"

    fun fileName(r: IncomingResponse): String {
        val cd = header(r, "Content-Disposition")
        // RFC 5987 filename*=UTF-8''... is not handled by URLUtil.
        val star = cd?.let { Regex("filename\\*\\s*=\\s*UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        val name = star ?: URLUtil.guessFileName(r.uri, cd, mime(r))
        return name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
    }

}
