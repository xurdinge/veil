package app.veil.core

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** User settings, including explicitly remembered identity rules erased by panic. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("veil", Context.MODE_PRIVATE)

    /** 0 = system, 1 = light, 2 = dark */
    var theme by int("theme", 0)
    var interfaceStyle by int("interface_style",0)
    var glassTint by int("glass_tint",75)
    var eink by bool("eink",false)
    var einkBinary by bool("eink_binary",false)
    var updateMirror by string("update_mirror","auto")
    var updateMirrorCustom by string("update_mirror_custom","")
    var autoUpdateCheck by bool("auto_update_check",true)
    var lastUpdateCheck by long("last_update_check",0L)
    var updateRetryAfter by long("update_retry_after",0L)
    var updateCheckFailures by int("update_check_failures",0)
    var updateSnoozedVersion by long("update_snoozed_version",0L)
    var updateSnoozedUntil by long("update_snoozed_until",0L)
    var einkContrast by bool("eink_contrast",true)
    var einkReducedMotion by bool("eink_reduced_motion",true)
    var einkPaging by int("eink_paging",1)
    var einkRefresh by int("eink_refresh",0)
    var einkPromptSeen by bool("eink_prompt_seen",false)
    var readerFontSize by int("reader_font_size",3)
    var readerLineHeight by int("reader_line_height",1)
    var readerWidth by int("reader_width",1)
    var readerFont by int("reader_font",0)
    var readerJustify by bool("reader_justify",false)
    var readerPalette by int("reader_palette",0)
    var readerImages by bool("reader_images",true)
    /** -1 follows e-ink mode until explicitly selected. */
    var readerPaging by int("reader_paging",-1)
    var pageZoom by int("page_zoom",100)
    var tabSwipe by bool("tab_swipe",true)
    var edgeGestures by bool("edge_gestures",true)
    var volumeKeyPaging by bool("volume_key_paging",false)
    var pipEnabled by bool("pip_enabled",true)
    var backgroundAudio by bool("background_audio",false)
    var playerGestures by bool("player_gestures",true)
    var playerSwipeSeek by bool("player_swipe_seek",true)
    var playerHoldSpeed by bool("player_hold_speed",true)
    var playerSwipeVolume by bool("player_swipe_volume",true)
    var playerSwipeBrightness by bool("player_swipe_brightness",true)
    var appIcon by string("app_icon", "black")
    var engineId by string("engine", "yandex")
    /** JSON array of {id,name,template} */
    var customEngines by string("custom_engines", "[]")
    var searchShortcuts by string("search_shortcuts", "{}")
    var sniffDepth by int("sniff_depth", SniffDepth.STANDARD.ordinal)
    var sniffEnabled by bool("sniff_enabled", true)
    var sniffFloatingButton by bool("sniff_floating_button",true)
    var adblock by bool("adblock", true)
    /** false = HTTPS-First (upgrade, fall back to http); true = HTTPS-Only (strict) */
    var httpsStrict by bool("https_strict", false)
    var safeBrowsing by bool("safe_browsing", false)
    /** index into Engine.DOH_PROVIDERS; 0 = off */
    var doh by int("doh", 0)
    var noScreenshots by bool("no_screenshots", false)
    var scanCameraAsked by bool("scan_camera_asked", false)
    var downloadNotificationAsked by bool("download_notification_asked", false)
    // Preserve the folder already selected before this setting was named "export location".
    var exportFolder by string("download_folder", "")
    var exportFolderName by string("download_folder_name", "")
    var askExportLocation by bool("ask_download_location", false)
    var autoExport by bool("auto_export",false)
    /** Keep cookies and site storage between launches (stay logged in). History is never kept. */
    var keepCookies by bool("keep_cookies", true)
    /** Close every tab and the app when Veil stays in the background for [autoClearDelay] s. */
    var autoClear by bool("auto_clear", false)
    /** Wipe search engines' cookies at every start and exit, so searches can't be tied together. */
    var clearSearchCookies by bool("clear_search_cookies", true)
    /** Show labels under the menu icons. */
    var menuLabels by bool("menu_labels", true)
    var menuLayout by string("menu_layout", "")
    var menuSeenVersion by int("menu_seen_version", 0)
    var menuCatalogVersion by int("menu_catalog_version", 0)
    var previewVolume by int("preview_volume", 100)
    var translationTarget by string("translation_target", "zh-Hans")
    var translationMode by int("translation_mode", 0)
    var translationExcluded by string("translation_excluded", "")
    var browserIdentity by string("browser_identity", "{}")
    /** Browsing traces: cleared by panic; private-space selections never enter this map. */
    var identitySites by string("identity_sites", "{}")
    var autoClearDelay by int("auto_clear_delay", 3)
    var clearOnScreenOff by bool("clear_on_screen_off",false)

    private fun int(key: String, def: Int) = pref(key, def, { k, d -> getInt(k, d) }, { k, v -> putInt(k, v) })
    private fun long(key: String, def: Long) = pref(key, def, { k, d -> getLong(k, d) }, { k, v -> putLong(k, v) })
    private fun bool(key: String, def: Boolean) =
        pref(key, def, { k, d -> getBoolean(k, d) }, { k, v -> putBoolean(k, v) })
    private fun string(key: String, def: String) =
        pref(key, def, { k, d -> getString(k, d) ?: d }, { k, v -> putString(k, v) })

    private fun <T> pref(
        key: String,
        def: T,
        get: SharedPreferences.(String, T) -> T,
        put: SharedPreferences.Editor.(String, T) -> Unit,
    ) = object : ReadWriteProperty<Any?, T> {
        private val state = mutableStateOf(sp.get(key, def))
        override fun getValue(thisRef: Any?, property: KProperty<*>): T = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            state.value = value
            sp.edit { put(key, value) }
        }
    }
}
