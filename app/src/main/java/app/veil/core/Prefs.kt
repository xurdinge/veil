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
    private class Slot(val read: () -> Any, val update: (Any) -> Unit)
    private val slots = mutableMapOf<String,Slot>()
    var extremePrivacy by bool("extreme_privacy",false)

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
    private var pipChoice by bool("pip_enabled",true)
    var pipEnabled: Boolean get() = !extremePrivacy && pipChoice; set(value) { pipChoice = value }
    private var audioChoice by bool("background_audio",true)
    var backgroundAudio: Boolean get() = !extremePrivacy && audioChoice; set(value) { audioChoice = value }
    var playerGestures by bool("player_gestures",true)
    var subtitleSize by int("subtitle_size",18)
    var subtitleBackground by int("subtitle_background",1)
    var playerSwipeSeek by bool("player_swipe_seek",true)
    var playerHoldSpeed by bool("player_hold_speed",true)
    var playerSwipeVolume by bool("player_swipe_volume",true)
    var playerSwipeBrightness by bool("player_swipe_brightness",true)
    var appIcon by string("app_icon", "black")
    var engineId by string("engine", "bing")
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
    var doh by int("doh", 3)
    private var screenshotChoice by bool("no_screenshots", false)
    var noScreenshots: Boolean get() = extremePrivacy || screenshotChoice; set(value) { screenshotChoice = value }
    var scanCameraAsked by bool("scan_camera_asked", false)
    var downloadNotificationAsked by bool("download_notification_asked", false)
    // Preserve the folder already selected before this setting was named "export location".
    var exportFolder by string("download_folder", "")
    var exportFolderName by string("download_folder_name", "")
    var askExportLocation by bool("ask_download_location", false)
    private var exportChoice by bool("auto_export",false)
    var autoExport: Boolean get() = !extremePrivacy && exportChoice; set(value) { exportChoice = value }
    var downloadWifiOnly by bool("download_wifi_only",false)
    var downloadSimultaneous by int("download_simultaneous",2)
    var downloadConnections by int("download_connections",5)
    var downloadMegabytes by int("download_megabytes",0)
    private var legacyKeepCookies by bool("keep_cookies", false)
    private var cookieModeValue by int("cookie_mode",if (sp.contains("keep_cookies")) CookieMode.legacy(legacyKeepCookies,sp.getString("login_sites","[]") ?: "[]").ordinal else CookieMode.NONE.ordinal)
    var cookieMode: CookieMode
        get() = if (extremePrivacy) CookieMode.NONE else CookieMode.from(cookieModeValue)
        set(value) { cookieModeValue = value.ordinal; legacyKeepCookies = value == CookieMode.ALL }
    /** Compatibility for older callers and v1 backups. New code uses [cookieMode]. */
    var keepCookies: Boolean
        get() = cookieMode == CookieMode.ALL
        set(value) { cookieMode = CookieMode.legacy(value,loginSites) }
    var cookieSelectionPromptSeen by bool("cookie_selection_prompt_seen",false)
    // A device-specific opt-in. Never enable a different phone's provider by restoring a backup.
    private var autofillChoice by bool("system_autofill",false)
    var systemAutofill: Boolean get() = !extremePrivacy && autofillChoice; set(value) { autofillChoice = value }
    /** Explicit ordinary-site exceptions when general cookie retention is disabled. */
    var loginSites by string("login_sites", "[]")
    /** Close every tab and the app when Veil stays in the background for [autoClearDelay] s. */
    private var autoClearChoice by bool("auto_clear", false)
    var autoClear: Boolean get() = extremePrivacy || autoClearChoice; set(value) { autoClearChoice = value }
    private var leaveChoice by bool("clear_unretained_on_leave",true)
    // ALL has no unretained sites. Preserve the previous choice for the other modes.
    var clearUnretainedOnLeave: Boolean get() = extremePrivacy || (cookieMode != CookieMode.ALL && leaveChoice); set(value) { leaveChoice = value }
    /** Wipe search engines' cookies at every start and exit, so searches can't be tied together. */
    private var searchCookieChoice by bool("clear_search_cookies", true)
    var clearSearchCookies: Boolean get() = extremePrivacy || searchCookieChoice; set(value) { searchCookieChoice = value }
    /** Show labels under the menu icons. */
    var menuLabels by bool("menu_labels", true)
    var menuLayout by string("menu_layout", "")
    var menuSeenVersion by int("menu_seen_version", 0)
    var menuCatalogVersion by int("menu_catalog_version", 0)
    var previewVolume by int("preview_volume", 100)
    var translationTarget by string("translation_target", "zh-Hans")
    var scanTranslationSource by string("scan_translation_source", "")
    var translationMode by int("translation_mode", 0)
    var translationExcluded by string("translation_excluded", "")
    var browserIdentity by string("browser_identity", "{}")
    /** Browsing traces: cleared by panic; private-space selections never enter this map. */
    var identitySites by string("identity_sites", "{}")
    private var delayChoice by int("auto_clear_delay", 0)
    var autoClearDelay: Int get() = if (extremePrivacy) 0 else delayChoice; set(value) { delayChoice = value }
    private var screenChoice by bool("clear_on_screen_off",false)
    var clearOnScreenOff: Boolean get() = extremePrivacy || screenChoice; set(value) { screenChoice = value }

    init {
        // Freeze the migration: removing the last selected site must not turn SELECTED into NONE.
        if (!sp.contains("cookie_mode") || cookieModeValue !in CookieMode.entries.indices) cookieMode = cookieMode
    }

    /** Deliberately excludes browsing traces, OS grants, prompts and update timestamps. */
    fun backupSettings(includeSites: Boolean): org.json.JSONObject = org.json.JSONObject().apply {
        BACKUP_KEYS.forEach { key -> put(key,slots.getValue(key).read()) }
        put("keep_cookies",CookieMode.from(cookieModeValue) == CookieMode.ALL)
        put("cookie_mode",CookieMode.from(cookieModeValue).ordinal)
        DOWNLOAD_RULE_KEYS.forEach { put(it,slots.getValue(it).read()) }
        SUBTITLE_KEYS.forEach { put(it,slots.getValue(it).read()) }
        SITE_CLEAR_KEYS.forEach { put(it,slots.getValue(it).read()) }
        if (includeSites) put("identity_sites",identitySites)
    }

    fun validateBackup(settings: org.json.JSONObject) {
        settings.keys().forEach { key ->
            require(key in BACKUP_KEYS || key in DOWNLOAD_RULE_KEYS || key in SUBTITLE_KEYS || key in SITE_CLEAR_KEYS || key == "identity_sites" || key == "cookie_mode")
            val current = slots.getValue(key).read(); val value = settings.get(key)
            require(when (current) { is Int -> value is Int; is Boolean -> value is Boolean; is String -> value is String && value.length <= 2*1024*1024; else -> false })
        }
        if (settings.has("cookie_mode")) require(settings.getInt("cookie_mode") in CookieMode.entries.indices)
        if (settings.has("download_simultaneous")) require(settings.getInt("download_simultaneous") in 1..5)
        if (settings.has("download_connections")) require(settings.getInt("download_connections") in 1..8)
        if (settings.has("download_megabytes")) require(settings.getInt("download_megabytes") in listOf(0,1,2,5,10))
        if (settings.has("subtitle_size")) require(settings.getInt("subtitle_size") in 12..32)
        if (settings.has("subtitle_background")) require(settings.getInt("subtitle_background") in 0..2)
    }

    fun restoreSettings(settings: org.json.JSONObject) {
        validateBackup(settings)
        val settings = org.json.JSONObject(settings.toString()).apply {
            if (has("keep_cookies") && !has("cookie_mode")) put("cookie_mode",CookieMode.legacy(getBoolean("keep_cookies"),optString("login_sites",loginSites)).ordinal)
            if (has("cookie_mode")) put("keep_cookies",getInt("cookie_mode") == CookieMode.ALL.ordinal)
        }
        check(sp.edit().apply {
            settings.keys().forEach { key -> when (val value = settings.get(key)) {
                is Int -> putInt(key,value); is Boolean -> putBoolean(key,value); is String -> putString(key,value)
            } }
        }.commit())
        settings.keys().forEach { key -> slots.getValue(key).update(settings.get(key)) }
    }

    companion object {
        // Optional v1 backup fields, so backups made before download rules remain readable.
        val DOWNLOAD_RULE_KEYS = setOf("download_wifi_only","download_simultaneous","download_connections","download_megabytes")
        val SUBTITLE_KEYS = setOf("subtitle_size","subtitle_background")
        val SITE_CLEAR_KEYS = setOf("clear_unretained_on_leave","extreme_privacy")
        val BACKUP_KEYS = setOf("theme","interface_style","glass_tint","eink","eink_binary","eink_contrast",
            "eink_reduced_motion","eink_paging","eink_refresh","reader_font_size","reader_line_height","reader_width",
            "reader_font","reader_justify","reader_palette","reader_images","reader_paging","page_zoom","tab_swipe",
            "edge_gestures","volume_key_paging","pip_enabled","background_audio","player_gestures","player_swipe_seek",
            "player_hold_speed","player_swipe_volume","player_swipe_brightness","app_icon","engine","custom_engines",
            "search_shortcuts","sniff_depth","sniff_enabled","sniff_floating_button","adblock","https_strict","safe_browsing",
            "doh","no_screenshots","ask_download_location","auto_export","keep_cookies","login_sites","auto_clear",
            "clear_search_cookies","menu_labels","menu_layout","preview_volume","translation_target","translation_mode",
            "browser_identity","auto_clear_delay","clear_on_screen_off","update_mirror","update_mirror_custom","auto_update_check")
    }

    private fun int(key: String, def: Int) = pref(key, def, { k, d -> getInt(k, d) }, { k, v -> putInt(k, v) })
    private fun long(key: String, def: Long) = pref(key, def, { k, d -> getLong(k, d) }, { k, v -> putLong(k, v) })
    private fun bool(key: String, def: Boolean) =
        pref(key, def, { k, d -> getBoolean(k, d) }, { k, v -> putBoolean(k, v) })
    private fun string(key: String, def: String) =
        pref(key, def, { k, d -> getString(k, d) ?: d }, { k, v -> putString(k, v) })

    private fun <T : Any> pref(
        key: String,
        def: T,
        get: SharedPreferences.(String, T) -> T,
        put: SharedPreferences.Editor.(String, T) -> Unit,
    ) = object : ReadWriteProperty<Any?, T> {
        private val state = mutableStateOf(sp.get(key, def))
        init {
            @Suppress("UNCHECKED_CAST")
            slots[key] = Slot({ state.value }, { state.value = it as T })
        }
        override fun getValue(thisRef: Any?, property: KProperty<*>): T = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            state.value = value
            sp.edit { put(key, value) }
        }
    }
}
