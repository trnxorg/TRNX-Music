package io.github.audiz.player

import io.github.audiz.soundcloud.SoundCloud
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.AudioPlayer
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.SystemMediaControls
import io.github.audiz.TrackPlaySource
import io.github.audiz.acquirePlaybackWakeLock
import io.github.audiz.currentTimeMillis
import io.github.audiz.getFileSize
import io.github.audiz.loadAppConfig
import io.github.audiz.localFileExists
import io.github.audiz.releasePlaybackWakeLock
import io.github.audiz.saveAppConfig
import io.github.audiz.AppConfigKeys
import io.github.audiz.stream.LocalStreamProxy
import io.github.audiz.api.MusicRepository
import io.github.audiz.models.DownloadedTrackAudio
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.DispatcherIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * 🎵 Выделенный менеджер воспроизведения музыки и управления очередью треков.
 * Инкапсулирует:
 * - Стейт-машину аудиоплеера (play, pause, seek, volume, прогресс, битрейт).
 * - Аппаратную интеграцию (AudioPlayer, SystemMediaControls, PlatformWakeLock).
 * - Навигацию по истории и очереди треков (Next, Prev, Shuffle, loop).
 *
 * Выбор следующего/предыдущего трека — [PlaybackNavigator], предзагрузка — [TrackPreloader],
 * сохранение очереди «Далее» — [PlaybackQueuePersistence], запись аудио на диск — [DownloadedAudioWriter].
 */
