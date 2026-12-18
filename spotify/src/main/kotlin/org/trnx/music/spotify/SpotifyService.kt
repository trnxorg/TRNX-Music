package org.trnx.music.spotify

import android.app.*
import android.content.*
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.*
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** The renderer and media session outlive the search activity. Only actual playback starts a foreground service. */
open class SpotifyService : Service() {
    inner class LocalBinder : Binder() { val service get() = this@SpotifyService }
    private val binder = LocalBinder()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var media: MediaSession
    private var wakeLock: PowerManager.WakeLock? = null
    private var expiry: Job? = null
    private var foreground = false
    private var played = false
    private var bound = false
    var playback by mutableStateOf<SpotifyPlayback?>(null)
        protected set
    var now by mutableStateOf(NowPlaying())
        private set
    var problem by mutableStateOf<String?>(null)
    var drm by mutableStateOf<String?>(null)
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && now.playing) command(Transport.PAUSE)
        }
    }

    override fun onCreate() {
        super.onCreate()
        active = this
        media = MediaSession(this, "Spotify")
        media.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = command(Transport.PLAY)
            override fun onPause() = command(Transport.PAUSE)
            override fun onSkipToPrevious() = command(Transport.PREVIOUS)
            override fun onSkipToNext() = command(Transport.NEXT)
            override fun onSeekTo(pos: Long) = command(Transport.SEEK, pos)
            override fun onStop() = endSession()
        })
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Spotify", NotificationManager.IMPORTANCE_LOW)
        )
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(noisy, filter)
    }

    open fun open(query: String) {
        val player = playback as? WebPlayer ?: WebPlayer(this).also { playback = it }
        player.search(query)
    }

    open fun contentIntent() = packageManager.getLaunchIntentForPackage(packageName) ?: Intent(this, SpotifyActivity::class.java)

    var changed: ((NowPlaying) -> Unit)? = null

    fun web(query: String): WebPlayer {
        if (playback == null) open(query)
        return playback as WebPlayer
    }

    fun command(action: Transport, position: Long = 0) {
        if (action in now.capabilities) playback?.command(action, position.coerceIn(0, now.duration))
    }

    fun report(state: NowPlaying) {
        val last = now
        if (last == state) return
        now = state
        changed?.invoke(state)
        if (state.playing && !last.playing) {
            played = true
            expiry?.cancel()
            if (!foreground) {
                try {
                    startService(Intent(this, javaClass))
                    startForeground(NOTICE, notification())
                    foreground = true
                } catch (_: IllegalStateException) {
                    problem = "Android ограничил фоновый запуск. Вернитесь в плеер и повторите."
                    playback?.command(Transport.PAUSE)
                    stopSelf()
                    return
                }
            }
            onPlayback?.invoke()
            media.isActive = true
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TRNX:Spotify").apply { acquire() }
        }
        if (!foreground) return
        if (!state.playing && last.playing) {
            releaseLock()
            expireOnPause()
        }
        val changed = last.copy(position = state.position) != state
        if (changed) {
            media.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.title.ifBlank { "Spotify" })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, state.artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, state.duration.takeIf { it > 0 } ?: -1).build())
            getSystemService(NotificationManager::class.java).notify(NOTICE, notification())
        }
        val flags = state.capabilities.fold(PlaybackState.ACTION_STOP) { mask, action ->
            mask or when (action) {
                Transport.PLAY -> PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE
                Transport.PAUSE -> PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
                Transport.NEXT -> PlaybackState.ACTION_SKIP_TO_NEXT
                Transport.PREVIOUS -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
                Transport.SEEK -> PlaybackState.ACTION_SEEK_TO
            }
        }
        media.setPlaybackState(PlaybackState.Builder().setActions(flags)
            .setState(if (state.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                state.position, if (state.playing) 1f else 0f).build())
    }

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(now.title.ifBlank { "Spotify" })
            .setContentText(now.artist.ifBlank { "Spotify" })
            .setOnlyAlertOnce(true).setOngoing(now.playing)
            .setContentIntent(PendingIntent.getActivity(this, 0,
                contentIntent().addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags))
        val actions = listOf(Transport.PREVIOUS, now.toggle, Transport.NEXT).filter { it in now.capabilities }
        for (action in actions) {
            val (icon, label) = when (action) {
                Transport.PLAY -> android.R.drawable.ic_media_play to "Играть"
                Transport.PAUSE -> android.R.drawable.ic_media_pause to "Пауза"
                Transport.PREVIOUS -> android.R.drawable.ic_media_previous to "Назад"
                else -> android.R.drawable.ic_media_next to "Дальше"
            }
            val pending = PendingIntent.getService(this, action.ordinal,
                Intent(this, javaClass).setAction(action.name), flags)
            builder.addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon),
                label, pending).build())
        }
        return builder.setStyle(Notification.MediaStyle().setMediaSession(media.sessionToken)
            .setShowActionsInCompactView(*actions.indices.toList().toIntArray())).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Transport.entries.firstOrNull { it.name == intent?.action }?.let { command(it) }
        if (!foreground) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder { bound = true; return binder }
    override fun onRebind(intent: Intent) { bound = true }
    override fun onUnbind(intent: Intent): Boolean {
        bound = false
        if (!now.playing) expireOnPause()
        return true
    }

    private fun expireOnPause() {
        expiry?.cancel()
        expiry = scope.launch {
            delay(180_000)
            if (!now.playing) {
                if (bound) stopMedia() else endSession()
            }
        }
    }

    private fun releaseLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun stopMedia() {
        media.isActive = false
        releaseLock()
        if (foreground) {
            foreground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    // The site can restore a non-empty paused bar after login even if this session
    // only searched. Keep a paused track only if the user really played it here.
    internal fun discardUnusedCatalog(player: WebPlayer) {
        if (playback === player && !played && !now.playing) endSession()
    }

    fun endSession() {
        expiry?.cancel()
        expiry = null
        played = false
        drm = null
        val previous = playback
        playback = null
        previous?.release()
        now = NowPlaying()
        changed?.invoke(now)
        stopMedia()
    }

    override fun onDestroy() {
        if (active === this) active = null
        scope.cancel()
        unregisterReceiver(noisy)
        endSession()
        media.release()
        super.onDestroy()
    }

    companion object {
        private const val NOTICE = 8601
        private const val CHANNEL = "spotify_playback"
        private var active: SpotifyService? = null
        var onPlayback: (() -> Unit)? = null
        fun yieldToLocalPlayer() {
            val service = active ?: return
            service.scope.launch {
                if (service.foreground || !service.bound) service.endSession()
            }
        }
    }
}

/** A service owns WebView, but dialogs, login and the keyboard need the visible activity's context. */
fun WebView.detachFromScreen() {
    (parent as? ViewGroup)?.removeView(this)
    (context as? MutableContextWrapper)?.baseContext = context.applicationContext
}
