package app.veil.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import app.veil.AppState
import app.veil.R
import app.veil.core.AppIconPreset
import app.veil.core.tr
import app.veil.ui.theme.*
import kotlinx.coroutines.delay
import java.text.Normalizer
import java.util.Locale

data class SettingsFocus(val page: SettingsPage,val titleId: Int,val token: Long = System.nanoTime())
internal data class SettingsFocusContext(val label: String,val token: Long,val clear: () -> Unit)
internal val LocalSettingsFocus = staticCompositionLocalOf<SettingsFocusContext?> { null }

@Composable internal fun Modifier.settingTarget(label: String): Modifier {
    val target = LocalSettingsFocus.current ?: return this
    if (target.label != label) return this
    val requester = remember { BringIntoViewRequester() }
    var attached by remember { mutableStateOf(false) }
    LaunchedEffect(target.token,attached) {
        if (attached) { withFrameNanos { }; requester.bringIntoView(); delay(1400); target.clear() }
    }
    return background(C.c.accent.copy(alpha = .12f),RoundedCornerShape(D.s2))
        .bringIntoViewRequester(requester).onGloballyPositioned { attached = true }
}

internal data class SettingsSearchEntry(val titleId: Int,val page: SettingsPage,val focus: Boolean = true) {
    val title get() = tr(titleId)
    val path get() = generateSequence(page) { it.parent }.toList().asReversed().joinToString(" › ") { it.title }
}

internal fun settingsSearchCatalog(privateUnlocked: Boolean = false): List<SettingsSearchEntry> {
    fun entries(page: SettingsPage,vararg titles: Int) = titles.map { SettingsSearchEntry(it,page) }
    val categories = SettingsPage.entries.map { SettingsSearchEntry(it.titleId,it,false) }
    return (categories+
        entries(SettingsPage.SEARCH,R.string.ui_search_engine)+
        entries(SettingsPage.APPEARANCE,R.string.ui_app_language,R.string.ui_theme,R.string.appearance_style,
            R.string.appearance_glass_tint,R.string.eink_mode,R.string.ui_show_menu_labels,R.string.ui_customize_menu)+
        entries(SettingsPage.WEB,R.string.ui_default_browser,R.string.ui_user_agent,R.string.ui_page_zoom)+
        entries(SettingsPage.INTERACTION,R.string.ui_tab_swipe,R.string.ui_edge_gestures,R.string.ui_volume_key_paging)+
        entries(SettingsPage.READING,R.string.reader_font_size,R.string.reader_line_height,R.string.reader_width,
            R.string.reader_font,R.string.reader_alignment,R.string.reader_palette,R.string.reader_images,R.string.eink_paging)+
        entries(SettingsPage.MEDIA,R.string.ui_system_pip_on_leave,R.string.ui_background_audio)+
        entries(SettingsPage.PLAYER_GESTURES,R.string.player_gestures_enabled,R.string.player_swipe_seek,R.string.player_hold_speed,
            R.string.player_swipe_volume,R.string.player_swipe_brightness)+
        entries(SettingsPage.PRIVACY,R.string.ui_https_only,R.string.ui_safe_browsing,R.string.ui_encrypted_dns,R.string.ui_block_screenshots,R.string.ui_usage_guide)+
        entries(SettingsPage.ADBLOCK,R.string.ui_block_ads_and_trackers,R.string.ubo_overview,R.string.ubo_filter_lists,
            R.string.ubo_custom_rules,R.string.ubo_trusted_sites,R.string.ubo_automatic_updates,R.string.ubo_advanced)+
        entries(SettingsPage.DATA,R.string.privacy_extreme,R.string.ui_keep_cookies,R.string.system_autofill,R.string.ui_clear_search_engine_cookies,R.string.ui_auto_clear_after_leaving,
            R.string.ui_delay,R.string.ui_clear_on_screen_off,R.string.ui_clear_all,R.string.backup_title,R.string.site_data_title)+
        entries(SettingsPage.BACKUP,R.string.backup_identity_sites,R.string.backup_credentials)+
        (if (privateUnlocked) entries(SettingsPage.BACKUP,R.string.backup_private) else emptyList())+
        entries(SettingsPage.SITE_DATA,R.string.site_data_clear_on_leave)+
        listOf(SettingsSearchEntry(R.string.cookies_stay_signed_in,SettingsPage.SITE_DATA,false))+
        entries(SettingsPage.SNIFF,R.string.ui_enable_sniffing_by_default,R.string.sniff_floating_button,R.string.ui_sniffing_depth)+
        entries(SettingsPage.DOWNLOAD_RULES,R.string.download_wifi_only,R.string.download_simultaneous,R.string.download_connections,R.string.download_speed_limit)+
        entries(SettingsPage.DOWNLOAD,R.string.ui_export_location,R.string.ui_ask_where_to_export_each_time,R.string.ui_auto_export,
            R.string.ui_reset_export_location,R.string.ui_open_downloads)+
        entries(SettingsPage.EINK,R.string.eink_two_colors,R.string.eink_contrast,R.string.eink_reduced_motion,R.string.eink_paging,R.string.eink_refresh)+
        entries(SettingsPage.ABOUT,R.string.ui_version,R.string.about_contact,R.string.about_github,R.string.ui_open_source_components)+
        entries(SettingsPage.UPDATE,R.string.update_auto_check)+
        listOf(SettingsSearchEntry(R.string.update_check,SettingsPage.UPDATE,false))+
        entries(SettingsPage.TRANSLATION,R.string.ui_target_language,R.string.ui_translation_mode,R.string.ui_languages_not_to_translate,R.string.ui_downloaded_language_packs,R.string.scan_ocr_packs)+
        entries(SettingsPage.ICONS,R.string.ui_custom_home_screen_icon)+
        AppIconPreset.entries.map { SettingsSearchEntry(it.labelId,SettingsPage.ICONS) })
        .filterNot { app.veil.browser.SYSTEM_WEBVIEW && it.titleId in setOf(R.string.ubo_advanced,R.string.backup_credentials) }
        .distinctBy { it.page to it.titleId }
}

