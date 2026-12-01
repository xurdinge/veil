package app.veil.browser

import app.veil.R
import app.veil.core.tr
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission

/**
 * Site permissions. Nothing is remembered: every request asks again, and anything
 * a browser does not need (notifications, persistent storage, XR...) is refused.
 */
internal class Permissions(private val b: Browser, private val tab: Tab) : PermissionDelegate {

    override fun onAndroidPermissionsRequest(
        session: GeckoSession,
        permissions: Array<out String>?,
        callback: PermissionDelegate.Callback,
    ) {
        val host = b.host
        if (permissions.isNullOrEmpty() || host == null) {
            callback.reject()
            return
        }
        host.requestAndroidPermissions(arrayOf(*permissions)) { ok -> if (ok) callback.grant() else callback.reject() }
    }

    override fun onContentPermissionRequest(session: GeckoSession, perm: ContentPermission): GeckoResult<Int> =
        when (perm.permission) {
            // Muted autoplay and DRM video playback are allowed; audible autoplay follows the per-tab toggle.
            PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE,
            PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
            -> GeckoResult.fromValue(ContentPermission.VALUE_ALLOW)

            PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
            -> GeckoResult.fromValue(if (tab.allowAudibleAutoplay) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_DENY)

            PermissionDelegate.PERMISSION_GEOLOCATION -> {
                val r = GeckoResult<Int>()
                b.ask(tab, UiRequest.Message(
                    b.nextId(), tr(R.string.ui_location), tr(R.string.ui_wants_your_location_permission_will_not_be_saved ,(tab.host).toString()),
                    confirm = tr(R.string.ui_allow), cancel = tr(R.string.ui_deny),
                ) { ok -> r.complete(if (ok) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_DENY) }) {
                    r.complete(ContentPermission.VALUE_DENY)
                }
                r
            }

            else -> GeckoResult.fromValue(ContentPermission.VALUE_DENY)
        }

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<out PermissionDelegate.MediaSource>?,
        audio: Array<out PermissionDelegate.MediaSource>?,
        callback: PermissionDelegate.MediaCallback,
    ) {
        val what = listOfNotNull(
            tr(R.string.ui_camera).takeIf { !video.isNullOrEmpty() },
            tr(R.string.ui_microphone).takeIf { !audio.isNullOrEmpty() },
        ).joinToString(tr(R.string.ui_and))
        if (what.isEmpty()) {
            callback.reject()
            return
        }
        b.ask(tab, UiRequest.Message(
            b.nextId(), tr(R.string.ui_use ,(what).toString()), tr(R.string.ui_wants_to_use_your_permission_will_not_be_saved ,(tab.host).toString(), (what).toString()),
            confirm = tr(R.string.ui_allow), cancel = tr(R.string.ui_deny),
        ) { ok ->
            if (ok) callback.grant(video?.firstOrNull(), audio?.firstOrNull()) else callback.reject()
        }) { callback.reject() }
    }
}
