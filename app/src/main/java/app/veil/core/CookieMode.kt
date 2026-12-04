package app.veil.core

import app.veil.R

enum class CookieMode(@param:androidx.annotation.StringRes val labelId: Int) {
    ALL(R.string.cookies_keep_all), SELECTED(R.string.cookies_keep_selected), NONE(R.string.cookies_keep_none), ASK(R.string.cookies_ask_to_save);
    val label get() = tr(labelId)
    companion object {
        fun from(value: Int) = entries.getOrNull(value) ?: ALL
        fun legacy(keepAll: Boolean,sites: String) = if (keepAll) ALL
            else if (runCatching { org.json.JSONArray(sites).length() > 0 }.getOrDefault(false)) SELECTED else NONE
    }
}