private fun searchKey(text: String) = Normalizer.normalize(text,Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()

@Composable internal fun ColumnScope.SettingsSearchContent(app: AppState,onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    // A result opens above the search, which stays here with its query for when the user comes back.
    val view = androidx.compose.ui.platform.LocalView.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    // Only settings this device shows can be found; a result must lead to a visible row.
    val catalog = settingsSearchCatalog(app.vault.opened != null).filter { item ->
        (item.titleId != R.string.eink_two_colors || BinaryDisplay.supported) &&
            (item.titleId != R.string.update_auto_check || app.updater.hasAutomaticSettings)
    }
    val key = searchKey(query)
    val matches = if (key.isEmpty()) catalog.filter { !it.focus && it.page.parent == null }
        else catalog.filter { item -> key.split(Regex("\\s+")).all { searchKey(item.title+" "+item.path).contains(it) } }
            .sortedBy { if (searchKey(it.title) == key) 0 else if (searchKey(it.title).startsWith(key)) 1 else 2 }
    CompositionLocalProvider(LocalSettingsFocus provides null) {
        Row(Modifier.fillMaxWidth().heightIn(min = D.bar).padding(horizontal = D.s2),verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.AutoMirrored.Rounded.ArrowBack,tr(R.string.ui_back),onClick = onClose)
            PrivateField(query,{ query = it },Modifier.weight(1f).heightIn(min = D.touch).padding(horizontal = D.s2),
                hint = tr(R.string.settings_search),autoFocus = true,hideKeyboardOnAction = false)
            if (query.isNotEmpty()) IconBtn(Icons.Rounded.Close,tr(R.string.ui_clear),onClick = { query = "" })
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = D.s4)) {
            if (matches.isEmpty()) Text(tr(R.string.settings_search_empty),style = T.body,color = C.c.textDim,
                modifier = Modifier.padding(horizontal = D.s4,vertical = D.s6))
            matches.forEach { entry -> ListRow(entry.title,caption = entry.path.takeUnless { key.isEmpty() || it == entry.title },onClick = {
                hideKeyboard(view); focus.clearFocus()
                val visibleTarget = when (entry.titleId) {
                    R.string.ui_delay -> if (app.prefs.autoClear) entry.titleId else R.string.ui_auto_clear_after_leaving
                    R.string.appearance_glass_tint -> if (app.prefs.eink) R.string.eink_mode else if (app.prefs.interfaceStyle == 1) entry.titleId else R.string.appearance_style
                    R.string.ui_auto_export,R.string.ui_reset_export_location -> if (app.prefs.exportFolder.isNotBlank()) entry.titleId else R.string.ui_export_location
                    else -> entry.titleId
                }
                app.settingsFocus = if (entry.focus) SettingsFocus(entry.page,visibleTarget) else null
                app.openSettings(entry.page)
            }) }
        }
    }
}
