package io.github.audiz.wave

import io.github.audiz.player.NETWORK_ERROR_MESSAGE
import io.github.audiz.player.looksLikeNetworkError
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import io.github.audiz.DispatcherIO
import kotlinx.coroutines.withContext
import io.github.audiz.TrackPlaySource
import io.github.audiz.api.MusicRepository
import io.github.audiz.api.RotorFeedbackItem
import io.github.audiz.api.WaveCatalogParser
import io.github.audiz.models.RotorSessionResponse
import io.github.audiz.models.WavePersonalCatalog
import io.github.audiz.models.WaveThemeCategory
import io.github.audiz.models.WaveThemeOption
import io.github.audiz.api.currentIsoUtcTimestamp
import io.github.audiz.api.generatePlayUuid
import io.github.audiz.loadWaveCatalogCache
import io.github.audiz.models.LastPlaybackSession
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.PlaybackManager
import io.github.audiz.player.PlaybackQueueManager
import io.github.audiz.player.WavePlaybackBridge
import io.github.audiz.AppConfigKeys
import io.github.audiz.loadAppConfig
import io.github.audiz.releasePlaybackWakeLock
import io.github.audiz.saveAppConfig
import io.github.audiz.saveWaveCatalogCache
import io.github.audiz.models.ThematicWavePreset
import io.github.audiz.currentTimeMillis
import io.github.audiz.util.AppLogger
import io.github.audiz.wave.ai.AiDailyWaveCard
import io.github.audiz.wave.ai.AiRecoveryStrategy
import io.github.audiz.wave.ai.AiTimelineEntry
import io.github.audiz.wave.ai.AiTimelineVerdict
import io.github.audiz.wave.ai.AiWaveCoordinator
import io.github.audiz.wave.ai.AiWaveSessionContext
import io.github.audiz.wave.ai.PersistedAiWaveContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class WaveManager(
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    private val getAccessToken: () -> String,
    private val onTrackLiked: ((String) -> Unit)? = null,
    private val onError: ((String) -> Unit)? = null,
    private val restoreTrackDetails: suspend (String) -> FullTrackInfo? = { id ->
        if (getAccessToken().isBlank()) null
        else repository.getTracksDetails(listOf(id)).result.firstOrNull { it.id == id }
    },
    private val shouldSkipRecommendedTrack: ((FullTrackInfo) -> Boolean)? = null,
    private val isRecentRepeat: (FullTrackInfo) -> Boolean = { false },
    private val awaitRecentHistory: suspend () -> Unit = {},
    private val getMusicStoragePath: () -> String = { "" },
    private val ourWaveEngineProvider: (() -> OurWaveEngine)? = null,
    private val onStationArtistsLoaded: ((List<String>) -> Unit)? = null,
    private val onWaveAnchorSkip: ((anchorArtists: List<String>, skippedArtist: String) -> Unit)? = null,
    private val onWaveAnchorPositive: ((anchorTracks: List<FullTrackInfo>, targetTrack: FullTrackInfo, liked: Boolean) -> Unit)? = null,
    private val onResetYouTubeAvailability: (() -> Unit)? = null,
    private val canReprobeYouTubeNow: (() -> Boolean)? = null,
) : WavePlaybackBridge {
    private val ourWaveEngine: OurWaveEngine? by lazy { ourWaveEngineProvider?.invoke() }
    private val ourWaveSessionMood = OurWaveSessionMood()
    private var ourWaveTraceLogger: OurWaveTraceLogger? = null
    private var aiWaveCoordinatorProvider: (() -> AiWaveCoordinator)? = null
    private val aiWaveCoordinator: AiWaveCoordinator?
        get() = aiWaveCoordinatorProvider?.invoke()
    private var playbackManager: PlaybackManager? = null

    var activeAiWaveContext by mutableStateOf<AiWaveSessionContext?>(null)
        private set
    private val recentAiTimeline = ArrayDeque<AiTimelineEntry>()
    private var outcomesSinceLastAiRecovery: Int = AI_RECOVERY_MIN_GAP
    private var lastAiRecoveryAtMs: Long = 0L
    private var preLockedTrackId: String? = null
    private var activeTailRebuildHasAiRecovery: Boolean = false
    private var activeTailRebuildPhase: WaveMoodPhase? = null
    private var tailRebuildToken: Long = 0L

    internal fun attachOurWaveTraceLogger(logger: OurWaveTraceLogger) {
        this.ourWaveTraceLogger = logger
    }

    internal fun attachAiWaveCoordinator(provider: () -> AiWaveCoordinator) {
        this.aiWaveCoordinatorProvider = provider
    }

    fun attachPlayback(playback: PlaybackManager) {
        this.playbackManager = playback
    }

    var ynisonWaveSessionId by mutableStateOf<String?>(null)
        private set
    var isFetchingYnison by mutableStateOf(false)
        private set
    var ynisonHost by mutableStateOf<String?>(null)
        private set
    var ynisonError by mutableStateOf<String?>(null)
        private set

    var waveRadioSessionId by mutableStateOf<String?>(null)
        private set
    var waveBatchId by mutableStateOf<String?>(null)
        private set
    override val waveTracks: SnapshotStateList<FullTrackInfo> = mutableStateListOf()
    override var waveCurrentIndex by mutableStateOf(0)
        private set
    override var isWaveMode by mutableStateOf(false)
        private set
    var isWaveLoading by mutableStateOf(false)
        private set

    var currentWaveTitle by mutableStateOf<String?>(null)
        private set
    var currentWaveSeeds by mutableStateOf<List<String>>(emptyList())
        private set
    var effectiveWaveSource by mutableStateOf<WaveEngineSource?>(null)
        private set
    var isWaveFallback by mutableStateOf(false)
        private set
    val activeWaveSource: WaveEngineSource
        get() = effectiveWaveSource ?: resolveWaveEngineSource(currentWaveSeeds)

    companion object {
        private const val MAX_WAVE_PAST_TRACKS = 20
        private const val MAX_AI_TIMELINE_ENTRIES = 12
        private const val AI_RECOVERY_MIN_GAP = 4
        private const val AI_RECOVERY_COOLDOWN_MS = 50_000L
        val ALL_STYLE_PRESETS: List<ThematicWavePreset> = listOf(
            ThematicWavePreset("Рок", listOf("genre:rock")),
            ThematicWavePreset("Поп", listOf("genre:pop")),
            ThematicWavePreset("Поп-рок", listOf("genre:pop-rock")),
            ThematicWavePreset("Хип-хоп", listOf("genre:rap")),
            ThematicWavePreset("Электроника", listOf("genre:electronic")),
            ThematicWavePreset("Метал", listOf("genre:metal")),
            ThematicWavePreset("Джаз", listOf("genre:jazz")),
            ThematicWavePreset("Инди", listOf("genre:indie")),
            ThematicWavePreset("Панк", listOf("genre:punk")),
            ThematicWavePreset("Lo-Fi", listOf("genre:lofi")),
            ThematicWavePreset("Классика", listOf("genre:classical")),
            ThematicWavePreset("R&B", listOf("genre:rnb")),
            ThematicWavePreset("Фолк", listOf("genre:folk")),
            ThematicWavePreset("Саундтреки", listOf("genre:soundtrack")),
            ThematicWavePreset("Диско", listOf("genre:disco")),
            ThematicWavePreset("Блюз", listOf("genre:blues")),
            ThematicWavePreset("Альтернатива", listOf("genre:alternative")),
            ThematicWavePreset("Эмбиент", listOf("genre:ambient")),
            ThematicWavePreset("Регги", listOf("genre:reggae")),
            ThematicWavePreset("Синти-поп", listOf("genre:synthpop")),
            ThematicWavePreset("Фанк", listOf("genre:funk"))
        )

        val LOCAL_FALLBACK_CATEGORIES: List<WaveThemeCategory> = listOf(
            WaveThemeCategory(
                id = "diversity",
                title = "Характер",
                items = listOf(
                    WaveThemeOption("diversity:discover", "Незнакомое", listOf("diversity:discover"), "diversity"),
                    WaveThemeOption("diversity:favorite", "Любимое", listOf("diversity:favorite"), "diversity"),
                    WaveThemeOption("diversity:popular", "Популярное", listOf("diversity:popular"), "diversity")
                )
            ),
            WaveThemeCategory(
                id = "mood",
                title = "Настроение",
                items = listOf(
                    WaveThemeOption("mood:active", "Бодрое", listOf("mood:active"), "mood"),
                    WaveThemeOption("mood:calm", "Спокойное", listOf("mood:calm"), "mood"),
                    WaveThemeOption("mood:fun", "Весёлое", listOf("mood:fun"), "mood"),
                    WaveThemeOption("mood:sad", "Грустное", listOf("mood:sad"), "mood")
                )
            ),
            WaveThemeCategory(
                id = "language",
                title = "Язык",
                items = listOf(
                    WaveThemeOption("language:russian", "На русском", listOf("language:russian"), "language"),
                    WaveThemeOption("language:not-russian", "Иностранное", listOf("language:not-russian"), "language")
                )
            ),
            WaveThemeCategory(
                id = "genre",
                title = "Жанры",
                items = ALL_STYLE_PRESETS.map { preset ->
                    WaveThemeOption(
                        id = preset.seeds.joinToString(","),
                        title = preset.title,
                        seeds = preset.seeds,
                        categoryId = "genre",
                        subtitle = preset.subTitle
                    )
                }
            )
        )
    }

    val personalWaveStations: SnapshotStateList<WaveThemeOption> = mutableStateListOf()
    val waveCategories: SnapshotStateList<WaveThemeCategory> = mutableStateListOf<WaveThemeCategory>().apply {
        addAll(LOCAL_FALLBACK_CATEGORIES)
    }
    var isWaveCatalogLoading by mutableStateOf(false)
        private set
    private var waveCatalogJob: Job? = null

    fun loadWaveCatalog(forceRefresh: Boolean = false) {
        if (!forceRefresh && waveCatalogJob?.isActive == true) return
        waveCatalogJob?.cancel()
        waveCatalogJob = scope.launch {
            isWaveCatalogLoading = true
            try {
                val storagePath = getMusicStoragePath()
                if (personalWaveStations.isEmpty() && storagePath.isNotBlank()) {
                    val cached = try {
                        withContext(DispatcherIO) { loadWaveCatalogCache(storagePath) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    if (cached != null && !cached.isEmpty) {
                        applyWaveCatalog(cached)
                    }
                }

                if (getAccessToken().isNotBlank()) {
                    try {
                        val catalog = withContext(DispatcherIO) {
                            repository.getWavePersonalCatalog()
                        }
                        if (!catalog.isEmpty) {
                            applyWaveCatalog(catalog)
                            if (storagePath.isNotBlank()) {
                                withContext(DispatcherIO) {
                                    saveWaveCatalogCache(storagePath, catalog)
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        AppLogger.e("WaveManager", "Ошибка загрузки каталога тем Волны: ${e.message}", e)
                    }
                }
            } finally {
                isWaveCatalogLoading = false
            }
        }
    }

    private fun applyWaveCatalog(catalog: WavePersonalCatalog) {
        if (catalog.personalStations.isNotEmpty()) {
            personalWaveStations.clear()
            personalWaveStations.addAll(catalog.personalStations)
        }
        val merged = WaveCatalogParser.mergeCategories(catalog.categories + LOCAL_FALLBACK_CATEGORIES)
        if (merged.isNotEmpty()) {
            waveCategories.clear()
            waveCategories.addAll(merged)
        }
    }

    fun buildQuickWaveChips(
        artistWaves: List<WaveThemeOption> = emptyList(),
        limit: Int = 4,
        includeYouTube: Boolean = true,
    ): List<ThematicWavePreset> {
        val result = mutableListOf<ThematicWavePreset>()
        val seenSeeds = mutableSetOf<List<String>>()
        fun addUnique(preset: ThematicWavePreset): Boolean {
            if (preset.seeds.isEmpty() || !seenSeeds.add(preset.seeds)) return false
            if (!includeYouTube && resolveWaveEngineSource(preset.seeds) == WaveEngineSource.OUR_YOUTUBE) return false
            result.add(preset)
            return result.size >= limit
        }

        for (recent in recentThematicWaves.take(2)) {
            if (addUnique(recent)) return result
        }
        personalWaveStations.firstOrNull()?.let { station ->
            if (addUnique(ThematicWavePreset(station.title, station.seeds, station.subtitle))) return result
        }
        waveCategories.firstOrNull { it.id == "diversity" || it.id == "mood" }?.items?.firstOrNull()?.let { option ->
            if (addUnique(ThematicWavePreset(option.title, option.seeds, option.subtitle))) return result
        }
        artistWaves.firstOrNull()?.let { artist ->
            if (addUnique(ThematicWavePreset(artist.title, artist.seeds, artist.subtitle))) return result
        }
        for (station in personalWaveStations.drop(1)) {
            if (addUnique(ThematicWavePreset(station.title, station.seeds, station.subtitle))) return result
        }
        for (cat in waveCategories.filter { it.id != "genre" }) {
            for (opt in cat.items) {
                if (addUnique(ThematicWavePreset(opt.title, opt.seeds, opt.subtitle))) return result
            }
        }
        for (preset in defaultThematicWaves) {
            if (addUnique(preset)) return result
        }
        return result
    }

    val defaultThematicWaves: SnapshotStateList<ThematicWavePreset> = mutableStateListOf()

    fun refreshDefaultThematicWaves() {
        val available = ALL_STYLE_PRESETS.filterNot { preset ->
            recentThematicWaves.any { it.title.equals(preset.title, ignoreCase = true) || it.seeds == preset.seeds }
        }
        val selected = available.shuffled().take(3)
        defaultThematicWaves.clear()
        defaultThematicWaves.addAll(selected)
    }

    val recentThematicWaves: SnapshotStateList<ThematicWavePreset> = mutableStateListOf()
    private val waveJson = Json { ignoreUnknownKeys = true }

    internal fun persistAiWaveContext(seed: String, ctx: AiWaveSessionContext) {
        if (seed.isBlank()) return
        try {
            saveAppConfig(
                AppConfigKeys.LAST_AI_WAVE_CONTEXT,
                waveJson.encodeToString(PersistedAiWaveContext.from(seed, ctx)),
            )
        } catch (e: Throwable) {
            AppLogger.w("WaveManager", "Не удалось сохранить контекст ИИ-волны: ${e.message}")
        }
    }

    internal fun restorePersistedAiWaveContext(seed: String): AiWaveSessionContext? {
        if (seed.isBlank()) return null
        val raw = loadAppConfig(AppConfigKeys.LAST_AI_WAVE_CONTEXT)?.takeIf { it.isNotBlank() } ?: return null
        return try {
            waveJson.decodeFromString<PersistedAiWaveContext>(raw)
                .takeIf { it.seed == seed }
                ?.toSessionContext()
        } catch (_: Throwable) {
            null
        }
    }

    fun loadSavedWaveStyle(): ThematicWavePreset? {
        return try {
            val jsonStr = loadAppConfig(AppConfigKeys.LAST_WAVE_STYLE)
            if (!jsonStr.isNullOrBlank()) {
                waveJson.decodeFromString<ThematicWavePreset>(jsonStr)
            } else null
        } catch (e: Throwable) {
            null
        }
    }

    fun restoreWaveStyleFromConfig(): ThematicWavePreset? {
        val saved = loadSavedWaveStyle()
        if (saved != null && saved.seeds.isNotEmpty()) {
            currentWaveTitle = saved.title
            currentWaveSeeds = saved.seeds
            effectiveWaveSource = null
            isWaveFallback = false
            isWaveMode = true
            return saved
        }
        return null
    }

    init {
        loadRecentThematicWaves()
        refreshDefaultThematicWaves()
    }

    private fun loadRecentThematicWaves() {
        try {
            val jsonStr = loadAppConfig(AppConfigKeys.RECENT_THEMATIC_WAVES)
            if (!jsonStr.isNullOrBlank()) {
                val list = waveJson.decodeFromString<List<ThematicWavePreset>>(jsonStr)
                recentThematicWaves.clear()
                recentThematicWaves.addAll(list.take(3))
            }
        } catch (e: Throwable) {
            AppLogger.e("WaveManager", "Ошибка загрузки недавних волн: ${e.message}", e)
        }
    }

    private fun recordThematicWave(title: String?, seeds: List<String>) {
        if (seeds.isEmpty()) return
        val displayTitle = title?.takeIf { it.isNotBlank() } ?: "Моя Волна"
        val entry = ThematicWavePreset(displayTitle, seeds)

        val filtered = recentThematicWaves.filterNot { it.seeds == seeds || it.title == displayTitle }
        val updated = (listOf(entry) + filtered).take(3)

        recentThematicWaves.clear()
        recentThematicWaves.addAll(updated)

        try {
            val jsonStr = waveJson.encodeToString(updated)
            saveAppConfig(AppConfigKeys.RECENT_THEMATIC_WAVES, jsonStr)
        } catch (e: Throwable) {
            AppLogger.e("WaveManager", "Ошибка сохранения недавних волн: ${e.message}", e)
        }

        // Если запущенная волна была среди пресетов, заменяем её новым стилем
        if (defaultThematicWaves.any { it.title.equals(displayTitle, ignoreCase = true) || it.seeds == seeds }) {
            refreshDefaultThematicWaves()
        }
    }

    var activeWaveTrack by mutableStateOf<FullTrackInfo?>(null)
        private set

    val currentWaveTrack: FullTrackInfo?
        get() = activeWaveTrack ?: waveTracks.getOrNull(waveCurrentIndex)

    override fun isRecentWaveRepeat(track: FullTrackInfo): Boolean = isRecentRepeat(track)

    private fun recommendedIndex(start: Int, currentId: String? = null): Int? {
        val firstEligible = (start until waveTracks.size).firstOrNull {
            val track = waveTracks[it]
            track.id != currentId && !isRecentRepeat(track)
        } ?: return null

        val shouldSkip = shouldSkipRecommendedTrack ?: return firstEligible
        if (!shouldSkip(waveTracks[firstEligible])) return firstEligible
        return (firstEligible + 1 until minOf(firstEligible + 5, waveTracks.size)).firstOrNull {
            val track = waveTracks[it]
            track.id != currentId && !isRecentRepeat(track) && !shouldSkip(track)
        } ?: firstEligible
    }

    /** Try a few fresh batches when every recommendation in the response was already played. */
    private suspend fun findUnplayedBatch(initial: RotorSessionResponse, sessionId: String?): RotorSessionResponse {
        awaitRecentHistory()
        var response = initial
        if (sessionId == null) return response
        repeat(3) {
            val tracks = response.sequence.mapNotNull { it.track }
            if (response.terminated || tracks.isEmpty() || tracks.any { !isRecentRepeat(it) }) return response
            response = repository.getRotorNextTracks(
                radioSessionId = sessionId,
                feedbacks = emptyList(),
                remainingQueue = emptyList()
            )
        }
        return response
    }

    override fun getNextWaveTrackCandidate(): FullTrackInfo? {
        val currentId = currentWaveTrack?.id
        return getForwardWaveTrackCandidate() ?: recommendedIndex(waveCurrentIndex + 1, currentId)?.let(waveTracks::get)
    }

    override fun getForwardWaveTrackCandidate(): FullTrackInfo? =
        waveFutureTracks.firstOrNull { it.id != currentWaveTrack?.id }

    override fun getPreviousWaveTrackCandidate(): FullTrackInfo? = wavePastTracks.lastOrNull()

    override fun getWavePlaybackHistory(): List<FullTrackInfo> = wavePastTracks.toList()

    // 🌊 История навигации Моей Волны (до 5 треков назад / вперед):
    // Защита от повторов применяется к рекомендациям, история сохраняет порядок переходов.
    val wavePastTracks: SnapshotStateList<FullTrackInfo> = mutableStateListOf()
    val waveFutureTracks: SnapshotStateList<FullTrackInfo> = mutableStateListOf()

    private val pendingWaveFeedbacks = mutableListOf<RotorFeedbackItem>()
    private val waveTrackBatchMap = mutableMapOf<String, String>()
    private val trackStartTimestamps = mutableMapOf<String, String>()
    private val trackPlayIds = mutableMapOf<String, String>()
    private var replenishmentJob: Job? = null
    private var ourWaveAnchorTrack: FullTrackInfo? = null
    private var pendingAutoAdvanceSource: TrackPlaySource? = null
    private var pendingAutoAdvanceCrossfadeMs: Long = 0L

    private fun queuePendingAdvance(source: TrackPlaySource, crossfadeMs: Long) {
        pendingAutoAdvanceSource = source
        pendingAutoAdvanceCrossfadeMs = crossfadeMs
        playbackManager?.setLoadingFor(source)
    }

    private fun consumePendingAdvance(): Pair<TrackPlaySource, Long>? {
        val src = pendingAutoAdvanceSource ?: return null
        val cf = pendingAutoAdvanceCrossfadeMs
        pendingAutoAdvanceSource = null
        pendingAutoAdvanceCrossfadeMs = 0L
        return src to cf
    }

    private fun clearPendingAdvanceAndResetLoading() {
        if (pendingAutoAdvanceSource != null) {
            pendingAutoAdvanceSource = null
            pendingAutoAdvanceCrossfadeMs = 0L
            playbackManager?.resetLoadingFlags()
        }
    }

    private fun finishInitialBatchPlayback(
        autoPlay: Boolean,
        source: TrackPlaySource,
        restoredTrack: FullTrackInfo?,
    ) {
        val pending = consumePendingAdvance()
        if (pending != null) {
            val (pendingSource, pendingCrossfade) = pending
            if (restoredTrack != null && waveTracks.isNotEmpty()) {
                if (wavePastTracks.lastOrNull()?.id != restoredTrack.id) {
                    wavePastTracks.add(restoredTrack)
                    if (wavePastTracks.size > MAX_WAVE_PAST_TRACKS) {
                        wavePastTracks.removeAt(0)
                    }
                }
                val nextIdx = recommendedIndex(waveCurrentIndex + 1, restoredTrack.id) ?: recommendedIndex(0)
                if (nextIdx != null) {
                    playWaveTrack(nextIdx, pendingSource, pendingCrossfade)
                } else {
                    playbackManager?.resetLoadingFlags()
                }
            } else if (waveTracks.isNotEmpty()) {
                playFirstRecommendation(source = pendingSource, crossfadeMs = pendingCrossfade)
            } else {
                playbackManager?.resetLoadingFlags()
            }
            return
        }
        if (autoPlay && waveTracks.isNotEmpty()) {
            playFirstRecommendation(source = source)
        } else if (autoPlay) {
            playbackManager?.resetLoadingFlags()
        }
    }

    fun onNetworkOrProxyChanged() {
        ourWaveEngine?.clearYouTubeFailureCaches()
        if (!isWaveMode || !isOurWaveActive) return
        val mode = OurWaveSeeds.modeForSeeds(currentWaveSeeds)
        if (mode == OurWaveMode.OFFLINE) return
        if (!isWaveFallback && effectiveWaveSource == WaveEngineSource.OUR_YOUTUBE) return
        val current = currentWaveTrack ?: return
        AppLogger.i("WaveManager", "🌊 Сеть/прокси обновлены — пробуем восстановить Нашу Волну на YouTube")
        rebuildOurWaveTail(
            triggerTrack = current,
            currentPlayingTrack = current,
            reason = "восстановление YouTube после смены прокси",
        )
    }

    val isOurWaveActive: Boolean
        get() = OurWaveSeeds.isOurWaveSeeds(currentWaveSeeds)

    /** Восстановить последний трек без автозапуска и загрузить продолжение волны. */
    fun restoreSession(session: LastPlaybackSession): Job? {
        val track = session.lastTrackId?.takeIf { it.isNotBlank() }?.let { id ->
            session.lastTrackInfo?.takeIf { it.id == id } ?: FullTrackInfo(
                id = id,
                title = session.lastTrackTitle.orEmpty(),
                artists = listOf(FullArtistInfo(id = 0L, name = session.lastArtistName.orEmpty())),
                coverUri = session.lastCoverUri,
                durationMs = session.lastDurationMs,
                available = true
            )
        }
        if (track != null) {
            installInitialTracks(emptyList(), track)
            playbackManager?.setInitialTrack(track)
        }
        if (session.waveSeeds.isNotEmpty()) {
            startThematicWave(session.waveTitle, session.waveSeeds, autoPlay = false, restoredTrack = track)
        } else {
            initializeWave(autoPlay = false, source = TrackPlaySource.PLAY, restoredTrack = track)
        }
        return if (track != null && track.durationMs <= 0L) scope.launch {
            try {
                val details = withContext(DispatcherIO) { restoreTrackDetails(track.id) } ?: return@launch
                if (details.id != track.id || !isWaveMode || currentWaveTrack?.id != track.id) return@launch
                val index = waveTracks.indexOfFirst { it.id == track.id }
                if (index >= 0) waveTracks[index] = details
                activeWaveTrack = details
                playbackManager?.refreshRestoredTrackMetadata(details)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("WaveManager", "Не удалось уточнить метаданные восстановленного трека: ${e.message}")
            }
        } else null
    }

    internal fun installInitialTracks(tracks: List<FullTrackInfo>, restoredTrack: FullTrackInfo? = null) {
        val selected = restoredTrack?.let { saved ->
            tracks.firstOrNull { it.id == saved.id && it.durationMs > 0L }
                ?: currentWaveTrack?.takeIf { it.id == saved.id && it.durationMs > 0L }
                ?: saved
        }
        waveTracks.clear()
        if (selected != null) waveTracks.add(selected)
        waveTracks.addAll(tracks.filter { it.id != selected?.id }.distinctBy { it.id })
        waveCurrentIndex = 0
        activeWaveTrack = waveTracks.firstOrNull()
        isWaveMode = waveTracks.isNotEmpty()
        if (restoredTrack != null && selected != null) playbackManager?.refreshRestoredTrackMetadata(selected)
    }

    override fun loadInitialWave(autoPlay: Boolean, source: TrackPlaySource) {
        initializeWave(autoPlay, source)
    }

    private fun initializeWave(autoPlay: Boolean, source: TrackPlaySource, restoredTrack: FullTrackInfo? = null) {
        currentWaveTitle = null
        currentWaveSeeds = emptyList()
        effectiveWaveSource = null
        isWaveFallback = false
        try {
            saveAppConfig(AppConfigKeys.LAST_WAVE_STYLE, "")
        } catch (e: Throwable) {
            AppLogger.e("WaveManager", "Ошибка сброса стиля волны: ${e.message}", e)
        }
        val token = getAccessToken()
        if (token.isBlank()) {
            if (ourWaveEngine != null) {
                startOurWaveBatch(
                    title = "Наша Волна",
                    seeds = listOf(OurWaveSeeds.PERSONAL),
                    autoPlay = autoPlay,
                    source = source,
                    restoredTrack = restoredTrack,
                )
            }
            return
        }
        if (autoPlay) {
            pendingAutoAdvanceSource = null
            pendingAutoAdvanceCrossfadeMs = 0L
            when (source) {
                TrackPlaySource.NEXT -> playbackManager?.setLoadingFlags(next = true, prev = false, play = false)
                TrackPlaySource.PREV -> playbackManager?.setLoadingFlags(next = false, prev = true, play = false)
                TrackPlaySource.PLAY -> playbackManager?.setLoadingFlags(next = false, prev = false, play = true)
            }
        }
        replenishmentJob?.cancel()
        replenishmentJob = scope.launch {
            isWaveLoading = true
            isFetchingYnison = true
            try {
                val sid = try {
                    repository.fetchYnisonWaveSessionId()
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    AppLogger.e("WaveManager", "Ошибка получения Ynison сессии: ${e.message}", e)
                    null
                }
                ynisonWaveSessionId = sid
                ynisonHost = repository.lastYnisonHost
                ynisonError = repository.lastYnisonError
                AppLogger.d("WaveManager", "Ynison Wave Session ID = $sid (host: $ynisonHost, error: $ynisonError)")

                var rotorResponse: RotorSessionResponse? = null
                if (!sid.isNullOrBlank()) {
                    try {
                        AppLogger.d("WaveManager", "Клонируем сессию Волны: $sid")
                        rotorResponse = repository.cloneRotorSession(sid)
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        AppLogger.e("WaveManager", "Ошибка клонирования Ynison сессии ($sid): ${e.message}, пробуем Rotor fallback...", e)
                    }
                }

                if (rotorResponse == null || rotorResponse.sequence.isEmpty()) {
                    AppLogger.d("WaveManager", "Ynison недоступен или пуст. Запрашиваем Rotor user:onyourwave...")
                    rotorResponse = repository.createRotorSession(listOf("user:onyourwave"))
                }

                val response = if (autoPlay) findUnplayedBatch(rotorResponse, rotorResponse.radioSessionId ?: sid) else rotorResponse
                if (restoredTrack != null && (!isWaveMode || currentWaveTrack?.id != restoredTrack.id)) {
                    clearPendingAdvanceAndResetLoading()
                    return@launch
                }
                waveRadioSessionId = response.radioSessionId ?: sid
                waveBatchId = response.batchId
                trackStartTimestamps.clear()
                trackPlayIds.clear()
                waveTracks.clear()
                wavePastTracks.clear()
                waveFutureTracks.clear()
                pendingWaveFeedbacks.clear()
                waveTrackBatchMap.clear()
                val parsedTracks = response.sequence.mapNotNull { it.track }.distinctBy { it.id }
                installInitialTracks(parsedTracks, restoredTrack)
                playbackManager?.onQueueUpdated()
                parsedTracks.forEach { t ->
                    response.batchId?.let { bId -> waveTrackBatchMap[t.id] = bId }
                }
                response.sequence.forEach { item ->
                    val t = item.track
                    if (item.liked && t != null) {
                        onTrackLiked?.invoke(t.id)
                    }
                }
                AppLogger.d("WaveManager", "Волна инициализирована! Загружено треков: ${waveTracks.size}, batchId: $waveBatchId")

                finishInitialBatchPlayback(autoPlay = autoPlay, source = source, restoredTrack = restoredTrack)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                AppLogger.e("WaveManager", "Ошибка инициализации Волны: ${e.message}", e)
                onError?.invoke(if (looksLikeNetworkError(e)) NETWORK_ERROR_MESSAGE else "Ошибка инициализации Волны: ${e.message}")
                if (autoPlay || pendingAutoAdvanceSource != null) {
                    pendingAutoAdvanceSource = null
                    pendingAutoAdvanceCrossfadeMs = 0L
                    playbackManager?.resetLoadingFlags()
                }
            } finally {
                isFetchingYnison = false
                isWaveLoading = false
            }
        }
    }

    fun startThematicWave(
        title: String?,
        seeds: List<String>,
        autoPlay: Boolean = true,
        source: TrackPlaySource = TrackPlaySource.PLAY,
        restoredTrack: FullTrackInfo? = null,
        anchorTrack: FullTrackInfo? = null,
    ) {
        if (seeds.isEmpty()) {
            initializeWave(autoPlay = autoPlay, source = source, restoredTrack = restoredTrack)
            return
        }

        if (OurWaveSeeds.isOurWaveSeeds(seeds)) {
            startOurWaveBatch(
                title = title,
                seeds = seeds,
                autoPlay = autoPlay,
                source = source,
                restoredTrack = restoredTrack,
                anchorTrack = anchorTrack,
            )
            return
        }

        ourWaveAnchorTrack = null
        currentWaveTitle = title
        currentWaveSeeds = seeds
        effectiveWaveSource = null
        isWaveFallback = false
        recordThematicWave(title, seeds)

        try {
            val jsonStr = waveJson.encodeToString(ThematicWavePreset(title?.takeIf { it.isNotBlank() } ?: "Моя Волна", seeds))
            saveAppConfig(AppConfigKeys.LAST_WAVE_STYLE, jsonStr)
        } catch (e: Throwable) {
            AppLogger.e("WaveManager", "Ошибка сохранения последнего стиля волны: ${e.message}", e)
        }

        val token = getAccessToken()
        if (token.isBlank()) {
            if (ourWaveEngine != null) {
                startOurWaveBatch(
                    title = title ?: "Наша Волна",
                    seeds = listOf(OurWaveSeeds.PERSONAL),
                    autoPlay = autoPlay,
                    source = source,
                    restoredTrack = restoredTrack,
                )
            }
            return
        }

        if (autoPlay) {
            pendingAutoAdvanceSource = null
            pendingAutoAdvanceCrossfadeMs = 0L
            when (source) {
                TrackPlaySource.NEXT -> playbackManager?.setLoadingFlags(next = true, prev = false, play = false)
                TrackPlaySource.PREV -> playbackManager?.setLoadingFlags(next = false, prev = true, play = false)
                TrackPlaySource.PLAY -> playbackManager?.setLoadingFlags(next = false, prev = false, play = true)
            }
        }

        var fallbackToPersonal = false
        replenishmentJob?.cancel()
        replenishmentJob = scope.launch {
            isWaveLoading = true
            try {
                AppLogger.d("WaveManager", "Запуск тематической Волны '$title', seeds=$seeds")
                var initial = try {
                    repository.createRotorSession(seeds)
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    val isAuthOrPlusError = e.message?.contains("Яндекс Плюс", ignoreCase = true) == true
                    if (seeds.size > 1 && !isAuthOrPlusError) {
                        AppLogger.d("WaveManager", "Комбинация seeds=$seeds не сработала (${e.message}), пробуем базовый seed ${seeds.first()}")
                        repository.createRotorSession(listOf(seeds.first()))
                    } else {
                        throw e
                    }
                }
                var sid = initial.radioSessionId
                var response = if (autoPlay) findUnplayedBatch(initial, sid) else initial
                var parsedTracks = response.sequence.mapNotNull { it.track }.distinctBy { it.id }
                if (parsedTracks.isEmpty() && seeds.size > 1) {
                    initial = repository.createRotorSession(listOf(seeds.first()))
                    sid = initial.radioSessionId
                    response = if (autoPlay) findUnplayedBatch(initial, sid) else initial
                    parsedTracks = response.sequence.mapNotNull { it.track }.distinctBy { it.id }
                }
                if (parsedTracks.isEmpty()) {
                    throw IllegalStateException("Для волны не найдено доступных треков")
                }

                if (restoredTrack != null && (!isWaveMode || currentWaveTrack?.id != restoredTrack.id)) {
                    clearPendingAdvanceAndResetLoading()
                    return@launch
                }
                waveRadioSessionId = sid
                waveBatchId = response.batchId
                trackStartTimestamps.clear()
                trackPlayIds.clear()
                waveTracks.clear()
                wavePastTracks.clear()
                waveFutureTracks.clear()
                pendingWaveFeedbacks.clear()
                waveTrackBatchMap.clear()

                installInitialTracks(parsedTracks, restoredTrack)
                playbackManager?.onQueueUpdated()
                parsedTracks.forEach { t ->
                    response.batchId?.let { bId -> waveTrackBatchMap[t.id] = bId }
                }
                response.sequence.forEach { item ->
                    val t = item.track
                    if (item.liked && t != null) {
                        onTrackLiked?.invoke(t.id)
                    }
                }
                AppLogger.i("WaveManager", "Тематическая Волна запущена! Загружено треков: ${waveTracks.size}, radioSessionId: $waveRadioSessionId, batchId: $waveBatchId")

                finishInitialBatchPlayback(autoPlay = autoPlay, source = source, restoredTrack = restoredTrack)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                AppLogger.e("WaveManager", "Ошибка запуска тематической Волны: ${e.message}", e)
                val waveName = title?.takeIf { it.isNotBlank() } ?: "выбранная волна"
                val reason = e.message?.takeIf { it.contains("Яндекс Плюс", ignoreCase = true) }
                    ?.let { " ($it)" } ?: ""
                onError?.invoke("Волна «$waveName» сейчас недоступна$reason. Включаем Мою Волну...")
                fallbackToPersonal = true
            } finally {
                isWaveLoading = false
                if (fallbackToPersonal) {
                    initializeWave(autoPlay = autoPlay, source = source, restoredTrack = restoredTrack)
                } else if ((autoPlay || pendingAutoAdvanceSource != null) && waveTracks.isEmpty()) {
                    pendingAutoAdvanceSource = null
                    pendingAutoAdvanceCrossfadeMs = 0L
                    playbackManager?.resetLoadingFlags()
                }
            }
        }
    }

    fun startAiPromptWave(
        prompt: String,
        autoPlay: Boolean = true,
        source: TrackPlaySource = TrackPlaySource.PLAY,
    ) {
        val coordinator = aiWaveCoordinator ?: run {
            onError?.invoke("ИИ-волна не инициализирована")
            return
        }
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return

        replenishmentJob?.cancel()
        if (autoPlay) {
            playbackManager?.setLoadingFlags(next = false, prev = false, play = true)
        }
        replenishmentJob = scope.launch {
            isWaveLoading = true
            try {
                val planned = coordinator.planWaveFromPrompt(cleanPrompt)
                val ctx = planned.getOrElse { err ->
                    onError?.invoke(err.message ?: "Не удалось создать ИИ-волну")
                    if (autoPlay) playbackManager?.resetLoadingFlags()
                    return@launch
                }
                activeAiWaveContext = ctx
                val slug = "${currentTimeMillis()}"
                val aiSeed = OurWaveSeeds.aiSeed(slug)
                persistAiWaveContext(aiSeed, ctx)
                startOurWaveBatch(
                    title = ctx.title,
                    seeds = listOf(aiSeed),
                    autoPlay = autoPlay,
                    source = source,
                    restoredTrack = null,
                    anchorTrack = ctx.resolvedSeeds.firstOrNull(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e("WaveManager", "Ошибка запуска ИИ-волны: ${e.message}", e)
                onError?.invoke("Ошибка запуска ИИ-волны: ${e.message}")
                if (autoPlay) playbackManager?.resetLoadingFlags()
                isWaveLoading = false
            }
        }
    }

    fun startAiDailyWave(
        card: AiDailyWaveCard,
        autoPlay: Boolean = true,
        source: TrackPlaySource = TrackPlaySource.PLAY,
    ) {
        val coordinator = aiWaveCoordinator ?: return
        replenishmentJob?.cancel()
        if (autoPlay) {
            playbackManager?.setLoadingFlags(next = false, prev = false, play = true)
        }
        replenishmentJob = scope.launch {
            isWaveLoading = true
            try {
                val planned = coordinator.buildDailyCardSession(card)
                val ctx = planned.getOrElse { err ->
                    onError?.invoke(err.message ?: "Не удалось запустить ИИ-волну дня")
                    if (autoPlay) playbackManager?.resetLoadingFlags()
                    return@launch
                }
                activeAiWaveContext = ctx
                val slug = card.id.ifBlank { "${currentTimeMillis()}" }
                val aiSeed = OurWaveSeeds.aiSeed(slug)
                persistAiWaveContext(aiSeed, ctx)
                startOurWaveBatch(
                    title = ctx.title,
                    seeds = listOf(aiSeed),
                    autoPlay = autoPlay,
                    source = source,
                    restoredTrack = null,
                    anchorTrack = ctx.resolvedSeeds.firstOrNull(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e("WaveManager", "Ошибка запуска ИИ-волны дня: ${e.message}", e)
                onError?.invoke("Ошибка запуска ИИ-волны: ${e.message}")
                if (autoPlay) playbackManager?.resetLoadingFlags()
                isWaveLoading = false
            }
        }
    }

    private fun startOurWaveBatch(
        title: String?,
        seeds: List<String>,
        autoPlay: Boolean,
        source: TrackPlaySource,
        restoredTrack: FullTrackInfo?,
        anchorTrack: FullTrackInfo? = null,
    ) {
        val engine = ourWaveEngine ?: return
        val isAiSeed = OurWaveSeeds.isAiWaveSeeds(seeds)
        if (!isAiSeed) {
            activeAiWaveContext = null
        } else if (activeAiWaveContext == null) {
            seeds.firstOrNull()?.let { seed ->
                activeAiWaveContext = restorePersistedAiWaveContext(seed)
            }
        }
        recentAiTimeline.clear()
        outcomesSinceLastAiRecovery = AI_RECOVERY_MIN_GAP
        val cleanTitle = title?.takeIf { it.isNotBlank() } ?: if (isAiSeed) "ИИ-волна" else "Наша Волна"
        currentWaveTitle = cleanTitle
        currentWaveSeeds = seeds
        effectiveWaveSource = null
        isWaveFallback = false
        ourWaveAnchorTrack = anchorTrack ?: ourWaveAnchorTrack?.takeIf {
            OurWaveSeeds.extractAnchorTrackId(seeds) == it.id
        } ?: restoredTrack
        if (isAiSeed) {
            // Эфемерный AI-контекст живёт в рамках сессии, не перезаписываем им LAST_WAVE_STYLE.
        } else if (!OurWaveSeeds.extractAnchorTrackId(seeds).isNullOrBlank()) {
            // Храним тематический стиль (кроме одноразового трека, если он без anchor при рестарте не загрузится — PERSONAL всегда подхватит)
            recordThematicWave(cleanTitle, seeds)
        } else {
            recordThematicWave(cleanTitle, seeds)
            try {
                val jsonStr = waveJson.encodeToString(ThematicWavePreset(cleanTitle, seeds))
                saveAppConfig(AppConfigKeys.LAST_WAVE_STYLE, jsonStr)
            } catch (_: Throwable) {}
        }

        if (autoPlay) {
            pendingAutoAdvanceSource = null
            pendingAutoAdvanceCrossfadeMs = 0L
            if (OurWaveSeeds.modeForSeeds(seeds) != OurWaveMode.OFFLINE) {
                // Ручной перезапуск Нашей Волны сразу перепроверяет YouTube (например, после включения внешнего VPN/прокси).
                onResetYouTubeAvailability?.invoke()
                engine.clearYouTubeFailureCaches()
            }
            when (source) {
                TrackPlaySource.NEXT -> playbackManager?.setLoadingFlags(next = true, prev = false, play = false)
                TrackPlaySource.PREV -> playbackManager?.setLoadingFlags(next = false, prev = true, play = false)
                TrackPlaySource.PLAY -> playbackManager?.setLoadingFlags(next = false, prev = false, play = true)
            }
        }

        replenishmentJob?.cancel()
        tailRebuildToken++
        activeTailRebuildHasAiRecovery = false
        activeTailRebuildPhase = null
        outcomesSinceLastAiRecovery = AI_RECOVERY_MIN_GAP
        lastAiRecoveryAtMs = 0L
        preLockedTrackId = null
        ourWaveSessionMood.reset()
        ourWaveTraceLogger?.recordSessionStart(
            mode = OurWaveSeeds.modeForSeeds(seeds),
            seeds = seeds,
            anchor = (ourWaveAnchorTrack ?: restoredTrack)?.let { t ->
                val a = t.artists.firstOrNull()?.name?.trim().orEmpty()
                if (a.isNotEmpty()) "$a — ${t.title}" else t.title
            },
        )
        replenishmentJob = scope.launch {
            isWaveLoading = true
            try {
                val resolvedAnchor = ourWaveAnchorTrack ?: restoredTrack
                val result = engine.generateBatchWithMeta(
                    seeds = seeds,
                    anchorTrack = resolvedAnchor,
                    excludedIds = emptySet(),
                    recentPastTracks = wavePastTracks.toList(),
                    sessionMood = ourWaveSessionMood.snapshot(),
                    allowCalibrationAnchor = restoredTrack == null,
                    aiContext = activeAiWaveContext,
                    recentOutcomeTimeline = recentAiTimeline.toList(),
                )
                val generated = result.tracks
                recordBatchMoodFeedback(result)
                if (generated.isEmpty() && restoredTrack == null) {
                    val mode = OurWaveSeeds.modeForSeeds(seeds)
                    val msg = if (mode == OurWaveMode.OFFLINE) {
                        "Для офлайн-волны нет подходящих треков на диске"
                    } else {
                        "Не удалось подобрать треки для Нашей Волны"
                    }
                    onError?.invoke(msg)
                    if (autoPlay || pendingAutoAdvanceSource != null) {
                        pendingAutoAdvanceSource = null
                        pendingAutoAdvanceCrossfadeMs = 0L
                        playbackManager?.resetLoadingFlags()
                    }
                    return@launch
                }
                val effectiveRestoredTrack = if (
                    restoredTrack != null &&
                    result.isFallback &&
                    result.effectiveSource == WaveEngineSource.OUR_OFFLINE &&
                    generated.isNotEmpty()
                ) {
                    val playableOffline = restoredTrack.id.startsWith("local:") ||
                        generated.any { PlaybackQueueManager.isSameTrack(it, restoredTrack.id) } ||
                        withContext(DispatcherIO) { playbackManager?.hasLocalFile(restoredTrack) == true }
                    if (playableOffline) restoredTrack else null
                } else {
                    restoredTrack
                }
                if (restoredTrack != null && (!isWaveMode || currentWaveTrack?.id != restoredTrack.id)) {
                    clearPendingAdvanceAndResetLoading()
                    return@launch
                }
                if (generated.isNotEmpty()) {
                    applyOurWaveSourceState(result, notifyOnInitialFallback = true)
                }
                waveRadioSessionId = null
                waveBatchId = null
                trackStartTimestamps.clear()
                trackPlayIds.clear()
                waveTracks.clear()
                wavePastTracks.clear()
                waveFutureTracks.clear()
                pendingWaveFeedbacks.clear()
                waveTrackBatchMap.clear()

                installInitialTracks(generated, effectiveRestoredTrack)
                if (restoredTrack != null && effectiveRestoredTrack == null && playbackManager?.isPlaying != true) {
                    waveTracks.firstOrNull()?.let { playbackManager?.setInitialTrack(it) }
                }
                playbackManager?.onQueueUpdated()
                AppLogger.i("WaveManager", "🌊 Наша Волна '$cleanTitle' запущена: ${waveTracks.size} треков")

                finishInitialBatchPlayback(autoPlay = autoPlay, source = source, restoredTrack = effectiveRestoredTrack)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e("WaveManager", "Ошибка запуска Нашей Волны: ${e.message}", e)
                onError?.invoke(if (looksLikeNetworkError(e)) NETWORK_ERROR_MESSAGE else "Ошибка запуска Нашей Волны: ${e.message}")
                if (autoPlay || pendingAutoAdvanceSource != null) {
                    pendingAutoAdvanceSource = null
                    pendingAutoAdvanceCrossfadeMs = 0L
                    playbackManager?.resetLoadingFlags()
                }
            } finally {
                isWaveLoading = false
            }
        }
    }

    private fun applyOurWaveSourceState(
        result: OurWaveBatchResult,
        notifyOnInitialFallback: Boolean = false,
    ) {
        val prevSource = effectiveWaveSource
        val wasFallback = isWaveFallback
        effectiveWaveSource = result.effectiveSource
        isWaveFallback = result.isFallback
        if (result.isFallback && (!wasFallback || prevSource != result.effectiveSource || notifyOnInitialFallback)) {
            val targetLabel = when (result.effectiveSource) {
                WaveEngineSource.OUR_DEEZER -> "Deezer"
                WaveEngineSource.OUR_SOUNDCLOUD -> "SoundCloud"
                WaveEngineSource.OUR_OFFLINE -> "диск"
                else -> result.effectiveSource.badgeLabel
            }
            val reason = result.fallbackReason?.takeIf { it.isNotBlank() }
            val message = if (reason != null) {
                "Наша Волна перешла на $targetLabel: $reason"
            } else {
                "Наша Волна перешла на $targetLabel: YouTube Music недоступен"
            }
            onError?.invoke(message)
        }
    }

    private fun replenishOurWaveAhead(finishedTrack: FullTrackInfo?, currentPlayingTrack: FullTrackInfo) {
        val engine = ourWaveEngine ?: return
        if (replenishmentJob?.isActive == true) return
        val seeds = currentWaveSeeds
        replenishmentJob = scope.launch {
            try {
                val excluded = buildSet {
                    addAll(waveTracks.map { it.id })
                    addAll(wavePastTracks.map { it.id })
                    finishedTrack?.let { add(it.id) }
                    add(currentPlayingTrack.id)
                }
                val result = engine.generateBatchWithMeta(
                    seeds = seeds,
                    anchorTrack = ourWaveAnchorTrack ?: currentPlayingTrack,
                    excludedIds = excluded,
                    recentPastTracks = wavePastTracks.toList() + listOfNotNull(finishedTrack, currentPlayingTrack),
                    sessionMood = ourWaveSessionMood.snapshot(),
                    batchSize = 14,
                    aiContext = activeAiWaveContext,
                    recentOutcomeTimeline = recentAiTimeline.toList(),
                )
                val batch = result.tracks
                if (!isWaveMode || currentWaveSeeds != seeds) return@launch
                recordBatchMoodFeedback(result)
                if (batch.isNotEmpty()) {
                    applyOurWaveSourceState(result)
                    val existing = waveTracks.mapTo(HashSet()) { it.id }
                    val unique = batch.filter { it.id !in existing }
                    waveTracks.addAll(unique)
                    playbackManager?.onQueueUpdated()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w("WaveManager", "Ошибка фонового пополнения Нашей Волны: ${e.message}")
            }
        }
    }

    private fun isAiRecoveryReadyByCooldown(): Boolean {
        val now = currentTimeMillis()
        // Regular OurWave switches taste clusters deterministically without LLM latency/hallucinations;
        // AI skip-recovery only refines explicit prompt-based AI waves.
        return activeAiWaveContext != null &&
            outcomesSinceLastAiRecovery >= AI_RECOVERY_MIN_GAP &&
            (lastAiRecoveryAtMs == 0L || now - lastAiRecoveryAtMs >= AI_RECOVERY_COOLDOWN_MS) &&
            aiWaveCoordinator?.isSkipRecoveryReady() == true
    }

    private fun recordBatchMoodFeedback(result: OurWaveBatchResult) {
        ourWaveSessionMood.registerBatchOrigins(result.trackOriginSeeds)
        ourWaveSessionMood.recordExploredClusters(result.exploredClusterKeys, result.totalAvailableClusters)
    }

    override fun onWaveTrackListenMilestone(trackId: String, listenedMs: Long, durationMs: Long) {
        if (!isWaveMode || !isOurWaveActive) return
        val current = currentWaveTrack ?: return
        if (!PlaybackQueueManager.isSameTrack(current, trackId)) return
        if (preLockedTrackId == current.id) return
        if (ourWaveSessionMood.phase != WaveMoodPhase.EXPLORING) return
        preLockedTrackId = current.id
        val moodAction = evaluateOurWaveOutcome(
            track = current,
            listenedMs = listenedMs,
            durationMs = durationMs,
            completed = false,
        )
        if (moodAction.shouldRebuildTail) {
            rebuildOurWaveTail(
                triggerTrack = current,
                currentPlayingTrack = current,
                reason = moodAction.reason ?: "вайб пойман заранее",
            )
        }
    }

    private fun rebuildOurWaveTail(
        triggerTrack: FullTrackInfo?,
        currentPlayingTrack: FullTrackInfo,
        reason: String?,
        triggeredSkipStreak: Int = 0,
    ) {
        val engine = ourWaveEngine ?: return
        val seeds = currentWaveSeeds
        if (!OurWaveSeeds.isOurWaveSeeds(seeds)) return
        var capturedPositiveGen = ourWaveSessionMood.positiveMoodGeneration
        var capturedSnapshot = ourWaveSessionMood.snapshot()
        val effectiveSkipStreak = maxOf(triggeredSkipStreak, ourWaveSessionMood.totalSkipStreak)
        val shouldTryAiRecovery = effectiveSkipStreak >= 3 && isAiRecoveryReadyByCooldown()
        val timelineSnapshot = recentAiTimeline.toList()
        val myToken = ++tailRebuildToken
        activeTailRebuildHasAiRecovery = shouldTryAiRecovery
        activeTailRebuildPhase = capturedSnapshot.phase
        replenishmentJob?.cancel()
        replenishmentJob = scope.launch {
            try {
                var aiRecoverySeeds: List<FullTrackInfo> = emptyList()
                if (shouldTryAiRecovery) {
                    outcomesSinceLastAiRecovery = 0
                    lastAiRecoveryAtMs = currentTimeMillis()
                    val recovery = aiWaveCoordinator?.recoverAfterSkipStreak(
                        timeline = timelineSnapshot,
                        aiContext = activeAiWaveContext,
                        cooledArtists = capturedSnapshot.cooledArtists,
                    )
                    if (recovery != null &&
                        isWaveMode &&
                        currentWaveSeeds == seeds &&
                        ourWaveSessionMood.positiveMoodGeneration == capturedPositiveGen &&
                        ourWaveSessionMood.phase == capturedSnapshot.phase
                    ) {
                        ourWaveSessionMood.applyAiRecovery(
                            avoidGenres = recovery.avoidGenres,
                            switchCluster = recovery.strategy == AiRecoveryStrategy.SWITCH_CLUSTER,
                        )
                        capturedPositiveGen = ourWaveSessionMood.positiveMoodGeneration
                        capturedSnapshot = ourWaveSessionMood.snapshot()
                        aiRecoverySeeds = recovery.resolvedSeeds
                        activeAiWaveContext?.let { ctx ->
                            val mergedSeeds = (recovery.resolvedSeeds + ctx.resolvedSeeds)
                                .distinctBy { it.id }
                                .take(6)
                            val updatedCtx = if (ctx.prompt.isNotBlank()) {
                                // Для целевой ИИ-волны не перезатираем исходный vibeNote и avoidGenres,
                                // обновляем только сиды с сохранением исходных якорей.
                                ctx.copy(resolvedSeeds = mergedSeeds)
                            } else if (recovery.targetVibe.isNotBlank()) {
                                ctx.copy(
                                    plan = ctx.plan.copy(
                                        vibeNote = recovery.targetVibe,
                                        avoidGenres = (ctx.plan.avoidGenres + recovery.avoidGenres).distinct(),
                                    ),
                                    resolvedSeeds = recovery.resolvedSeeds.ifEmpty { ctx.resolvedSeeds },
                                )
                            } else {
                                null
                            }
                            if (updatedCtx != null) {
                                activeAiWaveContext = updatedCtx
                                seeds.firstOrNull()?.let { persistAiWaveContext(it, updatedCtx) }
                            }
                        }
                    }
                }
                val playedSoFar = waveTracks.take((waveCurrentIndex + 1).coerceAtMost(waveTracks.size))
                val excluded = buildSet {
                    addAll(playedSoFar.map { it.id })
                    addAll(wavePastTracks.map { it.id })
                    triggerTrack?.let { add(it.id) }
                    add(currentPlayingTrack.id)
                }
                val result = engine.generateBatchWithMeta(
                    seeds = seeds,
                    anchorTrack = ourWaveAnchorTrack ?: currentPlayingTrack,
                    excludedIds = excluded,
                    recentPastTracks = wavePastTracks.toList() + listOfNotNull(triggerTrack, currentPlayingTrack),
                    sessionMood = capturedSnapshot,
                    batchSize = 16,
                    aiContext = activeAiWaveContext,
                    aiRecoverySeeds = aiRecoverySeeds,
                    recentOutcomeTimeline = recentAiTimeline.toList(),
                )
                if (!isWaveMode || currentWaveSeeds != seeds) return@launch
                if (ourWaveSessionMood.positiveMoodGeneration != capturedPositiveGen ||
                    ourWaveSessionMood.phase != capturedSnapshot.phase
                ) {
                    // За время сетевого запроса пользователь дал позитивный отклик или сменил фазу — не перезаписываем хвост.
                    return@launch
                }
                recordBatchMoodFeedback(result)
                if (result.tracks.isNotEmpty()) {
                    applyOurWaveSourceState(result)
                    val keepCount = (waveCurrentIndex + 1).coerceIn(0, waveTracks.size)
                    val keptAndPastIds = buildSet {
                        waveTracks.take(keepCount).forEach { add(it.id) }
                        wavePastTracks.forEach { add(it.id) }
                    }
                    val freshTail = result.tracks.filter { it.id !in keptAndPastIds }
                    if (freshTail.isNotEmpty()) {
                        while (waveTracks.size > keepCount) {
                            waveTracks.removeAt(waveTracks.lastIndex)
                        }
                        waveTracks.addAll(freshTail)
                        playbackManager?.onQueueUpdated()
                        AppLogger.i(
                            "WaveManager",
                            "🌊 Наша Волна: хвост обновлён (${freshTail.size} треков, фаза=${capturedSnapshot.phase}${reason?.let { ", $it" }.orEmpty()})"
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w("WaveManager", "Ошибка пересборки хвоста Нашей Волны: ${e.message}")
            } finally {
                if (tailRebuildToken == myToken) {
                    activeTailRebuildHasAiRecovery = false
                    activeTailRebuildPhase = null
                }
            }
        }
    }

    private fun dropOriginSeedFromTail(originSeedId: String) {
        val start = (waveCurrentIndex + 1).coerceAtMost(waveTracks.size)
        if (start >= waveTracks.size) return
        var removed = 0
        for (i in waveTracks.lastIndex downTo start) {
            if (ourWaveSessionMood.originSeedFor(waveTracks[i].id) == originSeedId) {
                waveTracks.removeAt(i)
                removed++
            }
        }
        if (removed > 0) {
            playbackManager?.onQueueUpdated()
            AppLogger.d("WaveManager", "🌊 Наша Волна: из хвоста убрано $removed треков кластера $originSeedId")
        }
    }

    private fun appendAiTimeline(track: FullTrackInfo, verdict: AiTimelineVerdict) {
        val artist = track.artists.joinToString(", ") { it.name }.trim()
        recentAiTimeline.addLast(
            AiTimelineEntry(
                trackId = track.id,
                artist = artist,
                title = track.title.trim(),
                verdict = verdict,
            )
        )
        while (recentAiTimeline.size > MAX_AI_TIMELINE_ENTRIES) {
            recentAiTimeline.removeFirst()
        }
        outcomesSinceLastAiRecovery++
    }

    fun onOurWaveTrackLiked(track: FullTrackInfo) {
        if (!isWaveMode || !isOurWaveActive) return
        appendAiTimeline(track, AiTimelineVerdict.DONE)
        val snapBefore = ourWaveSessionMood.snapshot()
        val phaseBefore = snapBefore.phase
        val confBefore = snapBefore.moodConfidence
        if (phaseBefore == WaveMoodPhase.LOCKED && snapBefore.positiveAnchors.isNotEmpty()) {
            onWaveAnchorPositive?.invoke(snapBefore.positiveAnchors, track, true)
        }
        val action = ourWaveSessionMood.onTrackLiked(track)
        recordOurWaveOutcomeTrace(
            track = track,
            listenedMs = playbackManager?.currentTrackListenedMs() ?: 0L,
            durationMs = track.durationMs,
            completed = false,
            liked = true,
            verdict = "LIKED",
            phaseBefore = phaseBefore,
            confBefore = confBefore,
            action = action,
        )
        if (action.shouldRebuildTail) {
            val current = currentWaveTrack ?: track
            rebuildOurWaveTail(track, current, action.reason)
        }
    }

    private fun evaluateOurWaveOutcome(
        track: FullTrackInfo,
        listenedMs: Long,
        durationMs: Long,
        completed: Boolean,
    ): SessionMoodAction {
        val snapBefore = ourWaveSessionMood.snapshot()
        val phaseBefore = snapBefore.phase
        val confBefore = snapBefore.moodConfidence
        val verdict = classifyTrackListen(listenedMs = listenedMs, durationMs = durationMs, completed = completed)
        appendAiTimeline(
            track = track,
            verdict = when (verdict) {
                TrackListenVerdict.POSITIVE_VIBE -> AiTimelineVerdict.DONE
                TrackListenVerdict.SKIP_NOT_IN_MOOD -> AiTimelineVerdict.SKIP
                TrackListenVerdict.NEUTRAL -> AiTimelineVerdict.PARTIAL
            },
        )
        // Обучаем граф вкуса на реальных исходах пользователя только внутри подтверждённого вайба (LOCKED),
        // чтобы в фазе EXPLORING не склеивать разножанровые пробные кластеры.
        if (phaseBefore == WaveMoodPhase.LOCKED && snapBefore.positiveAnchors.isNotEmpty()) {
            if (verdict == TrackListenVerdict.SKIP_NOT_IN_MOOD && listenedMs < 20_000L) {
                val skippedArtist = track.artists.firstOrNull()?.name?.trim().orEmpty()
                if (skippedArtist.isNotEmpty()) {
                    val anchors = snapBefore.positiveAnchors
                        .mapNotNull { it.artists.firstOrNull()?.name?.trim()?.takeIf { n -> n.isNotEmpty() } }
                        .distinct()
                    if (anchors.isNotEmpty()) {
                        onWaveAnchorSkip?.invoke(anchors, skippedArtist)
                    }
                }
            } else if (verdict == TrackListenVerdict.POSITIVE_VIBE) {
                onWaveAnchorPositive?.invoke(snapBefore.positiveAnchors, track, false)
            }
        }
        val action = ourWaveSessionMood.onTrackOutcome(
            track = track,
            listenedMs = listenedMs,
            durationMs = durationMs,
            completed = completed,
        )
        recordOurWaveOutcomeTrace(
            track = track,
            listenedMs = listenedMs,
            durationMs = durationMs,
            completed = completed,
            liked = false,
            verdict = verdict.name,
            phaseBefore = phaseBefore,
            confBefore = confBefore,
            action = action,
        )
        return action
    }

    private fun recordOurWaveOutcomeTrace(
        track: FullTrackInfo,
        listenedMs: Long,
        durationMs: Long,
        completed: Boolean,
        liked: Boolean,
        verdict: String,
        phaseBefore: WaveMoodPhase,
        confBefore: Float,
        action: SessionMoodAction,
    ) {
        val logger = ourWaveTraceLogger ?: return
        val snap = ourWaveSessionMood.snapshot()
        val actionName = when {
            action.shouldRebuildTail -> "rebuild_tail"
            action.dropOriginSeedId != null -> "drop_cluster"
            else -> "none"
        }
        logger.recordOutcome(
            WaveOutcomeTrace(
                ts = currentTimeMillis(),
                trackId = track.id,
                artist = track.artists.joinToString(", ") { it.name },
                title = track.title,
                originSeed = ourWaveSessionMood.originSeedFor(track.id),
                listenedMs = listenedMs,
                durationMs = durationMs,
                completed = completed,
                liked = liked,
                verdict = verdict,
                phaseBefore = phaseBefore.name,
                phaseAfter = snap.phase.name,
                confidenceBefore = kotlin.math.round(confBefore * 100f) / 100f,
                confidenceAfter = kotlin.math.round(snap.moodConfidence * 100f) / 100f,
                action = actionName,
                reason = action.reason,
                cooledArtists = snap.cooledArtists.toList(),
            )
        )
    }

    fun onRecommendationHidden(track: FullTrackInfo, hiddenArtistName: String? = null) {
        if (!isWaveMode) return
        val normArtist = hiddenArtistName?.let { io.github.audiz.likes.normalizeTrackTastePart(it) }.orEmpty()
        val start = (waveCurrentIndex + 1).coerceAtMost(waveTracks.size)
        var removed = 0
        for (i in waveTracks.lastIndex downTo start) {
            val candidate = waveTracks[i]
            val sameTrack = PlaybackQueueManager.isSameTrack(candidate, track.id)
            val sameArtist = normArtist.isNotEmpty() && candidate.artists.flatMap { it.name.split(",") }.any {
                io.github.audiz.likes.normalizeTrackTastePart(it) == normArtist
            }
            if (sameTrack || sameArtist) {
                waveTracks.removeAt(i)
                removed++
            }
        }
        if (removed > 0) {
            playbackManager?.onQueueUpdated()
        }
        if (isOurWaveActive) {
            val dur = track.durationMs.coerceAtLeast(180_000L)
            val action = evaluateOurWaveOutcome(track, listenedMs = 0L, durationMs = dur, completed = false)
            action.dropOriginSeedId?.let(::dropOriginSeedFromTail)
        }
    }

    private fun loadNextOurWaveBatch(lastFinishedTrack: FullTrackInfo?, crossfadeMs: Long, source: TrackPlaySource) {
        val engine = ourWaveEngine ?: run {
            playbackManager?.resetLoadingFlags()
            return
        }
        // Если уже идёт загрузка (например, фоновое восстановление сессии при старте), не сбрасываем клик Next,
        // а запоминаем отложенный переход — как только пачка придёт, трек сразу переключится.
        if (isWaveLoading && replenishmentJob?.isActive == true) {
            queuePendingAdvance(source, crossfadeMs)
            return
        }
        val seeds = currentWaveSeeds
        isWaveLoading = true
        pendingAutoAdvanceSource = null
        pendingAutoAdvanceCrossfadeMs = 0L
        playbackManager?.setLoadingFlags(
            next = source == TrackPlaySource.NEXT,
            prev = source == TrackPlaySource.PREV,
            play = source == TrackPlaySource.PLAY,
        )
        replenishmentJob?.cancel()
        replenishmentJob = scope.launch {
            try {
                val excluded = buildSet {
                    lastFinishedTrack?.let { add(it.id) }
                    addAll(wavePastTracks.map { it.id })
                }
                val result = engine.generateBatchWithMeta(
                    seeds = seeds,
                    anchorTrack = ourWaveAnchorTrack ?: lastFinishedTrack,
                    excludedIds = excluded,
                    recentPastTracks = wavePastTracks.toList() + listOfNotNull(lastFinishedTrack),
                    sessionMood = ourWaveSessionMood.snapshot(),
                    aiContext = activeAiWaveContext,
                    recentOutcomeTimeline = recentAiTimeline.toList(),
                )
                val batch = result.tracks
                if (currentWaveSeeds != seeds) {
                    clearPendingAdvanceAndResetLoading()
                    return@launch
                }
                recordBatchMoodFeedback(result)
                if (batch.isNotEmpty()) {
                    applyOurWaveSourceState(result)
                    waveTracks.clear()
                    waveTracks.addAll(batch)
                    waveCurrentIndex = 0
                    isWaveMode = true
                } else {
                    AppLogger.w("WaveManager", "Наша Волна вернула пустую пачку — сохраняем режим волны без сброса")
                }
                playbackManager?.onQueueUpdated()
                val pending = consumePendingAdvance()
                val effSource = pending?.first ?: source
                val effCrossfade = pending?.second ?: crossfadeMs
                if (waveTracks.isNotEmpty()) {
                    playFirstRecommendation(source = effSource, crossfadeMs = effCrossfade)
                } else {
                    playbackManager?.resetLoadingFlags()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e("WaveManager", "Ошибка продолжения Нашей Волны: ${e.message}", e)
                onError?.invoke(if (looksLikeNetworkError(e)) NETWORK_ERROR_MESSAGE else "Ошибка продолжения Нашей Волны: ${e.message}")
                pendingAutoAdvanceSource = null
                pendingAutoAdvanceCrossfadeMs = 0L
                playbackManager?.resetLoadingFlags()
            } finally {
                isWaveLoading = false
            }
        }
    }

    fun resetToDefaultWave(autoPlay: Boolean = true) {
        activeAiWaveContext = null
        recentAiTimeline.clear()
        outcomesSinceLastAiRecovery = AI_RECOVERY_MIN_GAP
        currentWaveTitle = null
        currentWaveSeeds = emptyList()
        effectiveWaveSource = null
        isWaveFallback = false
        try {
            saveAppConfig(AppConfigKeys.LAST_WAVE_STYLE, "")
        } catch (e: Throwable) {
            AppLogger.e("WaveManager", "Ошибка сброса стиля волны: ${e.message}", e)
        }
        loadInitialWave(autoPlay = autoPlay, source = TrackPlaySource.PLAY)
    }

    fun playWaveTrack() {
        playWaveTrack(waveCurrentIndex, TrackPlaySource.PLAY, 0L)
    }

    private fun playFirstRecommendation(source: TrackPlaySource, crossfadeMs: Long = 0L) {
        val index = recommendedIndex(0)
        if (index == null) {
            playbackManager?.resetLoadingFlags()
            releasePlaybackWakeLock()
            onError?.invoke("В рекомендациях Моей волны пока только недавно сыгранные треки")
        } else {
            playWaveTrack(index, source, crossfadeMs)
        }
    }

    override fun playWaveTrack(index: Int, source: TrackPlaySource, crossfadeMs: Long) {
        if (index < 0 || index >= waveTracks.size) {
            playbackManager?.resetLoadingFlags()
            return
        }
        pendingAutoAdvanceSource = null
        pendingAutoAdvanceCrossfadeMs = 0L
        val track = waveTracks[index]
        waveCurrentIndex = index
        isWaveMode = true
        activeWaveTrack = track
        onTrackPlaybackStarted(track)
        AppLogger.d("WaveManager", "🌊 Волна: Воспроизведение трека [$index/${waveTracks.size}]: ${track.title}")

        // 🌊 Превентивная дозагрузка: если впереди осталось <= 4 треков, сразу пополняем очередь в фоне
        val remainingAhead = waveTracks.size - (index + 1)
        if (remainingAhead <= 4 && replenishmentJob?.isActive != true) {
            replenishWaveAhead(null, track)
        }

        playbackManager?.playTrack(
            targetTrackId = track.id,
            targetTrackTitle = track.title,
            targetArtistName = track.artists.joinToString { it.name },
            targetAlbumId = track.albums.firstOrNull()?.id,
            targetCoverUri = track.coverUri,
            isManualSelection = false,
            isWave = true,
            source = source,
            crossfadeMs = crossfadeMs
        )
    }

    fun playWaveTrackDirect(track: FullTrackInfo, source: TrackPlaySource = TrackPlaySource.PLAY, crossfadeMs: Long = 0L) {
        pendingAutoAdvanceSource = null
        pendingAutoAdvanceCrossfadeMs = 0L
        isWaveMode = true
        activeWaveTrack = track
        val idx = waveTracks.indexOfFirst { it.id == track.id }
        if (idx != -1) {
            waveCurrentIndex = idx
        } else {
            // Если трек из истории отсутствовал в текущей пачке:
            // вставляем его в текущую пачку на текущую позицию, чтобы индекс и очередь были согласованы
            val insertIdx = waveCurrentIndex.coerceIn(0, waveTracks.size)
            waveTracks.add(insertIdx, track)
            waveCurrentIndex = insertIdx
        }
        onTrackPlaybackStarted(track)
        AppLogger.d("WaveManager", "🌊 Волна: Воспроизведение трека из истории: ${track.title}")
        playbackManager?.playTrack(
            targetTrackId = track.id,
            targetTrackTitle = track.title,
            targetArtistName = track.artists.joinToString { it.name },
            targetAlbumId = track.albums.firstOrNull()?.id,
            targetCoverUri = track.coverUri,
            isManualSelection = false,
            isWave = true,
            source = source,
            crossfadeMs = crossfadeMs
        )
    }

    private fun onTrackPlaybackStarted(track: FullTrackInfo) {
        val startTs = currentIsoUtcTimestamp()
        val playId = generatePlayUuid()
        trackStartTimestamps[track.id] = startTs
        trackPlayIds[track.id] = playId

        if (isOurWaveActive) return

        val radioSessionId = waveRadioSessionId ?: ynisonWaveSessionId
        val bId = waveTrackBatchMap[track.id] ?: waveBatchId
        if (!radioSessionId.isNullOrBlank() && !bId.isNullOrBlank()) {
            val albumId = track.albums.firstOrNull()?.id ?: 0
            val trackIdWithAlbum = "${track.id}:$albumId"
            scope.launch {
                repository.sendRotorFeedbackTrackStarted(
                    radioSessionId = radioSessionId,
                    batchId = bId,
                    trackIdWithAlbum = trackIdWithAlbum,
                    timestamp = startTs
                )
            }
        }
    }

    override fun playPrevWaveTrack() {
        try {
            if (!isWaveMode) {
                if (waveTracks.isNotEmpty()) {
                    playWaveTrack(waveCurrentIndex, source = TrackPlaySource.PREV)
                }
                return
            }

            if (wavePastTracks.isEmpty()) {
                AppLogger.d("WaveManager", "🌊 Волна: История назад пуста (достигнут лимит 5 треков)")
                val currentPos = playbackManager?.positionMs ?: 0L
                if (currentPos > 2000L) {
                    playbackManager?.seekTo(0L)
                }
                return
            }

            playbackManager?.setLoadingFlags(next = false, prev = true, play = false)

            val current = currentWaveTrack
            if (current != null) {
                waveFutureTracks.removeAll { it.id == current.id }
                waveFutureTracks.add(0, current)
                while (waveFutureTracks.size > 5) {
                    waveFutureTracks.removeLastOrNull()
                }
            }

            val prevTrack = wavePastTracks.removeLastOrNull() ?: run {
                AppLogger.e("WaveManager", "🌊 Волна: Не удалось извлечь предыдущий трек из истории")
                playbackManager?.setLoadingFlags(next = false, prev = false, play = false)
                return
            }
            waveFutureTracks.removeAll { it.id == prevTrack.id }
            AppLogger.d("WaveManager", "🌊 Волна: Назад к треку [в истории назад: ${wavePastTracks.size}, вперед: ${waveFutureTracks.size}]: ${prevTrack.title}")
            playWaveTrackDirect(prevTrack, source = TrackPlaySource.PREV)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            AppLogger.e("WaveManager", "Ошибка в playPrevWaveTrack: ${t.message}", t)
            playbackManager?.setLoadingFlags(next = false, prev = false, play = false)
        }
    }

    /**
     * ⏭ Переход к следующему треку в Моей волне:
     * Если пользователь ранее нажимал «Назад», возвращаемся вперед по истории.
     * Если история вперед исчерпана — пропускаем трек (skip) с запросом новой пачки.
     */
    override fun playNextWaveTrack(crossfadeMs: Long, source: TrackPlaySource) {
        playbackManager?.setLoadingFor(source)

        val current = currentWaveTrack
        while (waveFutureTracks.firstOrNull()?.id?.let { it == current?.id } == true) {
            waveFutureTracks.removeAt(0)
        }

        if (waveFutureTracks.isNotEmpty()) {
            if (current != null && wavePastTracks.lastOrNull()?.id != current.id) {
                wavePastTracks.add(current)
                if (wavePastTracks.size > MAX_WAVE_PAST_TRACKS) {
                    wavePastTracks.removeAt(0)
                }
            }
            val nextTrack = waveFutureTracks.removeAt(0)
            AppLogger.d("WaveManager", "🌊 Волна: Вперед по истории к треку [в истории вперед: ${waveFutureTracks.size}]: ${nextTrack.title}")
            playWaveTrackDirect(nextTrack, source = source, crossfadeMs = crossfadeMs)
        } else {
            skipWaveTrack(crossfadeMs = crossfadeMs, source = source)
        }
    }

    /**
     * 🌊 Возобновить или запустить Мою Волну с сохранением выбранного стиля (без сброса на дефолт)
     */
    override fun resumeOrLoadWave(autoPlay: Boolean, source: TrackPlaySource) {
        if (waveTracks.isNotEmpty()) {
            if (autoPlay) {
                val current = waveTracks.getOrNull(waveCurrentIndex)
                val playingId = playbackManager?.trackId
                if (current != null && (PlaybackQueueManager.isSameTrack(current, playingId) || !isRecentRepeat(current))) {
                    playWaveTrack(waveCurrentIndex, source)
                } else {
                    val index = recommendedIndex(waveCurrentIndex)
                    if (index != null) playWaveTrack(index, source)
                    else loadNextWaveBatchAfterNaturalCompletion(current)
                }
            }
        } else if (currentWaveSeeds.isNotEmpty()) {
            startThematicWave(currentWaveTitle, currentWaveSeeds, autoPlay = autoPlay, source = source)
        } else {
            loadInitialWave(autoPlay = autoPlay, source = source)
        }
    }

    fun togglePlayPauseWave() {
        val pm = playbackManager
        if (isWaveMode && pm?.trackId != null) {
            pm.togglePlayPause()
        } else {
            resumeOrLoadWave(autoPlay = true, source = TrackPlaySource.PLAY)
        }
    }

    /**
     * ⏭ Пропустить трек в Моей волне (skip):
     * Если в очереди уже есть следующий трек — переключаем мгновенно (Zero Latency)
     * и в фоне отправляем фидбек + обновляем хвост очереди.
     */
    fun skipWaveTrack(crossfadeMs: Long = 0L, source: TrackPlaySource = TrackPlaySource.NEXT) {
        if (!isWaveMode) {
            if (waveTracks.isNotEmpty()) {
                val nextIndex = if (waveCurrentIndex + 1 < waveTracks.size) waveCurrentIndex + 1 else 0
                val index = recommendedIndex(nextIndex)
                if (index != null) playWaveTrack(index, source, crossfadeMs)
                else playbackManager?.resetLoadingFlags()
            } else {
                playbackManager?.resetLoadingFlags()
            }
            return
        }

        val nextIndex = recommendedIndex(waveCurrentIndex + 1, currentWaveTrack?.id)
        if (nextIndex != null) {
            val oldTrack = currentWaveTrack
            val oldListenedMs = playbackManager?.currentTrackListenedMs() ?: 0L
            val oldDurationMs = oldTrack?.durationMs?.takeIf { it > 0L } ?: (playbackManager?.durationMs ?: 0L)

            if (oldTrack != null && wavePastTracks.lastOrNull()?.id != oldTrack.id) {
                wavePastTracks.add(oldTrack)
                if (wavePastTracks.size > MAX_WAVE_PAST_TRACKS) {
                    wavePastTracks.removeAt(0)
                }
            }
            waveFutureTracks.clear()

            playWaveTrack(nextIndex, source, crossfadeMs)
            val nextTrack = waveTracks[waveCurrentIndex]

            if (isOurWaveActive) {
                val wasPreLocked = oldTrack != null && preLockedTrackId == oldTrack.id
                preLockedTrackId = null
                val moodAction = if (oldTrack != null && !wasPreLocked) {
                    evaluateOurWaveOutcome(
                        track = oldTrack,
                        listenedMs = oldListenedMs,
                        durationMs = oldDurationMs,
                        completed = false,
                    )
                } else {
                    SessionMoodAction()
                }
                moodAction.dropOriginSeedId?.let(::dropOriginSeedFromTail)
                val shouldRecoverYouTube = isWaveFallback &&
                    OurWaveSeeds.modeForSeeds(currentWaveSeeds) != OurWaveMode.OFFLINE &&
                    canReprobeYouTubeNow?.invoke() == true
                if (shouldRecoverYouTube) {
                    ourWaveEngine?.clearYouTubeFailureCaches()
                }
                val shouldTriggerAiRecovery = moodAction.triggeredSkipStreak >= 3 && isAiRecoveryReadyByCooldown()
                val aiRecoveryInFlight = activeTailRebuildHasAiRecovery && replenishmentJob?.isActive == true
                val exploringRebuildInFlight = activeTailRebuildPhase == WaveMoodPhase.EXPLORING &&
                    replenishmentJob?.isActive == true &&
                    ourWaveSessionMood.phase == WaveMoodPhase.EXPLORING &&
                    !shouldTriggerAiRecovery
                if (shouldRecoverYouTube || (!aiRecoveryInFlight && !exploringRebuildInFlight && (moodAction.shouldRebuildTail || shouldTriggerAiRecovery))) {
                    rebuildOurWaveTail(
                        triggerTrack = oldTrack,
                        currentPlayingTrack = nextTrack,
                        reason = when {
                            shouldRecoverYouTube -> "восстановление YouTube"
                            shouldTriggerAiRecovery && !moodAction.shouldRebuildTail -> "ИИ-смена кластера после ${moodAction.triggeredSkipStreak} скипов"
                            else -> moodAction.reason
                        },
                        triggeredSkipStreak = moodAction.triggeredSkipStreak,
                    )
                } else {
                    val remainingAhead = waveTracks.size - (waveCurrentIndex + 1)
                    if (remainingAhead <= 4) {
                        replenishOurWaveAhead(oldTrack, nextTrack)
                    }
                }
                return
            }

        val radioSessionId = waveRadioSessionId ?: ynisonWaveSessionId
            val batchId = waveBatchId
            if (radioSessionId == null || batchId == null) {
                return
            }

            replenishmentJob?.cancel()
            replenishmentJob = scope.launch {
                try {
                    val oldAlbumId = oldTrack?.albums?.firstOrNull()?.id ?: 0
                    val oldTrackIdWithAlbum = "${oldTrack?.id}:$oldAlbumId"
                    val bId = (oldTrack?.let { waveTrackBatchMap[it.id] }) ?: waveBatchId ?: batchId
                    val playedSeconds = ((playbackManager?.positionMs ?: 0L).toDouble() / 1000.0).coerceAtLeast(0.0)
                    val durSeconds = if ((oldTrack?.durationMs ?: 0L) > 0) (oldTrack!!.durationMs.toDouble() / 1000.0) else playedSeconds
                    val startTs = (oldTrack?.let { trackStartTimestamps[it.id] }) ?: currentIsoUtcTimestamp()
                    val playId = (oldTrack?.let { trackPlayIds[it.id] }) ?: generatePlayUuid()

                    if (oldTrack != null) {
                        repository.sendPlayReport(
                            trackId = oldTrack.id,
                            albumId = oldAlbumId.toString(),
                            radioSessionId = radioSessionId,
                            batchId = bId,
                            totalPlayedSeconds = playedSeconds,
                            endPositionSeconds = playedSeconds,
                            trackLengthSeconds = durSeconds,
                            startTimestamp = startTs,
                            changeReason = "skip",
                            playId = playId
                        )

                        // Добавляем событие skip в буфер фидбеков (без trackLengthSeconds)
                        pendingWaveFeedbacks.add(
                            RotorFeedbackItem(
                                batchId = bId,
                                trackId = oldTrackIdWithAlbum,
                                eventType = "skip",
                                totalPlayedSeconds = playedSeconds,
                                trackLengthSeconds = null
                            )
                        )
                    }

                    val feedbacksToSend = pendingWaveFeedbacks.toList()
                    pendingWaveFeedbacks.clear()

                    val nextAlbumId = nextTrack.albums.firstOrNull()?.id ?: 0
                    val nextTrackIdWithAlbum = "${nextTrack.id}:$nextAlbumId"
                    val transitionQueue = listOf(nextTrackIdWithAlbum)

                    AppLogger.d("WaveManager", "🌊 Волна: отправка ${feedbacksToSend.size} фидбеков (skip: ${oldTrack?.title}), обновляем очередь после ${nextTrack.title}...")
                    val nextResponse = repository.getRotorNextTracks(
                        radioSessionId = radioSessionId,
                        feedbacks = feedbacksToSend,
                        remainingQueue = transitionQueue
                    )

                    // Заменяем треки в очереди ПОСЛЕ текущего играющего (waveCurrentIndex)
                    while (waveTracks.size > waveCurrentIndex + 1) {
                        waveTracks.removeLastOrNull() ?: break
                    }
                    val newTracks = applyRotorBatch(
                        response = nextResponse,
                        replaceQueue = false,
                        excludedIds = setOfNotNull(oldTrack?.id, nextTrack.id),
                    )
                    AppLogger.d("WaveManager", "🌊 Волна: Очередь обновлена новыми рекомендациями (${newTracks.size} шт). Всего в очереди: ${waveTracks.size}")
                    playbackManager?.onQueueUpdated()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.e("WaveManager", "Ошибка обновления очереди после skip: ${e.message}", e)
                }
            }
            return
        }

        if (isOurWaveActive) {
            val current = currentWaveTrack
            if (current != null && wavePastTracks.lastOrNull()?.id != current.id) {
                wavePastTracks.add(current)
                if (wavePastTracks.size > MAX_WAVE_PAST_TRACKS) {
                    wavePastTracks.removeAt(0)
                }
            }
            waveFutureTracks.clear()
            loadNextOurWaveBatch(current, crossfadeMs = crossfadeMs, source = source)
            return
        }

        val radioSessionId = waveRadioSessionId ?: ynisonWaveSessionId
        val batchId = waveBatchId
        if (radioSessionId == null) {
            if (isWaveLoading && replenishmentJob?.isActive == true) {
                queuePendingAdvance(source, crossfadeMs)
                return
            }
            AppLogger.w("WaveManager", "skipWaveTrack - сессия не готова, перезапускаем")
            if (currentWaveSeeds.isNotEmpty()) {
                startThematicWave(currentWaveTitle, currentWaveSeeds, autoPlay = true, source = source)
            } else {
                loadInitialWave(autoPlay = true, source = source)
            }
            return
        }

        playbackManager?.setLoadingFor(source)
        val current = currentWaveTrack
        if (current != null && wavePastTracks.lastOrNull()?.id != current.id) {
            wavePastTracks.add(current)
            if (wavePastTracks.size > MAX_WAVE_PAST_TRACKS) {
                wavePastTracks.removeAt(0)
            }
        }
        waveFutureTracks.clear()

        replenishmentJob?.cancel()
        replenishmentJob = scope.launch {
            isWaveLoading = true
            try {
                val albumId = current?.albums?.firstOrNull()?.id ?: 0
                val trackIdWithAlbum = "${current?.id}:$albumId"
                val bId = (current?.let { waveTrackBatchMap[it.id] }) ?: waveBatchId ?: batchId ?: ""
                val playedSeconds = ((playbackManager?.positionMs ?: 0L).toDouble() / 1000.0).coerceAtLeast(0.0)
                val durSeconds = if ((current?.durationMs ?: 0L) > 0) (current!!.durationMs.toDouble() / 1000.0) else playedSeconds
                val startTs = (current?.let { trackStartTimestamps[it.id] }) ?: currentIsoUtcTimestamp()
                val playId = (current?.let { trackPlayIds[it.id] }) ?: generatePlayUuid()

                if (current != null) {
                    repository.sendPlayReport(
                        trackId = current.id,
                        albumId = albumId.toString(),
                        radioSessionId = radioSessionId,
                        batchId = bId,
                        totalPlayedSeconds = playedSeconds,
                        endPositionSeconds = playedSeconds,
                        trackLengthSeconds = durSeconds,
                        startTimestamp = startTs,
                        changeReason = "skip",
                        playId = playId
                    )
                    pendingWaveFeedbacks.add(
                        RotorFeedbackItem(
                            batchId = bId,
                            trackId = trackIdWithAlbum,
                            eventType = "skip",
                            totalPlayedSeconds = playedSeconds,
                            trackLengthSeconds = null
                        )
                    )
                }

                val feedbacksToSend = pendingWaveFeedbacks.toList()
                pendingWaveFeedbacks.clear()

                val transitionQueue = emptyList<String>()

                AppLogger.d("WaveManager", "🌊 Волна: очередь пуста, отправка ${feedbacksToSend.size} фидбеков, запрашиваем новую пачку...")
                val initial = repository.getRotorNextTracks(
                    radioSessionId = radioSessionId,
                    feedbacks = feedbacksToSend,
                    remainingQueue = transitionQueue
                )
                val nextResponse = findUnplayedBatch(initial, radioSessionId)
                applyRotorBatch(
                    response = nextResponse,
                    replaceQueue = true,
                    excludedIds = setOfNotNull(current?.id),
                )
                waveCurrentIndex = 0
                isWaveMode = true
                AppLogger.i("WaveManager", "🌊 Волна: Новая пачка из ${waveTracks.size} треков загружена после skip! Запуск первого трека.")

                if (waveTracks.isNotEmpty()) {
                    playFirstRecommendation(source = source)
                } else {
                    playbackManager?.resetLoadingFlags()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e("WaveManager", "Ошибка при skip в Волне: ${e.message}", e)
                onError?.invoke(if (looksLikeNetworkError(e)) NETWORK_ERROR_MESSAGE else "Ошибка при skip в Волне: ${e.message}")
                playbackManager?.resetLoadingFlags()
            } finally {
                isWaveLoading = false
            }
        }
    }

    /**
     * 🌊 Обработка естественного окончания трека (Next не нажималась):
     * Если в истории вперед есть треки (пользователь нажимал назад) -> играем следующий из истории.
     * Иначе: если в текущей пачке еще есть треки (1..4) -> играем следующий.
     * Если доиграл 5-й трек -> загружаем новую пачку из 5 треков.
     */
    override fun onWaveTrackFinished(crossfadeMs: Long) {
        if (!isWaveMode) return
        // Доиграл трек из очереди «Далее»: он не относится к Волне, переход определяет очередь.
        if (playbackManager?.isPlayingUpNextTrack == true) {
            AppLogger.d("WaveManager", "🌊 Волна: доиграл трек очереди, фидбек Волне не отправляется")
            playbackManager?.playNextTrack(source = TrackPlaySource.PLAY, crossfadeMs = crossfadeMs)
            return
        }

        val current = currentWaveTrack
        if (current != null) recordWaveTrackFinished(current)

        while (waveFutureTracks.firstOrNull()?.id?.let { it == current?.id } == true) {
            waveFutureTracks.removeAt(0)
        }

        if (waveFutureTracks.isNotEmpty()) {
            val nextTrack = waveFutureTracks.removeAt(0)
            AppLogger.d("WaveManager", "🌊 Волна: трек доиграл. Переход к следующему из истории: ${nextTrack.title}")
            playWaveTrackDirect(nextTrack, source = TrackPlaySource.PLAY, crossfadeMs = crossfadeMs)
            return
        }

        val nextIndex = recommendedIndex(waveCurrentIndex + 1, current?.id)
        if (nextIndex != null) {
            AppLogger.d("WaveManager", "🌊 Волна: трек доиграл. Переходим к следующему треку пачки ($nextIndex/${waveTracks.size})")
            playWaveTrack(nextIndex, TrackPlaySource.PLAY, crossfadeMs)
            val nextTrack = waveTracks[waveCurrentIndex]
            if (isOurWaveActive && current != null) {
                val wasPreLocked = preLockedTrackId == current.id
                preLockedTrackId = null
                val dur = current.durationMs.takeIf { it > 0L } ?: (playbackManager?.durationMs ?: 0L)
                val moodAction = if (wasPreLocked) {
                    SessionMoodAction()
                } else {
                    evaluateOurWaveOutcome(
                        track = current,
                        listenedMs = dur,
                        durationMs = dur,
                        completed = true,
                    )
                }
                val shouldRecoverYouTube = isWaveFallback &&
                    OurWaveSeeds.modeForSeeds(currentWaveSeeds) != OurWaveMode.OFFLINE &&
                    canReprobeYouTubeNow?.invoke() == true
                if (shouldRecoverYouTube) {
                    ourWaveEngine?.clearYouTubeFailureCaches()
                }
                if (moodAction.shouldRebuildTail || shouldRecoverYouTube) {
                    rebuildOurWaveTail(
                        current,
                        nextTrack,
                        if (shouldRecoverYouTube) "восстановление YouTube" else moodAction.reason,
                    )
                    return
                }
            }
            val remainingAhead = waveTracks.size - (waveCurrentIndex + 1)
            if (remainingAhead <= 4) {
                replenishWaveAhead(current, nextTrack)
            }
            return
        }

        if (isWaveLoading && replenishmentJob?.isActive == true) {
            queuePendingAdvance(TrackPlaySource.PLAY, crossfadeMs)
            return
        }
        AppLogger.d("WaveManager", "🌊 Волна: вся пачка из ${waveTracks.size} треков доиграла. Запрашиваем следующую пачку...")
        loadNextWaveBatchAfterNaturalCompletion(current, crossfadeMs = crossfadeMs)
    }

    /** Следующим играет трек очереди «Далее»: учитываем завершение текущего трека Волны без перехода. */
    override fun reportWaveTrackFinished(trackId: String?) {
        if (!isWaveMode) return
        val current = currentWaveTrack ?: return
        if (trackId != null && !PlaybackQueueManager.isSameTrack(current, trackId)) return
        recordWaveTrackFinished(current)
    }

    private var lastFinishedPlayId: String? = null

    private fun recordWaveTrackFinished(current: FullTrackInfo) {
        if (wavePastTracks.lastOrNull()?.id != current.id) {
            wavePastTracks.add(current)
            if (wavePastTracks.size > MAX_WAVE_PAST_TRACKS) {
                wavePastTracks.removeAt(0)
            }
        }
        if (isOurWaveActive) return

        val albumId = current.albums.firstOrNull()?.id ?: 0
        val trackIdWithAlbum = "${current.id}:$albumId"
        val bId = waveTrackBatchMap[current.id] ?: waveBatchId ?: ""
        val playedSec = ((playbackManager?.durationMs ?: 0L).toDouble() / 1000.0).coerceAtLeast(0.0)
        val lengthSec = if (current.durationMs > 0) current.durationMs.toDouble() / 1000.0 else playedSec
        val startTs = trackStartTimestamps[current.id] ?: currentIsoUtcTimestamp()
        val playId = trackPlayIds[current.id] ?: generatePlayUuid()
        val radioSessionId = waveRadioSessionId ?: ynisonWaveSessionId
        // Одно прослушивание учитывается один раз, даже если завершение пришло из нескольких источников.
        if (playId == lastFinishedPlayId) return
        lastFinishedPlayId = playId

        if (!radioSessionId.isNullOrBlank() && bId.isNotBlank()) {
            scope.launch {
                repository.sendPlayReport(
                    trackId = current.id,
                    albumId = albumId.toString(),
                    radioSessionId = radioSessionId,
                    batchId = bId,
                    totalPlayedSeconds = playedSec,
                    endPositionSeconds = playedSec,
                    trackLengthSeconds = lengthSec,
                    startTimestamp = startTs,
                    changeReason = "finish",
                    playId = playId
                )
            }
        }

        pendingWaveFeedbacks.add(
            RotorFeedbackItem(
                batchId = bId,
                trackId = trackIdWithAlbum,
                eventType = "trackFinished",
                totalPlayedSeconds = playedSec,
                trackLengthSeconds = lengthSec
            )
        )
    }

    private fun replenishWaveAhead(finishedTrack: FullTrackInfo?, currentPlayingTrack: FullTrackInfo) {
        if (isOurWaveActive) {
            replenishOurWaveAhead(finishedTrack, currentPlayingTrack)
            return
        }

        val radioSessionId = waveRadioSessionId ?: ynisonWaveSessionId ?: return
        if (replenishmentJob?.isActive == true) return
        replenishmentJob = scope.launch {
            try {
                val feedbacksToSend = pendingWaveFeedbacks.toList()
                pendingWaveFeedbacks.clear()

                val currentAlbumId = currentPlayingTrack.albums.firstOrNull()?.id ?: 0
                val queueTransition = listOf("${currentPlayingTrack.id}:$currentAlbumId")

                AppLogger.d("WaveManager", "🌊 Волна: фоновое пополнение очереди (${feedbacksToSend.size} фидбеков, queue: $queueTransition)...")
                val nextResponse = repository.getRotorNextTracks(
                    radioSessionId = radioSessionId,
                    feedbacks = feedbacksToSend,
                    remainingQueue = queueTransition
                )

                applyRotorBatch(
                    response = nextResponse,
                    replaceQueue = false,
                    excludedIds = setOfNotNull(finishedTrack?.id, currentPlayingTrack.id),
                )
                AppLogger.i("WaveManager", "🌊 Волна: Очередь успешно пополнена! Всего треков: ${waveTracks.size}")
                playbackManager?.onQueueUpdated()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e("WaveManager", "Ошибка при фоновом пополнении Волны: ${e.message}", e)
            }
        }
    }

    fun loadNextWaveBatchAfterNaturalCompletion(lastFinishedTrack: FullTrackInfo? = null, crossfadeMs: Long = 0L) {
        if (!isWaveMode) return
        if (isWaveLoading && replenishmentJob?.isActive == true) return
        if (isOurWaveActive) {
            loadNextOurWaveBatch(lastFinishedTrack, crossfadeMs = crossfadeMs, source = TrackPlaySource.PLAY)
            return
        }

        val radioSessionId = waveRadioSessionId ?: ynisonWaveSessionId
        if (radioSessionId == null) {
            loadInitialWave(autoPlay = true, source = TrackPlaySource.PLAY)
            return
        }

        isWaveLoading = true
        playbackManager?.setLoadingFlags(next = false, prev = false, play = true)
        replenishmentJob?.cancel()
        replenishmentJob = scope.launch {
            try {
                val feedbacksToSend = pendingWaveFeedbacks.toList()
                pendingWaveFeedbacks.clear()

                val queueList = emptyList<String>()

                AppLogger.d("WaveManager", "🌊 Волна: пачка завершена, отправка ${feedbacksToSend.size} накопленных фидбеков...")
                val initial = repository.getRotorNextTracks(
                    radioSessionId = radioSessionId,
                    feedbacks = feedbacksToSend,
                    remainingQueue = queueList
                )
                val nextResponse = findUnplayedBatch(initial, radioSessionId)
                applyRotorBatch(
                    response = nextResponse,
                    replaceQueue = true,
                    excludedIds = setOfNotNull(lastFinishedTrack?.id),
                )
                waveCurrentIndex = 0
                isWaveMode = true
                AppLogger.d("WaveManager", "🌊 Волна: Новая пачка из ${waveTracks.size} треков получена после завершения предыдущей! Запуск.")

                if (waveTracks.isNotEmpty()) {
                    playFirstRecommendation(source = TrackPlaySource.PLAY, crossfadeMs = crossfadeMs)
                } else {
                    playbackManager?.resetLoadingFlags()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e("WaveManager", "Ошибка при загрузке следующей пачки Волны: ${e.message}", e)
                onError?.invoke(if (looksLikeNetworkError(e)) NETWORK_ERROR_MESSAGE else "Ошибка при загрузке следующей пачки Волны: ${e.message}")
                playbackManager?.resetLoadingFlags()
            } finally {
                isWaveLoading = false
            }
        }
    }

    private fun applyRotorBatch(
        response: RotorSessionResponse,
        replaceQueue: Boolean,
        excludedIds: Set<String> = emptySet(),
    ): List<FullTrackInfo> {
        waveBatchId = response.batchId
        if (replaceQueue) waveTracks.clear()
        val newTracks = response.sequence.mapNotNull { it.track }
        if (newTracks.size >= 2) {
            onStationArtistsLoaded?.invoke(newTracks.mapNotNull { it.artists.firstOrNull()?.name })
        }
        val existingIds = if (replaceQueue) emptySet() else waveTracks.map { it.id }.toSet()
        val pastIds = wavePastTracks.map { it.id }.toSet()
        val forbiddenIds = buildSet {
            addAll(existingIds)
            addAll(pastIds)
            addAll(excludedIds)
        }
        val filteredNew = newTracks.filter { it.id !in forbiddenIds }.distinctBy { it.id }
        val finalNew = if (filteredNew.isNotEmpty()) {
            filteredNew
        } else {
            newTracks.filter { it.id !in existingIds && it.id !in excludedIds }.distinctBy { it.id }
        }
        waveTracks.addAll(if (replaceQueue && finalNew.isEmpty()) newTracks else finalNew)
        response.batchId?.let { batchId ->
            newTracks.forEach { waveTrackBatchMap[it.id] = batchId }
        }
        response.sequence.forEach { item ->
            val track = item.track
            if (item.liked && track != null) {
                onTrackLiked?.invoke(track.id)
            }
        }
        return newTracks
    }

    override fun onTrackIdResolved(originalTrackId: String, resolvedTrackId: String) {
        if (originalTrackId == resolvedTrackId || resolvedTrackId.isBlank()) return
        fun FullTrackInfo.withResolvedId(): FullTrackInfo =
            if (PlaybackQueueManager.isSameTrack(this, originalTrackId) && realId != resolvedTrackId) {
                copy(realId = resolvedTrackId)
            } else {
                this
            }

        for (i in waveTracks.indices) {
            val updated = waveTracks[i].withResolvedId()
            if (updated !== waveTracks[i]) waveTracks[i] = updated
        }
        for (i in wavePastTracks.indices) {
            val updated = wavePastTracks[i].withResolvedId()
            if (updated !== wavePastTracks[i]) wavePastTracks[i] = updated
        }
        for (i in waveFutureTracks.indices) {
            val updated = waveFutureTracks[i].withResolvedId()
            if (updated !== waveFutureTracks[i]) waveFutureTracks[i] = updated
        }
        activeWaveTrack = activeWaveTrack?.withResolvedId()
    }

    fun removeTrackFromQueue(trackId: String, playNextIfCurrent: Boolean = false) {
        val removedIndices = waveTracks.indices.filter { PlaybackQueueManager.isSameTrack(waveTracks[it], trackId) }
        val removedCurrent = waveTracks.getOrNull(waveCurrentIndex)?.let { PlaybackQueueManager.isSameTrack(it, trackId) } == true
        for (idx in removedIndices.asReversed()) {
            waveTracks.removeAt(idx)
            if (idx < waveCurrentIndex) {
                waveCurrentIndex--
            }
        }
        wavePastTracks.removeAll { PlaybackQueueManager.isSameTrack(it, trackId) }
        waveFutureTracks.removeAll { PlaybackQueueManager.isSameTrack(it, trackId) }
        val searchStart = (if (removedCurrent) waveCurrentIndex else waveCurrentIndex + 1).coerceAtLeast(0)
        waveCurrentIndex = if (waveTracks.isEmpty()) 0 else waveCurrentIndex.coerceIn(0, waveTracks.lastIndex)
        if (removedCurrent) {
            activeWaveTrack = waveTracks.getOrNull(waveCurrentIndex)
        }
        if (removedIndices.isNotEmpty()) {
            playbackManager?.onQueueUpdated()
        }
        if (playNextIfCurrent && isWaveMode) {
            val nextIndex = recommendedIndex(searchStart, trackId)
            if (nextIndex != null) {
                playWaveTrack(nextIndex, TrackPlaySource.PLAY)
            } else {
                loadNextWaveBatchAfterNaturalCompletion(null)
            }
        }
    }

    /**
     * Сбросить режим Волны при запуске трека не из Волны (из поиска или плейлиста).
     */
    fun resetWaveMode() {
        isWaveMode = false
        pendingAutoAdvanceSource = null
        pendingAutoAdvanceCrossfadeMs = 0L
        replenishmentJob?.cancel()
        activeTailRebuildHasAiRecovery = false
        activeTailRebuildPhase = null
        pendingWaveFeedbacks.clear()
        trackStartTimestamps.clear()
        trackPlayIds.clear()
    }
}
