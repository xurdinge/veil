package app.veil.ui

import androidx.activity.compose.BackHandler
import app.veil.R
import app.veil.core.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import app.veil.AppState
import app.veil.BuildConfig
import app.veil.browser.BrowserIdentity
import app.veil.browser.UiRequest
import app.veil.browser.SYSTEM_WEBVIEW
import app.veil.core.*
import app.veil.ui.theme.*
import kotlinx.coroutines.launch

enum class SettingsPage(@param:androidx.annotation.StringRes val titleId: Int) {
    SEARCH(R.string.ui_search), APPEARANCE(R.string.ui_personalization), WEB(R.string.settings_browsing), ADBLOCK(R.string.ui_ad_blocking),
    INTERACTION(R.string.settings_interaction), READING(R.string.settings_reading), MEDIA(R.string.settings_media),
    PRIVACY(R.string.ui_privacy_and_security), DATA(R.string.settings_data), DOWNLOAD(R.string.settings_downloads), ABOUT(R.string.ui_about), TRANSLATION(R.string.ui_page_translation), SHORTCUTS(R.string.ui_quick_search), SNIFF(R.string.ui_sniffer), ICONS(R.string.ui_app_icon), UPDATE(R.string.update_title)
    , EINK(R.string.eink_settings), UPDATE_MIRRORS(R.string.update_mirrors), PLAYER_GESTURES(R.string.player_gestures),
    TERMS(R.string.legal_terms), PRIVACY_POLICY(R.string.legal_privacy), BACKUP(R.string.backup_title), SITE_DATA(R.string.site_data_title), DOWNLOAD_RULES(R.string.download_rules);
    val title: String get() = tr(titleId)
    val parent: SettingsPage? get() = when (this) {
        ADBLOCK -> PRIVACY
        TRANSLATION -> WEB
        SHORTCUTS -> SEARCH
        SNIFF, DOWNLOAD_RULES -> DOWNLOAD
        ICONS, EINK -> APPEARANCE
        UPDATE -> ABOUT
        UPDATE_MIRRORS -> UPDATE
        PLAYER_GESTURES -> MEDIA
        TERMS, PRIVACY_POLICY -> ABOUT
        BACKUP, SITE_DATA -> DATA
        else -> null
    }
}