class PlaybackManager(
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    val localTrackResolver: LocalTrackResolver,
    val queueSource: PlaybackQueueSource,
    val queueManager: PlaybackQueueManager = PlaybackQueueManager(),
    val waveBridge: WavePlaybackBridge? = null,
    private val getSelectedQuality: () -> String,
    private val isRecordToDisk: () -> Boolean,
    private val onTrackSavedToDisk: (() -> Unit)? = null,
    private val onTrackStarted: ((trackId: String, title: String, artist: String, coverUri: String?, isWave: Boolean, source: TrackPlaySource) -> Unit)? = null,
    private val onError: (String) -> Unit = {},
    private val onTrackMetadataChanged: ((FullTrackInfo) -> Unit)? = null,
    private val onPlaybackConfirmed: ((String) -> Unit)? = null,
    private val onPlaybackOutcome: ((trackId: String, listenedMs: Long, durationMs: Long, completed: Boolean) -> Unit)? = null,
) {
    private val selectionListener: (String, String?) -> Unit = ::restartSelectedTrack
    private data class StreamInitFailure(
        val trackId: String,
        val errorMessage: String?,
        val recordedAt: TimeMark,
    )

    private val streamReadFailureEvents = Channel<String>(Channel.CONFLATED)
    internal val streamReadFailures = streamReadFailureEvents.receiveAsFlow()
    private var lastStreamWarningTrackId: String? = null
    private var lastStreamWarningAt: TimeMark? = null
    @Volatile private var lastStreamInitFailure: StreamInitFailure? = null
    private var confirmedPlayTrackId: String? = null
    private var confirmedListenedMs: Long = 0L
    private var lastListenTickMs: Long = 0L
    private var confirmedPlayDurationMs: Long = 0L
    internal var saveListenedTrack: ((String, String, String, Long) -> Unit)? = null
    internal var saveAfterListening: () -> Boolean = { false }
    private val listenSave = ListenSaveGate()

    private fun checkListenedSave(id: String, listened: Long, total: Long) {
        if (trackId != id || currentPlayingFilePath != null || !saveAfterListening()) return
        if (!listenSave.claim(id, listened, total)) return
        saveListenedTrack?.invoke(id, trackTitle, artistName, total)
    }
    private var wavePreLockNotifiedTrackId: String? = null
    private var awaitingStreamStart: String? = null

    fun currentTrackListenedMs(): Long {
        if (confirmedPlayTrackId == null || confirmedPlayTrackId != trackId) return 0L
        val pending = if (isPlaying && !isPaused && lastListenTickMs > 0L) {
            (currentTimeMillis() - lastListenTickMs).coerceIn(0L, 2_000L)
        } else 0L
        return confirmedListenedMs + pending
    }

    private fun flushPlaybackOutcome(completed: Boolean) {
        val finishedId = confirmedPlayTrackId ?: return
        val listened = if (trackId == finishedId) currentTrackListenedMs() else confirmedListenedMs
        val total = if (confirmedPlayDurationMs > 0L || trackId != finishedId) confirmedPlayDurationMs else durationMs
        checkListenedSave(finishedId, listened, total)
        confirmedPlayTrackId = null
        confirmedListenedMs = 0L
        lastListenTickMs = 0L
        confirmedPlayDurationMs = 0L
        onPlaybackOutcome?.invoke(finishedId, listened, total, completed)
    }

    val upNextQueue = UpNextQueue()
    private var restoringUpNext = false
    private val queuePersistence = PlaybackQueuePersistence(scope)
    private val navigator = PlaybackNavigator(upNextQueue, queueManager, queueSource, waveBridge, ::findTrackInfo)
    private val audioWriter = DownloadedAudioWriter(repository, localTrackResolver, ::findTrackInfo)
    private val preloader = TrackPreloader(
        scope = scope,
        repository = repository,
        localTrackResolver = localTrackResolver,
        audioWriter = audioWriter,
        getSelectedQuality = getSelectedQuality,
        isRecordToDisk = isRecordToDisk,
        onTrackSavedToDisk = onTrackSavedToDisk,
        currentTrackId = { trackId },
        plannedNextTrackId = { plannedNextTrack?.id },
        coverUriForTags = { coverUri },
    )

    /** Освобождает только фоновый ByteArray следующего трека; текущее воспроизведение и очередь не меняются. */
    fun releasePreloadedAudioForHeavyDownload() {
        preloader.reset()
    }

    suspend fun restoreUpNextQueue() {
        val saved = queuePersistence.load()
        if (saved != null && upNextQueue.state == UpNextState()) {
            // Санитизация восстановленного состояния: стек «вперёд» (redo)
            // и подвешенная точка возврата после перезапуска могут указывать
            // на треки вне текущего списка — при естественном завершении
            // трека очередь «прыгала» на несколько позиций. Доверяем им
            // только если восстанавливается играющий вставленный трек
            // (законная середина очереди «Далее»).
            val legitSuspend = saved.suspended && saved.current?.inserted == true
            val sanitized = saved.copy(
                forward = emptyList(),
                suspended = legitSuspend,
                resumeTrack = if (legitSuspend) saved.resumeTrack else null,
                resumePrepared = false,
            )
            upNextQueue.restore(sanitized)
            queueManager.playedInCycleTrackIds.addAll(saved.shuffleCycle)
            restoringUpNext = saved.current?.inserted == true
            if (restoringUpNext) saved.current?.track?.let { setInitialTrack(it) }
        }
        queuePersistence.startAutoSave(upNextQueue)
    }

    fun addToUpNext(track: FullTrackInfo, first: Boolean = false) {
        // FckCensor: регистрируем контекст для YTM-фолбэка (срабатывает до preload)
        try { YtmFallback.registerTrack(track.id, track) } catch (_: Exception) {}
        val state = upNextQueue.state
        if (state.pending.isEmpty() && !state.suspended && state.forward.isEmpty()) {
            val resume = navigator.calculateResumeTrack(trackId)
            upNextQueue.prepareResume(resume, trackId, queueManager.playedInCycleTrackIds)
        }
        upNextQueue.add(track, first)
        refreshUpNextPreload()
    }

    fun refreshUpNextPreload() {
        preloader.cancel()
        preloader.clearAudio()
        plannedNextTrack = null
        plannedNextTrack = calculateNextTrackCandidate()
        if (isPlaying) schedulePreload()
    }

    fun clearUpNextForSelection() {
        restoringUpNext = false
        upNextQueue.reset()
        plannedNextTrack = null
    }

    private fun playUpNextTrack(track: FullTrackInfo, source: TrackPlaySource, crossfadeMs: Long = 0L) {
        val waveIndex = waveBridge?.waveTracks?.indexOfFirst { PlaybackQueueManager.isSameTrack(it, track.id) } ?: -1
        val bridge = waveBridge
        if (bridge?.isWaveMode == true && upNextQueue.state.current?.inserted == false) {
            if (source != TrackPlaySource.PREV && PlaybackQueueManager.isSameTrack(track, bridge.getForwardWaveTrackCandidate()?.id)) {
                bridge.playNextWaveTrack(crossfadeMs, source)
                return
            }
            if (waveIndex >= 0) {
                bridge.playWaveTrack(waveIndex, source, crossfadeMs)
                return
            }
        }
        playTrack(track.id, track.title, track.artists.joinToString { it.name },
            targetAlbumId = track.albums.firstOrNull()?.id, targetCoverUri = track.coverUri,
            isManualSelection = false, source = source, crossfadeMs = crossfadeMs, queueSelection = true)
    }

    /** Сейчас играет трек из очереди «Далее», а не из исходного списка или Волны. */
    val isPlayingUpNextTrack: Boolean get() = navigator.isPlayingUpNextTrack

    /**
     * Единая точка автоперехода после окончания трека: очередь «Далее» всегда имеет приоритет над Волной.
     * [finished] = false означает, что трек не доигран (ошибка), и о завершении Волне не сообщаем.
     */
    internal fun advanceAfterTrackEnd(prevId: String? = trackId, crossfadeMs: Long, finished: Boolean = true) {
        if (prevId != null && prevId == confirmedPlayTrackId) {
            flushPlaybackOutcome(completed = finished)
        }
        val bridge = waveBridge
        if (bridge?.isWaveMode == true && !navigator.hasUpNextTransition) {
            if (finished) bridge.onWaveTrackFinished(crossfadeMs)
            else bridge.onWaveTrackFailed(crossfadeMs)
            return
        }
        if (finished && bridge?.isWaveMode == true && !isPlayingUpNextTrack) {
            bridge.reportWaveTrackFinished(prevId)
        }
        playNextTrack(prevId, source = TrackPlaySource.PLAY, crossfadeMs = crossfadeMs)
    }

    private fun skipFailedUpNext(id: String) {
        if (upNextQueue.state.current?.inserted == true && upNextQueue.state.current?.track?.id == id) {
            upNextQueue.discardFailedCurrent()
            scope.launch { playNextTrack(id, TrackPlaySource.PLAY) }
        }
    }

    /**
     * Вторичный конструктор для 100% обратной совместимости с тестами и существующим кодом.
     */
    constructor(
        scope: CoroutineScope,
        repository: MusicRepository,
        getMusicStoragePath: () -> String,
        getSelectedQuality: () -> String,
        isRecordToDisk: () -> Boolean,
        onTrackSavedToDisk: (() -> Unit)? = null,
        isTrackDownloaded: (artist: String, title: String) -> Boolean = { _, _ -> false },
        getLoadedTracks: () -> List<FullTrackInfo>,
        getSearchTracks: () -> List<FullTrackInfo> = { emptyList() },
        onLoadMoreTracks: (suspend () -> Boolean)? = null,
        isWaveMode: () -> Boolean = { false },
        onPlayWaveByIndex: ((Int, TrackPlaySource) -> Unit)? = null,
        onPlayNextWave: (() -> Unit)? = null,
        onPlayPrevWave: (() -> Unit)? = null,
        onWaveTrackFinished: ((crossfadeMs: Long) -> Unit)? = null,
        onInitialWave: ((autoPlay: Boolean, source: TrackPlaySource) -> Unit)? = null,
        getWaveTracks: () -> List<FullTrackInfo> = { emptyList() },
        getWaveCurrentIndex: () -> Int = { 0 },
        getNextWaveTrack: (() -> FullTrackInfo?)? = null,
        onWaveTrackFinishedReported: ((trackId: String?) -> Unit)? = null,
        onError: (String) -> Unit = {}
    ) : this(
        scope = scope,
        repository = repository,
        localTrackResolver = LocalTrackResolver(getMusicStoragePath),
        queueSource = object : PlaybackQueueSource {
            override fun getLoadedTracks(): List<FullTrackInfo> = getLoadedTracks()
            override fun getSearchTracks(): List<FullTrackInfo> = getSearchTracks()
            override suspend fun loadMoreTracks(): Boolean = onLoadMoreTracks?.invoke() ?: false
        },
        queueManager = PlaybackQueueManager(),
        waveBridge = object : WavePlaybackBridge {
            override val isWaveMode: Boolean get() = isWaveMode()
            override val waveTracks: List<FullTrackInfo> get() = getWaveTracks()
            override val waveCurrentIndex: Int get() = getWaveCurrentIndex()
            override fun playWaveTrack(index: Int, source: TrackPlaySource, crossfadeMs: Long) {
                onPlayWaveByIndex?.invoke(index, source)
            }
            override fun playNextWaveTrack(crossfadeMs: Long, source: TrackPlaySource) { onPlayNextWave?.invoke() }
            override fun playPrevWaveTrack() { onPlayPrevWave?.invoke() }
            override fun onWaveTrackFinished(crossfadeMs: Long) { onWaveTrackFinished?.invoke(crossfadeMs) }
            override fun loadInitialWave(autoPlay: Boolean, source: TrackPlaySource) { onInitialWave?.invoke(autoPlay, source) }
            override fun resumeOrLoadWave(autoPlay: Boolean, source: TrackPlaySource) {
                if (autoPlay && waveTracks.isNotEmpty()) playWaveTrack(waveCurrentIndex, source)
                else onInitialWave?.invoke(autoPlay, source)
            }
            override fun getNextWaveTrackCandidate(): FullTrackInfo? = getNextWaveTrack?.invoke()
            override fun reportWaveTrackFinished(trackId: String?) { onWaveTrackFinishedReported?.invoke(trackId) }
        },
        getSelectedQuality = getSelectedQuality,
        isRecordToDisk = isRecordToDisk,
        onTrackSavedToDisk = onTrackSavedToDisk,
        onError = onError
    )

    companion object {
        const val PREV_RESTART_THRESHOLD_MS = 5000L // 5 секунд: если трек играет дольше, ⏮ начинает его сначала
        const val PREV_DOUBLE_CLICK_WINDOW_MS = 2000L // 2 секунды: окно для повторного нажатия ⏮ для перехода на предыдущий
    }

    val audioPlayer = AudioPlayer()
    val systemMediaControls = SystemMediaControls()
    var isTrackLiked: ((String?) -> Boolean)? = null
    internal var trackLoudnessStore: TrackLoudnessStore? = null

    var isPlaying by mutableStateOf(false)
        private set
    var isPaused by mutableStateOf(false)
        private set
    var trackId by mutableStateOf<String?>(null)
        private set
    var albumId by mutableStateOf<Long?>(null)
        private set
    var trackTitle by mutableStateOf("")
        private set
    var artistName by mutableStateOf("")
        private set
    var durationMs by mutableStateOf(0L)
        private set
    var positionMs by mutableStateOf(0L)
        private set
    var bitrateEstimated by mutableStateOf(false)
        private set
    var playbackSource by mutableStateOf<String?>(null)
        private set
    var bitrate by mutableStateOf<Int?>(null)
        private set
    var coverUri by mutableStateOf<String?>(null)
        private set
    private val androidPlayer = io.github.audiz.getPlatform().name.startsWith("Android")
    // Android controls STREAM_MUSIC. Never apply the old in-app attenuation on top of it.
    var volume by mutableStateOf(
        if (androidPlayer) 1f else loadAppConfig(AppConfigKeys.PLAYER_VOLUME)?.toFloatOrNull() ?: 1f
    )
        private set

    var crossfadeSeconds by mutableStateOf(
        loadAppConfig(AppConfigKeys.PLAYER_CROSSFADE_SECONDS)?.toIntOrNull() ?: if (androidPlayer) 0 else 3
    )

    var isYouTubeVolumeNormalizationEnabled by mutableStateOf(
        loadAppConfig(AppConfigKeys.PLAYER_YOUTUBE_VOLUME_NORMALIZATION)?.toBooleanStrictOrNull()
            ?: loadAppConfig(AppConfigKeys.PLAYER_VOLUME_NORMALIZATION)?.toBooleanStrictOrNull()
            ?: true
    )
        private set
    var isYandexVolumeNormalizationEnabled by mutableStateOf(
        loadAppConfig(AppConfigKeys.PLAYER_YANDEX_VOLUME_NORMALIZATION)?.toBooleanStrictOrNull() ?: false
    )
        private set
    var youtubeLoudnessOffsetDb by mutableStateOf(
        loadAppConfig(AppConfigKeys.PLAYER_YOUTUBE_LOUDNESS_OFFSET_DB)?.toFloatOrNull()
            ?.takeIf { it.isFinite() }
            ?.coerceIn(
                VolumeNormalization.MIN_LOUDNESS_OFFSET_DB.toFloat(),
                VolumeNormalization.MAX_LOUDNESS_OFFSET_DB.toFloat(),
            )
            ?: VolumeNormalization.DEFAULT_YOUTUBE_OFFSET_DB.toFloat()
    )
        private set
    var yandexLoudnessOffsetDb by mutableStateOf(
        loadAppConfig(AppConfigKeys.PLAYER_YANDEX_LOUDNESS_OFFSET_DB)?.toFloatOrNull()
            ?.takeIf { it.isFinite() }
            ?.coerceIn(
                VolumeNormalization.MIN_LOUDNESS_OFFSET_DB.toFloat(),
                VolumeNormalization.MAX_LOUDNESS_OFFSET_DB.toFloat(),
            )
            ?: VolumeNormalization.DEFAULT_YANDEX_OFFSET_DB.toFloat()
    )
        private set
    private val streamLoudnessDbCache = LinkedHashMap<String, Double>()
    private val streamDurationMsCache = LinkedHashMap<String, Long>()

    val isShuffleEnabled: Boolean get() = queueManager.isShuffleEnabled

    var isNextLoading by mutableStateOf(false)
        private set
    var isPrevLoading by mutableStateOf(false)
        private set
    var isPlayLoading by mutableStateOf(false)
        private set

    var currentPlayingFilePath: String? = null
        private set
    var currentPlayingSizeBytes: Long? = null
        private set
    var isCurrentTrackHQ: Boolean = false
        private set

    var plannedNextTrack: FullTrackInfo?
        get() = queueManager.plannedNextTrack
        set(value) { queueManager.plannedNextTrack = value }
    val preloadedAudio: PreloadedAudio? get() = preloader.preloadedAudio

    // ⏱ Запас на запуск следующего трека перед кроссфейдом по фактическим замерам
    private val transitionLead = TransitionLeadEstimator { currentTimeMillis() }

    private var progressJob: Job? = null
    private var playTrackJob: Job? = null
    @kotlin.concurrent.Volatile private var isSeeking: Boolean = false
    @kotlin.concurrent.Volatile private var hasTriggeredAutoAdvance: Boolean = false
    // ID трека, чей старт физически подтвердил плеер (onPlaybackStarted).
    // В переходном окне (trackId уже новый, а mediaPlayer ещё старый) позиция
    // и длительность принадлежат ПРЕДЫДУЩЕМУ треку: progress-poll обязан её
    // игнорировать, иначе чужая позиция сбрасывает флаг автоперехода и через
    // ~3 секунды попадает в near-end окно нового трека — срабатывает ВТОРОЙ
    // переход и ещё не заигравший трек пропускается.
    @kotlin.concurrent.Volatile private var playbackStartConfirmedTrackId: String? = null
    @kotlin.concurrent.Volatile private var lastSeekTimestamp: Long = 0L
    @kotlin.concurrent.Volatile private var lastPrevClickTimestamp: Long = 0L
    private var trackStartSystemTime: Long = 0L

    val playbackHistory: MutableList<String> get() = queueManager.playbackHistory
    val forwardHistory: MutableList<String> get() = queueManager.forwardHistory

    var wasInterruptedBySystem: Boolean = false
        private set

    init {
        audioPlayer.setVolume(volume)

        systemMediaControls.initialize(
            onPlay = ::play,
            onPause = ::pause,
            onTogglePlayPause = ::togglePlayPause,
            onNext = { playNextTrack() },
            onPrev = { playPrevTrack() },
            onSeek = { seekTo(it) }
        )

        audioPlayer.setOnCompletionListener {
            if (!hasTriggeredAutoAdvance) {
                handleTrackFinished(isNaturalCompletion = true)
            }
        }

        // 📻 Нативный аппаратный тайм-обсервер (надежно срабатывает в фоне / при выключенном экране на iOS)
        audioPlayer.setOnNearEndListener {
            val totalDur = if (durationMs > 0) durationMs else audioPlayer.getDurationMs()
            val effectiveCrossfadeMs = effectiveCrossfadeMs(totalDur)

            if (!hasTriggeredAutoAdvance && !isSeeking && isPlaying && !isPaused && totalDur > 6000L) {
                hasTriggeredAutoAdvance = true
                if (effectiveCrossfadeMs > 0L) {
                    transitionLead.onTransitionRequested(isNextTrackLocal(), isNextTrackPreloaded())
                }
                println("PlaybackManager: 📻 Аппаратный TimeObserver: автопереход к следующему треку (кроссфейд: ${effectiveCrossfadeMs}мс)")
                advanceAfterTrackEnd(crossfadeMs = effectiveCrossfadeMs)
            }
        }

        audioPlayer.setOnPlaybackStartedListener {
            // Контекст захватывается СИНХРОННО: к моменту исполнения корутины
            // trackId может уже указывать на другой трек.
            val startedId = trackId
            scope.launch {
                // Плеер реально переключился на новый трек: с этого момента
                // позиция принадлежит ему, а EOF предыдущего плеера глушится
                // нативно (attachCompletion: mediaPlayer === player). Флаг
                // автоперехода можно безопасно снять — именно ЗДЕСЬ, а не по
                // позиции: в переходном окне poll видит позицию старого трека
                // и снимал бы флаг задолго до реального старта нового.
                if (startedId != null && trackId == startedId) {
                    playbackStartConfirmedTrackId = startedId
                    if (awaitingStreamStart == startedId) {
                        awaitingStreamStart = null
                        schedulePreload()
                    }
                    hasTriggeredAutoAdvance = false

                    val isNewTrackStart = confirmedPlayTrackId != startedId
                    if (isNewTrackStart) {
                        if (confirmedPlayTrackId != null) {
                            flushPlaybackOutcome(completed = false)
                        }
                        val now = currentTimeMillis()
                        confirmedPlayTrackId = startedId
                        listenSave.start(startedId)
                        confirmedListenedMs = 0L
                        wavePreLockNotifiedTrackId = null
                        lastListenTickMs = now
                        confirmedPlayDurationMs = durationMs
                        onPlaybackConfirmed?.invoke(startedId)
                    } else {
                        lastListenTickMs = currentTimeMillis()
                        if (durationMs > confirmedPlayDurationMs) {
                            confirmedPlayDurationMs = durationMs
                        }
                    }
                }
                transitionLead.onPlaybackStarted()
                isNextLoading = false
                isPrevLoading = false
                isPlayLoading = false
                isPlaying = true
                isPaused = false
                releasePlaybackWakeLock()
                systemMediaControls.updatePlaybackState(true, false, positionMs)
                startProgressPolling()
            }
        }

        audioPlayer.setOnErrorListener { errorMsg ->
            val request = attempts.generation
            scope.launch { handlePlaybackError(errorMsg, request) }
        }

        audioPlayer.setOnInterruptionListener { shouldPause, canResume ->
            scope.launch {
                if (shouldPause) {
                    if (!canResume) wasInterruptedBySystem = false
                    if (isPlaying && !isPaused) {
                        positionMs = audioPlayer.getCurrentPositionMs()
                        audioPlayer.pause()
                        isPaused = true
                        wasInterruptedBySystem = canResume
                        systemMediaControls.updatePlaybackState(isPlaying = false, isPaused = true, positionMs)
                    }
                } else {
                    val shouldResume = wasInterruptedBySystem && isPaused && canResume
                    wasInterruptedBySystem = false
                    if (shouldResume) resumePausedPlayback()
                }
            }
        }

        try {
            LocalStreamProxy.start(
                repository = repository,
                getMusicStoragePath = localTrackResolver.getMusicStoragePath,
                isRecordToDisk = isRecordToDisk,
                onTrackSaved = { savedTrackId, filePath ->
                    if (trackId == savedTrackId) {
                        currentPlayingFilePath = filePath
                        currentPlayingSizeBytes = getFileSize(filePath).takeIf { it > 0 }
                    }
                    scope.launch {
                        val savedInfo = findTrackInfo(savedTrackId)
                        val savedArtist = savedInfo?.artists?.joinToString(", ") { it.name }.orEmpty()
                            .ifBlank { if (trackId == savedTrackId) artistName else "" }
                        val savedTitle = savedInfo?.title.orEmpty()
                            .ifBlank { if (trackId == savedTrackId) trackTitle else "" }
                        trackLoudnessStore?.recordSavedTrack(
                            filePath = filePath,
                            artist = savedArtist,
                            title = savedTitle,
                            loudnessDb = streamLoudnessDbCache[savedTrackId],
                            r128 = savedInfo?.originalLoudness(savedTrackId),
                        )
                    }
                    onTrackSavedToDisk?.invoke()
                },
                onStreamReadFailed = { failedTrackId ->
                    scope.launch { reportStreamReadFailure(failedTrackId) }
                },
                onStreamInitFailed = { failedTrackId, errorMessage ->
                    recordStreamInitFailure(failedTrackId, errorMessage)
                },
                onStreamMetaResolved = { resolvedTrackId, meta ->
                    handleStreamMetaResolved(resolvedTrackId, meta)
                }
            )
        } catch (e: Throwable) {
            println("PlaybackManager: Ошибка запуска LocalStreamProxy: ${e.message}")
        }

        io.github.audiz.FckOverridesPersistence.init()
        try {
            startCatalogServices(scope, repository)
        } catch (e: Exception) {
            io.github.audiz.util.AppLogger.w("PlaybackManager", "Не удалось запустить дополнительные источники")
        }

        repository.onPlaybackStreamMeta = { id, meta ->
            if (id == trackId) {
                currentPlayingSizeBytes = meta.totalSizeBytes.takeIf { it > 0L }
                bitrate = meta.bitrate?.takeIf { it > 0 }
                bitrateEstimated = false
                playbackSource = streamLabel(meta)
            }
        }
        io.github.audiz.FckOverridesPersistence.onSelection = selectionListener
    }

    private fun restartSelectedTrack(key: String, value: String?) {
        val current = trackId ?: return
        if (trackTitle.isBlank() || !YtmFallback.scopeAffects(key, current)) return
        preloader.clearAudio()
        // Selection has already changed. Time from the previous recording cannot count towards its replacement.
        listenSave.cancel()
        flushPlaybackOutcome(completed = false)
        streamLoudnessDbCache.remove(current)
        YtmFallback.invalidate(current, keepVideo = value)
        playTrack(
            targetTrackId = current,
            targetTrackTitle = trackTitle,
            targetArtistName = artistName,
            isManualSelection = false,
            source = TrackPlaySource.PLAY,
            queueSelection = true,
        )
    }

    /** Попытки повторного резолва подменённого трека (чтобы не зациклиться). */
    private val attempts = PlaybackAttempts()
    private val maxManualSourceRetries = 3
    private val maxAutoReresolveRetries = 2

    /**
     * Сбой воспроизведения трека, для которого работала подмена аудио.
     * Ручной выбор источника: НЕ играем цензурный оригинал и НЕ пропускаем трек —
     * сбрасываем кэш и перезапрашиваем выбранный источник (ссылки googlevideo
     * протухают ~через 6 часов, поэтому нужен свежий резолв). После нескольких
     * неудач — стоп с сообщением, но всё равно без оригинала и без пропуска.
     * Автоподмена: сначала свежий резолв, затем (как раньше) один раз оригинал.
     * true = ситуация обработана (пропуск не нужен).
     */
    private fun retryOriginalInsteadOfSkip(
        id: String,
        title: String,
        resumePositionOverrideMs: Long? = null,
    ): Boolean {
        // Треки из каталогов Deezer (dz:) и YouTube Music (ytm:) в Яндексе не
        // существуют: для них нет оригинала и перескакивать нельзя — ведём
        // себя как с ручным источником.
        val isDeezer = runCatching {
            io.github.audiz.fckcensor.DeezerClient.isDeezerTrackId(id)
        }.getOrDefault(false)
        val isYtm = runCatching {
            io.github.audiz.fckcensor.YtmCatalog.isYtmTrackId(id)
        }.getOrDefault(false)
        if (SoundCloud.selected(id) != null) return false
        val isForeignCatalog = isDeezer || isYtm
        val replaced = isForeignCatalog || runCatching {
            YtmFallback.isReplaced(id) ||
                io.github.audiz.fckcensor.FckCensorSpoofer.hasReplacement(id)
        }.getOrDefault(false)
        if (!replaced) return false
        if (title.isBlank()) return false

        val manual = isForeignCatalog || runCatching {
            YtmFallback.hasManualUncensorOverride(id)
        }.getOrDefault(false)
        val youtubeStream = androidPlayer && YtmFallback.isYoutubeAudio(id)
        val maxAttempts = if (youtubeStream) 1 else if (manual) maxManualSourceRetries else maxAutoReresolveRetries

        if (attempts.retry(maxAttempts)) {
            val resumePositionMs = (resumePositionOverrideMs ?: positionMs).coerceAtLeast(0L)
            // A renewed stream in another format is valid after a reopen. Preserve it for this retry.
            if (!youtubeStream) YtmFallback.invalidate(id)
            playTrack(
                targetTrackId = id,
                targetTrackTitle = title,
                targetArtistName = artistName,
                isManualSelection = false,
                source = TrackPlaySource.PLAY,
                queueSelection = true,
                resumePositionMs = resumePositionMs,
                retryingSource = true,
            )
            return true
        }

        if (manual) {
            // Ручной источник или заведомо цензурный трек: НЕ играем оригинал
            // (это цензура) и НЕ перескакиваем на следующий трек — только
            // сообщение об ошибке.
            onError("Выбранная версия недоступна. Попробуйте позже или выберите другую.")
            return true
        }

        // A missing community recording may fall back to Yandex. A manual selection never changes.
        YtmFallback.bypassOnce(id)
        io.github.audiz.fckcensor.FckCensorSpoofer.bypassOnce(id)
        YtmFallback.invalidate(id)
        playTrack(
            targetTrackId = id,
            targetTrackTitle = title,
            targetArtistName = artistName,
            isManualSelection = false,
            source = TrackPlaySource.PLAY,
            queueSelection = true,
        )
        return true
    }

    private fun resetStreamWarnings() {
        awaitingStreamStart = null
        lastStreamInitFailure = null
        lastStreamWarningTrackId = null
        lastStreamWarningAt = null
    }

    internal fun recordStreamInitFailure(failedTrackId: String, errorMessage: String?) {
        if (failedTrackId != trackId || currentPlayingFilePath != null) return
        lastStreamInitFailure = StreamInitFailure(
            trackId = failedTrackId,
            errorMessage = errorMessage,
            recordedAt = TimeSource.Monotonic.markNow(),
        )
    }

    internal fun hasLocalFile(track: FullTrackInfo): Boolean {
        if (track.id.startsWith("local:")) return true
        val artist = track.artists.joinToString { it.name }.trim()
        val title = track.title.trim()
        return localTrackResolver.findLocalTrackFile(track.id, artist, title, getSelectedQuality()) != null
    }

    private fun reportStreamReadFailure(failedTrackId: String) {
        if (failedTrackId != trackId || currentPlayingFilePath != null || (!isPlaying && !isPlayLoading)) return
        if (failedTrackId == lastStreamWarningTrackId && lastStreamWarningAt?.elapsedNow()?.let { it < 15.seconds } == true) return

        lastStreamWarningTrackId = failedTrackId
        lastStreamWarningAt = TimeSource.Monotonic.markNow()
        streamReadFailureEvents.trySend(failedTrackId)
    }

    fun changeVolume(newVolume: Float) {
        if (androidPlayer) return
        volume = newVolume
        audioPlayer.setVolume(newVolume)
        saveAppConfig(AppConfigKeys.PLAYER_VOLUME, newVolume.toString())
    }

    fun changeCrossfade(seconds: Int) {
        val clamped = seconds.coerceIn(0, 12)
        crossfadeSeconds = clamped
        saveAppConfig(AppConfigKeys.PLAYER_CROSSFADE_SECONDS, clamped.toString())
    }

    fun toggleYouTubeVolumeNormalization(enabled: Boolean) {
        isYouTubeVolumeNormalizationEnabled = enabled
        saveAppConfig(AppConfigKeys.PLAYER_YOUTUBE_VOLUME_NORMALIZATION, enabled.toString())
        reapplyCurrentTrackNormalization()
    }

    fun toggleYandexVolumeNormalization(enabled: Boolean) {
        isYandexVolumeNormalizationEnabled = enabled
        saveAppConfig(AppConfigKeys.PLAYER_YANDEX_VOLUME_NORMALIZATION, enabled.toString())
        reapplyCurrentTrackNormalization()
    }

    fun updateYouTubeLoudnessOffsetDb(offsetDb: Float) {
        val rounded = sanitizeLoudnessOffsetDb(offsetDb)
        youtubeLoudnessOffsetDb = rounded
        saveAppConfig(AppConfigKeys.PLAYER_YOUTUBE_LOUDNESS_OFFSET_DB, rounded.toString())
        if (isYouTubeVolumeNormalizationEnabled) {
            reapplyCurrentTrackNormalization()
        }
    }

    fun updateYandexLoudnessOffsetDb(offsetDb: Float) {
        val rounded = sanitizeLoudnessOffsetDb(offsetDb)
        yandexLoudnessOffsetDb = rounded
        saveAppConfig(AppConfigKeys.PLAYER_YANDEX_LOUDNESS_OFFSET_DB, rounded.toString())
        if (isYandexVolumeNormalizationEnabled) {
            reapplyCurrentTrackNormalization()
        }
    }

    private fun sanitizeLoudnessOffsetDb(offsetDb: Float): Float {
        val clamped = offsetDb.coerceIn(
            VolumeNormalization.MIN_LOUDNESS_OFFSET_DB.toFloat(),
            VolumeNormalization.MAX_LOUDNESS_OFFSET_DB.toFloat(),
        )
        return kotlin.math.round(clamped * 2f) / 2f
    }

    private fun reapplyCurrentTrackNormalization() {
        val currentId = trackId
        if (currentId != null) {
            applyTrackNormalizationGain(currentId)
        } else {
            audioPlayer.setTrackGain(VolumeNormalization.NEUTRAL_GAIN, resetAll = true)
        }
    }

    private fun rememberLoudnessDb(targetTrackId: String, loudnessDb: Double?) {
        if (loudnessDb == null || !loudnessDb.isFinite()) return
        if (streamLoudnessDbCache.size >= 128 && targetTrackId !in streamLoudnessDbCache) {
            val oldest = streamLoudnessDbCache.keys.firstOrNull()
            if (oldest != null) streamLoudnessDbCache.remove(oldest)
        }
        streamLoudnessDbCache[targetTrackId] = loudnessDb
    }

    private fun rememberDurationMs(targetTrackId: String, durationMs: Long?) {
        if (durationMs == null || durationMs <= 0L) return
        val key = downloadKey(targetTrackId) ?: return
        if (streamDurationMsCache.size >= 128 && key !in streamDurationMsCache) {
            val oldest = streamDurationMsCache.keys.firstOrNull()
            if (oldest != null) streamDurationMsCache.remove(oldest)
        }
        streamDurationMsCache[key] = durationMs
    }

    internal fun resolveKnownDurationMs(vararg trackIds: String): Long {
        for (id in trackIds) {
            streamDurationMsCache[downloadKey(id)]?.takeIf { it > 0L }?.let { return it }
            findTrackInfo(id)?.durationMs?.takeIf { it > 0L }?.let { return it }
        }
        return 0L
    }

    internal fun handleStreamMetaResolved(resolvedTrackId: String, meta: io.github.audiz.models.TrackStreamMeta) {
        val selection = downloadKey(resolvedTrackId)
        val loudnessDb = meta.loudnessDb
        val metaDurationMs = meta.durationMs?.takeIf { it > 0L }
        if ((loudnessDb != null && loudnessDb.isFinite()) || metaDurationMs != null) {
            scope.launch {
                if (selection != downloadKey(resolvedTrackId)) return@launch
                streamLoudnessDbCache.remove(resolvedTrackId)
                if (loudnessDb != null && loudnessDb.isFinite()) {
                    rememberLoudnessDb(resolvedTrackId, loudnessDb)
                    if (trackId == resolvedTrackId && currentPlayingFilePath == null) {
                        applyTrackNormalizationGain(resolvedTrackId, loudnessDb)
                    }
                }
                if (metaDurationMs != null) {
                    rememberDurationMs(resolvedTrackId, metaDurationMs)
                    if (trackId == resolvedTrackId && currentPlayingFilePath == null) {
                        if (durationMs != metaDurationMs) {
                            durationMs = metaDurationMs
                            if (confirmedPlayTrackId == resolvedTrackId) {
                                confirmedPlayDurationMs = metaDurationMs
                            }
                            findTrackInfo(resolvedTrackId)?.copy(durationMs = metaDurationMs)
                                ?.let { onTrackMetadataChanged?.invoke(it) }
                            systemMediaControls.updateMetadata(
                                title = trackTitle,
                                artist = artistName,
                                album = "",
                                durationMs = durationMs,
                                trackId = trackId,
                                coverUri = coverUri,
                                isLiked = isTrackLiked?.invoke(trackId) == true
                            )
                        }
                    }
                }
            }
        }
    }

    private fun applyTrackNormalizationGain(targetTrackId: String, loudnessDbOverride: Double? = null) {
        if (!isYouTubeVolumeNormalizationEnabled && !isYandexVolumeNormalizationEnabled) {
            audioPlayer.setTrackGain(VolumeNormalization.NEUTRAL_GAIN, resetAll = true)
            return
        }
        val filePath = currentPlayingFilePath?.takeIf { trackId == targetTrackId }
            ?: targetTrackId.removePrefix("local:").takeIf { targetTrackId.startsWith("local:") }
        val loudnessDb = loudnessDbOverride ?: if (filePath != null) {
            // Different masters often share artist and title.
            trackLoudnessStore?.findLoudnessDb(filePath)
        } else streamLoudnessDbCache[targetTrackId]
        val isYoutube = YtmFallback.isYoutubeAudio(targetTrackId) || loudnessDb != null ||
            filePath?.replace('\\', '/')?.contains("/YouTube/", ignoreCase = true) == true
        val isYandex = targetTrackId.substringBefore(':').toLongOrNull() != null ||
            filePath?.replace('\\', '/')?.contains("/Yandex/", ignoreCase = true) == true ||
            findTrackInfo(targetTrackId)?.originalLoudness(targetTrackId) != null
        audioPlayer.setTrackGain(VolumeNormalization.resolveTrackGain(
            youtubeEnabled = isYouTubeVolumeNormalizationEnabled,
            yandexEnabled = isYandex && isYandexVolumeNormalizationEnabled,
            loudnessDb = loudnessDb,
            r128 = findTrackInfo(targetTrackId)?.originalLoudness(targetTrackId),
            youtubeOffsetDb = youtubeLoudnessOffsetDb.toDouble(),
            yandexOffsetDb = yandexLoudnessOffsetDb.toDouble(),
            isYouTubeTrack = isYoutube,
        ))
    }

    private inline fun startPlayerWithNormalization(
        targetTrackId: String,
        crossfadeMs: Long,
        loudnessDbOverride: Double? = null,
        start: () -> Unit,
    ) {
        rememberLoudnessDb(targetTrackId, loudnessDbOverride)
        if (androidPlayer || crossfadeMs > 0L) {
            start()
            applyTrackNormalizationGain(targetTrackId, loudnessDbOverride)
        } else {
            applyTrackNormalizationGain(targetTrackId, loudnessDbOverride)
            start()
        }
    }

    fun toggleShuffle() {
        queueManager.toggleShuffle()
        upNextQueue.captureShuffleCycle(queueManager.playedInCycleTrackIds)
        preloader.cancel()
        preloader.clearAudio()
        queueManager.plannedNextTrack = null
        queueManager.plannedNextTrack = calculateNextTrackCandidate()
        schedulePreload()
    }

    fun setLoadingFlags(next: Boolean, prev: Boolean, play: Boolean) {
        isNextLoading = next
        isPrevLoading = prev
        isPlayLoading = play
    }

    internal fun setLoadingFor(source: TrackPlaySource) = setLoadingFlags(
        next = source == TrackPlaySource.NEXT,
        prev = source == TrackPlaySource.PREV,
        play = source == TrackPlaySource.PLAY,
    )

    fun resetLoadingFlags() {
        isNextLoading = false
        isPrevLoading = false
        isPlayLoading = false
    }

    fun updateCurrentPlayingFilePath(path: String?) {
        currentPlayingFilePath = path
    }

    fun stopPlayback() {
        attempts.begin()
        wasInterruptedBySystem = false
        hasTriggeredAutoAdvance = false
        playbackStartConfirmedTrackId = null
        lastPrevClickTimestamp = 0L
        flushPlaybackOutcome(completed = false)
        playTrackJob?.cancel()
        playTrackJob = null
        resetStreamWarnings()
        isNextLoading = false
        isPrevLoading = false
        isPlayLoading = false
        progressJob?.cancel()
        audioPlayer.stop()
        releasePlaybackWakeLock()
        isPlaying = false
        isPaused = false
        trackId = null
        albumId = null
        positionMs = 0L
        durationMs = 0L
        trackTitle = ""
        artistName = ""
        coverUri = null
        bitrate = null
        bitrateEstimated = false
        playbackSource = null
        currentPlayingFilePath = null
        currentPlayingSizeBytes = null
        isCurrentTrackHQ = false
        preloader.reset()
        queueManager.clearAll()
        systemMediaControls.clear()
    }

    fun seekTo(position: Long) {
        val safePos = position.coerceAtLeast(0L)
        lastSeekTimestamp = currentTimeMillis()
        isSeeking = true
        hasTriggeredAutoAdvance = false
        try {
            io.github.audiz.dsp.AudioVisualizer.resetTrackAudibility()
        } catch (_: Throwable) {}
        try {
            audioPlayer.seekTo(safePos)
            positionMs = safePos
            systemMediaControls.updatePlaybackState(isPlaying, isPaused, safePos)
        } catch (t: Throwable) {
            println("PlaybackManager: Ошибка seekTo: ${t.message}")
        } finally {
            scope.launch {
                delay(700)
                if (currentTimeMillis() - lastSeekTimestamp >= 600) {
                    isSeeking = false
                }
            }
        }
    }

    fun togglePlayPause() {
        // Флаги могут расходиться с железом (рассинхрон стейта): если плеер
        // реально звучит — «переключить» всегда означает «пауза».
        if ((isPlaying && !isPaused) || (!isPaused && audioPlayer.isPlaying())) pause() else play()
    }

    internal fun pause() {
        wasInterruptedBySystem = false
        if (!isPlaying || isPaused) {
            // Защита от рассинхрона: флаги говорят «не играет», а железный
            // плеер звучит. Ставим паузу по факту звука и чиним флаги.
            if (!isPaused && audioPlayer.isPlaying()) {
                positionMs = audioPlayer.getCurrentPositionMs()
                audioPlayer.pause()
                isPlaying = true
                isPaused = true
                systemMediaControls.updatePlaybackState(false, true, positionMs)
            }
            return
        }
        positionMs = audioPlayer.getCurrentPositionMs()
        audioPlayer.pause()
        isPaused = true
        systemMediaControls.updatePlaybackState(false, true, positionMs)
    }

    internal fun play() {
        wasInterruptedBySystem = false
        if (isPlaying && !isPaused) return
        if (isPaused) {
            resumePausedPlayback()
            return
        }
        if (isPlayLoading || isNextLoading || isPrevLoading) return
        if (trackId == null) {
            if (upNextQueue.state.pending.isNotEmpty()) {
                playNextTrack(source = TrackPlaySource.PLAY)
                return
            }
            waveBridge?.resumeOrLoadWave(true, TrackPlaySource.PLAY)
        } else if (waveBridge?.isWaveMode == true && upNextQueue.state.current?.inserted != true &&
            waveBridge.waveTracks.getOrNull(waveBridge.waveCurrentIndex)?.id == trackId) {
            waveBridge.playWaveTrack(waveBridge.waveCurrentIndex, TrackPlaySource.PLAY)
        } else {
            isPlayLoading = true
            playTrack(
                targetTrackId = trackId!!,
                targetTrackTitle = trackTitle,
                targetArtistName = artistName,
                targetAlbumId = albumId,
                isManualSelection = false,
                source = TrackPlaySource.PLAY,
                queueSelection = upNextQueue.state.current?.inserted == true
            )
        }
    }

    private fun resumePausedPlayback() {
        if (!audioPlayer.resume()) return
        isPaused = false
        systemMediaControls.updatePlaybackState(true, false, positionMs)
        startProgressPolling()
    }

    /**
     * 🎵 Установить начальный трек (для восстановления сессии при рестарте).
     * Выставляет метаданные трека в плеере в состоянии готовности к запуску.
     */
    fun setInitialTrack(initial: FullTrackInfo) {
        // Гонка восстановления сессии: восстановленный список (restoreTrackId)
        // грузится фоном и может завершиться ПОСЛЕ того, как пользователь уже
        // запустил другой трек. Затирать состояние плеера в этом случае
        // нельзя: аудио продолжало играть, мини-плеер показывал чужой трек
        // «на паузе», а пауза из шторки была мертва (guard isPlaying ниже).
        if (isPlaying || isPaused || isPlayLoading || isNextLoading || isPrevLoading ||
            playTrackJob?.isActive == true
        ) return
        attempts.begin()
        resetStreamWarnings()
        val track = if (restoringUpNext) upNextQueue.state.current?.track ?: initial else initial
        if (!restoringUpNext) upNextQueue.restoreOriginalTrack(initial)
        trackId = track.id
        trackTitle = track.title
        artistName = track.artists.joinToString { it.name }.ifBlank { "Unknown Artist" }
        albumId = track.albums.firstOrNull()?.id
        durationMs = track.durationMs
        positionMs = 0L
        coverUri = track.coverUri
        isPlaying = false
        isPaused = false
    }

    internal fun refreshRestoredTrackMetadata(track: FullTrackInfo) {
        if (trackId != track.id) return
        // FckCensor: регистрируем контекст восстановленного трека для YTM-фолбэка
        try { YtmFallback.registerTrack(track.id, track) } catch (_: Exception) {}
        upNextQueue.restoreOriginalTrack(track)
        if (track.durationMs > 0L) durationMs = track.durationMs
        if (track.title.isNotBlank()) trackTitle = track.title
        if (track.artists.isNotEmpty()) artistName = track.artists.joinToString { it.name }
        albumId = track.albums.firstOrNull()?.id ?: albumId
        coverUri = track.coverUri ?: coverUri
        onTrackMetadataChanged?.invoke(track)
        if (isPlaying || isPaused) {
            systemMediaControls.updateMetadata(trackTitle, artistName, "", durationMs, trackId, coverUri,
                isLiked = isTrackLiked?.invoke(trackId) == true)
        }
    }

    fun sanitizeKeepSpaces(input: String): String = LocalTrackResolver.sanitizeKeepSpaces(input)

    /** Трек, запущенный вне списка (например, с главной): хранит метаданные для плеера. */
    var standaloneTrack: FullTrackInfo? = null

    fun findTrackInfo(targetTrackId: String): FullTrackInfo? {
        val cleanTarget = targetTrackId.removePrefix("local:")
        fun matches(it: FullTrackInfo): Boolean {
            return it.id == targetTrackId || it.realId == targetTrackId ||
                   it.id.removePrefix("local:") == cleanTarget ||
                   it.realId?.removePrefix("local:") == cleanTarget
        }
        return upNextQueue.findTrack(targetTrackId)
            ?: queueSource.getLoadedTracks().firstOrNull(::matches)
            ?: waveBridge?.waveTracks?.firstOrNull(::matches)
            ?: queueSource.getSearchTracks().firstOrNull(::matches)
            ?: standaloneTrack?.takeIf(::matches)
    }

    private suspend fun streamAddress(id: String, quality: String, title: String, artist: String,
                                      standard: Boolean = false): String {
        val cloudId = SoundCloud.selected(id)
            ?: return LocalStreamProxy.getStreamUrl(id, quality, title, artist)
        val stream = SoundCloud.backend.stream(cloudId, standard)
        check(SoundCloud.selected(id) == cloudId) { "Версия записи изменилась" }
        bitrate = stream.format.kbps
        bitrateEstimated = false
        isCurrentTrackHQ = stream.format.high
        durationMs = stream.durationMs
        playbackSource = "SoundCloud · " + stream.format.codec + if (stream.format.high) " HQ" else ""
        // Only a URL signed by SoundCloud goes to Media3. Never log the query string.
        return (if (stream.hls) "hls+" else "sc+") + stream.url
    }

    fun playTrack(
        targetTrackId: String,
        targetTrackTitle: String,
        targetArtistName: String,
        targetAlbumId: Long? = null,
        targetCoverUri: String? = null,
        isManualSelection: Boolean = true,
        isWave: Boolean = false,
        source: TrackPlaySource = TrackPlaySource.PLAY,
        crossfadeMs: Long = 0L,
        queueSelection: Boolean = false,
        resumePositionMs: Long = 0L,
        retryingSource: Boolean = false,
    ) {
        attempts.begin(retryingSource)
        if (confirmedPlayTrackId != null && (confirmedPlayTrackId != targetTrackId || isManualSelection)) {
            flushPlaybackOutcome(completed = false)
        }
        // FckCensor: регистрируем контекст для YTM-фолбэка
        try { YtmFallback.registerTrack(targetTrackId, findTrackInfo(targetTrackId)) } catch (_: Exception) {}
        // С этого момента и до onPlaybackStarted плеер может ещё играть
        // предыдущий трек — подтверждение старта сбрасываем.
        playbackStartConfirmedTrackId = null
        if (isManualSelection) {
            clearUpNextForSelection()
        }
        restoringUpNext = false
        if (!isManualSelection && !queueSelection) {
            val info = findTrackInfo(targetTrackId) ?: FullTrackInfo(id = targetTrackId, title = targetTrackTitle)
            upNextQueue.normalTrackSelected(info)
        }
        if (crossfadeMs <= 0L) {
            // Сброс флага автоперехода — только при ручном выборе трека.
            // При автоматическом переходе флаг обязан оставаться взведённым,
            // пока новый трек уверенно не заиграет (его снимает progress-poll
            // после >2.5 сек воспроизведения): иначе поздний EOF предыдущего
            // трека или повторный near-end триггер успевают выполнить ЛИШНИЙ
            // переход вперёд — в списке пропускаются треки.
            if (isManualSelection) hasTriggeredAutoAdvance = false
            transitionLead.cancel()
        }
        isFallbackDownloading = false
        hasAttemptedLqFallback = false
        wasInterruptedBySystem = false
        progressJob?.cancel()
        val effectiveCrossfade = if (crossfadeMs > 0L) {
            crossfadeMs
        } else {
            0L
        }
        lastPrevClickTimestamp = 0L
        val cleanArtist = targetArtistName.trim()
        val cleanTitle = targetTrackTitle.trim()
        val targetInfo = findTrackInfo(targetTrackId)
        val resolvedAlbumId = targetAlbumId ?: targetInfo?.albums?.firstOrNull()?.id
        val knownDuration = resolveKnownDurationMs(targetTrackId)
        val requestedCover = targetCoverUri ?: targetInfo?.coverUri
        if (isManualSelection) {
            val currentId = trackId
            if (currentId != null && currentId != targetTrackId) {
                queueManager.recordPlayed(currentId)
                queueManager.clearForwardHistory()
            }
        }
        // Обновляем отображаемый трек сразу, чтобы быстрые свайпы и клики планировались уже от него, не дожидаясь IO.
        trackId = targetTrackId
        coverUri = requestedCover
        albumId = resolvedAlbumId
        trackTitle = cleanTitle
        artistName = cleanArtist
        positionMs = 0L
        durationMs = knownDuration
        currentPlayingFilePath = null
        currentPlayingSizeBytes = null
        playbackSource = null
        bitrate = null
        bitrateEstimated = false

        playTrackJob?.cancel()
        resetStreamWarnings()
        preloader.cancel()
        io.github.audiz.dsp.AudioVisualizer.resetTrackAudibility()
        preloader.keepOnlyFor(targetTrackId)
        setLoadingFor(source)

        var thisJob: Job? = null
        thisJob = scope.launch {
            val selectedQuality = getSelectedQuality()
            var isStreamingStarted = false
            try {
                val preloaded = preloadedAudio
                val existingFilePath = withContext(DispatcherIO) {
                    preloaded?.filePath?.takeIf {
                        preloaded.trackId == targetTrackId && preloaded.quality == selectedQuality && localFileExists(it)
                    } ?: localTrackResolver.findLocalTrackFile(targetTrackId, cleanArtist, cleanTitle, selectedQuality, findTrackInfo(targetTrackId)?.version)
                }

                if (existingFilePath != null) {
                    println("▶️ Играем с диска: $existingFilePath")
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                    trackId = targetTrackId
                    coverUri = requestedCover
                    albumId = resolvedAlbumId
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    currentPlayingFilePath = existingFilePath
                    playbackSource = "На диске"
                    currentPlayingSizeBytes = withContext(DispatcherIO) { getFileSize(existingFilePath).takeIf { it > 0 } }
                    isCurrentTrackHQ = selectedQuality == "2" &&
                        (existingFilePath.endsWith(".flac", true) || existingFilePath.contains("/HQ/", true))
                    val knownDuration = resolveKnownDurationMs(targetTrackId)
                    positionMs = resumePositionMs.coerceAtLeast(0L)
                    durationMs = knownDuration
                    startPlayerWithNormalization(targetTrackId, effectiveCrossfade) {
                        audioPlayer.playFromFile(existingFilePath, effectiveCrossfade)
                    }
                    if (durationMs <= 0L) {
                        val playerDur = audioPlayer.getDurationMs()
                        if (playerDur > 0L) {
                            durationMs = playerDur
                        } else {
                            try {
                                val localInfo = withContext(DispatcherIO) {
                                    io.github.audiz.getTracksFromLocalPaths(listOf(existingFilePath)).firstOrNull()
                                }
                                if (localInfo != null && localInfo.durationMs > 0L) {
                                    durationMs = localInfo.durationMs
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {}
                        }
                    }
                    isPlaying = true
                    isPaused = false
                    releasePlaybackWakeLock()
                    systemMediaControls.updateMetadata(
                        cleanTitle,
                        cleanArtist,
                        "",
                        durationMs,
                        targetTrackId,
                        coverUri,
                        isLiked = isTrackLiked?.invoke(targetTrackId) == true
                    )
                    systemMediaControls.updatePlaybackState(true, false, 0L)
                    onTrackStarted?.invoke(targetTrackId, cleanTitle, cleanArtist, coverUri, isWave, source)
                    preloader.clearAudio()
                    if (resumePositionMs > 0L) seekTo(resumePositionMs)
                    startProgressPolling()
                    planNextAndPreload()
                    return@launch
                }

                // 2. Если трек локальный, но файла нет — не запрашиваем сеть
                if (targetTrackId.startsWith("local:")) {
                    onError("Локальный файл не найден на диске: ${targetTrackId.removePrefix("local:")}")
                    skipFailedUpNext(targetTrackId)
                    releasePlaybackWakeLock()
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                    return@launch
                }

                val isPreloadedInMemory = preloaded?.trackId == targetTrackId && preloaded.quality == selectedQuality && preloaded.audioData != null

                if (!isPreloadedInMemory && LocalStreamProxy.isRunning()) {
                    trackId = targetTrackId
                    coverUri = requestedCover
                    albumId = resolvedAlbumId
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    val knownDuration = resolveKnownDurationMs(targetTrackId)
                    positionMs = resumePositionMs.coerceAtLeast(0L)
                    durationMs = knownDuration
                    isCurrentTrackHQ = (selectedQuality == "2")
                    currentPlayingFilePath = null
                    currentPlayingSizeBytes = null

                    val streamUrl = streamAddress(targetTrackId, selectedQuality, cleanTitle, cleanArtist)
                    isStreamingStarted = true
                    deferPreloadUntilStreamStarts(targetTrackId)
                    startPlayerWithNormalization(targetTrackId, effectiveCrossfade) {
                        audioPlayer.playFromUrl(streamUrl, effectiveCrossfade)
                    }

                    isPlaying = true
                    isPaused = false
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                    releasePlaybackWakeLock()
                    systemMediaControls.updateMetadata(
                        cleanTitle,
                        cleanArtist,
                        "",
                        durationMs,
                        targetTrackId,
                        coverUri,
                        isLiked = isTrackLiked?.invoke(targetTrackId) == true
                    )
                    systemMediaControls.updatePlaybackState(true, false, 0L)
                    onTrackStarted?.invoke(targetTrackId, cleanTitle, cleanArtist, coverUri, isWave, source)
                    if (resumePositionMs > 0L) seekTo(resumePositionMs)
                    startProgressPolling()
                    return@launch
                }

                val download = preparePlaybackDownload(
                    targetTrackId, cleanTitle, cleanArtist, selectedQuality,
                    if (isPreloadedInMemory) preloaded.audioData else null,
                )
                preloader.clearAudio()

                trackId = targetTrackId
                coverUri = requestedCover
                albumId = resolvedAlbumId
                trackTitle = cleanTitle
                artistName = cleanArtist
                playDownloaded(download, cleanTitle, cleanArtist, resumePositionMs, effectiveCrossfade)

                isPlaying = true
                isPaused = false
                isNextLoading = false
                isPrevLoading = false
                isPlayLoading = false
                releasePlaybackWakeLock()
                systemMediaControls.updateMetadata(
                    cleanTitle,
                    cleanArtist,
                    "",
                    durationMs,
                    targetTrackId,
                    coverUri,
                    isLiked = isTrackLiked?.invoke(targetTrackId) == true
                )
                systemMediaControls.updatePlaybackState(true, false, 0L)
                onTrackStarted?.invoke(targetTrackId, cleanTitle, cleanArtist, coverUri, isWave, source)
                if (resumePositionMs > 0L) seekTo(resumePositionMs)
                startProgressPolling()
                planNextAndPreload()

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                releasePlaybackWakeLock()
                isNextLoading = false
                isPrevLoading = false
                isPlayLoading = false
                val errorMsg = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "Неизвестная ошибка"
                io.github.audiz.util.AppLogger.e("PlaybackManager", "Ошибка воспроизведения '$cleanTitle': $errorMsg", e)
                onError(if (looksLikeNetworkError(e)) NETWORK_ERROR_MESSAGE else "Ошибка воспроизведения: $errorMsg")
                if (retryOriginalInsteadOfSkip(targetTrackId, cleanTitle)) return@launch
                skipFailedUpNext(targetTrackId)
            } finally {
                if (!isStreamingStarted) {
                    val currentJob = coroutineContext[Job]
                    if (currentJob == null || !currentJob.isCancelled || playTrackJob === currentJob || playTrackJob === thisJob) {
                        isNextLoading = false
                        isPrevLoading = false
                        isPlayLoading = false
                    }
                }
            }
        }
        playTrackJob = thisJob
    }

    fun playTrackForceLQ(
        targetTrackId: String,
        targetTrackTitle: String,
        targetArtistName: String,
        source: TrackPlaySource = TrackPlaySource.PLAY
    ) {
        attempts.begin(retry = true)
        wasInterruptedBySystem = false
        playbackStartConfirmedTrackId = null
        playTrackJob?.cancel()
        resetStreamWarnings()
        setLoadingFor(source)
        var thisJob: Job? = null
        thisJob = scope.launch {
            val cleanArtist = targetArtistName.trim()
            val cleanTitle = targetTrackTitle.trim()
            try {
                val existingFilePath = localTrackResolver.findLocalTrackFile(
                    trackId = targetTrackId,
                    artist = cleanArtist,
                    title = cleanTitle,
                    selectedQuality = "1",
                    version = findTrackInfo(targetTrackId)?.version,
                )
                val info = findTrackInfo(targetTrackId)
                val knownDuration = resolveKnownDurationMs(targetTrackId)
                val requestedCover = info?.coverUri ?: coverUri.takeIf { trackId == targetTrackId }

                if (existingFilePath != null) {
                    println("▶️ Играем LQ с диска: $existingFilePath")
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                    trackId = targetTrackId
                    coverUri = requestedCover
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    currentPlayingFilePath = existingFilePath
                    positionMs = 0L
                    durationMs = knownDuration
                    currentPlayingSizeBytes = getFileSize(existingFilePath).takeIf { it > 0 }
                    bitrate = null
                    bitrateEstimated = false
                    playbackSource = "На диске"
                    startPlayerWithNormalization(targetTrackId, 0L) {
                        audioPlayer.playFromFile(existingFilePath)
                    }
                    isPlaying = true
                    isPaused = false
                    releasePlaybackWakeLock()
                    startProgressPolling()
                    planNextAndPreload()
                    return@launch
                }

                if (LocalStreamProxy.isRunning()) {
                    trackId = targetTrackId
                    coverUri = requestedCover
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    positionMs = 0L
                    durationMs = knownDuration
                    bitrate = null
                    bitrateEstimated = false
                    playbackSource = null
                    isCurrentTrackHQ = false
                    currentPlayingFilePath = null
                    currentPlayingSizeBytes = null

                    val streamUrl = streamAddress(targetTrackId, "1", cleanTitle, cleanArtist, standard = true)
                    deferPreloadUntilStreamStarts(targetTrackId)
                    startPlayerWithNormalization(targetTrackId, 0L) {
                        audioPlayer.playFromUrl(streamUrl)
                    }

                    val resolvedCoverUri = findTrackInfo(targetTrackId)?.coverUri ?: requestedCover
                    coverUri = resolvedCoverUri
                    val isWave = waveBridge?.isWaveMode == true

                    isPlaying = true
                    isPaused = false
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                    releasePlaybackWakeLock()
                    systemMediaControls.updateMetadata(
                        cleanTitle,
                        cleanArtist,
                        "",
                        durationMs,
                        targetTrackId,
                        resolvedCoverUri,
                        isLiked = isTrackLiked?.invoke(targetTrackId) == true
                    )
                    systemMediaControls.updatePlaybackState(true, false, 0L)
                    onTrackStarted?.invoke(targetTrackId, cleanTitle, cleanArtist, resolvedCoverUri, isWave, source)
                    startProgressPolling()
                    return@launch
                }

                println("📥 Скачиваем LQ трек...")
                val download = preparePlaybackDownload(targetTrackId, cleanTitle, cleanArtist, "1")
                trackId = targetTrackId
                coverUri = requestedCover
                trackTitle = cleanTitle
                artistName = cleanArtist
                playDownloaded(download, cleanTitle, cleanArtist, 0L, 0L)

                isPlaying = true
                isPaused = false
                isNextLoading = false
                isPrevLoading = false
                isPlayLoading = false
                releasePlaybackWakeLock()
                startProgressPolling()
                planNextAndPreload()

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                releasePlaybackWakeLock()
                isNextLoading = false
                isPrevLoading = false
                isPlayLoading = false
                io.github.audiz.util.AppLogger.e("PlaybackManager", "Ошибка LQ fallback: ${e.message}", e)
                onError("Ошибка LQ fallback: ${e.message}")
            } finally {
                val currentJob = coroutineContext[Job]
                if (currentJob == null || !currentJob.isCancelled || playTrackJob === currentJob || playTrackJob === thisJob) {
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                }
            }
        }
        playTrackJob = thisJob
    }

    /** Медленная подготовка — не EOF и не основание переключать очередь. */
    internal fun onSlowPlaybackStartDetected() {
        println("PlaybackManager: Запуск занимает больше 12 секунд; ждём результат плеера без автоперехода")
    }

    internal fun shouldRecoverUnconfirmedStart(checksWithoutPlaying: Int, fallbackDownloading: Boolean): Boolean =
        checksWithoutPlaying >= 240 && !fallbackDownloading // 60 секунд; прямой fallback не прерываем

    private fun startProgressPolling() {
        progressJob?.cancel()
        trackStartSystemTime = currentTimeMillis()
        progressJob = scope.launch {
            var hasStartedPlaying = false
            var checksWithoutPlaying = 0

            while (true) {
                delay(250)
                val isAudioPlaying = audioPlayer.isPlaying()
                if (!isAudioPlaying || isPaused || isSeeking) lastListenTickMs = 0L
                // Переходное окно: слышно ещё ПРЕДЫДУЩИЙ трек (новый готовится),
                // поэтому позиция/длительность плеера относятся не к этому треку.
                val startConfirmed = playbackStartConfirmedTrackId != null &&
                    playbackStartConfirmedTrackId == trackId

                if (isAudioPlaying && !startConfirmed) {
                    // Чужая позиция не должна ни сбрасывать флаг автоперехода,
                    // ни попадать в near-end окно этого трека — пропускаем тик.
                    continue
                }

                if (isAudioPlaying) {
                    hasStartedPlaying = true
                    checksWithoutPlaying = 0
                    positionMs = audioPlayer.getCurrentPositionMs()
                    if (positionMs > 0L) transitionLead.onAudioAdvancing()
                    val audioDur = audioPlayer.getDurationMs()
                    if (audioDur > 0 && durationMs != audioDur) {
                        durationMs = audioDur
                        trackId?.let { id ->
                            findTrackInfo(id)?.copy(durationMs = audioDur)?.let { onTrackMetadataChanged?.invoke(it) }
                        }
                        systemMediaControls.updateMetadata(
                            title = trackTitle,
                            artist = artistName,
                            album = "",
                            durationMs = durationMs,
                            trackId = trackId,
                            coverUri = coverUri,
                            isLiked = isTrackLiked?.invoke(trackId) == true
                        )
                    }

                    systemMediaControls.updatePlaybackState(true, false, positionMs)

                    val totalDur = if (durationMs > 0) durationMs else audioDur
                    if (trackId != null && trackId == confirmedPlayTrackId) {
                        val nowTick = currentTimeMillis()
                        if (isPlaying && !isPaused && lastListenTickMs > 0L) {
                            confirmedListenedMs += (nowTick - lastListenTickMs).coerceIn(0L, 2_000L)
                        }
                        lastListenTickMs = nowTick
                        if (totalDur > confirmedPlayDurationMs) confirmedPlayDurationMs = totalDur
                        confirmedPlayTrackId?.let { checkListenedSave(it, confirmedListenedMs, confirmedPlayDurationMs) }
                        val activeId = trackId
                        if (activeId != null &&
                            wavePreLockNotifiedTrackId != activeId &&
                            waveBridge?.isWaveMode == true &&
                            !isPlayingUpNextTrack &&
                            confirmedPlayDurationMs >= 30_000L &&
                            confirmedListenedMs >= (confirmedPlayDurationMs * 0.65).toLong()
                        ) {
                            wavePreLockNotifiedTrackId = activeId
                            waveBridge?.onWaveTrackListenMilestone(activeId, confirmedListenedMs, confirmedPlayDurationMs)
                        }
                    }
                    val playedSinceStartMs = currentTimeMillis() - trackStartSystemTime

                    if ((bitrate == null || bitrateEstimated) && audioDur > 0) {
                        val average = DownloadedAudioWriter.bitrateFromSize(currentPlayingSizeBytes, audioDur)
                        if (average != null) {
                            bitrate = average
                            bitrateEstimated = true
                        }
                    }

                    val crossfadeMs = crossfadeSeconds * 1000L
                    val maxAllowedCrossfade = (totalDur * 0.35f).toLong()
                    val effectiveCrossfadeMs = effectiveCrossfadeMs(totalDur)
                    val isNextLocal = isNextTrackLocal()
                    val isNextPreloaded = isNextTrackPreloaded()

                    val leadHeadroomMs = if (androidPlayer) 0L else transitionLead.leadMs(
                        hasCrossfade = crossfadeMs > 0L,
                        isNextLocal = isNextLocal,
                        isNextPreloaded = isNextPreloaded
                    )
                    val triggerThresholdMs = if (crossfadeMs > 0L) {
                        (effectiveCrossfadeMs + leadHeadroomMs).coerceAtMost(maxAllowedCrossfade + leadHeadroomMs).coerceAtMost((totalDur * 0.45f).toLong())
                    } else {
                        leadHeadroomMs
                    }
                    audioPlayer.updateNearEndThreshold(triggerThresholdMs, totalDur)

                    // Обнаружение тишины в хвосте трека (активно как при радио-кроссфейде, так и без него)
                    val isSilenceAtTail = !androidPlayer && crossfadeMs > 0L &&
                        io.github.audiz.dsp.AudioVisualizer.isSilenceDetectedInTail(positionMs, totalDur)
                    val isNearTrackEnd = if (androidPlayer) {
                        withinFadeWindow(positionMs, audioDur, effectiveCrossfadeMs)
                    } else crossfadeMs > 0L && positionMs >= totalDur - triggerThresholdMs

                    if (!hasTriggeredAutoAdvance && !isSeeking && totalDur > 6000L && playedSinceStartMs > 3000L && (isNearTrackEnd || isSilenceAtTail)) {
                        hasTriggeredAutoAdvance = true
                        if (effectiveCrossfadeMs > 0L) {
                            transitionLead.onTransitionRequested(isNextLocal, isNextPreloaded)
                        }
                        println("PlaybackManager: 📻 Автопереключение на следующий трек (кроссфейд: ${effectiveCrossfadeMs}мс, позиция: $positionMs / $totalDur мс, тишина: $isSilenceAtTail)")
                        advanceAfterTrackEnd(crossfadeMs = effectiveCrossfadeMs)
                    }
                } else if (!isPaused && isPlaying) {
                    if (isSeeking) {
                        continue
                    }
                    if (!hasStartedPlaying) {
                        checksWithoutPlaying++
                        if (checksWithoutPlaying == 48) onSlowPlaybackStartDetected()
                        // До первого onPlaybackStarted нельзя считать молчание
                        // доказательством неудачи: подготовка и резолв источника
                        // ещё идут. Фатальный сбой придёт через onError, успешный
                        // старт — через onPlaybackStarted. Автопереход отсюда
                        // запрещён, иначе медленный первый запуск пропускает трек.
                        if (shouldRecoverUnconfirmedStart(checksWithoutPlaying, isFallbackDownloading)) {
                            println("PlaybackManager: Источник не подготовился за 60 секунд -> штатное восстановление без EOF")
                            handlePlaybackError("Таймаут подготовки аудиопотока")
                            break
                        }
                        continue
                    }

                    // Трек уже играл, но временно не играет (буферизация, системная пауза или естественный конец)
                    val currentPos = audioPlayer.getCurrentPositionMs()
                    val totalDur = if (durationMs > 0) durationMs else audioPlayer.getDurationMs()
                    val nearEndThreshold = if (crossfadeSeconds > 0) ((crossfadeSeconds * 1000L) + 3000L).coerceAtMost((totalDur * 0.45f).toLong()) else 3500L
                    // Android reports completion separately. A temporary stall even at 95% is not EOF.
                    val isNearEnd = !androidPlayer && totalDur > 0L &&
                        (currentPos >= totalDur - nearEndThreshold || (totalDur > 10_000L && currentPos >= totalDur * 0.95f))

                    val timeSinceStart = currentTimeMillis() - trackStartSystemTime
                    if (isNearEnd && timeSinceStart > 3000L) {
                        println("PlaybackManager: Трек завершился около конца ($currentPos / $totalDur мс)")
                        if (!hasTriggeredAutoAdvance) {
                            handleTrackFinished(isNaturalCompletion = true)
                        }
                        break
                    }

                    checksWithoutPlaying++
                    if (checksWithoutPlaying < 12) { // даем 3 секунды на буферизацию
                        continue
                    }

                    // Если через 3 секунды плеер все еще не играет и пауза не была нажата пользователем:
                    // Синхронизируем стейт с реальным состоянием аудиоустройства (звонок, отключение BT)
                    if (!audioPlayer.isPlaying()) {
                        println("PlaybackManager: Воспроизведение остановлено в середине трека -> синхронизируем паузу")
                        positionMs = currentPos
                        isPaused = true
                        systemMediaControls.updatePlaybackState(isPlaying = false, isPaused = true, positionMs)
                        break
                    }
                }
            }
        }
    }

    private var isFallbackDownloading = false
    private var hasAttemptedLqFallback = false

    internal suspend fun handlePlaybackError(errorMsg: String, request: Long = attempts.generation) {
        if (!attempts.claimError(request)) return
        try {
            recoverPlayback(errorMsg, request)
        } finally {
            attempts.finishError(request)
        }
    }

    private suspend fun recoverPlayback(errorMsg: String, request: Long) {
        println("PlaybackManager: ⚠️ Ошибка воспроизведения: $errorMsg (trackId=$trackId, currentPlayingFilePath=$currentPlayingFilePath)")
        val currentId = trackId
        val currentTitle = trackTitle
        val currentArtist = artistName
        val failurePositionMs = positionMs.coerceAtLeast(0L)

        val initFailure = lastStreamInitFailure?.takeIf {
            it.trackId == currentId && currentPlayingFilePath == null && it.recordedAt.elapsedNow() < 15.seconds
        }
        // A failed URL lookup cannot be recovered by downloading the same missing stream.
        val youtubeInitFailed = initFailure != null && currentId != null &&
            YtmFallback.isYoutubeAudio(currentId)
        if (youtubeInitFailed && currentId != null) LocalStreamProxy.invalidateSession(currentId)
        val youtubeStream = androidPlayer && currentId != null && currentPlayingFilePath == null &&
            YtmFallback.isYoutubeAudio(currentId) && LocalStreamProxy.isRunning()
        // Reopen YouTube at the current position. A full mix can be hours long.
        if (!youtubeInitFailed && !youtubeStream && currentId != null && SoundCloud.selected(currentId) == null &&
            !currentId.startsWith("local:") && currentPlayingFilePath == null && !isFallbackDownloading) {
            println("PlaybackManager: 🔄 Потоковое воспроизведение не удалось. Переключаемся на прямое скачивание для трека $currentTitle ($currentId)...")
            isFallbackDownloading = true
            playbackStartConfirmedTrackId = null
            try {
                // Если играла ЗАМЕНА (расцензуренный трек) — она только что
                // умерла в плеере: помечаем источник мёртвым и инвалидируем
                // кэш ДО скачивания, иначе фолбэк скачает ТОТ ЖЕ битый поток
                // из закэшированной меты и упадёт повторно.
                runCatching {
                    if (YtmFallback.isReplaced(currentId)) {
                        YtmFallback.invalidate(currentId)
                    }
                }
                val selectedQuality = getSelectedQuality()
                val cleanTitle = currentTitle.trim()
                val cleanArtist = currentArtist.trim()
                val download = preparePlaybackDownload(currentId, cleanTitle, cleanArtist, selectedQuality)
                if (request != attempts.generation || trackId != currentId) return
                playDownloaded(download, cleanTitle, cleanArtist, failurePositionMs, 0L)
                if (request != attempts.generation || trackId != currentId) return

                isPlaying = true
                isPaused = false
                isNextLoading = false
                isPrevLoading = false
                isPlayLoading = false
                releasePlaybackWakeLock()
                systemMediaControls.updateMetadata(
                    cleanTitle,
                    cleanArtist,
                    "",
                    durationMs,
                    currentId,
                    coverUri,
                    isLiked = isTrackLiked?.invoke(currentId) == true
                )
                systemMediaControls.updatePlaybackState(true, false, failurePositionMs)
                if (failurePositionMs > 0L) seekTo(failurePositionMs)
                startProgressPolling()
                planNextAndPreload()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("PlaybackManager: ❌ Прямое скачивание после ошибки стриминга завершилось ошибкой: ${e.message}")
            } finally {
                if (request == attempts.generation) isFallbackDownloading = false
            }
        }

        if (request != attempts.generation || trackId != currentId) return
        if (!youtubeInitFailed && !youtubeStream && isCurrentTrackHQ && currentId != null &&
            !currentId.startsWith("local:") && !io.github.audiz.external.isExternalTrackId(currentId) &&
            !hasAttemptedLqFallback) {
            hasAttemptedLqFallback = true
            isCurrentTrackHQ = false
            println("PlaybackManager: ♻️ Ошибка воспроизведения HQ -> страховочный fallback на LQ для $currentTitle ($currentId)")
            playTrackForceLQ(currentId, currentTitle, currentArtist, source = TrackPlaySource.PLAY)
            return
        }

        isNextLoading = false
        isPrevLoading = false
        isPlayLoading = false
        isPlaying = false
        isPaused = false
        releasePlaybackWakeLock()
        if (!youtubeInitFailed && youtubeStream && currentId != null && retryOriginalInsteadOfSkip(currentId, currentTitle, failurePositionMs)) return
        val fullError = when {
            youtubeInitFailed && isYouTubeBotCheckText(initFailure?.errorMessage) -> YOUTUBE_BOT_CHECK_ERROR_MESSAGE
            looksLikeNetworkText(errorMsg) || looksLikeNetworkText(initFailure?.errorMessage) -> NETWORK_ERROR_MESSAGE
            else -> "Ошибка воспроизведения: $errorMsg"
        }
        io.github.audiz.util.AppLogger.e("PlaybackManager", fullError)
        onError(fullError)
        if (request != attempts.generation || trackId != currentId) return
        val failedId = trackId
        if (!youtubeInitFailed && failedId != null && retryOriginalInsteadOfSkip(failedId, trackTitle)) return
        failedId?.let { skipFailedUpNext(it) }
    }

    fun handleTrackFinished(isNaturalCompletion: Boolean = false) {
        // Контекст захватывается СИНХРОННО в потоке вызова: корутина может
        // выполниться уже после того, как плеер переключился на новый трек.
        val prevId = trackId
        val prevTitle = trackTitle
        val prevArtist = artistName
        val failurePositionMs = positionMs.coerceAtLeast(0L)
        val wasAutoTriggered = hasTriggeredAutoAdvance
        val interrupted = isNaturalCompletion && !wasAutoTriggered && currentPlayingFilePath == null &&
            lastStreamWarningTrackId == prevId &&
            isPrematureStreamEnd(failurePositionMs, durationMs, lastStreamWarningAt?.elapsedNow()?.inWholeMilliseconds)
        val finished = isNaturalCompletion && !interrupted
        // Флаг взводится немедленно: иначе дублирующее событие (OnCompletion
        // плеера + near-end срабатывание progress-poll в том же тике) проходит
        // проверку на стороне вызова до старта корутины, и оба обработчика
        // делают переход вперёд — трек(и) в очереди пропускаются.
        hasTriggeredAutoAdvance = true
        scope.launch {
            if (!isPlaying && !isNaturalCompletion) return@launch
            if (isSeeking) return@launch
            // Устаревшее событие: воспроизведение уже переключено на другой
            // трек (например, поздний EOF предыдущего трека, пришедший после
            // автоперехода) — повторный переход выполнять нельзя.
            if (prevId == null || trackId != prevId) return@launch
            if (finished && prevId == confirmedPlayTrackId) {
                checkListenedSave(prevId, currentTrackListenedMs(), confirmedPlayDurationMs)
            }

            acquirePlaybackWakeLock()

            progressJob?.cancel()
            isPlaying = false
            trackId = null
            playbackStartConfirmedTrackId = null
            positionMs = if (finished) durationMs else failurePositionMs

            run {
                if (interrupted) {
                    LocalStreamProxy.invalidateSession(prevId)
                    advanceAfterTrackEnd(prevId, 0L, finished = false)
                } else if (finished) {
                    if (LocalStreamProxy.isRunning()) {
                        LocalStreamProxy.onTrackCompleted(prevId, if (isCurrentTrackHQ) "2" else "1")
                    }
                    val naturalCrossfadeMs = if (wasAutoTriggered) {
                        (crossfadeSeconds * 1000L).takeIf { it > 0L } ?: 0L
                    } else {
                        0L // Если трек физически уже завершился (EOF) до автоперехода — играем следующий сразу на 100% громкости
                    }
                    advanceAfterTrackEnd(prevId, naturalCrossfadeMs)
                } else {
                    if (androidPlayer && YtmFallback.isYoutubeAudio(prevId) &&
                        retryOriginalInsteadOfSkip(prevId, prevTitle, failurePositionMs)) return@launch
                    if (upNextQueue.state.current?.inserted == true) {
                        onError("Не удалось воспроизвести трек очереди: $prevTitle")
                        if (retryOriginalInsteadOfSkip(prevId, prevTitle, failurePositionMs)) return@launch
                        skipFailedUpNext(prevId)
                        return@launch
                    }
                    println("⚠️ Трек упал или не смог запуститься.")
                    if (prevId.startsWith("local:")) {
                        onError("Ошибка: не удалось воспроизвести локальный файл.")
                        advanceAfterTrackEnd(prevId, 0L, finished = false)
                    } else if (isCurrentTrackHQ) {
                        println("♻️ Fallback: Пытаемся скачать и воспроизвести LQ версию...")
                        isCurrentTrackHQ = false
                        playTrackForceLQ(prevId, prevTitle, prevArtist, source = TrackPlaySource.PLAY)
                    } else {
                        onError("Ошибка: не удалось воспроизвести трек даже в LQ.")
                        if (retryOriginalInsteadOfSkip(prevId, prevTitle, failurePositionMs)) return@launch
                        advanceAfterTrackEnd(prevId, 0L, finished = false)
                    }
                }
            }
        }
    }

    fun playNextTrack(currentId: String? = trackId, source: TrackPlaySource = TrackPlaySource.NEXT, crossfadeMs: Long = 0L) {
        lastPrevClickTimestamp = 0L
        if (source == TrackPlaySource.NEXT) setLoadingFor(source)
        playNextTarget(navigator.resolveNext(currentId ?: trackId), source, crossfadeMs)
    }

    internal fun planSwipe(previous: Boolean): PlayerSwipePlan? {
        val current = trackId ?: return null
        val target = if (previous) navigator.planPrevious(current) else navigator.planNext(current)
        if (target == NavigationTarget.None) return null
        if (previous) {
            val track = target.preview ?: return null
            if (PlaybackQueueManager.isSameTrack(track, current)) return null
        }
        return PlayerSwipePlan(current, previous, target)
    }

    internal fun commitSwipe(plan: PlayerSwipePlan): Boolean {
        if (trackId != plan.currentId) return false
        val currentPlan = planSwipe(plan.previous) ?: return false
        val target = when {
            currentPlan == plan -> plan.target
            // Фоновая догрузка Волны может обновить хвост очереди во время 180ms слайда — не откатываем свайп.
            plan.target is NavigationTarget.Wave && currentPlan.target is NavigationTarget.Wave -> currentPlan.target
            else -> return false
        }
        lastPrevClickTimestamp = 0L
        return try {
            if (plan.previous) {
                setLoadingFor(TrackPlaySource.PREV)
                playPreviousTarget(navigator.resolvePrevious(plan.currentId, target), TrackPlaySource.PREV)
            } else {
                setLoadingFor(TrackPlaySource.NEXT)
                playNextTarget(navigator.resolveNext(plan.currentId, target), TrackPlaySource.NEXT, 0L)
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            resetLoadingFlags()
            onError("Не удалось переключить трек")
            io.github.audiz.util.AppLogger.e("PlaybackManager", "Ошибка переключения трека жестом", error)
            false
        }
    }

    internal suspend fun findSwipeCoverFile(track: FullTrackInfo): String? = withContext(DispatcherIO) {
        try {
            localTrackResolver.findLocalTrackFile(track.id, track.artists.joinToString { it.name }, track.title)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            io.github.audiz.util.AppLogger.e("PlaybackManager", "Ошибка поиска обложки", error)
            null
        }
    }

    private fun playNextTarget(target: NavigationTarget, source: TrackPlaySource, crossfadeMs: Long) {
        when (target) {
            is NavigationTarget.UpNext -> playUpNextTrack(target.preview, source, crossfadeMs)
            is NavigationTarget.Wave -> waveBridge?.playNextWaveTrack(crossfadeMs, source)
            is NavigationTarget.Track -> playNavigationTrack(target, source, crossfadeMs)
            is NavigationTarget.LoadMoreAfter -> loadMoreAndPlayNext(target.currentIndex, source, crossfadeMs)
            NavigationTarget.WaveFallback -> waveBridge?.playNextWaveTrack(source = source)
            NavigationTarget.None -> isNextLoading = false
        }
    }

    /** Последний трек списка: догружаем следующую страницу, иначе начинаем список заново. */
    private fun loadMoreAndPlayNext(currentIndex: Int, source: TrackPlaySource, crossfadeMs: Long) {
        if (source == TrackPlaySource.NEXT) isNextLoading = true
        scope.launch {
            try {
                val loaded = queueSource.loadMoreTracks()
                val updatedTracks = queueSource.getLoadedTracks()
                if (loaded && currentIndex + 1 < updatedTracks.size) {
                    playNavigationTrack(updatedTracks[currentIndex + 1], source, crossfadeMs)
                    return@launch
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("PlaybackManager: Ошибка догрузки следующей страницы: ${e.message}")
                if (source == TrackPlaySource.NEXT) isNextLoading = false
            }
            val firstTrack = queueSource.getLoadedTracks().firstOrNull()
            if (firstTrack != null) {
                playNavigationTrack(firstTrack, source, crossfadeMs)
            } else if (source == TrackPlaySource.NEXT) {
                isNextLoading = false
            }
        }
    }

    private fun playNavigationTrack(track: FullTrackInfo, source: TrackPlaySource, crossfadeMs: Long) =
        playNavigationTrack(NavigationTarget.Track(track, track.albums.firstOrNull()?.id), source, crossfadeMs)

    private fun playNavigationTrack(target: NavigationTarget.Track, source: TrackPlaySource, crossfadeMs: Long = 0L) {
        playTrack(
            targetTrackId = target.preview.id,
            targetTrackTitle = target.preview.title,
            targetArtistName = target.preview.artists.joinToString { it.name },
            targetAlbumId = target.albumId,
            targetCoverUri = target.preview.coverUri,
            isManualSelection = false,
            source = source,
            crossfadeMs = crossfadeMs
        )
    }

    /**
     * Переход к предыдущему треку в очереди (или перезапуск текущего, если прошло > 5 сек)
     */
    fun playPrevTrack(
        currentId: String? = trackId,
        source: TrackPlaySource = TrackPlaySource.PREV,
        restartCurrent: Boolean = true,
    ) {
        try {
            val now = currentTimeMillis()
            val currentPos = if (positionMs > 0L) positionMs else audioPlayer.getCurrentPositionMs()
            val timeSinceLastPrev = now - lastPrevClickTimestamp

            if (restartCurrent && trackId != null && currentPos > PREV_RESTART_THRESHOLD_MS && timeSinceLastPrev > PREV_DOUBLE_CLICK_WINDOW_MS) {
                println("PlaybackManager: ⏮ Трек играет $currentPos мс (> 5 сек) -> перезапуск с начала")
                lastPrevClickTimestamp = now
                seekTo(0L)
                if (isPaused) {
                    resumePausedPlayback()
                } else if (!isPlaying) {
                    togglePlayPause()
                }
                return
            }

            lastPrevClickTimestamp = 0L

            if (source == TrackPlaySource.PREV) setLoadingFor(source)
            playPreviousTarget(navigator.resolvePrevious(currentId ?: trackId), source)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            io.github.audiz.util.AppLogger.e("PlaybackManager", "Ошибка playPrevTrack: ${t.message}", t)
            isPrevLoading = false
        }
    }

    private fun playPreviousTarget(target: NavigationTarget, source: TrackPlaySource) {
        when (target) {
            is NavigationTarget.UpNext -> playUpNextTrack(target.preview, source)
            is NavigationTarget.Wave, NavigationTarget.WaveFallback -> waveBridge?.playPrevWaveTrack()
            is NavigationTarget.Track -> playNavigationTrack(target, source)
            is NavigationTarget.LoadMoreAfter, NavigationTarget.None -> isPrevLoading = false
        }
    }

    /**
     * ⏭ Вычислить кандидата на следующий трек в очереди с учетом приоритетов:
     * 1. Очередь «Далее»
     * 2. Моя Волна (getNextWaveTrack)
     * 3. История перемотки вперед (forwardHistory)
     * 4. Текущий список треков (loadedTracks) со случайным (Shuffle) или последовательным порядком
     * 5. Результаты поиска (searchTracks)
     */
    fun calculateNextTrackCandidate(): FullTrackInfo? {
        val target = navigator.planNext(trackId)
        if (target !is NavigationTarget.UpNext && !isPlayingUpNextTrack) {
            upNextQueue.captureShuffleCycle(queueManager.playedInCycleTrackIds)
        }
        return target.preview
    }

    /** Следующий трек запустится без сети: файл на диске или аудио уже в памяти. */
    private fun isNextTrackLocal(): Boolean =
        preloader.isLocallyAvailable(queueManager.plannedNextTrack, allowDiskLookup = currentPlayingFilePath != null)

    private fun isNextTrackPreloaded(): Boolean = preloader.isPreloaded(queueManager.plannedNextTrack?.id)

    fun schedulePreload() = preloader.schedule(plannedNextTrack)

    // Plan once even for shuffle. A failed stream must not kick off another audio request.
    private fun deferPreloadUntilStreamStarts(id: String) {
        preloader.clearAudio()
        queueManager.plannedNextTrack = calculateNextTrackCandidate()
        io.github.audiz.ui.CoverImageLoader.prefetch(queueManager.plannedNextTrack?.coverUri)
        awaitingStreamStart = id
    }

    private fun planNextAndPreload() {
        queueManager.plannedNextTrack = calculateNextTrackCandidate()
        schedulePreload()
    }

    private suspend fun preparePlaybackDownload(
        id: String, title: String, artist: String, quality: String, cached: DownloadedTrackAudio? = null,
    ): PreloadedAudio {
        if (isRecordToDisk() && localTrackResolver.getMusicStoragePath().isNotBlank()) {
            audioWriter.recordYoutube(id, title, artist, coverUri)?.let {
                return PreloadedAudio(id, null, quality, it)
            }
        }
        return PreloadedAudio(id, cached ?: repository.downloadTrackAudio(id, quality), quality)
    }

    private suspend fun playDownloaded(
        download: PreloadedAudio, title: String, artist: String, position: Long, crossfade: Long,
    ) {
        val (id, audio, quality, file) = download
        val path = if (file != null) {
            val info = withContext(DispatcherIO) { io.github.audiz.inspectLocalAudioFile(file) }
            currentPlayingSizeBytes = info.sizeBytes
            durationMs = info.durationMs
            positionMs = position.coerceAtLeast(0L)
            bitrate = info.estimatedBitrateKbps
            bitrateEstimated = true
            playbackSource = "На диске"
            isCurrentTrackHQ = quality == "2"
            file
        } else {
            applyDownloadedAudioInfo(checkNotNull(audio), id, quality, position)
            if (!isRecordToDisk() || localTrackResolver.getMusicStoragePath().isBlank()) {
                currentPlayingFilePath = null
                startPlayerWithNormalization(id, crossfade, audio.loudnessDb) {
                    audioPlayer.playFromBytes(audio.result, crossfade)
                }
                return
            }
            audioWriter.save(id, title, artist, audio, coverUri).also { saved ->
                trackLoudnessStore?.recordSavedTrack(
                    saved, artist, title, audio.loudnessDb, findTrackInfo(id)?.originalLoudness(id),
                )
            }
        }
        onTrackSavedToDisk?.invoke()
        currentPlayingFilePath = path
        startPlayerWithNormalization(id, crossfade, audio?.loudnessDb) {
            audioPlayer.playFromFile(path, crossfade)
        }
    }

    internal fun applyDownloadedAudioInfo(
        audio: DownloadedTrackAudio,
        forTrackId: String,
        quality: String,
        startPositionMs: Long = 0L,
    ) {
        positionMs = startPositionMs.coerceAtLeast(0L)
        durationMs = findTrackInfo(forTrackId)?.durationMs?.takeIf { it > 0 } ?: 0L
        currentPlayingSizeBytes = audio.result.size.toLong()
        bitrate = DownloadedAudioWriter.resolveBitrate(audio, 0)
        bitrateEstimated = false
        playbackSource = null
        isCurrentTrackHQ = (quality == "2")
    }

    /** Длительность кроссфейда с учётом ограничения в 35% длины трека. */
    private fun effectiveCrossfadeMs(totalDurationMs: Long): Long {
        val crossfadeMs = crossfadeSeconds * 1000L
        return if (crossfadeMs > 0L) minOf(crossfadeMs, (totalDurationMs * 0.35f).toLong()) else 0L
    }

    fun onQueueUpdated() {
        val candidate = calculateNextTrackCandidate()
        if (candidate?.id != plannedNextTrack?.id) {
            plannedNextTrack = candidate
            if (isPlaying && (currentPlayingFilePath != null || confirmedPlayTrackId == trackId)) {
                schedulePreload()
            }
        }
    }

    fun release() {
        if (io.github.audiz.FckOverridesPersistence.onSelection === selectionListener) {
            io.github.audiz.FckOverridesPersistence.onSelection = null
        }
        attempts.begin()
        repository.onPlaybackStreamMeta = null
        preloader.reset()
        plannedNextTrack = null
        playTrackJob?.cancel()
        progressJob?.cancel()
        audioPlayer.release()
        systemMediaControls.release()
        LocalStreamProxy.stop()
    }
}

internal fun isPrematureStreamEnd(positionMs: Long, durationMs: Long, warningAgeMs: Long?): Boolean =
    warningAgeMs != null && warningAgeMs in 0L until 20_000L &&
        durationMs > 15_000L && positionMs < durationMs - 12_000L

internal const val NETWORK_ERROR_MESSAGE = "Нет соединения с интернетом — не удалось загрузить трек"
internal const val YOUTUBE_BOT_CHECK_ERROR_MESSAGE =
    "YouTube запросил подтверждение. Попробуйте позже или смените сеть."

private fun isYouTubeBotCheckText(text: String?): Boolean {
    val t = text?.lowercase() ?: return false
    return "login_required" in t || "не бот" in t || "not a bot" in t
}

private val networkErrorMarkers = listOf(
    "unresolvedaddress", "unknownhost", "connectexception", "sockettimeout", "timeout", "timed out",
    "nsurlerror", "offline", "network", "internet", "connection", "connect to", "unreachable",
    "ioexception", "could not connect", "failed to connect", "no route"
)

private fun looksLikeNetworkText(text: String?): Boolean {
    val t = text?.lowercase() ?: return false
    return networkErrorMarkers.any { it in t }
}

internal fun looksLikeNetworkError(e: Throwable): Boolean {
    var cur: Throwable? = e
    var depth = 0
    while (cur != null && depth < 5) {
        if (looksLikeNetworkText(cur::class.simpleName) || looksLikeNetworkText(cur.message)) return true
        cur = cur.cause
        depth++
    }
    return false
}


internal fun withinFadeWindow(positionMs: Long, actualDurationMs: Long, fadeMs: Long): Boolean =
    fadeMs > 0 && actualDurationMs > 0 && positionMs in (actualDurationMs - fadeMs) until actualDurationMs

internal fun streamLabel(meta: TrackStreamMeta): String = when {
    meta.sourceId?.startsWith("ym-liberty:") == true -> "YM Liberty"
    meta.sourceId?.startsWith("fck:") == true -> "FckCensor"
    meta.dzBlowfish || meta.sourceId == YtmFallback.DZ_FULL_SOURCE_ID ||
        meta.sourceId == YtmFallback.DZ_ORIGINAL_OVERRIDE -> "Deezer"
    meta.sourceId == YtmFallback.YTM_DIRECT_SOURCE_ID -> "YouTube Music"
    !meta.sourceId.isNullOrBlank() -> "YouTube"
    else -> "Яндекс"
}
