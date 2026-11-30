package app.veil.ui

import androidx.compose.runtime.Composable
import app.veil.AppState
import app.veil.R
import app.veil.core.tr

@Composable internal fun PlayerGestureSettings(app: AppState) {
    val p = app.prefs
    Group { SwitchRow(tr(R.string.player_gestures_enabled),p.playerGestures) { p.playerGestures = it } }
    Group {
        SwitchRow(tr(R.string.player_swipe_seek),p.playerSwipeSeek,enabled = p.playerGestures) { p.playerSwipeSeek = it }
        SwitchRow(tr(R.string.player_hold_speed),p.playerHoldSpeed,enabled = p.playerGestures) { p.playerHoldSpeed = it }
        SwitchRow(tr(R.string.player_swipe_volume),p.playerSwipeVolume,enabled = p.playerGestures) { p.playerSwipeVolume = it }
        SwitchRow(tr(R.string.player_swipe_brightness),p.playerSwipeBrightness,enabled = p.playerGestures) { p.playerSwipeBrightness = it }
    }
}
