package io.github.audiz.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.AudioPlayer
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
    private var confirmedPlayStartedAtMs: Long = 0L
    private var lastListenTickMs: Long = 0L
    private var confirmedPlayDurationMs: Long = 0L
    private var savedAtListenedThresholdTrackId: String? = null
    private var wavePreLockNotifiedTrackId: String? = null

    fun currentTrackListenedMs(): Long {
        if (confirmedPlayTrackId == null) return positionMs
        if (confirmedListenedMs > 0L) return confirmedListenedMs
        return if (confirmedPlayStartedAtMs > 0L) {
            (currentTimeMillis() - confirmedPlayStartedAtMs).coerceAtLeast(0L)
        } else {
            positionMs
        }
    }

    private fun flushPlaybackOutcome(completed: Boolean) {
        val finishedId = confirmedPlayTrackId ?: return
        confirmedPlayTrackId = null
        val fallbackElapsed = if (confirmedPlayStartedAtMs > 0L) {
            (currentTimeMillis() - confirmedPlayStartedAtMs).coerceAtLeast(1L)
        } else 0L
        val listened = if (confirmedListenedMs > 0L) confirmedListenedMs else fallbackElapsed
        val total = if (confirmedPlayDurationMs > 0L) confirmedPlayDurationMs else durationMs
        confirmedListenedMs = 0L
        confirmedPlayStartedAtMs = 0L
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
        isRecordToDisk = { isRecordToDisk() && !isRecordOnlyListened() },
        onTrackSavedToDisk = onTrackSavedToDisk,
        currentTrackId = { trackId },
        plannedNextTrackId = { plannedNextTrack?.id },
        coverUriForTags = { coverUri },
    )

    suspend fun restoreUpNextQueue() {
        val saved = queuePersistence.load()
        if (saved != null && upNextQueue.state == UpNextState()) {
            upNextQueue.restore(saved)
            queueManager.playedInCycleTrackIds.addAll(saved.shuffleCycle)
            restoringUpNext = saved.current?.inserted == true
            if (restoringUpNext) saved.current?.track?.let { setInitialTrack(it) }
        }
        queuePersistence.startAutoSave(upNextQueue)
    }

    fun addToUpNext(track: FullTrackInfo, first: Boolean = false) {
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
            if (finished) {
                bridge.onWaveTrackFinished(crossfadeMs)
            } else {
                bridge.playNextWaveTrack(crossfadeMs, TrackPlaySource.PLAY)
            }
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
    private suspend fun resolveDeezerTrackForPlayback(
        deezerTrackId: String,
        artist: String,
        title: String,
    ): Pair<String, Long?>? {
        resolvedDeezerIds[deezerTrackId]?.let { return it }
        val query = listOf(artist.trim(), title.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (query.isBlank()) return null

        val normArtist = artist.trim().lowercase()
        val normTitle = title.trim().lowercase()

        val resolved: Pair<String, Long?>? = withContext(DispatcherIO) {
            if (repository.getAccessToken().isNotBlank()) {
                val ymTracks = try {
                    repository.searchInstant(query).items.mapNotNull { it.track }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
                val bestYm = ymTracks.firstOrNull { t ->
                    t.title.trim().lowercase() == normTitle &&
                        t.artists.any { it.name.trim().lowercase() == normArtist }
                } ?: ymTracks.firstOrNull()
                if (bestYm != null) {
                    return@withContext bestYm.id to bestYm.albums.firstOrNull()?.id
                }
            }

            if (isSoundCloudEnabled?.invoke() == true) {
                val scTrack = try {
                    repository.searchSoundCloudTracks(query, limit = 3).firstOrNull()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (scTrack != null) {
                    return@withContext scTrack.id to null
                }
            }

            if (checkYouTubeAvailable?.invoke() != false) {
                val ytTrack = try {
                    repository.searchYouTubeTracks(query, limit = 3).firstOrNull()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                if (ytTrack != null) {
                    return@withContext ytTrack.id to null
                }
            }
            null
        }

        if (resolved != null) {
            if (resolvedDeezerIds.size >= 256) {
                resolvedDeezerIds.keys.firstOrNull()?.let { resolvedDeezerIds.remove(it) }
            }
            resolvedDeezerIds[deezerTrackId] = resolved
        }
        return resolved
    }

    internal var checkYouTubeAvailable: (suspend () -> Boolean)? = null
    internal var onYouTubeAvailable: (() -> Unit)? = null
    internal var isSoundCloudEnabled: (() -> Boolean)? = null
    private val resolvedDeezerIds = LinkedHashMap<String, Pair<String, Long?>>()
    internal var isRecordOnlyListened: () -> Boolean = { false }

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
    // Авторитетная длительность из метаданных/потока; защищает от 2x-удвоения AVFoundation на фрагментированных DASH M4A.
    private var authoritativeDurationMs: Long = 0L
    var positionMs by mutableStateOf(0L)
        private set
    var bitrate by mutableStateOf<Int?>(null)
        private set
    var coverUri by mutableStateOf<String?>(null)
        private set
    var volume by mutableStateOf(loadAppConfig(AppConfigKeys.PLAYER_VOLUME)?.toFloatOrNull() ?: 1f)
        private set

    // 📻 Плавный переход между треками (Кроссфейд в секундах, 0 = Выкл / Умный стык)
    var crossfadeSeconds by mutableStateOf(loadAppConfig(AppConfigKeys.PLAYER_CROSSFADE_SECONDS)?.toIntOrNull() ?: 3)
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
    private var errorHandlingJob: Job? = null
    @Volatile private var isSeeking: Boolean = false
    @Volatile private var hasTriggeredAutoAdvance: Boolean = false
    @Volatile private var lastSeekTimestamp: Long = 0L
    @Volatile private var lastPrevClickTimestamp: Long = 0L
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
            val startedId = trackId
            scope.launch {
                if (startedId != null) {
                    val isNewTrackStart = confirmedPlayTrackId != startedId
                    if (isNewTrackStart) {
                        if (confirmedPlayTrackId != null) {
                            flushPlaybackOutcome(completed = false)
                        }
                        val now = currentTimeMillis()
                        confirmedPlayTrackId = startedId
                        confirmedListenedMs = 0L
                        savedAtListenedThresholdTrackId = null
                        wavePreLockNotifiedTrackId = null
                        confirmedPlayStartedAtMs = now
                        lastListenTickMs = now
                        confirmedPlayDurationMs = durationMs
                        onPlaybackConfirmed?.invoke(startedId)
                        if (currentPlayingFilePath == null) {
                            planNextAndPreload()
                        }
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
            errorHandlingJob?.cancel()
            errorHandlingJob = scope.launch {
                handlePlaybackError(errorMsg)
            }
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
                isRecordOnlyListened = { isRecordOnlyListened() },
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
                            r128 = savedInfo?.r128,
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
    }

    internal fun recordStreamInitFailure(failedTrackId: String, errorMessage: String?) {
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
            audioPlayer.setTrackGain(VolumeNormalization.NEUTRAL_GAIN)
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
        if (streamDurationMsCache.size >= 128 && targetTrackId !in streamDurationMsCache) {
            val oldest = streamDurationMsCache.keys.firstOrNull()
            if (oldest != null) streamDurationMsCache.remove(oldest)
        }
        streamDurationMsCache[targetTrackId] = durationMs
    }

    internal fun resolveKnownDurationMs(vararg trackIds: String): Long {
        for (id in trackIds) {
            streamDurationMsCache[id]?.takeIf { it > 0L }?.let { return it }
            findTrackInfo(id)?.durationMs?.takeIf { it > 0L }?.let { return it }
        }
        return 0L
    }

    internal fun handleStreamMetaResolved(resolvedTrackId: String, meta: io.github.audiz.models.TrackStreamMeta) {
        if (io.github.audiz.external.isYouTubeTrackId(resolvedTrackId)) {
            onYouTubeAvailable?.invoke()
        }
        val loudnessDb = meta.loudnessDb
        val metaDurationMs = meta.durationMs?.takeIf { it > 0L }
        if ((loudnessDb != null && loudnessDb.isFinite()) || metaDurationMs != null) {
            scope.launch {
                if (loudnessDb != null && loudnessDb.isFinite()) {
                    rememberLoudnessDb(resolvedTrackId, loudnessDb)
                    if (trackId == resolvedTrackId) {
                        applyTrackNormalizationGain(resolvedTrackId, loudnessDb)
                    }
                }
                if (metaDurationMs != null) {
                    rememberDurationMs(resolvedTrackId, metaDurationMs)
                    if (trackId == resolvedTrackId) {
                        authoritativeDurationMs = metaDurationMs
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
        val trackInfo = findTrackInfo(targetTrackId)
        val r128 = trackInfo?.r128
        val filePath = currentPlayingFilePath?.takeIf { trackId == targetTrackId }
            ?: targetTrackId.removePrefix("local:").takeIf { targetTrackId.startsWith("local:") }
        val resolvedArtist = trackInfo?.artists?.joinToString(", ") { it.name }.orEmpty()
            .ifBlank { if (trackId == targetTrackId) artistName else "" }
        val resolvedTitle = trackInfo?.title.orEmpty()
            .ifBlank { if (trackId == targetTrackId) trackTitle else "" }
        val loudnessDb = loudnessDbOverride
            ?: streamLoudnessDbCache[targetTrackId]
            ?: if (r128 == null) trackLoudnessStore?.findLoudnessDb(filePath, resolvedArtist, resolvedTitle) else null
        val isYouTubeTrack = io.github.audiz.external.isYouTubeTrackId(targetTrackId) ||
            loudnessDbOverride != null ||
            streamLoudnessDbCache.containsKey(targetTrackId) ||
            (filePath != null && (filePath.contains("/YouTube/", ignoreCase = true) || filePath.contains("\\YouTube\\", ignoreCase = true)))
        val gain = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = isYouTubeVolumeNormalizationEnabled,
            yandexEnabled = isYandexVolumeNormalizationEnabled,
            loudnessDb = loudnessDb,
            r128 = r128,
            youtubeOffsetDb = youtubeLoudnessOffsetDb.toDouble(),
            yandexOffsetDb = yandexLoudnessOffsetDb.toDouble(),
            isYouTubeTrack = isYouTubeTrack,
        )
        if (loudnessDb != null || r128 != null || gain != VolumeNormalization.NEUTRAL_GAIN) {
            val activeEnabled = if (isYouTubeTrack) isYouTubeVolumeNormalizationEnabled else isYandexVolumeNormalizationEnabled
            val activeOffset = if (isYouTubeTrack) youtubeLoudnessOffsetDb else yandexLoudnessOffsetDb
            io.github.audiz.util.AppLogger.d(
                "PlaybackManager",
                "🎚️ Нормализация [$targetTrackId]: source=${if (isYouTubeTrack) "YT" else "Yandex"}, enabled=$activeEnabled, loudnessDb=$loudnessDb, r128=${r128?.integratedLoudness}, offsetDb=$activeOffset, gain=$gain",
            )
        }
        audioPlayer.setTrackGain(gain)
    }

    private inline fun startPlayerWithNormalization(
        targetTrackId: String,
        crossfadeMs: Long,
        loudnessDbOverride: Double? = null,
        start: () -> Unit,
    ) {
        rememberLoudnessDb(targetTrackId, loudnessDbOverride)
        if (crossfadeMs > 0L) {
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
        wasInterruptedBySystem = false
        hasTriggeredAutoAdvance = false
        lastPrevClickTimestamp = 0L
        flushPlaybackOutcome(completed = false)
        playTrackJob?.cancel()
        playTrackJob = null
        errorHandlingJob?.cancel()
        errorHandlingJob = null
        lastStreamInitFailure = null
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
        authoritativeDurationMs = 0L
        trackTitle = ""
        artistName = ""
        bitrate = null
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
        if (isPlaying && !isPaused) pause() else play()
    }

    internal fun pause() {
        wasInterruptedBySystem = false
        if (!isPlaying || isPaused) return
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
        val track = if (restoringUpNext) upNextQueue.state.current?.track ?: initial else initial
        if (!restoringUpNext) upNextQueue.restoreOriginalTrack(initial)
        trackId = track.id
        trackTitle = track.title
        artistName = track.artists.joinToString { it.name }.ifBlank { "Unknown Artist" }
        albumId = track.albums.firstOrNull()?.id
        durationMs = track.durationMs
        authoritativeDurationMs = track.durationMs.takeIf { it > 0L } ?: 0L
        positionMs = 0L
        coverUri = track.coverUri
        isPlaying = false
        isPaused = false
    }

    internal fun refreshRestoredTrackMetadata(track: FullTrackInfo) {
        if (trackId != track.id) return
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
        queueSelection: Boolean = false
    ) {
        if (confirmedPlayTrackId != null && confirmedPlayTrackId != targetTrackId) {
            flushPlaybackOutcome(completed = false)
        }
        if (isManualSelection) clearUpNextForSelection()
        restoringUpNext = false
        if (!isManualSelection && !queueSelection) {
            val info = findTrackInfo(targetTrackId) ?: FullTrackInfo(id = targetTrackId, title = targetTrackTitle)
            upNextQueue.normalTrackSelected(info)
        }
        if (crossfadeMs <= 0L) {
            hasTriggeredAutoAdvance = false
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
        coverUri = targetCoverUri ?: targetInfo?.coverUri
        if (isManualSelection) {
            val currentId = trackId
            if (currentId != null && currentId != targetTrackId) {
                queueManager.recordPlayed(currentId)
                queueManager.clearForwardHistory()
            }
        }
        // Обновляем отображаемый трек сразу, чтобы быстрые свайпы и клики планировались уже от него, не дожидаясь IO.
        trackId = targetTrackId
        albumId = resolvedAlbumId
        trackTitle = cleanTitle
        artistName = cleanArtist
        positionMs = 0L
        durationMs = knownDuration
        authoritativeDurationMs = knownDuration

        playTrackJob?.cancel()
        errorHandlingJob?.cancel()
        errorHandlingJob = null
        lastStreamInitFailure = null
        preloader.cancel()
        io.github.audiz.dsp.AudioVisualizer.resetTrackAudibility()
        preloader.keepOnlyFor(targetTrackId)
        setLoadingFor(source)

        var thisJob: Job? = null
        thisJob = scope.launch {
            val musicStoragePath = localTrackResolver.getMusicStoragePath()
            val selectedQuality = getSelectedQuality()
            var isStreamingStarted = false
            try {
                val preloaded = preloadedAudio
                val existingFilePath = withContext(DispatcherIO) {
                    preloaded?.filePath?.takeIf {
                        preloaded.trackId == targetTrackId && preloaded.quality == selectedQuality && localFileExists(it)
                    } ?: localTrackResolver.findLocalTrackFile(targetTrackId, cleanArtist, cleanTitle, selectedQuality)
                }

                if (existingFilePath != null) {
                    println("▶️ Играем с диска: $existingFilePath")
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                    trackId = targetTrackId
                    albumId = resolvedAlbumId
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    currentPlayingFilePath = existingFilePath
                    currentPlayingSizeBytes = withContext(DispatcherIO) { getFileSize(existingFilePath).takeIf { it > 0 } }
                    isCurrentTrackHQ = (selectedQuality == "2") && existingFilePath.contains("HQ", ignoreCase = true)
                    val knownDuration = resolveKnownDurationMs(targetTrackId)
                    positionMs = 0L
                    durationMs = knownDuration
                    if (knownDuration > 0L) authoritativeDurationMs = knownDuration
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

                // 2.2. Ленивый резолв рекомендаций Deezer (dz:...) в реальный воспроизводимый источник
                var effectiveTrackId = targetTrackId
                var effectiveAlbumId = resolvedAlbumId
                if (io.github.audiz.external.deezer.DeezerRecommendationClient.isDeezerTrackId(effectiveTrackId)) {
                    val resolved = resolveDeezerTrackForPlayback(effectiveTrackId, cleanArtist, cleanTitle)
                    if (resolved == null) {
                        io.github.audiz.util.AppLogger.w("PlaybackManager", "Не удалось найти поток для Deezer-трека: $cleanArtist — $cleanTitle")
                        skipFailedUpNext(targetTrackId)
                        releasePlaybackWakeLock()
                        isNextLoading = false
                        isPrevLoading = false
                        isPlayLoading = false
                        return@launch
                    }
                    effectiveTrackId = resolved.first
                    if (effectiveAlbumId == null) effectiveAlbumId = resolved.second
                    waveBridge?.onTrackIdResolved(targetTrackId, effectiveTrackId)
                    upNextQueue.bindResolvedTrackId(targetTrackId, effectiveTrackId)
                    standaloneTrack?.let { standalone ->
                        if (PlaybackQueueManager.isSameTrack(standalone, targetTrackId) && standalone.realId != effectiveTrackId) {
                            standaloneTrack = standalone.copy(realId = effectiveTrackId)
                        }
                    }
                }

                // 2.5. Быстрая проверка доступности YouTube до запуска прокси/FFmpeg (исключает 3-минутные таймауты).
                if (io.github.audiz.external.isYouTubeTrackId(effectiveTrackId)) {
                    val ytAvailable = checkYouTubeAvailable?.invoke() ?: true
                    if (!ytAvailable) {
                        io.github.audiz.util.AppLogger.w(
                            "PlaybackManager",
                            "Остановка воспроизведения [$effectiveTrackId]: YouTube недоступен по результатам проверки"
                        )
                        audioPlayer.stop()
                        isPlaying = false
                        isPaused = false
                        isNextLoading = false
                        isPrevLoading = false
                        isPlayLoading = false
                        releasePlaybackWakeLock()
                        systemMediaControls.updatePlaybackState(false, false, positionMs)
                        onError("YouTube недоступен — проверьте прокси или VPN в настройках")
                        return@launch
                    }
                }

                val isPreloadedInMemory = preloaded?.trackId == effectiveTrackId && preloaded.quality == selectedQuality && preloaded.audioData != null

                if (!isPreloadedInMemory && LocalStreamProxy.isRunning()) {
                    trackId = effectiveTrackId
                    albumId = effectiveAlbumId
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    val knownDuration = resolveKnownDurationMs(effectiveTrackId, targetTrackId)
                    positionMs = 0L
                    durationMs = knownDuration
                    authoritativeDurationMs = knownDuration
                    bitrate = DownloadedAudioWriter.defaultBitrate(selectedQuality)
                    isCurrentTrackHQ = (selectedQuality == "2")
                    currentPlayingFilePath = null
                    currentPlayingSizeBytes = null

                    if (lastStreamWarningTrackId == effectiveTrackId) {
                        LocalStreamProxy.invalidateSession(effectiveTrackId)
                    }
                    val streamUrl = LocalStreamProxy.getStreamUrl(
                        trackId = effectiveTrackId,
                        quality = selectedQuality,
                        title = cleanTitle,
                        artist = cleanArtist
                    )
                    println("⚡ [Стриминг] Мгновенный запуск потока через LocalStreamProxy: $streamUrl")
                    isStreamingStarted = true
                    startPlayerWithNormalization(effectiveTrackId, effectiveCrossfade) {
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
                        effectiveTrackId,
                        coverUri,
                        isLiked = isTrackLiked?.invoke(effectiveTrackId) == true
                    )
                    systemMediaControls.updatePlaybackState(true, false, 0L)
                    onTrackStarted?.invoke(effectiveTrackId, cleanTitle, cleanArtist, coverUri, isWave, source)
                    startProgressPolling()
                    preloader.clearAudio()
                    // Предзагрузку следующего стрима запускаем только после подтверждённого старта текущего (onPlaybackStarted),
                    // чтобы при ошибках/медленном старте не удваивать поток запросов к YouTube.
                    queueManager.plannedNextTrack = calculateNextTrackCandidate()
                    io.github.audiz.ui.CoverImageLoader.prefetch(queueManager.plannedNextTrack?.coverUri)
                    return@launch
                }

                val audioData = if (isPreloadedInMemory) {
                    println("⚡ [Предзагрузка] Используем готовое аудио из памяти для: $cleanTitle")
                    preloaded.audioData
                } else {
                    repository.downloadTrackAudio(effectiveTrackId, quality = selectedQuality)
                }
                preloader.clearAudio()

                trackId = effectiveTrackId
                albumId = effectiveAlbumId
                trackTitle = cleanTitle
                artistName = cleanArtist
                applyDownloadedAudioInfo(audioData, effectiveTrackId, selectedQuality)

                if (isRecordToDisk() && !isRecordOnlyListened() && musicStoragePath.isNotBlank()) {
                    val savedPath = audioWriter.save(effectiveTrackId, cleanTitle, cleanArtist, selectedQuality, audioData, coverUri)
                    localTrackResolver.invalidateCache()
                    onTrackSavedToDisk?.invoke()
                    val resolvedFile = localTrackResolver.findLocalTrackFile(
                        trackId = effectiveTrackId,
                        artist = cleanArtist,
                        title = cleanTitle,
                        selectedQuality = selectedQuality
                    ) ?: savedPath
                    currentPlayingFilePath = resolvedFile
                    trackLoudnessStore?.recordSavedTrack(
                        filePath = resolvedFile,
                        artist = cleanArtist,
                        title = cleanTitle,
                        loudnessDb = audioData.loudnessDb ?: streamLoudnessDbCache[effectiveTrackId],
                        r128 = findTrackInfo(effectiveTrackId)?.r128,
                    )
                    startPlayerWithNormalization(effectiveTrackId, effectiveCrossfade, audioData.loudnessDb) {
                        audioPlayer.playFromFile(resolvedFile, effectiveCrossfade)
                    }
                } else {
                    println("💾 Record to disk выключен: воспроизводим трек без сохранения в библиотеку")
                    currentPlayingFilePath = null
                    startPlayerWithNormalization(effectiveTrackId, effectiveCrossfade, audioData.loudnessDb) {
                        audioPlayer.playFromBytes(audioData.result, effectiveCrossfade)
                    }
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
                    effectiveTrackId,
                    coverUri,
                    isLiked = isTrackLiked?.invoke(effectiveTrackId) == true
                )
                systemMediaControls.updatePlaybackState(true, false, 0L)
                onTrackStarted?.invoke(effectiveTrackId, cleanTitle, cleanArtist, coverUri, isWave, source)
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
        wasInterruptedBySystem = false
        playTrackJob?.cancel()
        errorHandlingJob?.cancel()
        errorHandlingJob = null
        setLoadingFor(source)
        var thisJob: Job? = null
        thisJob = scope.launch {
            val cleanArtist = targetArtistName.trim()
            val cleanTitle = targetTrackTitle.trim()
            val musicStoragePath = localTrackResolver.getMusicStoragePath()
            try {
                val existingFilePath = localTrackResolver.findLocalTrackFile(
                    trackId = targetTrackId,
                    artist = cleanArtist,
                    title = cleanTitle,
                    selectedQuality = "1"
                )
                val knownDuration = resolveKnownDurationMs(targetTrackId)

                if (existingFilePath != null) {
                    println("▶️ Играем LQ с диска: $existingFilePath")
                    isNextLoading = false
                    isPrevLoading = false
                    isPlayLoading = false
                    trackId = targetTrackId
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    currentPlayingFilePath = existingFilePath
                    positionMs = 0L
                    durationMs = knownDuration
                    authoritativeDurationMs = knownDuration
                    currentPlayingSizeBytes = getFileSize(existingFilePath).takeIf { it > 0 }
                    bitrate = DownloadedAudioWriter.bitrateFromSize(currentPlayingSizeBytes, durationMs) ?: 192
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
                    trackTitle = cleanTitle
                    artistName = cleanArtist
                    positionMs = 0L
                    durationMs = knownDuration
                    authoritativeDurationMs = knownDuration
                    bitrate = 192
                    isCurrentTrackHQ = false
                    currentPlayingFilePath = null
                    currentPlayingSizeBytes = null

                    if (lastStreamWarningTrackId == targetTrackId) {
                        LocalStreamProxy.invalidateSession(targetTrackId)
                    }
                    val streamUrl = LocalStreamProxy.getStreamUrl(
                        trackId = targetTrackId,
                        quality = "1",
                        title = cleanTitle,
                        artist = cleanArtist
                    )
                    println("⚡ [Стриминг LQ] Запуск потока через LocalStreamProxy: $streamUrl")
                    startPlayerWithNormalization(targetTrackId, 0L) {
                        audioPlayer.playFromUrl(streamUrl)
                    }

                    val resolvedCoverUri = findTrackInfo(targetTrackId)?.coverUri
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
                    preloader.clearAudio()
                    planNextAndPreload()
                    return@launch
                }

                println("📥 Скачиваем LQ трек...")
                val audioData = repository.downloadTrackAudio(targetTrackId, quality = "1")

                trackId = targetTrackId
                trackTitle = cleanTitle
                artistName = cleanArtist
                applyDownloadedAudioInfo(audioData, targetTrackId, quality = "1")

                if (isRecordToDisk() && !isRecordOnlyListened() && musicStoragePath.isNotBlank()) {
                    val savedPath = audioWriter.save(targetTrackId, cleanTitle, cleanArtist, "1", audioData, coverUri)
                    onTrackSavedToDisk?.invoke()
                    val resolvedFile = localTrackResolver.findLocalTrackFile(
                        trackId = targetTrackId,
                        artist = cleanArtist,
                        title = cleanTitle,
                        selectedQuality = "1"
                    ) ?: savedPath
                    currentPlayingFilePath = resolvedFile
                    trackLoudnessStore?.recordSavedTrack(
                        filePath = resolvedFile,
                        artist = cleanArtist,
                        title = cleanTitle,
                        loudnessDb = audioData.loudnessDb ?: streamLoudnessDbCache[targetTrackId],
                        r128 = findTrackInfo(targetTrackId)?.r128,
                    )
                    startPlayerWithNormalization(targetTrackId, 0L, audioData.loudnessDb) {
                        audioPlayer.playFromFile(resolvedFile)
                    }
                } else {
                    currentPlayingFilePath = null
                    startPlayerWithNormalization(targetTrackId, 0L, audioData.loudnessDb) {
                        audioPlayer.playFromBytes(audioData.result)
                    }
                }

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

    private fun startProgressPolling() {
        progressJob?.cancel()
        trackStartSystemTime = currentTimeMillis()
        progressJob = scope.launch {
            var hasStartedPlaying = false
            var checksWithoutPlaying = 0

            while (true) {
                delay(250)
                val isAudioPlaying = audioPlayer.isPlaying()

                if (isAudioPlaying) {
                    hasStartedPlaying = true
                    checksWithoutPlaying = 0
                    positionMs = audioPlayer.getCurrentPositionMs()
                    if (positionMs > 0L) transitionLead.onAudioAdvancing()
                    val audioDur = audioPlayer.getDurationMs()
                    val isAnomalousPlayerDuration = authoritativeDurationMs > 0L &&
                        audioDur > (authoritativeDurationMs * 1.35).toLong()
                    if (audioDur > 0 && durationMs != audioDur && !isAnomalousPlayerDuration) {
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
                        if (currentPlayingFilePath == null &&
                            isRecordToDisk() &&
                            isRecordOnlyListened() &&
                            activeId != null &&
                            !activeId.startsWith("local:") &&
                            savedAtListenedThresholdTrackId != activeId &&
                            confirmedPlayDurationMs > 0L &&
                            confirmedListenedMs >= (confirmedPlayDurationMs * 0.80).toLong()
                        ) {
                            savedAtListenedThresholdTrackId = activeId
                            if (LocalStreamProxy.isRunning()) {
                                LocalStreamProxy.onTrackCompleted(activeId, if (isCurrentTrackHQ) "2" else "1")
                            }
                        }
                    }
                    val playedSinceStartMs = currentTimeMillis() - trackStartSystemTime

                    // Сбрасываем флаг автоперехода только когда новый трек уверенно заиграл (> 2.5 сек)
                    if (hasTriggeredAutoAdvance && playedSinceStartMs > 1500L && (positionMs > 2500L || (totalDur in 1..5000L && positionMs > totalDur / 2))) {
                        hasTriggeredAutoAdvance = false
                    }

                    if ((bitrate == null || bitrate == 0) && durationMs > 0) {
                        val sizeBytes = currentPlayingSizeBytes
                            ?: currentPlayingFilePath?.let { getFileSize(it) }?.takeIf { it > 0 }
                        if (sizeBytes != null && sizeBytes > 0) {
                            val calculated = ((sizeBytes * 8) / durationMs).toInt()
                            if (calculated > 0) {
                                bitrate = calculated
                            }
                        }
                        if (bitrate == null || bitrate == 0) {
                            bitrate = if (isCurrentTrackHQ) 320 else 192
                        }
                    }

                    val crossfadeMs = crossfadeSeconds * 1000L
                    val maxAllowedCrossfade = (totalDur * 0.35f).toLong()
                    val effectiveCrossfadeMs = effectiveCrossfadeMs(totalDur)
                    val isNextLocal = isNextTrackLocal()
                    val isNextPreloaded = isNextTrackPreloaded()

                    val leadHeadroomMs = transitionLead.leadMs(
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
                    val isSilenceAtTail = io.github.audiz.dsp.AudioVisualizer.isSilenceDetectedInTail(positionMs, totalDur)
                    val isNearTrackEnd = if (crossfadeMs > 0L) {
                        positionMs >= (totalDur - triggerThresholdMs)
                    } else {
                        false
                    }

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
                        if (checksWithoutPlaying < 48) { // 12 секунд на сетевой запуск и буферизацию
                            continue
                        }
                        println("PlaybackManager: Трек не запустился за 12 секунд -> ошибка запуска")
                        handleTrackFinished(isNaturalCompletion = false)
                        break
                    }

                    // Трек уже играл, но временно не играет (буферизация, системная пауза или естественный конец)
                    val currentPos = audioPlayer.getCurrentPositionMs()
                    val totalDur = if (durationMs > 0) durationMs else audioPlayer.getDurationMs()
                    val nearEndThreshold = if (crossfadeSeconds > 0) ((crossfadeSeconds * 1000L) + 3000L).coerceAtMost((totalDur * 0.45f).toLong()) else 3500L
                    val isNearEnd = totalDur > 0 && (currentPos >= (totalDur - nearEndThreshold) || (totalDur > 10000L && currentPos >= totalDur * 0.95f))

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

    internal suspend fun handlePlaybackError(errorMsg: String) {
        println("PlaybackManager: ⚠️ Ошибка воспроизведения: $errorMsg (trackId=$trackId, currentPlayingFilePath=$currentPlayingFilePath)")
        val currentId = trackId
        val currentTitle = trackTitle
        val currentArtist = artistName

        val initFailure = lastStreamInitFailure?.takeIf {
            it.trackId == currentId && it.recordedAt.elapsedNow() < 15.seconds
        }
        // Если LocalStreamProxy только что не смог извлечь YouTube-поток, повторный downloadTrackAudio прогонит
        // те же профили YouTubeExtractor во второй раз и только усилит антибот-троттлинг.
        val skipRedundantYouTubeDownload = currentId != null &&
            io.github.audiz.external.isYouTubeTrackId(currentId) &&
            initFailure != null

        if (currentId != null &&
            !currentId.startsWith("local:") &&
            currentPlayingFilePath == null &&
            !isFallbackDownloading &&
            !skipRedundantYouTubeDownload
        ) {
            println("PlaybackManager: 🔄 Потоковое воспроизведение не удалось. Переключаемся на прямое скачивание для трека $currentTitle ($currentId)...")
            isFallbackDownloading = true
            try {
                val selectedQuality = getSelectedQuality()
                val audioData = repository.downloadTrackAudio(currentId, quality = selectedQuality)

                if (trackId != currentId) {
                    println("PlaybackManager: Трек сменился во время фоллбэк-скачивания ($currentId -> $trackId), отменяем воспроизведение")
                    return
                }

                val cleanTitle = currentTitle.trim()
                val cleanArtist = currentArtist.trim()
                applyDownloadedAudioInfo(audioData, currentId, selectedQuality)

                if (isRecordToDisk() && !isRecordOnlyListened()) {
                    val filePath = audioWriter.save(currentId, cleanTitle, cleanArtist, selectedQuality, audioData, coverUri)
                    onTrackSavedToDisk?.invoke()
                    currentPlayingFilePath = filePath
                    trackLoudnessStore?.recordSavedTrack(
                        filePath = filePath,
                        artist = cleanArtist,
                        title = cleanTitle,
                        loudnessDb = audioData.loudnessDb ?: streamLoudnessDbCache[currentId],
                        r128 = findTrackInfo(currentId)?.r128,
                    )
                    startPlayerWithNormalization(currentId, 0L, audioData.loudnessDb) {
                        audioPlayer.playFromFile(filePath, 0L)
                    }
                } else {
                    currentPlayingFilePath = null
                    startPlayerWithNormalization(currentId, 0L, audioData.loudnessDb) {
                        audioPlayer.playFromBytes(audioData.result, 0L)
                    }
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
                    currentId,
                    coverUri,
                    isLiked = isTrackLiked?.invoke(currentId) == true
                )
                systemMediaControls.updatePlaybackState(true, false, 0L)
                startProgressPolling()
                planNextAndPreload()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("PlaybackManager: ❌ Прямое скачивание после ошибки стриминга завершилось ошибкой: ${e.message}")
            } finally {
                isFallbackDownloading = false
            }
        }

        if (currentId != null && trackId != currentId) {
            return
        }

        if (isCurrentTrackHQ &&
            currentId != null &&
            !currentId.startsWith("local:") &&
            !io.github.audiz.external.isExternalTrackId(currentId) &&
            !hasAttemptedLqFallback
        ) {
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
        val fullError = when {
            isYouTubeBotCheckText(initFailure?.errorMessage) -> YOUTUBE_BOT_CHECK_ERROR_MESSAGE
            looksLikeNetworkText(errorMsg) || looksLikeNetworkText(initFailure?.errorMessage) -> NETWORK_ERROR_MESSAGE
            else -> "Ошибка воспроизведения: $errorMsg"
        }
        io.github.audiz.util.AppLogger.e("PlaybackManager", fullError)
        onError(fullError)
        trackId?.let { skipFailedUpNext(it) }
    }

    fun handleTrackFinished(isNaturalCompletion: Boolean = false) {
        scope.launch {
            if (!isPlaying && !isNaturalCompletion) return@launch
            if (isSeeking) return@launch

            val wasAutoTriggered = hasTriggeredAutoAdvance
            hasTriggeredAutoAdvance = true
            acquirePlaybackWakeLock()

            progressJob?.cancel()
            val prevId = trackId
            val prevTitle = trackTitle
            val prevArtist = artistName
            val prevPositionMs = positionMs
            val prevDurationMs = durationMs
            val interruptedByStreamFailure = isNaturalCompletion &&
                currentPlayingFilePath == null &&
                prevId != null &&
                lastStreamWarningTrackId == prevId &&
                lastStreamWarningAt?.elapsedNow()?.let { it < 20.seconds } == true &&
                prevDurationMs > 15_000L &&
                prevPositionMs < prevDurationMs - 12_000L
            isPlaying = false
            trackId = null
            if (!interruptedByStreamFailure) {
                positionMs = durationMs
            }

            if (prevId != null) {
                if (interruptedByStreamFailure) {
                    LocalStreamProxy.invalidateSession(prevId)
                    advanceAfterTrackEnd(prevId, 0L, finished = false)
                } else if (isNaturalCompletion) {
                    val allowCompleteSave = !isRecordOnlyListened() ||
                        savedAtListenedThresholdTrackId == prevId ||
                        (confirmedPlayDurationMs > 0L && confirmedListenedMs >= (confirmedPlayDurationMs * 0.80).toLong())
                    if (allowCompleteSave && LocalStreamProxy.isRunning()) {
                        LocalStreamProxy.onTrackCompleted(prevId, if (isCurrentTrackHQ) "2" else "1")
                    }
                    val naturalCrossfadeMs = if (wasAutoTriggered) {
                        (crossfadeSeconds * 1000L).takeIf { it > 0L } ?: 0L
                    } else {
                        0L // Если трек физически уже завершился (EOF) до автоперехода — играем следующий сразу на 100% громкости
                    }
                    advanceAfterTrackEnd(prevId, naturalCrossfadeMs)
                } else {
                    if (upNextQueue.state.current?.inserted == true) {
                        onError("Не удалось воспроизвести трек очереди: $prevTitle")
                        skipFailedUpNext(prevId)
                        return@launch
                    }
                    println("⚠️ Трек упал или не смог запуститься.")
                    if (prevId.startsWith("local:")) {
                        onError("Ошибка: не удалось воспроизвести локальный файл.")
                        playNextTrack(prevId, source = TrackPlaySource.PLAY, crossfadeMs = 0L)
                    } else if (isCurrentTrackHQ) {
                        println("♻️ Fallback: Пытаемся скачать и воспроизвести LQ версию...")
                        isCurrentTrackHQ = false
                        playTrackForceLQ(prevId, prevTitle, prevArtist, source = TrackPlaySource.PLAY)
                    } else {
                        onError("Ошибка: не удалось воспроизвести трек даже в LQ.")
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
    fun playPrevTrack(currentId: String? = trackId, source: TrackPlaySource = TrackPlaySource.PREV) {
        try {
            val now = currentTimeMillis()
            val currentPos = if (positionMs > 0L) positionMs else audioPlayer.getCurrentPositionMs()
            val timeSinceLastPrev = now - lastPrevClickTimestamp

            if (trackId != null && currentPos > PREV_RESTART_THRESHOLD_MS && timeSinceLastPrev > PREV_DOUBLE_CLICK_WINDOW_MS) {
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

    private fun planNextAndPreload() {
        queueManager.plannedNextTrack = calculateNextTrackCandidate()
        schedulePreload()
    }

    private fun applyDownloadedAudioInfo(audio: DownloadedTrackAudio, forTrackId: String, quality: String) {
        positionMs = 0L
        durationMs = resolveKnownDurationMs(forTrackId)
        currentPlayingSizeBytes = audio.result.size.toLong()
        bitrate = DownloadedAudioWriter.resolveBitrate(audio, durationMs) ?: DownloadedAudioWriter.defaultBitrate(quality)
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
        preloader.reset()
        plannedNextTrack = null
        playTrackJob?.cancel()
        errorHandlingJob?.cancel()
        progressJob?.cancel()
        audioPlayer.release()
        systemMediaControls.release()
        LocalStreamProxy.stop()
    }
}

internal const val NETWORK_ERROR_MESSAGE = "Нет соединения с интернетом — не удалось загрузить трек"
internal const val YOUTUBE_BOT_CHECK_ERROR_MESSAGE =
    "YouTube запросил проверку «вы не бот» — смените сервер прокси/VPN или настройте PO Token"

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
