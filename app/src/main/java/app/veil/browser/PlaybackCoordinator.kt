package app.veil.browser

import android.content.Context
import androidx.compose.runtime.*
import androidx.media3.common.Player
import app.veil.core.Prefs

/** One foreground playback owner; private sessions never become background playback owners. */
class PlaybackCoordinator(private val context: Context,private val prefs: Prefs,private val browser: Browser) {
    var nativePlayer: Player? = null; private set
    private var nativePrivate = false
    private var nativeVideo = false
    private var nativeAspect = 16f/9f
    var aspect: Float
        get() = if (nativePlayer != null) nativeAspect else browser.videoAspect
        set(value) { if (value.isFinite() && value > 0) nativeAspect = value }
    var inBackground = false
    val playing get() = nativePlayer?.let { it.playWhenReady && it.playbackState != Player.STATE_ENDED && it.playbackState != Player.STATE_IDLE }
        ?: (browser.current?.mediaPlaying == true)
    val eligible get() = !prefs.autoClear && if (nativePlayer != null) !nativePrivate else browser.current?.let { !it.vault && !it.home } == true
    val canPip get() = eligible && playing && (if (nativePlayer != null) nativeVideo else browser.fullscreen)
    // Enabling background audio alone must not exempt every ordinary web page from cleanup.
    val canContinueAudio get() = eligible && prefs.backgroundAudio && playing
    fun attach(player: Player,private: Boolean,video: Boolean) { browser.current?.mediaControls?.pause(); nativePlayer = player; nativePrivate = private; nativeVideo = video; nativeAspect = 16f/9f }
    fun detach(player: Player) { if (nativePlayer === player) { nativePlayer = null; syncService(false) } }
    fun play() { nativePlayer?.play() ?: browser.current?.mediaControls?.play() }
    fun pause() { nativePlayer?.pause() ?: browser.current?.mediaControls?.pause() }
    fun stopBackground() { if (inBackground) pause(); syncService(false) }
    fun syncService(running: Boolean = inBackground && eligible && playing) { PlaybackService.update(context,running) }
}
