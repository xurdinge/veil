package app.veil.browser

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.veil.*
import app.veil.core.tr
import kotlinx.coroutines.*

/** System playback controls contain no page titles, URLs, file names or private-space state. */
class PlaybackService : Service() {
    private val scope = MainScope()
    private val app get() = (application as VeilApp).state
    private var media: MediaSession? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,tr(R.string.ui_media_playback),NotificationManager.IMPORTANCE_LOW).apply {
            lockscreenVisibility = Notification.VISIBILITY_SECRET; setShowBadge(false)
        })
        media = MediaSession(this,"Veil").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { app.playback.play() }
                override fun onPause() { app.playback.pause() }
                override fun onStop() { requested = false; app.playback.pause(); stopSelf() }
            }); isActive = true
        }
        // A resume/close may arrive before onStartCommand. Satisfy the foreground contract first.
        promote()
        instance = this; starting = false
    }
    private fun promote() {
        val notification = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID,notification)
    }
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        promote()
        if (intent?.action == STOP) { requested = false; app.playback.pause(); stopSelf(); return START_NOT_STICKY }
        if (!requested) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == TOGGLE) { if (app.playback.playing) app.playback.pause() else app.playback.play() }
        scope.coroutineContext.cancelChildren()
        scope.launch {
            while (requested && app.playback.eligible && app.playback.inBackground && (app.prefs.backgroundAudio || app.inPip)) {
                getSystemService(NotificationManager::class.java).notify(ID,notification()); delay(1000)
            }
            requested = false; stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun action(value: String) = PendingIntent.getService(this,value.hashCode(),Intent(this,PlaybackService::class.java).setAction(value),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun notification(): Notification {
        val playing = app.playback.playing
        media?.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,PlaybackState.PLAYBACK_POSITION_UNKNOWN,1f).build())
        val open = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(tr(if (playing) R.string.ui_media_playing else R.string.ui_media_paused)).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_SECRET).setOngoing(true).setOnlyAlertOnce(true)
            .setStyle(Notification.MediaStyle().setMediaSession(media?.sessionToken).setShowActionsInCompactView(0,1))
            .addAction(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,tr(if (playing) R.string.ui_pause else R.string.ui_resume),action(TOGGLE))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel,tr(R.string.ui_stop),action(STOP)).build()
    }
    override fun onTaskRemoved(rootIntent: Intent?) { requested = false; app.playback.pause(); stopSelf() }
    override fun onDestroy() {
        scope.cancel(); media?.release(); media = null; stopForeground(STOP_FOREGROUND_REMOVE)
        if (instance === this) instance = null
        super.onDestroy()
        if (requested) update(applicationContext,true)
    }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        private const val CHANNEL = "veil.playback"
        private const val ID = 15
        private const val STOP = "stop"
        private const val TOGGLE = "toggle"
        private var requested = false
        private var starting = false
        private var instance: PlaybackService? = null
        fun update(context: Context,running: Boolean) {
            if (Looper.myLooper() != Looper.getMainLooper()) { Handler(Looper.getMainLooper()).post { update(context.applicationContext,running) }; return }
            requested = running
            val intent = Intent(context,PlaybackService::class.java)
            if (running && instance == null && !starting) {
                starting = true
                runCatching { ContextCompat.startForegroundService(context,intent) }.onFailure { starting = false; requested = false }
            } else if (!running) {
                // A pending start must reach startForeground before it can stop on Android 16.
                // onStartCommand reads the latest request if onCreate has not arrived yet.
                instance?.stopSelf()
            }
        }
    }
}
