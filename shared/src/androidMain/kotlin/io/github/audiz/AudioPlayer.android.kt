package io.github.audiz

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.Equalizer as AndroidEqualizer
import android.media.audiofx.Visualizer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import io.github.audiz.dsp.AudioVisualizer
import io.github.audiz.dsp.TrackGainAudioProcessor
import io.github.audiz.dsp.EqualizerEngine
import io.github.audiz.dsp.SpectrumBands
import io.github.audiz.dsp.VisualizerConstants
import io.github.audiz.stream.AndroidStreamDataSource
import io.github.audiz.stream.AndroidStreamSession
import io.github.audiz.stream.LocalStreamProxy
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.roundToInt

internal fun playbackPrepareTimeoutMs(trackId: String, isTorrent: Boolean): Long = when {
    isTorrent -> 150_000L
    trackId.startsWith("ytm:") -> 40_000L
    else -> 45_000L
}

@OptIn(UnstableApi::class)
actual class AudioPlayer actual constructor() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val playerScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    private var activePlayer: ExoPlayer? = null
    private var fadingPlayer: ExoPlayer? = null
    private var preparingPlayer: ExoPlayer? = null

    private var activeStreamSession: AndroidStreamSession? = null
    private var fadingStreamSession: AndroidStreamSession? = null
    private var preparingStreamSession: AndroidStreamSession? = null

    @Volatile private var currentSessionId: Long = 0L
    @Volatile private var cachedIsPlaying: Boolean = false
    @Volatile private var cachedDurationMs: Long = 0L
    @Volatile private var cachedPositionMs: Long = 0L
    @Volatile private var currentVolume: Float = 1f

    private var prepareTimeoutJob: Job? = null
    private var crossfadeJob: Job? = null
    private var visualizer: Visualizer? = null
    private var equalizer: AndroidEqualizer? = null
    // Эквалайзер уходящего при кроссфейде плеера: живёт, пока тот доигрывает, чтобы тембр не менялся
    private var fadingEqualizer: AndroidEqualizer? = null

    private var onCompletionListener: (() -> Unit)? = null
    private var onInterruptionListener: ((shouldPause: Boolean, canResume: Boolean) -> Unit)? = null
    private var onErrorListener: ((String) -> Unit)? = null
    private var onPlaybackStartedListener: (() -> Unit)? = null
    private var onNearEndListener: (() -> Unit)? = null

    private var audioFocusRequest: AudioFocusRequest? = null
    private var isNoisyReceiverRegistered = false

    init {
        playerScope.launch {
            EqualizerEngine.state.collect { state ->
                applyEqualizerState(state)
            }
        }
        playerScope.launch {
            AudioVisualizer.isEnabledFlow.collect { enabled ->
                if (!enabled) {
                    releaseVisualizer()
                } else if (visualizer == null && isPlaying()) {
                    val sessionId = activePlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
                    if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
                        setupVisualizer(sessionId)
                    }
                }
            }
        }
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                AppLogger.d("AudioPlayer", "ACTION_AUDIO_BECOMING_NOISY (BT/гарнитура отключена) -> пауза")
                pause()
                onInterruptionListener?.invoke(true, false)
            }
        }
    }

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                AppLogger.d("AudioPlayer", "AUDIOFOCUS_LOSS -> постоянная потеря фокуса -> пауза")
                pause()
                onInterruptionListener?.invoke(true, false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                AppLogger.d("AudioPlayer", "AUDIOFOCUS_LOSS_TRANSIENT (звонок/навигатор) -> пауза")
                pause()
                onInterruptionListener?.invoke(true, true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                AppLogger.d("AudioPlayer", "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> пауза")
                pause()
                onInterruptionListener?.invoke(true, true)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                AppLogger.d("AudioPlayer", "AUDIOFOCUS_GAIN -> восстановление фокуса")
                onInterruptionListener?.invoke(false, true)
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        io.github.audiz.search.SpotifyEntry.client?.releasePlayback()
        val context = AppContextHolder.appContext
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true

        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val playbackAttributes = PlatformAudioAttributes.Builder()
                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(playbackAttributes)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .build()
            audioFocusRequest = request
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        try {
            val context = AppContextHolder.appContext
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(audioFocusChangeListener)
            }
        } catch (e: Exception) {
            AppLogger.e("AudioPlayer", "Ошибка abandonAudioFocus: ${e.message}", e)
        }
    }

    private fun registerNoisyReceiver() {
        if (isNoisyReceiverRegistered) return
        try {
            val context = AppContextHolder.appContext
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            context.registerReceiver(becomingNoisyReceiver, filter)
            isNoisyReceiverRegistered = true
        } catch (e: Exception) {
            AppLogger.e("AudioPlayer", "Ошибка регистрации becomingNoisyReceiver: ${e.message}", e)
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!isNoisyReceiverRegistered) return
        try {
            val context = AppContextHolder.appContext
            context.unregisterReceiver(becomingNoisyReceiver)
        } catch (e: Exception) {
            AppLogger.e("AudioPlayer", "Ошибка отмены регистрации becomingNoisyReceiver: ${e.message}", e)
        } finally {
            isNoisyReceiverRegistered = false
        }
    }

    private val trackProcessors = mutableMapOf<ExoPlayer, TrackGainAudioProcessor>()

    private fun createExoPlayer(): ExoPlayer {
        val trackGain = TrackGainAudioProcessor()
        val context = AppContextHolder.appContext
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                // Приводим 24-bit / 32-bit PCM (например, Hi-Res FLAC-in-MP4) к 16-bit PCM,
                // чтобы AudioTrack, Equalizer и Visualizer стабильно работали на всех Android-устройствах.
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(ToInt16PcmAudioProcessor(), trackGain))
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }.setEnableDecoderFallback(true)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        return ExoPlayer.Builder(context, renderersFactory)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().also { trackProcessors[it] = trackGain }
    }

    private fun releasePlayerSafely(player: ExoPlayer?) {
        if (player == null) return
        trackProcessors.remove(player)
        try {
            player.stop()
        } catch (_: Exception) {}
        try {
            player.release()
        } catch (_: Exception) {}
    }

    private fun prepareForNewPlayback(crossfadeMs: Long): Long {
        val newSessionId = ++currentSessionId
        prepareTimeoutJob?.cancel()
        prepareTimeoutJob = null

        val oldPreparing = preparingPlayer
        preparingPlayer = null
        val oldPreparingSession = preparingStreamSession
        preparingStreamSession = null
        releasePlayerSafely(oldPreparing)
        oldPreparingSession?.close()

        crossfadeJob?.cancel()
        crossfadeJob = null

        if (crossfadeMs <= 0L) {
            releasePlayerSafely(fadingPlayer)
            fadingPlayer = null
            releaseFadingEqualizer()
            fadingStreamSession?.close()
            fadingStreamSession = null

            releasePlayerSafely(activePlayer)
            activePlayer = null
            activeStreamSession?.close()
            activeStreamSession = null
            releaseVisualizer()
            releaseEqualizer()

            cachedIsPlaying = false
            cachedDurationMs = 0L
            cachedPositionMs = 0L
        } else {
            releasePlayerSafely(fadingPlayer)
            fadingPlayer = null
            releaseFadingEqualizer()
            fadingStreamSession?.close()
            fadingStreamSession = null
        }

        return newSessionId
    }

    private fun startCrossfade(newPlayer: ExoPlayer, newStreamSession: AndroidStreamSession?, crossfadeMs: Long) {
        crossfadeJob?.cancel()
        val outgoing = activePlayer
        val outgoingSession = activeStreamSession
        val canCrossfade = outgoing != null &&
                outgoing !== newPlayer &&
                (try { outgoing.isPlaying } catch (_: Exception) { false }) &&
                crossfadeMs > 0L

        if (canCrossfade && outgoing != null) {
            fadingPlayer = outgoing
            fadingStreamSession = outgoingSession
            activePlayer = newPlayer
            activeStreamSession = newStreamSession

            val newAudioSessionId = newPlayer.audioSessionId
            if (newAudioSessionId != C.AUDIO_SESSION_ID_UNSET && newAudioSessionId > 0) {
                setupVisualizer(newAudioSessionId)
                releaseFadingEqualizer()
                fadingEqualizer = equalizer
                equalizer = null
                setupEqualizer(newAudioSessionId)
            }

            val stepIntervalMs = 40L
            val steps = (crossfadeMs / stepIntervalMs).toInt().coerceAtLeast(1)

            crossfadeJob = playerScope.launch {
                for (step in 1..steps) {
                    delay(stepIntervalMs)
                    val t = step.toFloat() / steps
                    val outFactor = kotlin.math.cos(t * (kotlin.math.PI / 2)).toFloat().coerceIn(0f, 1f)
                    val inFactor = kotlin.math.sin(t * (kotlin.math.PI / 2)).toFloat().coerceIn(0f, 1f)

                    val baseGain = volumeToGain(currentVolume)
                    val outGain = baseGain * outFactor
                    val inGain = baseGain * inFactor

                    try { fadingPlayer?.volume = outGain } catch (_: Exception) {}
                    try { newPlayer.volume = inGain } catch (_: Exception) {}
                }

                releasePlayerSafely(fadingPlayer)
                fadingPlayer = null
                releaseFadingEqualizer()
                fadingStreamSession?.close()
                fadingStreamSession = null

                val finalGain = volumeToGain(currentVolume)
                try { newPlayer.volume = finalGain } catch (_: Exception) {}
            }
        } else {
            if (outgoing !== newPlayer) {
                releasePlayerSafely(outgoing)
                outgoingSession?.close()
            }
            releasePlayerSafely(fadingPlayer)
            fadingPlayer = null
            releaseFadingEqualizer()
            fadingStreamSession?.close()
            fadingStreamSession = null

            activePlayer = newPlayer
            activeStreamSession = newStreamSession
            val gain = volumeToGain(currentVolume)
            try { newPlayer.volume = gain } catch (_: Exception) {}

            val newAudioSessionId = newPlayer.audioSessionId
            if (newAudioSessionId != C.AUDIO_SESSION_ID_UNSET && newAudioSessionId > 0) {
                setupVisualizer(newAudioSessionId)
                setupEqualizer(newAudioSessionId)
            }
        }
    }

    private fun startMediaSource(
        mediaSource: MediaSource,
        streamSession: AndroidStreamSession?,
        crossfadeMs: Long,
        sourceLabel: String,
        timeoutMs: Long = 12000L
    ) {
        val sessionId = prepareForNewPlayback(crossfadeMs)
        try {
            val newPlayer = createExoPlayer()
            preparingPlayer = newPlayer
            preparingStreamSession = streamSession

            val wasPlaying = try { activePlayer?.isPlaying == true } catch (_: Exception) { false }
            newPlayer.volume = if (crossfadeMs > 0L && wasPlaying) 0f else volumeToGain(currentVolume)

            var hasNotifiedStarted = false

            newPlayer.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (sessionId != currentSessionId) {
                        if (preparingPlayer === newPlayer) {
                            preparingPlayer = null
                            preparingStreamSession = null
                        }
                        releasePlayerSafely(newPlayer)
                        streamSession?.close()
                        return
                    }

                    when (playbackState) {
                        Player.STATE_READY -> {
                            prepareTimeoutJob?.cancel()
                            prepareTimeoutJob = null

                            val dur = newPlayer.duration
                            if (dur != C.TIME_UNSET && dur > 0L) {
                                cachedDurationMs = dur
                            }

                            if (!hasNotifiedStarted) {
                                hasNotifiedStarted = true
                                if (preparingPlayer === newPlayer) {
                                    preparingPlayer = null
                                }
                                if (preparingStreamSession === streamSession) {
                                    preparingStreamSession = null
                                }

                                requestAudioFocus()
                                registerNoisyReceiver()
                                startCrossfade(newPlayer, streamSession, crossfadeMs)
                                cachedIsPlaying = newPlayer.playWhenReady
                                onPlaybackStartedListener?.invoke()
                            }
                        }

                        Player.STATE_ENDED -> {
                            if (activePlayer === newPlayer) {
                                cachedIsPlaying = false
                                releasePlayerSafely(fadingPlayer)
                                fadingPlayer = null
                                releaseFadingEqualizer()
                                fadingStreamSession?.close()
                                fadingStreamSession = null

                                abandonAudioFocus()
                                unregisterNoisyReceiver()
                                releaseVisualizer()
                                releaseEqualizer()
                                onCompletionListener?.invoke()
                            }
                        }

                        else -> Unit
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (activePlayer === newPlayer) {
                        cachedIsPlaying = isPlaying
                    }
                }

                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    if (activePlayer === newPlayer && audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                        setupVisualizer(audioSessionId)
                        setupEqualizer(audioSessionId)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (sessionId != currentSessionId) {
                        // An old player must never cancel the new player's prepare timeout.
                        if (activePlayer !== newPlayer && preparingPlayer !== newPlayer) {
                            releasePlayerSafely(newPlayer)
                            streamSession?.close()
                        }
                        return
                    }
                    val cloud = sourceLabel == "SoundCloud"
                    val causeMsg = when {
                        cloud && error.errorCode in 6000..6999 -> "Не удалось получить лицензию Widevine у SoundCloud"
                        cloud -> "Запись SoundCloud недоступна"
                        else -> error.cause?.message ?: error.message ?: "unknown"
                    }
                    AppLogger.e(
                        "AudioPlayer",
                        "Ошибка ExoPlayer ($sourceLabel, сессия=$sessionId, code=${error.errorCodeName}): $causeMsg",
                        if (cloud) null else error
                    )
                    prepareTimeoutJob?.cancel()
                    prepareTimeoutJob = null

                    if (preparingPlayer === newPlayer) {
                        preparingPlayer = null
                    }
                    if (preparingStreamSession === streamSession) {
                        preparingStreamSession = null
                    }
                    if (activePlayer === newPlayer) {
                        activePlayer = null
                        activeStreamSession = null
                        cachedIsPlaying = false
                        releaseVisualizer()
                        releaseEqualizer()
                    }
                    releasePlayerSafely(newPlayer)
                    streamSession?.close()

                    if (sessionId == currentSessionId) {
                        val userMsg = if (causeMsg.contains("EACCES") || causeMsg.contains("Permission denied", ignoreCase = true)) {
                            "Ошибка доступа к файлу: нет разрешения на чтение хранилища. Предоставьте доступ в настройках устройства."
                        } else {
                            "Ошибка декодирования или загрузки ($sourceLabel, ${error.errorCodeName}): $causeMsg"
                        }
                        onErrorListener?.invoke(userMsg)
                    }
                }
            })

            if (timeoutMs > 0L) {
                prepareTimeoutJob = playerScope.launch {
                    delay(timeoutMs)
                    if (sessionId == currentSessionId && preparingPlayer === newPlayer) {
                        AppLogger.w("AudioPlayer", "Таймаут буферизации ExoPlayer для сессии $sessionId ($sourceLabel)")
                        preparingPlayer = null
                        preparingStreamSession = null
                        releasePlayerSafely(newPlayer)
                        streamSession?.close()
                        onErrorListener?.invoke("Таймаут буферизации аудиопотока")
                    }
                }
            }

            newPlayer.setMediaSource(mediaSource)
            newPlayer.playWhenReady = true
            newPlayer.prepare()
        } catch (e: Exception) {
            AppLogger.e("AudioPlayer", "Ошибка запуска ExoPlayer ($sourceLabel): ${e.message}", e)
            streamSession?.close()
            if (sessionId == currentSessionId) {
                preparingPlayer = null
                preparingStreamSession = null
                onErrorListener?.invoke("Не удалось инициализировать аудиоплеер: ${e.message}")
            }
        }
    }

    actual fun playFromBytes(bytes: ByteArray) = playFromBytes(bytes, 0L)

    actual fun playFromBytes(bytes: ByteArray, crossfadeMs: Long) {
        runOnMain {
            val factory = DataSource.Factory { ByteArrayDataSource(bytes) }
            val mediaSource = ProgressiveMediaSource.Factory(factory, DefaultExtractorsFactory())
                .createMediaSource(MediaItem.fromUri(Uri.parse("memory://audio")))
            startMediaSource(
                mediaSource = mediaSource,
                streamSession = null,
                crossfadeMs = crossfadeMs,
                sourceLabel = "bytes",
                timeoutMs = 10000L
            )
        }
    }

    actual fun playFromFile(filePath: String) = playFromFile(filePath, 0L)

    actual fun playFromFile(filePath: String, crossfadeMs: Long) {
        runOnMain {
            val cleanPath = filePath.trim().removePrefix("local:").removePrefix("file://")
            val resolvedPath = resolveLocalPath(cleanPath)
            val file = File(resolvedPath)

            if (!file.exists()) {
                val sessionId = prepareForNewPlayback(0L)
                if (sessionId == currentSessionId) {
                    onErrorListener?.invoke("Локальный файл не найден: $resolvedPath")
                }
                return@runOnMain
            }
            if (!file.canRead()) {
                val sessionId = prepareForNewPlayback(0L)
                if (sessionId == currentSessionId) {
                    onErrorListener?.invoke("Ошибка доступа к файлу: нет разрешения на чтение хранилища. Предоставьте доступ в настройках устройства.")
                }
                return@runOnMain
            }

            val context = AppContextHolder.appContext
            val dataSourceFactory = DefaultDataSource.Factory(context)
            val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory, DefaultExtractorsFactory())
                .createMediaSource(MediaItem.fromUri(Uri.fromFile(file)))

            startMediaSource(
                mediaSource = mediaSource,
                streamSession = null,
                crossfadeMs = crossfadeMs,
                sourceLabel = "file",
                timeoutMs = 10000L
            )
        }
    }

    actual fun playFromUrl(url: String) = playFromUrl(url, 0L)

    actual fun playFromUrl(url: String, crossfadeMs: Long) {
        runOnMain {
            if (url.startsWith("yamusic-stream://")) {
                val queryParams = parseQueryParams(url)
                val trackIdWithExt = url.substringAfter("yamusic-stream://stream/").substringBefore("?")
                val trackId = if (trackIdWithExt.contains(".")) trackIdWithExt.substringBeforeLast(".") else trackIdWithExt
                val quality = queryParams["quality"] ?: "1"
                val title = queryParams["title"] ?: ""
                val artist = queryParams["artist"] ?: ""

                val streamSession = LocalStreamProxy.createStreamSession(trackId, quality, title, artist)
                if (streamSession == null) {
                    val sessionId = prepareForNewPlayback(0L)
                    if (sessionId == currentSessionId) {
                        onErrorListener?.invoke("Потоковый прокси не инициализирован")
                    }
                    return@runOnMain
                }

                val mediaSource = ProgressiveMediaSource.Factory(
                    AndroidStreamDataSource.Factory(streamSession),
                    DefaultExtractorsFactory()
                ).createMediaSource(MediaItem.fromUri(Uri.parse(url)))

                startMediaSource(
                    mediaSource = mediaSource,
                    streamSession = streamSession,
                    crossfadeMs = crossfadeMs,
                    sourceLabel = "stream",
                    timeoutMs = playbackPrepareTimeoutMs(trackId, streamSession.isTorrent)
                )
            } else {
                val context = AppContextHolder.appContext
                val cloud = url.startsWith("hls+https://") || url.startsWith("sc+https://")
                val dataSourceFactory: DataSource.Factory = if (cloud) io.github.audiz.trnx.SoundCloudDataSource.Factory()
                    else DefaultDataSource.Factory(context)
                val mediaSource = if (url.startsWith("hls+https://")) {
                    androidx.media3.exoplayer.hls.HlsMediaSource.Factory(dataSourceFactory)
                        .createMediaSource(io.github.audiz.trnx.SoundCloudPlayback.item(url.removePrefix("hls+")))
                } else ProgressiveMediaSource.Factory(dataSourceFactory, DefaultExtractorsFactory())
                    .createMediaSource(MediaItem.fromUri(Uri.parse(url.removePrefix("sc+"))))

                startMediaSource(
                    mediaSource = mediaSource,
                    streamSession = null,
                    crossfadeMs = crossfadeMs,
                    sourceLabel = if (cloud) "SoundCloud" else "url",
                    timeoutMs = if (cloud) 30000L else 12000L
                )
            }
        }
    }

    private fun parseQueryParams(url: String): Map<String, String> {
        val query = url.substringAfter("?", "")
        if (query.isBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        query.split("&").forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx != -1) {
                val k = pair.substring(0, idx)
                val v = pair.substring(idx + 1)
                result[k] = LocalStreamProxy.decodeParam(v)
            }
        }
        return result
    }

    actual fun pause() {
        runOnMain {
            try { activePlayer?.pause() } catch (_: Exception) {}
            try { fadingPlayer?.pause() } catch (_: Exception) {}
            cachedIsPlaying = false
            try { visualizer?.enabled = false } catch (_: Exception) {}
            unregisterNoisyReceiver()
        }
    }

    actual fun resume(): Boolean {
        runOnMain {
            requestAudioFocus()
            registerNoisyReceiver()
            try {
                activePlayer?.play()
                fadingPlayer?.play()
                cachedIsPlaying = activePlayer?.playWhenReady == true
                try {
                    val sessionId = activePlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
                    if (!AudioVisualizer.isEnabled) {
                        releaseVisualizer()
                    } else if (visualizer == null) {
                        if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) setupVisualizer(sessionId)
                    } else {
                        visualizer?.enabled = true
                    }
                } catch (_: Throwable) {}
                try {
                    val sessionId = activePlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
                    if (equalizer == null) {
                        if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) setupEqualizer(sessionId)
                    } else {
                        applyEqualizerState(EqualizerEngine.state.value)
                    }
                } catch (_: Throwable) {}
            } catch (_: Throwable) {}
        }
        return true
    }

    actual fun stop() {
        runOnMain {
            currentSessionId++
            prepareTimeoutJob?.cancel()
            prepareTimeoutJob = null

            releasePlayerSafely(preparingPlayer)
            preparingPlayer = null
            preparingStreamSession?.close()
            preparingStreamSession = null

            crossfadeJob?.cancel()
            crossfadeJob = null
            releasePlayerSafely(fadingPlayer)
            fadingPlayer = null
            releaseFadingEqualizer()
            fadingStreamSession?.close()
            fadingStreamSession = null

            releasePlayerSafely(activePlayer)
            activePlayer = null
            activeStreamSession?.close()
            activeStreamSession = null

            cachedIsPlaying = false
            cachedDurationMs = 0L
            cachedPositionMs = 0L

            abandonAudioFocus()
            unregisterNoisyReceiver()
            releaseVisualizer()
            releaseEqualizer()
        }
    }

    actual fun isPlaying(): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return cachedIsPlaying
        }
        return try {
            val playing = (activePlayer?.isPlaying == true) || (fadingPlayer?.isPlaying == true)
            cachedIsPlaying = playing
            playing
        } catch (_: Exception) {
            cachedIsPlaying
        }
    }

    actual fun getDurationMs(): Long {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return cachedDurationMs
        }
        return try {
            val dur = activePlayer?.duration ?: C.TIME_UNSET
            if (dur != C.TIME_UNSET && dur > 0L) {
                cachedDurationMs = dur
                dur
            } else {
                cachedDurationMs
            }
        } catch (_: Exception) {
            cachedDurationMs
        }
    }

    actual fun getCurrentPositionMs(): Long {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return cachedPositionMs
        }
        return try {
            val pos = activePlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
            cachedPositionMs = pos
            pos
        } catch (_: Exception) {
            cachedPositionMs
        }
    }

    actual fun seekTo(positionMs: Long) {
        val safePos = positionMs.coerceAtLeast(0L)
        cachedPositionMs = safePos
        runOnMain {
            try {
                activePlayer?.seekTo(safePos)
            } catch (_: Throwable) {}
        }
    }

    actual fun setTrackGain(gain: Float, resetAll: Boolean) {
        runOnMain {
            if (resetAll) {
                trackProcessors.values.forEach { it.gain = 1f }
            } else {
                val target = preparingPlayer ?: activePlayer ?: return@runOnMain
                trackProcessors[target]?.gain = gain.takeIf { it.isFinite() }?.coerceIn(0.1f, 3f) ?: 1f
            }
        }
    }

    actual fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        runOnMain {
            if (crossfadeJob?.isActive != true) {
                val gain = volumeToGain(currentVolume)
                try {
                    activePlayer?.volume = gain
                } catch (_: Exception) {}
            }
        }
    }

    actual fun setOnCompletionListener(listener: (() -> Unit)?) {
        onCompletionListener = listener
    }

    actual fun setOnInterruptionListener(listener: ((shouldPause: Boolean, canResume: Boolean) -> Unit)?) {
        onInterruptionListener = listener
    }

    actual fun setOnErrorListener(listener: ((error: String) -> Unit)?) {
        onErrorListener = listener
    }

    actual fun setOnPlaybackStartedListener(listener: (() -> Unit)?) {
        onPlaybackStartedListener = listener
    }

    actual fun setOnNearEndListener(listener: (() -> Unit)?) {
        onNearEndListener = listener
    }

    actual fun updateNearEndThreshold(thresholdMs: Long, expectedDurationMs: Long) {
        // Android handles near-end progress via PlaybackManager polling
    }

    actual fun release() {
        stop()
        runOnMain {
            releaseVisualizer()
            releaseEqualizer()
            releaseFadingEqualizer()
            playerScope.cancel()
            onCompletionListener = null
            onInterruptionListener = null
            onErrorListener = null
            onPlaybackStartedListener = null
            onNearEndListener = null
        }
    }

    private fun setupEqualizer(audioSessionId: Int) {
        releaseEqualizer()
        if (audioSessionId <= 0 || audioSessionId == C.AUDIO_SESSION_ID_UNSET) return

        try {
            val eq = AndroidEqualizer(0, audioSessionId)
            equalizer = eq
            applyEqualizerState(EqualizerEngine.state.value)
            AppLogger.i("AudioPlayer", "Equalizer успешно запущен (session=$audioSessionId, bands=${eq.numberOfBands})")
        } catch (e: Throwable) {
            AppLogger.e("AudioPlayer", "Не удалось запустить Equalizer: ${e.message}", e)
            releaseEqualizer()
        }
    }

    private fun applyEqualizerState(state: EqualizerEngine.State) {
        equalizer?.let { applyEqualizerState(it, state) }
        fadingEqualizer?.let { applyEqualizerState(it, state) }
    }

    private fun applyEqualizerState(eq: AndroidEqualizer, state: EqualizerEngine.State) {
        try {
            if (!state.isEnabled) {
                eq.enabled = false
                return
            }

            val range = eq.bandLevelRange
            val minMb = if (range != null && range.size >= 2) range[0] else -1500.toShort()
            val maxMb = if (range != null && range.size >= 2) range[1] else 1500.toShort()

            // У системного эквалайзера нет предусилителя: запас по уровню вычитается из всех полос
            val headroomDb = EqualizerEngine.headroomDb(state)
            val numBands = eq.numberOfBands
            for (b in 0 until numBands) {
                val centerFreqHz = eq.getCenterFreq(b.toShort()) / 1000f
                val targetGainDb = EqualizerEngine.calculateEffectiveGainDb(centerFreqHz) - headroomDb
                val targetMb = (targetGainDb * 100f).roundToInt().coerceIn(minMb.toInt(), maxMb.toInt()).toShort()
                eq.setBandLevel(b.toShort(), targetMb)
            }

            eq.enabled = true
        } catch (e: Throwable) {
            AppLogger.e("AudioPlayer", "Ошибка применения настроек эквалайзера: ${e.message}", e)
        }
    }

    private fun releaseFadingEqualizer() {
        try {
            fadingEqualizer?.enabled = false
            fadingEqualizer?.release()
        } catch (_: Throwable) {
        } finally {
            fadingEqualizer = null
        }
    }

    private fun releaseEqualizer() {
        try {
            equalizer?.enabled = false
            equalizer?.release()
        } catch (_: Throwable) {
        } finally {
            equalizer = null
        }
    }

    private fun setupVisualizer(audioSessionId: Int) {
        releaseVisualizer()
        if (!AudioVisualizer.isEnabled || audioSessionId <= 0 || audioSessionId == C.AUDIO_SESSION_ID_UNSET) return

        val context = AppContextHolder.appContext
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            AppLogger.d("AudioPlayer", "RECORD_AUDIO не предоставлено -> Visualizer не активен (fallback волна)")
            return
        }

        try {
            val v = Visualizer(audioSessionId)
            val range = Visualizer.getCaptureSizeRange()
            val captureSize = if (range.size >= 2) range[1].coerceAtMost(1024) else 512
            v.captureSize = captureSize

            val maxRate = Visualizer.getMaxCaptureRate()
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(visualizer: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}

                override fun onFftDataCapture(visualizer: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    if (fft == null || fft.isEmpty() || !cachedIsPlaying) return
                    try {
                        processAndroidFft(fft, samplingRate, captureSize)
                    } catch (_: Throwable) {}
                }
            }, maxRate, false, true)

            v.enabled = true
            visualizer = v
            AppLogger.i("AudioPlayer", "Visualizer успешно запущен (session=$audioSessionId, captureSize=$captureSize, rate=$maxRate)")
        } catch (e: Throwable) {
            AppLogger.e("AudioPlayer", "Ошибка инициализации Visualizer: ${e.message}", e)
            releaseVisualizer()
        }
    }

    private fun releaseVisualizer() {
        try {
            visualizer?.enabled = false
            visualizer?.release()
        } catch (_: Throwable) {
        } finally {
            visualizer = null
        }
        AudioVisualizer.clearDelayQueue()
    }

    private fun processAndroidFft(fft: ByteArray, samplingRateMilliHz: Int, captureSize: Int) {
        val n = minOf(fft.size, captureSize)
        val numBins = n / 2
        if (numBins < 4) return

        val sampleRateHz = if (samplingRateMilliHz > 0) samplingRateMilliHz / 1000f else 44100f
        val binHz = sampleRateHz / n.toFloat()
        if (binHz <= 0f) return

        val amplitudes = FloatArray(numBins)
        for (k in 1 until numBins) {
            val r = fft[2 * k].toFloat()
            val i = fft[2 * k + 1].toFloat()
            val mag = hypot(r, i)
            amplitudes[k] = mag / 128f
        }

        val spectrum25 = FloatArray(25)
        for (k in 0 until 25) {
            val (fStart, fEnd) = FREQ_RANGES_25[k]
            spectrum25[k] = SpectrumBands.bandLevel(amplitudes, numBins, binHz, fStart, fEnd, SpectrumBands.tiltDb(k))
        }

        AudioVisualizer.updateSpectrum(spectrum25)
    }

    companion object {
        private val FREQ_RANGES_25 get() = VisualizerConstants.FREQ_RANGES_25
    }
}