@Composable
fun SettingsScreen(app: AppState, page: SettingsPage?, active: Boolean) {
    val c = C.c; val p = app.prefs; val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var defaultBrowser by remember { mutableStateOf(DefaultBrowser.selected(context)) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _,event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) defaultBrowser = DefaultBrowser.selected(context)
        }
        lifecycle.addObserver(observer); onDispose { lifecycle.removeObserver(observer) }
    }
    val themes = listOf(tr(R.string.ui_follow_system),tr(R.string.ui_light),tr(R.string.ui_dark))
    var picker by remember { mutableStateOf<String?>(null) }
    var engineForm by remember { mutableStateOf<SearchEngine?>(null) }
    var zoomPicker by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = searchOpen && active) { searchOpen = false }
    var taps by remember { mutableIntStateOf(0) }; var lastTap by remember { mutableLongStateOf(0L) }
    val scroll = remember(page) { androidx.compose.foundation.ScrollState(0) }
    val glass = S.current.material.glass
    var titleHeight by remember(page,glass) { mutableIntStateOf(0) }
    val title = page?.title ?: tr(R.string.ui_settings)
    val focus = app.settingsFocus?.takeIf { it.page == page }
    CompositionLocalProvider(LocalSettingsFocus provides focus?.let { target ->
        SettingsFocusContext(tr(target.titleId),target.token) { if (app.settingsFocus == target) app.settingsFocus = null }
    }) {
    NativeStylePage {
    Column(Modifier.fillMaxSize().background(if (glass) androidx.compose.ui.graphics.Color.Transparent else c.bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        if (searchOpen) SettingsSearchContent(app) { searchOpen = false }
        else {
        TopBar(if (glass && (titleHeight == 0 || scroll.value < titleHeight)) "" else title, { app.back() }) {
            IconBtn(Icons.Rounded.Search,tr(R.string.settings_search),onClick = { searchOpen = true })
        }
        key(page) {
            Column(Modifier.weight(1f).then(if (page in listOf(SettingsPage.SITE_DATA,SettingsPage.ADBLOCK)) Modifier else Modifier.verticalScroll(scroll))) {
                if (glass) Text(title,style = T.large,color = c.text,modifier = Modifier.padding(horizontal = D.s6,vertical = D.s2).onSizeChanged { titleHeight = it.height })
                if (page == null) {
                    val groups = listOf(
                        listOf(SettingsPage.SEARCH to Icons.Rounded.Search,SettingsPage.APPEARANCE to Icons.Rounded.Palette,
                            SettingsPage.WEB to Icons.Rounded.Language),
                        listOf(SettingsPage.INTERACTION to Icons.Rounded.Swipe,SettingsPage.READING to Icons.AutoMirrored.Rounded.MenuBook,
                            SettingsPage.MEDIA to Icons.Rounded.PlayCircle),
                        listOf(SettingsPage.PRIVACY to Icons.Rounded.Lock,
                            SettingsPage.DATA to Icons.Rounded.Cookie),
                        listOf(SettingsPage.DOWNLOAD to Icons.Rounded.Download,SettingsPage.ABOUT to Icons.Rounded.Info),
                    )
                    groups.forEach { rows -> Group {
                    rows.forEach { (target,icon) -> ListRow(target.title,onClick = { app.openSettings(target) },
                        leading = { Icon(icon,null,tint = c.textDim,modifier = Modifier.size(D.icon)) },
                        trailing = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint = c.textDim,modifier = Modifier.size(D.icon)) }) }
                    } }
                } else when (page) {
                    SettingsPage.SEARCH -> Group {
                        ValueRow(tr(R.string.ui_search_engine),Search.current(p).name) { picker = "engine" }
                        ValueRow(tr(R.string.ui_quick_search),"") { app.openSettings(SettingsPage.SHORTCUTS) }
                    }
                    SettingsPage.APPEARANCE -> AppearanceSettings(app,{ picker = "language" },{ picker = "theme" })
                    SettingsPage.EINK -> EinkSettings(app)
                    SettingsPage.WEB -> Group {
                        ValueRow(tr(R.string.ui_default_browser),if (defaultBrowser) tr(R.string.ui_default_browser_selected) else tr(R.string.ui_default_browser_set)) { app.chooseDefaultBrowser?.invoke() }
                        ValueRow(tr(R.string.ui_user_agent),BrowserIdentity.global(p).label) { app.identitySettings = true }
                        ValueRow(tr(R.string.ui_page_zoom),"${p.pageZoom}%") { zoomPicker = true }
                        ValueRow(tr(R.string.ui_page_translation),app.translations.targetLabel) { app.openSettings(SettingsPage.TRANSLATION) }
                    }
                    SettingsPage.INTERACTION -> Group {
                        SwitchRow(tr(R.string.ui_tab_swipe),p.tabSwipe) { p.tabSwipe = it }
                        SwitchRow(tr(R.string.ui_edge_gestures),p.edgeGestures) { p.edgeGestures = it }
                        SwitchRow(tr(R.string.ui_volume_key_paging),p.volumeKeyPaging) { p.volumeKeyPaging = it }
                    }
                    SettingsPage.READING -> ReaderAppearanceControls(app)
                    SettingsPage.MEDIA -> Group {
                        SwitchRow(tr(R.string.ui_system_pip_on_leave),p.pipEnabled,enabled = !p.extremePrivacy) { p.pipEnabled = it }
                        SwitchRow(tr(R.string.ui_background_audio),p.backgroundAudio,enabled = !p.extremePrivacy) { p.backgroundAudio = it; if (!it) app.playback.stopBackground() }
                        ValueRow(tr(R.string.player_gestures),"") { app.openSettings(SettingsPage.PLAYER_GESTURES) }
                    }
                    SettingsPage.PLAYER_GESTURES -> PlayerGestureSettings(app)
                    SettingsPage.TERMS -> LegalDocument(false)
                    SettingsPage.PRIVACY_POLICY -> LegalDocument(true)
                    SettingsPage.ADBLOCK -> AdblockSettings(app,active)
                    SettingsPage.PRIVACY -> PrivacySettings(app) { picker = "doh" }
                    SettingsPage.SNIFF -> SniffSettings(app)
                    SettingsPage.ICONS -> AppIconSettings(app)
                    SettingsPage.DATA -> Group {
                        SwitchRow(tr(R.string.privacy_extreme),p.extremePrivacy) { app.setExtremePrivacy(it) }
                        CookieSettings(app)
                        SwitchRow(tr(R.string.system_autofill),p.systemAutofill,enabled = !p.extremePrivacy) {
                            p.systemAutofill = it
                            app.browser.syncAutofill()
                        }
                        ValueRow(tr(R.string.site_data_title),"") { app.openSettings(SettingsPage.SITE_DATA) }
                        ValueRow(tr(R.string.backup_title),"") { app.openSettings(SettingsPage.BACKUP) }
                        SwitchRow(tr(R.string.ui_clear_search_engine_cookies),p.clearSearchCookies,enabled = !p.extremePrivacy && p.cookieMode != CookieMode.NONE) { p.clearSearchCookies = it; if (it) Engine.clearSearchCookies(p) }
                        SwitchRow(tr(R.string.ui_auto_clear_after_leaving),p.autoClear,enabled = !p.extremePrivacy) { p.autoClear = it; app.downloads.onChanged?.invoke(); if (!it && app.downloads.activeCount > 0) requestDownloadNotifications(app) }
                        if (p.autoClear) ValueRow(tr(R.string.ui_delay),if (p.autoClearDelay == 0) tr(R.string.ui_immediate) else tr(R.string.ui_s,p.autoClearDelay.toString())) { if (!p.extremePrivacy) picker = "delay" }
                        SwitchRow(tr(R.string.ui_clear_on_screen_off),p.clearOnScreenOff,enabled = !p.extremePrivacy) { p.clearOnScreenOff = it }
                        ListRow(tr(R.string.ui_clear_all),titleColor = c.danger,centered = true,onClick = { app.panic(); app.browser.host?.toast(tr(R.string.ui_cleared)) })
                    }
                    SettingsPage.BACKUP -> BackupSettings(app,active)
                    SettingsPage.SITE_DATA -> SiteDataSettings(app,active)
                    SettingsPage.DOWNLOAD_RULES -> DownloadRulesSettings(app)
                    SettingsPage.DOWNLOAD -> {
                        Group { ValueRow(tr(R.string.ui_sniffer),if (p.sniffEnabled) SniffDepth.from(p.sniffDepth).label else tr(R.string.ui_enable_manually)) { app.openSettings(SettingsPage.SNIFF) } }
                        Group { ValueRow(tr(R.string.download_rules),"") { app.openSettings(SettingsPage.DOWNLOAD_RULES) } }
                        Group(tr(R.string.ui_export)) {
                            ListRow(tr(R.string.ui_export_location),caption = p.exportFolderName.ifBlank { tr(R.string.ui_choose_each_time) },onClick = { scope.launch {
                                try { app.pickExportFolder?.invoke(true) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (_: Exception) { app.browser.host?.toast(tr(R.string.ui_could_not_choose_folder)) }
                            } })
                            SwitchRow(tr(R.string.ui_ask_where_to_export_each_time),p.askExportLocation) { p.askExportLocation = it }
                            if (p.exportFolder.isNotBlank()) SwitchRow(tr(R.string.ui_auto_export),p.autoExport,enabled = !p.extremePrivacy) { p.autoExport = it }
                            if (p.exportFolder.isNotBlank()) ListRow(tr(R.string.ui_reset_export_location),onClick = { p.exportFolder = ""; p.exportFolderName = ""; p.autoExport = false })
                        }
                        Group { ListRow(tr(R.string.ui_open_downloads),onClick = { app.openDownloads() }) }
                    }
                    SettingsPage.TRANSLATION -> TranslationSettings(app)
                    SettingsPage.SHORTCUTS -> SearchShortcutSettings(app)
                    SettingsPage.UPDATE -> UpdateSettings(app)
                    SettingsPage.UPDATE_MIRRORS -> UpdateMirrorSettings(app)
                    SettingsPage.ABOUT -> Group {
                        ValueRow(tr(R.string.ui_version),BuildConfig.VERSION_NAME,chevron = false) {
                            if (app.vaultSetupOpen) return@ValueRow
                            val now = android.os.SystemClock.uptimeMillis()
                            taps = if (now-lastTap < 600) taps+1 else 1
                            lastTap = now
                            if (taps >= 7) { taps = 0; app.vaultSetupOpen = true }
                        }
                        ValueRow(tr(R.string.update_check),"") { app.openSettings(SettingsPage.UPDATE); app.updater.check() }
                        ValueRow(tr(R.string.about_contact),"") { app.openProjectPage(contact = true) }
                        ValueRow(tr(R.string.about_github),"") { app.openProjectPage(contact = false) }
                        ValueRow(tr(R.string.legal_terms),"") { app.openSettings(SettingsPage.TERMS) }
                        ValueRow(tr(R.string.legal_privacy),"") { app.openSettings(SettingsPage.PRIVACY_POLICY) }
                        ValueRow(tr(R.string.ui_open_source_components),"") { app.browser.requests += UiRequest.Message(app.browser.nextId(),tr(R.string.ui_open_source_components),
                            tr(R.string.ui_geckoview_mpl_2_0_ublock_origin_gpl_v3_easylist_adguard_and_other_fi).let { if (SYSTEM_WEBVIEW) it.substringAfter('\n').replace("uBlock Origin","uAssets") else it }) { } }
                    }
                }
                Spacer(Modifier.height(D.s6))
            }
        }
        }
    }
    when (picker) {
        "language" -> PickDialog(tr(R.string.ui_app_language),AppLanguage.options.map { it.label },
            AppLanguage.options.indexOfFirst { it.tag == AppLanguage.tag },{ picker = null }) { index ->
            val selected = AppLanguage.options[index]
            if (selected.tag != AppLanguage.tag) {
                AppLanguage.select(context,selected.tag)
                app.downloads.onChanged?.invoke()
            }
        }
        "theme" -> PickDialog(tr(R.string.ui_theme),themes,p.theme,{ picker = null }) { p.theme = it; app.applyAppearance() }
        "doh" -> PickDialog(tr(R.string.ui_encrypted_dns),Engine.DOH_PROVIDERS.map { it.name },p.doh,{ picker = null }) { p.doh = it; Engine.applyDoh(it) }
        "delay" -> {
            val delays = listOf(0,3,5,15,60)
            PickDialog(tr(R.string.ui_delay),delays.map { if (it == 0) tr(R.string.ui_immediate) else tr(R.string.ui_s,it.toString()) },delays.indexOf(p.autoClearDelay).coerceAtLeast(0),{ picker = null }) { p.autoClearDelay = delays[it] }
        }
        "engine" -> EngineDialog(app,{ picker = null }) { e -> picker = null; engineForm = e ?: SearchEngine("","","https://",custom = true) }
    }
    engineForm?.let { EngineForm(app,it) { engineForm = null } }
    if (zoomPicker) {
        val levels = listOf(50,75,85,100,115,125,150,175,200)
        PickDialog(tr(R.string.ui_page_zoom),levels.map { "$it%" },levels.indices.minBy { kotlin.math.abs(levels[it]-p.pageZoom) },{ zoomPicker = false }) { index ->
            p.pageZoom = levels[index]; app.browser.tabs.forEach { it.reader.setZoom(p.pageZoom) }
        }
    }
    }
    }
}
