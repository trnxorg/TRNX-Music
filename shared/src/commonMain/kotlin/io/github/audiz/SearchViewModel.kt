package io.github.audiz

import io.github.audiz.api.CatalogRepository
import io.github.audiz.soundcloud.SoundCloud
import io.github.audiz.soundcloud.CloudSave
import io.github.audiz.soundcloud.CloudLikes
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.search.TrnxWaveCatalog
import io.github.audiz.wave.OurWaveSeeds
import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.search.HomeMix
import io.github.audiz.fckcensor.YtmDiscovery
import kotlin.concurrent.Volatile
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.audiz.api.MusicRepository
import io.github.audiz.addons.AiBlacklist
import io.github.audiz.addons.AiFilterMode
import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.FckCensorControl
import io.github.audiz.fckcensor.FckCensorSettings
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.ui.AppBackgroundColor
import io.github.audiz.ui.BackgroundPattern
import io.github.audiz.addons.loadBundledAiBlacklist
import io.github.audiz.models.ArtistAlbumBrief
import io.github.audiz.models.ArtistInfo
import io.github.audiz.models.AlbumInfo
import io.github.audiz.models.SearchResults
import io.github.audiz.models.TypedResult
import io.github.audiz.models.toTrackInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.LrcParser
import io.github.audiz.models.LyricsSource
import io.github.audiz.models.TrackChartEntrySummary
import io.github.audiz.models.TrackExtendedInfo
import io.github.audiz.models.TrackLyrics
import io.github.audiz.models.ThematicWavePreset
import io.github.audiz.models.WaveThemeCategory
import io.github.audiz.models.WaveThemeOption
import io.github.audiz.models.isLocal
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.api.generatePlayUuid
import io.github.audiz.download.DownloadManager
import io.github.audiz.player.LocalTrackResolver
import io.github.audiz.player.PlaybackManager
import io.github.audiz.player.RecentPlaybackHistory
import io.github.audiz.player.PlaybackQueueSource
import io.github.audiz.player.PlaybackQueueManager
import io.github.audiz.player.PlayerUiState
import io.github.audiz.player.PlayerTrackRemoval
import io.github.audiz.player.TrackRemovalSelection
import io.github.audiz.player.resolvePlayerArtist
import io.github.audiz.playlist.PlaylistManager
import io.github.audiz.playlist.PlaylistDownloadProgress
import io.github.audiz.playlist.PlaylistDownloadReport
import io.github.audiz.settings.SettingsManager
import io.github.audiz.wave.WaveDisplayInfo
import io.github.audiz.wave.WaveManager
import io.github.audiz.wave.WaveTitleFormatter
import io.github.audiz.local.LocalMediaManager
import io.github.audiz.models.CustomMediaSource
import io.github.audiz.models.FolderListing
import io.github.audiz.models.LocalSourceType
import io.github.audiz.models.LastPlaybackSession
import io.github.audiz.models.LastPlaybackType
import io.github.audiz.player.PlaybackSessionManager
import io.github.audiz.tracklist.TrackListCoordinator
import io.github.audiz.tracklist.TrackListNavigation
import io.github.audiz.tracklist.TrackListScrollRequest
import io.github.audiz.tracklist.TrackListSort
import io.github.audiz.tracklist.TrackListSortField
import io.github.audiz.util.AppLogger
import io.github.audiz.search.PlaylistTrackIndex
import io.github.audiz.search.SearchSource
import io.github.audiz.search.MusicServices
import io.github.audiz.search.SpotifyEntry
import io.github.audiz.search.SpotifyRow
import io.github.audiz.search.spotifyTrackId
import io.github.audiz.search.spotifyLikes
import io.github.audiz.search.musicAlbumDetails
import io.github.audiz.search.albumInfo
import io.github.audiz.search.toFullTrackInfo
import io.github.audiz.search.SearchTarget
import io.github.audiz.search.SearchFilter
import io.github.audiz.search.SearchSuggestion
import io.github.audiz.search.SearchSuggestionType
import io.github.audiz.search.SuggestionPlaylistRef
import io.github.audiz.search.buildSearchSuggestions
import io.github.audiz.torrent.TrackerSearchController
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

enum class TrackPlaySource {
    PLAY,
    NEXT,
    PREV
}

internal fun shouldDisplayWaveQueue(
    isWaveMode: Boolean,
    isPreviewingTrackList: Boolean,
    isDownloadedTracksScreen: Boolean,
): Boolean = isWaveMode && !isPreviewingTrackList && !isDownloadedTracksScreen

enum class TracksListOrigin {
    HOME,
    SEARCH,
    COLLECTIONS,
    FOLDER_BROWSER,
    MEDIA_LIBRARY,
    MOBILE_PLAYER
}

internal enum class AlbumLikeToggleResult {
    LIKED,
    UNLIKED,
    LIKE_FAILED,
    UNLIKE_FAILED,
}

/**
 * Оптимистично меняет лайк альбома Яндекса. При неуспешном сетевом вызове
 * запись возвращается на прежнее место, поэтому ложного исчезновения нет.
 * Сетевые лямбды сами могут переключаться на IO; список меняется в потоке UI.
 */
internal suspend fun toggleYandexAlbumLike(
    albums: MutableList<ArtistAlbumBrief>,
    album: ArtistAlbumBrief,
    likeRemote: suspend () -> Boolean,
    unlikeRemote: suspend () -> Boolean,
): AlbumLikeToggleResult {
    val existingIndex = albums.indexOfFirst { it.id == album.id }
    if (existingIndex >= 0) {
        val existing = albums.removeAt(existingIndex)
        val succeeded = try {
            unlikeRemote()
        } catch (error: Exception) {
            if (albums.none { it.id == existing.id }) {
                albums.add(existingIndex.coerceIn(0, albums.size), existing)
            }
            throw error
        }
        if (succeeded) {
            // Фоновое обновление могло вернуть старую серверную копию во время запроса.
            albums.removeAll { it.id == existing.id }
            return AlbumLikeToggleResult.UNLIKED
        }
        if (albums.none { it.id == existing.id }) {
            albums.add(existingIndex.coerceIn(0, albums.size), existing)
        }
        return AlbumLikeToggleResult.UNLIKE_FAILED
    }

    if (!likeRemote()) return AlbumLikeToggleResult.LIKE_FAILED
    if (albums.none { it.id == album.id }) albums.add(album)
    return AlbumLikeToggleResult.LIKED
}

class SearchViewModel(private val repository: MusicRepository = CatalogRepository()) : ViewModel() {

    private val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        AppLogger.e("SearchViewModel", "❌ Uncaught coroutine exception: ${throwable.message}")
    }

    private fun launchSafe(block: suspend CoroutineScope.() -> Unit): Job {
        return viewModelScope.launch(Dispatchers.Main.immediate + coroutineExceptionHandler) {
            try {
                block()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                AppLogger.e("SearchViewModel", "❌ Error in safe coroutine: ${t.message}")
            }
        }
    }

    var searchQuery: String
        get() = searchCoordinator.searchQuery
        set(value) { searchCoordinator.searchQuery = value }
    val activeSearchQuery: String?
        get() = searchCoordinator.activeSearchQuery
    var isLoading by mutableStateOf(false)
        private set
    var errorMessage by mutableStateOf<String?>(null)
    var infoMessage by mutableStateOf<String?>(null)
    val searchResult: SearchResults?
        get() = searchCoordinator.searchResult

    val loadedTracks: androidx.compose.runtime.snapshots.SnapshotStateList<FullTrackInfo>
        get() = trackListCoordinator.loadedTracks

    var isDownloadedTracksScreen: Boolean
        get() = trackListCoordinator.isDownloadedTracksScreen
        set(value) { trackListCoordinator.isDownloadedTracksScreen = value }

    private var _isTracksListVisible = mutableStateOf(loadAppConfig(AppConfigKeys.TRACKS_LIST_VISIBLE) == "true")
    var isTracksListVisible: Boolean
        get() = _isTracksListVisible.value
        set(value) {
            _isTracksListVisible.value = value
            saveAppConfig(AppConfigKeys.TRACKS_LIST_VISIBLE, value.toString())
        }

    var activeBrowsedFolderSource: CustomMediaSource?
        get() = trackListCoordinator.activeBrowsedFolderSource
        set(value) { trackListCoordinator.activeBrowsedFolderSource = value }
    var activeBrowsedFolderPath: String?
        get() = trackListCoordinator.activeBrowsedFolderPath
        set(value) { trackListCoordinator.activeBrowsedFolderPath = value }
    var tracksListOrigin: TracksListOrigin
        get() = trackListCoordinator.tracksListOrigin
        set(value) { trackListCoordinator.tracksListOrigin = value }

    fun resetBrowsedFolder() = trackListCoordinator.resetBrowsedFolder()

    var activeQueueSource: CustomMediaSource?
        get() = trackListCoordinator.activeQueueSource
        set(value) { trackListCoordinator.activeQueueSource = value }
    var activeQueueFolderPath: String?
        get() = trackListCoordinator.activeQueueFolderPath
        set(value) { trackListCoordinator.activeQueueFolderPath = value }
    var activeQueueFolderName: String?
        get() = trackListCoordinator.activeQueueFolderName
        set(value) { trackListCoordinator.activeQueueFolderName = value }

    val personalPlaylists: androidx.compose.runtime.snapshots.SnapshotStateList<io.github.audiz.models.PersonalPlaylistItemData>
        get() = playlistManager.personalPlaylists
    val isPersonalPlaylistsLoading: Boolean
        get() = playlistManager.isPersonalPlaylistsLoading

    val editorialCharts: androidx.compose.runtime.snapshots.SnapshotStateList<io.github.audiz.models.ChartCollection>
        get() = playlistManager.editorialCharts
    val editorialPlaylists: androidx.compose.runtime.snapshots.SnapshotStateList<PlaylistInfo>
        get() = playlistManager.editorialPlaylists
    val editorialNewReleases: androidx.compose.runtime.snapshots.SnapshotStateList<io.github.audiz.models.NewReleaseAlbum>
        get() = playlistManager.editorialNewReleases
    val isEditorialShowcaseLoading: Boolean
        get() = playlistManager.isEditorialShowcaseLoading
    val chartTrackPositions: Map<String, io.github.audiz.models.ChartPositionInfo>
        get() = trackListCoordinator.chartTrackPositions

    val localPlaylists: androidx.compose.runtime.snapshots.SnapshotStateList<LocalPlaylist>
        get() = playlistManager.localPlaylists
    val isLocalPlaylistsLoading: Boolean
        get() = playlistManager.isLocalPlaylistsLoading

    val userPlaylists: androidx.compose.runtime.snapshots.SnapshotStateList<PlaylistInfo>
        get() = playlistManager.userPlaylists
    val isUserPlaylistsLoading: Boolean
        get() = playlistManager.isUserPlaylistsLoading
    var currentOpenUserPlaylist: PlaylistInfo?
        get() = if (trackListNavigation.isPreview) trackListCoordinator.viewedUserPlaylist else playlistManager.currentOpenUserPlaylist
        set(value) { playlistManager.currentOpenUserPlaylist = value }

    val userPlaylistsTrackIds: androidx.compose.runtime.snapshots.SnapshotStateMap<Long, Set<String>>
        get() = playlistManager.userPlaylistsTrackIds

    var currentScreenTitle: String
        get() = trackListCoordinator.currentScreenTitle
        set(value) { trackListCoordinator.currentScreenTitle = value }

    val isShuffleEnabled: Boolean
        get() = playbackManager.isShuffleEnabled

    fun toggleShuffle() {
        playbackManager.toggleShuffle()
    }

    val allTrackIds: List<String>
        get() = trackListCoordinator.allTrackIds
    val totalTracksCount: Int
        get() = trackListCoordinator.totalTracksCount

    val isLoadingAllPages: Boolean
        get() = trackListCoordinator.isLoadingAllPages

    val canLoadMore: Boolean
        get() = trackListCoordinator.canLoadMore

    val currentTrackListSort: TrackListSort
        get() = trackListCoordinator.sortOrder

    fun selectTrackListSort(field: TrackListSortField) {
        trackListCoordinator.selectSortField(field)
    }

    val downloadingTrackId: String? get() = downloadManager.downloadingTrackId
    val isTrackDownloading: Boolean get() = downloadManager.isTrackDownloading
    val downloadVersion: Int get() = downloadManager.downloadVersion

    val currentAccessToken: String
        get() = settingsManager.currentAccessToken

    var currentSessionCookie: String
        get() = settingsManager.currentSessionCookie
        set(value) { settingsManager.currentSessionCookie = value }

    val ynisonWaveSessionId: String? get() = waveManager.ynisonWaveSessionId
    val isFetchingYnison: Boolean get() = waveManager.isFetchingYnison
    val ynisonHost: String? get() = waveManager.ynisonHost
    val ynisonError: String? get() = waveManager.ynisonError
    val waveRadioSessionId: String? get() = waveManager.waveRadioSessionId
    val waveBatchId: String? get() = waveManager.waveBatchId
    val waveTracks: androidx.compose.runtime.snapshots.SnapshotStateList<FullTrackInfo> get() = waveManager.waveTracks
    val waveCurrentIndex: Int get() = waveManager.waveCurrentIndex
    val isWaveMode: Boolean get() = waveManager.isWaveMode
    val isWaveLoading: Boolean get() = waveManager.isWaveLoading
    val activeWaveTrack: FullTrackInfo? get() = waveManager.activeWaveTrack
    val currentWaveTrack: FullTrackInfo? get() = waveManager.currentWaveTrack
    val wavePastTracks: androidx.compose.runtime.snapshots.SnapshotStateList<FullTrackInfo> get() = waveManager.wavePastTracks
    val waveFutureTracks: androidx.compose.runtime.snapshots.SnapshotStateList<FullTrackInfo> get() = waveManager.waveFutureTracks
    val currentWaveTitle: String? get() = waveManager.currentWaveTitle
    val currentWaveSeeds: List<String> get() = waveManager.currentWaveSeeds
    val recentThematicWaves: List<ThematicWavePreset> get() = waveManager.recentThematicWaves
    val defaultThematicWaves: List<ThematicWavePreset> get() = waveManager.defaultThematicWaves
    val thematicWavePresets: List<ThematicWavePreset> get() = WaveManager.ALL_STYLE_PRESETS
    val personalWaveStations: List<WaveThemeOption> get() = waveManager.personalWaveStations
    val waveCategories: List<WaveThemeCategory> get() = waveManager.waveCategories
    val isWaveCatalogLoading: Boolean get() = waveManager.isWaveCatalogLoading
    val suggestedWaveArtists: List<WaveThemeOption>
        get() = buildSuggestedWaveArtists()
    val quickWaveChips: List<ThematicWavePreset>
        get() = waveManager.buildQuickWaveChips(artistWaves = suggestedWaveArtists, limit = 4)
    val currentWaveTrackCandidate: WaveThemeOption?
        get() = buildCurrentTrackWaveCandidate()
    val currentWaveDisplay: WaveDisplayInfo?
        get() {
            val title = currentWaveTitle
            val seeds = currentWaveSeeds
            if (seeds.isEmpty() && (title.isNullOrBlank() || title.equals("Моя Волна", ignoreCase = true))) {
                return null
            }
            return WaveTitleFormatter.format(title, seeds, waveCategories)
        }

    fun formatWavePresetDisplay(title: String?, seeds: List<String>): WaveDisplayInfo =
        WaveTitleFormatter.format(title, seeds, waveCategories)

    val cookieService: YandexCookieService get() = settingsManager.cookieService
    val isExchangingToken: Boolean get() = settingsManager.isExchangingToken
    var authStatusMessage: String?
        get() = settingsManager.authStatusMessage
        set(value) { settingsManager.authStatusMessage = value }
    private val messageEvents = Channel<String>(Channel.CONFLATED)
    val messages = messageEvents.receiveAsFlow()

    private fun showMessage(message: String) {
        messageEvents.trySend(message)
    }

    private val playbackErrorEvents = Channel<String>(Channel.CONFLATED)
    /** Ошибки воспроизведения/загрузки трека: показываются поверх плеера закрываемым уведомлением. */
    val playbackErrors = playbackErrorEvents.receiveAsFlow()

    var storageStatusMessage: String?
        get() = settingsManager.storageStatusMessage
        set(value) { settingsManager.storageStatusMessage = value }

    val plusStatus get() = settingsManager.plusStatus
    fun refreshPlusSubscription() {
        launchSafe { settingsManager.checkPlusSubscription() }
    }

    // 🎚️ Качество скачивания ("1" = low, "2" = high)
    val selectedQuality: String
        get() = settingsManager.selectedQuality

    // 🎨 Тема (Dark, Light, System)
    val appTheme: String
        get() = settingsManager.appTheme

    val accentColor: String
        get() = settingsManager.accentColor

    val accentShade: Float
        get() = settingsManager.accentShade

    val accentTone: Float
        get() = settingsManager.accentTone

    val wallpaperCoordinator = io.github.audiz.settings.WallpaperCoordinator(launchSafe = ::launchSafe)

    val backgroundColor get() = settingsManager.backgroundColor
    val wallpaperDim get() = settingsManager.wallpaperDim

    fun saveBackgroundColor(color: AppBackgroundColor) {
        if (wallpaperCoordinator.isWallpaperImporting) return
        settingsManager.saveBackgroundColor(color)
        wallpaperCoordinator.saveBackgroundPattern(BackgroundPattern.Plain)
    }

    fun saveWallpaperDim(percent: Int) = settingsManager.saveWallpaperDim(percent)


    fun saveQuality(quality: String) {
        settingsManager.saveQuality(quality)
    }

    fun saveTheme(theme: String) {
        settingsManager.saveTheme(theme)
    }

    fun saveAccentColor(color: String) {
        settingsManager.saveAccentColor(color)
    }

    fun updateAccentShade(shade: Float, persist: Boolean) {
        settingsManager.updateAccentShade(shade, persist)
    }

    fun updateAccentTone(tone: Float, persist: Boolean) {
        settingsManager.updateAccentTone(tone, persist)
    }

    val uiMode: String
        get() = settingsManager.uiMode

    fun saveUiMode(mode: String) {
        settingsManager.saveUiMode(mode)
    }

    val isMobileUi: Boolean
        get() = settingsManager.isMobileUi

    val isRecordToDiskActive: Boolean get() = downloadManager.isRecordToDiskActive
    val isRecordOnlyListenedActive: Boolean get() = downloadManager.isRecordOnlyListenedActive
    fun toggleRecordToDisk(active: Boolean = !isRecordToDiskActive) = downloadManager.toggleRecordToDisk(active)
    fun toggleRecordOnlyListened(active: Boolean = !isRecordOnlyListenedActive) = downloadManager.toggleRecordOnlyListened(active)

    val isUiWatchdogActive: Boolean get() = settingsManager.isUiWatchdogEnabled
    fun toggleUiWatchdog(active: Boolean = !isUiWatchdogActive) = settingsManager.toggleUiWatchdog(active)

    val isSpectrumVisualizerEnabled: Boolean get() = settingsManager.isSpectrumVisualizerEnabled
    fun toggleSpectrumVisualizer(enabled: Boolean = !isSpectrumVisualizerEnabled) =
        settingsManager.toggleSpectrumVisualizer(enabled)

    val isLyricsTranslationEnabled: Boolean get() = settingsManager.isLyricsTranslationEnabled
    fun toggleLyricsTranslation(enabled: Boolean = !isLyricsTranslationEnabled) =
        settingsManager.toggleLyricsTranslation(enabled)

    val homeMediaCoordinator: io.github.audiz.settings.HomeMediaCoordinator by lazy {
        io.github.audiz.settings.HomeMediaCoordinator(
            repository = repository,
            settingsManager = settingsManager,
            launchSafe = ::launchSafe,
            getAccessToken = { currentAccessToken },
            getPlayerCoverUri = { playerCoverUri },
            isCurrentTrackLiked = { isCurrentTrackLiked },
            getFirstLikedTrackId = { likedTrackIds.firstOrNull() },
            getLatestHistoryCoverUri = { latestHistoryCoverUri },
        )
    }

    val isHomeHeroBackdropEnabled: Boolean get() = settingsManager.isHomeHeroBackdropEnabled
    fun toggleHomeHeroBackdrop(enabled: Boolean) = settingsManager.toggleHomeHeroBackdrop(enabled)

    val pinnedHomeHeroCoverUri: String? get() = settingsManager.pinnedHomeHeroCoverUri
    val isHomeHeroCoverPinned: Boolean get() = pinnedHomeHeroCoverUri != null

    val isHomeRowCoversEnabled: Boolean get() = settingsManager.isHomeRowCoversEnabled
    fun toggleHomeRowCovers(enabled: Boolean) = settingsManager.toggleHomeRowCovers(enabled)

    val isHomeRowCoversPinned: Boolean get() = settingsManager.isHomeRowCoversPinned
    val pinnedHomeQuickCoverUri: String? get() = settingsManager.pinnedHomeQuickCoverUri
    val pinnedHomeSecondaryCoverUri: String? get() = settingsManager.pinnedHomeSecondaryCoverUri

    val homeLayout: io.github.audiz.ui.HomeLayout get() = settingsManager.homeLayout
    fun saveHomeLayout(layout: io.github.audiz.ui.HomeLayout) = settingsManager.saveHomeLayout(layout)

    val homeFreshSourceKey: String? get() = settingsManager.homeFreshSourceKey
    fun saveHomeFreshSource(key: String?) = settingsManager.saveHomeFreshSource(key)

    val proxySettings: io.github.audiz.network.ProxySettings get() = settingsManager.proxySettings
    val isTestingProxy: Boolean get() = settingsManager.isTestingProxy
    val proxyTestResult: io.github.audiz.network.ProxyTestResult? get() = settingsManager.proxyTestResult
    val isTestingYouTubeRadio: Boolean get() = settingsManager.isTestingYouTubeRadio
    val youTubeRadioTestResult: io.github.audiz.network.ProxyTestResult? get() = settingsManager.youTubeRadioTestResult
    private var proxyTestJob: Job? = null
    private var youtubeRadioTestJob: Job? = null

    fun saveProxySettings(settings: io.github.audiz.network.ProxySettings) {
        proxyTestJob?.cancel()
        youtubeRadioTestJob?.cancel()
        settingsManager.saveProxySettings(settings)
        io.github.audiz.fckcensor.ytmBackground.reset()
        io.github.audiz.fckcensor.YtmDiscovery.resetRadio()
        homeReleases.resetRetry()
        waveManager.onNetworkOrProxyChanged()
    }

    fun testProxyConnection(settings: io.github.audiz.network.ProxySettings) {
        proxyTestJob?.cancel()
        proxyTestJob = viewModelScope.launch {
            settingsManager.testProxyConnection(settings)
            if (settingsManager.proxyTestResult is io.github.audiz.network.ProxyTestResult.Success) {
                if (settings.normalized() == settingsManager.proxySettings.normalized()) {
                    io.github.audiz.fckcensor.ytmBackground.reset()
                    io.github.audiz.fckcensor.YtmDiscovery.resetRadio()
                    homeReleases.resetRetry()
                    waveManager.onNetworkOrProxyChanged()
                }
            }
        }
    }

    fun testYouTubeRadio(settings: io.github.audiz.network.ProxySettings) {
        youtubeRadioTestJob?.cancel()
        youtubeRadioTestJob = viewModelScope.launch {
            settingsManager.testYouTubeRadio(settings)
            if (settingsManager.youTubeRadioTestResult is io.github.audiz.network.ProxyTestResult.Success) {
                if (settings.normalized() == settingsManager.proxySettings.normalized()) {
                    io.github.audiz.fckcensor.ytmBackground.reset()
                    io.github.audiz.fckcensor.YtmDiscovery.resetRadio()
                    homeReleases.resetRetry()
                    waveManager.onNetworkOrProxyChanged()
                }
            }
        }
    }

    val trackTitleMarqueeMode: io.github.audiz.ui.TrackTitleMarqueeMode
        get() = settingsManager.trackTitleMarqueeMode

    fun saveTrackTitleMarqueeMode(mode: io.github.audiz.ui.TrackTitleMarqueeMode) =
        settingsManager.saveTrackTitleMarqueeMode(mode)

    val isCurrentTrackSavingToDisk: Boolean get() = downloadManager.isCurrentTrackSavingToDisk

    val isCurrentTrackLocal: Boolean
        get() {
            val id = playerTrackId ?: currentWaveTrack?.id ?: return false
            return isLocalTrackId(id)
        }

    internal fun saveOrManagePlayerTrack(onManage: (FullTrackInfo) -> Unit) {
        val id = playerTrackId ?: return
        if (isLocalTrackId(id) || isCurrentTrackSavingToDisk) return
        val track = playerActionTrack() ?: return
        val title = playerTrackTitle
        val artist = playerArtistName
        launchSafe {
            val saved = withContext(DispatcherIO) {
                downloadManager.isTrackDownloaded(artist, title, id, track.version)
            }
            if (playerTrackId != id || isCurrentTrackSavingToDisk) return@launchSafe
            if (saved) onManage(track) else downloadTrack(track)
        }
    }

    var isSharingTrack by mutableStateOf(false)
        private set

    /** Поделиться текущим воспроизводимым треком через мессенджер (без скачивания на диск) */
    fun shareCurrentTrack() {
        val trackId = playerTrackId ?: currentWaveTrack?.id ?: return
        val wave = currentWaveTrack.forPlayer(trackId)
        val title = playerTrackTitle.ifBlank { wave?.title.orEmpty() }
        val artist = playerArtistName.ifBlank { wave?.artists?.joinToString { it.name }.orEmpty() }
        val albumId = playerAlbumId ?: wave?.albums?.firstOrNull()?.id

        // Если файл уже скачан или играет с диска — передаем его путь.
        // Иначе трек НЕ скачиваем на диск, передаем пустую строку (отправляется текстовая ссылка).
        val existingFilePath = currentPlayingFilePath?.takeIf { localFileExists(it) }
            ?: downloadManager.getDownloadedTrackPath(artist, title, trackId, playbackManager.findTrackInfo(trackId)?.version)

        try {
            shareTrackFile(
                filePath = existingFilePath ?: "",
                title = title,
                artist = artist,
                trackId = trackId,
                albumId = albumId
            )
            showMessage("📋 Ссылка на трек скопирована в буфер обмена")
        } catch (e: Exception) {
            errorMessage = "Ошибка при отправке трека: ${e.message}"
        }
    }

    val musicStoragePath: String
        get() = settingsManager.musicStoragePath

    val likedTrackIds: androidx.compose.runtime.snapshots.SnapshotStateSet<String> get() = playlistManager.likedTrackIds

    val dislikedTrackIds: androidx.compose.runtime.snapshots.SnapshotStateSet<String> get() = playlistManager.dislikedTrackIds

    val isCurrentTrackLiked: Boolean
        get() = isTrackFavorite(playerTrackId ?: currentWaveTrack?.id, playlistManager::isTrackLiked)

    val isCurrentTrackDisliked: Boolean
        get() {
            val id = playerTrackId ?: currentWaveTrack?.id
            return trackLikeSource(id) == TrackLikeSource.YANDEX && playlistManager.isTrackDisliked(id)
        }

    /** 🔄 Версия состояния плейлистов (для реактивного обновления UI при добавлении/удалении треков) */
    val playlistsVersion: Long get() = playlistManager.playlistsVersion

    fun toggleLikeCurrentTrack() {
        val id = playerTrackId ?: currentWaveTrack?.id ?: return
        val source = trackLikeSource(id) ?: return
        val wave = currentWaveTrack.forPlayer(id)
        if (source == TrackLikeSource.YANDEX) {
            playlistManager.toggleLike(id, playerAlbumId ?: wave?.albums?.firstOrNull()?.id)
            val liked = playlistManager.isTrackLiked(id)
            playbackManager.systemMediaControls.updateLikedState(liked)
            if (liked && wave != null) waveManager.onOurWaveTrackLiked(wave)
            return
        }
        toggleLikeTrack(externalLikeMetadata(
            id = id,
            catalog = playbackManager.findTrackInfo(id) ?: SoundCloud.row(id)?.track,
            wave = wave,
            title = playerTrackTitle,
            artist = playerArtistName,
            durationMs = playerDurationMs,
            cover = playbackManager.coverUri,
        ))
    }

    internal fun isTasteTrackLiked(track: FullTrackInfo): Boolean? =
        track.favoriteId()?.let { isTrackFavorite(it, playlistManager::isTrackLiked) }

    fun toggleLikeTrack(track: FullTrackInfo) {
        val id = track.favoriteId() ?: return
        likes.toggleLikeTrack(track)
        val playing = playerTrackId ?: currentWaveTrack?.id
        if (trackLikeSource(playing) == trackLikeSource(id) && PlaybackQueueManager.isSameTrack(track, playing)) {
            val liked = likes.isLiked(track)
            playbackManager.systemMediaControls.updateLikedState(liked)
            if (liked) waveManager.onOurWaveTrackLiked(track)
        }
    }

    /** Всегда поставить дизлайк текущему треку и переключить на следующий */
    fun dislikeCurrentTrackAndSkip() {
        if (isCurrentTrackLocal) {
            playNextTrack(source = TrackPlaySource.PLAY)
            return
        }
        val trackId = playerTrackId ?: currentWaveTrack?.id ?: run {
            playNextTrack(source = TrackPlaySource.PLAY)
            return
        }
        val albumId = playerAlbumId ?: currentWaveTrack.forPlayer(trackId)?.albums?.firstOrNull()?.id
        if (trackLikeSource(trackId) != TrackLikeSource.YANDEX) {
            playNextTrack(source = TrackPlaySource.PLAY)
            return
        }
        playlistManager.dislikeTrack(trackId, albumId) {
            playNextTrack(source = TrackPlaySource.PLAY)
        }
        playbackManager.systemMediaControls.updateLikedState(false)
    }

    fun toggleDislikeCurrentTrack() {
        if (isCurrentTrackLocal) return
        val trackId = playerTrackId ?: currentWaveTrack?.id ?: return
        val albumId = playerAlbumId ?: currentWaveTrack.forPlayer(trackId)?.albums?.firstOrNull()?.id
        if (trackLikeSource(trackId) != TrackLikeSource.YANDEX) {
            showMessage("Дизлайки доступны в Яндекс Музыке")
            return
        }
        playlistManager.toggleDislike(trackId, albumId) {
            playNextTrack(source = TrackPlaySource.PLAY)
        }
        val isLikedNow = playlistManager.isTrackLiked(trackId)
        playbackManager.systemMediaControls.updateLikedState(isLikedNow)
    }

    internal val playerTrackRemovalCoordinator: io.github.audiz.player.PlayerTrackRemovalCoordinator by lazy {
        io.github.audiz.player.PlayerTrackRemovalCoordinator(
            playlistManager = playlistManager,
            downloadManager = downloadManager,
            localTrackResolver = localTrackResolver,
            playbackManager = playbackManager,
            playbackSessionManager = playbackSessionManager,
            trackListNavigation = trackListNavigation,
            launchSafe = ::launchSafe,
            getCurrentPlayingFilePath = { currentPlayingFilePath },
            getPlayerTrackId = { playerTrackId },
            getCurrentWaveTrackId = { currentWaveTrack?.id },
            getCurrentOpenUserPlaylist = { currentOpenUserPlaylist },
            isTracksListVisible = { isTracksListVisible },
            getDisplayedCoordinator = { trackListCoordinator },
            onToggleLike = ::toggleLikeTrack,
            isLiked = { likes.isLiked(it) },
            onRemoveTrackFromYandexPlaylist = { playlist, track -> removeTrackFromYandexPlaylist(playlist, track) },
            onPlayNextTrack = { source -> playNextTrack(source = source) },
            onRecommendationHidden = { track, artist -> waveManager.onRecommendationHidden(track, artist) },
        )
    }

    fun syncLikedTrackIds() {
        playlistManager.syncLikedTrackIds()
    }

    val settingsManager: SettingsManager = SettingsManager(
        repository = repository,
        onTokenUpdated = { _ ->
            aiFilterCoordinator.resetLikedArtists()
            playlistManager.syncLikedTrackIds()
            aiFilterCoordinator.syncLikedArtists()
            playlistManager.loadPersonalPlaylists()
            playlistManager.loadEditorialShowcase(forceRefresh = true)
            playlistManager.loadUserPlaylists()
            refreshLatestHistoryCover()
            waveManager.loadWaveCatalog(forceRefresh = true)
            loadInitialWave(autoPlay = false)
            refreshPlusSubscription()
        },
        onStoragePathUpdated = { _ ->
            viewModelScope.launch { playlistManager.hiddenRecommendationsStore.loadFromDisk() }
            viewModelScope.launch { artistSimilarityStore.loadFromDisk() }
            viewModelScope.launch { trackPlayStatsStore.loadFromDisk() }
            viewModelScope.launch { trackLoudnessStore.loadFromDisk() }
            playlistManager.loadPersonalPlaylists()
            playlistManager.loadEditorialShowcase()
            playlistManager.loadUserPlaylists()
            playlistManager.loadLocalPlaylistsFromDisk()
            waveManager.loadWaveCatalog()
        }
    )

    // ---- FckCensor: управление расцензурированием ----

    var fckCensorControl by mutableStateOf(
        FckCensorControl.fromSaved(loadAppConfig(AppConfigKeys.FCK_CENSOR_CONTROL))
    )
        private set

    /** Статус последней проверки источников (экран настроек). */
    var fckSourcesStatus by mutableStateOf<String?>(null)
        private set

    var fckProbeInProgress by mutableStateOf(false)
        private set

    /** Последние успешные замены (экран настроек «Версии треков»). */
    val fckRecentReplacements = mutableStateListOf<String>()

    init {
        FckCensorSettings.applyControl(fckCensorControl)
        YtmFallback.onReplacement = { line ->
            fckRecentReplacements.add(0, line)
            while (fckRecentReplacements.size > 15) {
                fckRecentReplacements.removeAt(fckRecentReplacements.lastIndex)
            }
        }
    }

    fun saveFckCensorControl(control: FckCensorControl) {
        fckCensorControl = control
        FckCensorSettings.applyControl(control)
        YtmFallback.clearResolvedAudio()
        viewModelScope.launch(DispatcherIO) {
            saveAppConfig(AppConfigKeys.FCK_CENSOR_CONTROL, control.name)
            if (control.liberty) io.github.audiz.fckcensor.YmLibertyStore.ensureLoaded()
            if (control.fck && io.github.audiz.fckcensor.FckCensorStore.snapshot.isEmpty) {
                io.github.audiz.fckcensor.FckCensorStore.refreshNow()
            }
        }
    }

    fun probeFckSources() {
        if (fckProbeInProgress) return
        fckProbeInProgress = true
        fckSourcesStatus = "Проверяю источники…"
        viewModelScope.launch {
            try {
                val tracks = withContext(DispatcherIO) {
                    kotlinx.coroutines.withTimeoutOrNull(8_000) {
                        io.github.audiz.fckcensor.YtmCatalog.searchTracks("NASA Apollo 11", limit = 3)
                    }
                }
                fckSourcesStatus = when {
                    tracks == null -> "YouTube Music не ответил"
                    tracks.isEmpty() -> "Поиск YouTube Music не вернул результатов"
                    else -> "Поиск YouTube Music работает"
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                fckSourcesStatus = "Ошибка проверки: ${e.message}"
            } finally {
                fckProbeInProgress = false
            }
        }
    }

    fun resetFckMatchCache() {
        YtmFallback.clearCaches()
        fckSourcesStatus = "Кэш подбора сброшен"
    }

    val aiFilterCoordinator: io.github.audiz.addons.AiFilterCoordinator by lazy {
        io.github.audiz.addons.AiFilterCoordinator(
            scope = viewModelScope,
            repository = repository,
            getAccessToken = { settingsManager.currentAccessToken },
            onLikedArtistsUpdated = {
                if (waveManager.isWaveMode && playerIsPlaying) playbackManager.onQueueUpdated()
            },
        )
    }

    var waveLoopProtectionEnabled by mutableStateOf(false)
        private set

    var waveLoopHistoryLimit by mutableIntStateOf(RecentPlaybackHistory.MAX_TRACKS)
        private set

    private val recentPlaybackHistory = RecentPlaybackHistory(viewModelScope)
    private val waveLoopSettingsLock = Mutex()
    private val waveLoopSettingLoaded = CompletableDeferred<Unit>()
    private var waveLoopSettingEdited = false
    private var waveLoopLimitEdited = false
    private var waveSoundCloudEdited = false

    var waveSoundCloudEnabled by mutableStateOf(false)
        private set

    fun toggleWaveSoundCloud(enabled: Boolean) {
        waveSoundCloudEdited = true
        waveSoundCloudEnabled = enabled
        saveWaveLoopSetting(AppConfigKeys.WAVE_SOUNDCLOUD_ENABLED, enabled.toString())
    }

    fun setWaveLoopProtection(enabled: Boolean) {
        waveLoopSettingEdited = true
        waveLoopProtectionEnabled = enabled
        if (waveManager.isWaveMode && playerIsPlaying) playbackManager.onQueueUpdated()
        saveWaveLoopSetting(AppConfigKeys.WAVE_LOOP_PROTECTION, enabled.toString())
    }

    fun saveWaveLoopHistoryLimit(limit: Int) {
        waveLoopLimitEdited = true
        val newLimit = limit.coerceIn(RecentPlaybackHistory.MIN_TRACKS, RecentPlaybackHistory.MAX_TRACKS)
        if (waveLoopHistoryLimit == newLimit && waveLoopSettingLoaded.isCompleted) return
        waveLoopHistoryLimit = newLimit
        if (waveLoopProtectionEnabled && waveManager.isWaveMode && playerIsPlaying) playbackManager.onQueueUpdated()
        saveWaveLoopSetting(AppConfigKeys.WAVE_LOOP_HISTORY_LIMIT, newLimit.toString())
    }

    private fun saveWaveLoopSetting(key: String, value: String) {
        viewModelScope.launch {
            waveLoopSettingsLock.withLock {
                withContext(DispatcherIO) { saveAppConfig(key, value) }
            }
        }
    }

    private val ourWaveTraceLogger = io.github.audiz.wave.OurWaveTraceLogger(
        enabled = { io.github.audiz.wave.WaveDiagnostics.enabled },
        scope = viewModelScope,
        getMusicStoragePath = { settingsManager.musicStoragePath },
    )

    private val trackPlayStatsStore = io.github.audiz.player.TrackPlayStatsStore(
        scope = viewModelScope,
        getMusicStoragePath = { settingsManager.musicStoragePath },
    ).also { store ->
        viewModelScope.launch {
            store.loadFromDisk()
            recentPlaybackHistory.awaitLoaded()
            store.bootstrapFromHistoryIfEmpty(recentPlaybackHistory.allEntriesSnapshot())
        }
    }

    private val artistSimilarityStore = io.github.audiz.wave.ArtistSimilarityStore(
        scope = viewModelScope,
        getMusicStoragePath = { settingsManager.musicStoragePath },
        coreArtistsProvider = ::collectCoreTasteArtists,
    ).also { store ->
        viewModelScope.launch { store.loadFromDisk() }
    }

    private fun collectCoreTasteArtists(): Set<String> {
        val likes = latestWaveLikes
        val softLiked = trackPlayStatsStore.snapshot().softLikedEntries(minCompletions = 2)
        if (likes.isEmpty() && softLiked.isEmpty()) return emptySet()
        val core = HashSet<String>(likes.size + softLiked.size)
        for (like in likes) {
            val primary = like.artist.substringBefore(",").trim()
            if (primary.isNotEmpty()) core.add(primary)
        }
        for (entry in softLiked) {
            val primary = entry.artist.substringBefore(",").trim()
            if (primary.isNotEmpty()) core.add(primary)
        }
        return core
    }

    private fun reinforceWaveVibeInGraph(
        anchorTracks: List<FullTrackInfo>,
        targetTrack: FullTrackInfo,
        liked: Boolean,
    ) {
        val targetArtist = targetTrack.artists.firstOrNull()?.name?.trim().orEmpty()
        if (targetArtist.isEmpty() || anchorTracks.isEmpty()) return
        val anchorArtists = anchorTracks
            .mapNotNull { it.artists.firstOrNull()?.name?.trim()?.takeIf { n -> n.isNotEmpty() } }
            .distinct()
        if (anchorArtists.isEmpty()) return

        val familyByArtist = HashMap<String, String>(
            io.github.audiz.wave.buildDominantGenreFamilyByArtist(
                latestWaveLikes
            )
        )
        for (track in anchorTracks + targetTrack) {
            val artistNorm = io.github.audiz.wave.normalizeGraphArtist(track.artists.firstOrNull()?.name.orEmpty())
            val rawGenre = track.albums.firstOrNull()?.genre
                ?.let { io.github.audiz.likes.normalizeTrackTastePart(it) }
                ?.takeIf { it.isNotEmpty() }
            if (artistNorm.isNotEmpty() && rawGenre != null && artistNorm !in familyByArtist) {
                familyByArtist[artistNorm] = io.github.audiz.wave.waveGenreFamily(rawGenre)
            }
        }
        artistSimilarityStore.reinforcePositiveVibe(
            anchorArtists = anchorArtists,
            targetArtist = targetArtist,
            liked = liked,
            weightScaleForAnchor = if (familyByArtist.isNotEmpty()) {
                { anchorNorm, targetNorm ->
                    val anchorFamily = familyByArtist[anchorNorm]
                    val targetFamily = familyByArtist[targetNorm]
                    if (anchorFamily != null && targetFamily != null && anchorFamily != targetFamily) 0.45f else 1f
                }
            } else {
                null
            },
        )
    }

    private val trackLoudnessStore = io.github.audiz.player.TrackLoudnessStore(
        scope = viewModelScope,
        getMusicStoragePath = { settingsManager.musicStoragePath },
    ).also { store ->
        viewModelScope.launch { store.loadFromDisk() }
    }

    private val waveCatalog = TrnxWaveCatalog({ currentAccessToken.isNotBlank() }, ::registerCatalogTracks)

    @kotlin.concurrent.Volatile
    private var latestWaveLikes = emptyList<io.github.audiz.likes.LikedTrackEntry>()

    private suspend fun waveLikes(): List<io.github.audiz.likes.LikedTrackEntry> {
        recentPlaybackHistory.awaitLoaded()
        return waveCatalog.likes(catalogLikedFullTracks, likedTrackIds.toSet(), settingsManager.musicStoragePath,
            if (showingFavoriteTracks) loadedTracks.toList() else emptyList()).also { latestWaveLikes = it }
    }

    private fun waveHistory() = recentPlaybackHistory.toUniqueTracksNewestFirst(onlyMeaningfulListens = true).filter(waveCatalog::available)

    internal val homeReleases = io.github.audiz.releases.YouTubeNewReleasesService()

    internal suspend fun personalizedReleases(): List<io.github.audiz.models.NewReleaseAlbum> {
        playlistManager.awaitHiddenStoreLoaded()
        val likes = waveLikes()
        val now = currentTimeMillis()
        val artists = withContext(Dispatchers.Default) {
            io.github.audiz.releases.HomeFreshTracksSelector.artists(
                likes, waveHistory(), recentPlaybackHistory.artistImplicitScores(now), now,
            )
        }
        return homeReleases.load(musicStoragePath, artists, playlistManager::isArtistHiddenFromRecommendations)
    }

    internal fun excludeFreshTrack(track: FullTrackInfo) =
        playlistManager.isTrackOrArtistHidden(track) ||
            aiFilterCoordinator.shouldSkipInWave(track) { likes.isLiked(track) }

    private val aiLlmClient: io.github.audiz.ai.OpenAiCompatibleLlmClient by lazy {
        io.github.audiz.ai.OpenAiCompatibleLlmClient { io.github.audiz.network.CatalogNetwork.model }
    }

    private val aiSpeechToTextClient: io.github.audiz.ai.AiSpeechToTextClient by lazy {
        io.github.audiz.ai.AiSpeechToTextClient { io.github.audiz.network.CatalogNetwork.model }
    }

    private val aiFallbackRouter: io.github.audiz.ai.LlmFallbackRouter by lazy {
        io.github.audiz.ai.LlmFallbackRouter(
            client = aiLlmClient,
            getSettings = { settingsManager.aiWaveSettings },
            nowMs = ::currentTimeMillis,
        )
    }

    internal val aiWaveCoordinator: io.github.audiz.wave.ai.AiWaveCoordinator by lazy {
        io.github.audiz.wave.ai.AiWaveCoordinator(
            router = aiFallbackRouter,
            searchYoutube = { query, limit ->
                io.github.audiz.fckcensor.YtmCatalog.searchTracks(query, limit, officialOnly = false)
                    .map { it.toFullTrackInfo() }.also { tracks ->
                        withContext(kotlinx.coroutines.Dispatchers.Main) { registerCatalogTracks(tracks) }
                    }
            },
            searchYandex = { query ->
                repository.searchInstant(query).items.mapNotNull { it.track?.toFullTrackInfo() }
            },
            getLikes = { waveLikes() },
            getHistory = {
                recentPlaybackHistory.awaitLoaded()
                recentPlaybackHistory.allEntriesSnapshot()
            },
            getStats = { trackPlayStatsStore.awaitLoaded(); trackPlayStatsStore.exportEntries() },
            io = DispatcherIO,
            readTextFile = ::readTextFile,
            writeTextFileAtomic = ::writeTextFileAtomic,
            nowMs = ::currentTimeMillis,
            tzOffsetMs = ::localTimezoneOffsetMs,
            getSettings = { settingsManager.aiWaveSettings },
            isYouTubeEnabled = { SearchSource.YOUTUBE_MUSIC in MusicServices.current },
            hasYandexAccessToken = { currentAccessToken.isNotBlank() && SearchSource.YANDEX in MusicServices.current },
            getMusicStoragePath = { settingsManager.musicStoragePath },
            traceLogger = ourWaveTraceLogger,
        )
    }

    private val ourWaveEngine: io.github.audiz.wave.OurWaveEngine by lazy {
        io.github.audiz.wave.OurWaveEngine(
            getLikes = ::waveLikes,
            getHistory = ::waveHistory,
            getArtistScores = recentPlaybackHistory::artistImplicitScores,
            getStats = {
                trackPlayStatsStore.awaitLoaded()
                trackPlayStatsStore.snapshot()
            },
            allowRediscovery = waveCatalog::available,
            deezerRadio = waveCatalog::deezerRadio,
            soundCloudRadio = waveCatalog::soundCloudRadio,
            soundCloudEnabled = { waveSoundCloudEnabled && SearchSource.SOUNDCLOUD in MusicServices.enabled },
            onBatch = ourWaveTraceLogger::recordBatch,
            radio = waveCatalog::radio,
            radioUnavailable = waveCatalog::unavailableReason,
            getDownloadedTracks = {
                if (SearchSource.LOCAL !in MusicServices.current) emptyList()
                else withContext(DispatcherIO) { getCachedLocalTracks().filter { it.id.startsWith("local:") } }
            },
            nowMs = ::currentTimeMillis,
            isTrackDisliked = { track -> playlistManager.isTrackOrArtistHidden(track) },
            shouldSkipTrack = { track -> aiFilterCoordinator.shouldSkipInWave(track) { likes.isLiked(track) } },
            isRecentRepeat = { track ->
                val limit = waveLoopHistoryLimit
                waveLoopProtectionEnabled && recentPlaybackHistory.wasTrackPlayedRecently(track, limit)
            },
            awaitHiddenStoreLoaded = { playlistManager.awaitHiddenStoreLoaded() },
            getSimilarityGraph = {
            artistSimilarityStore.awaitLoaded()
            artistSimilarityStore.snapshotGraph()
        },
        getCoListens = { recentPlaybackHistory.coListenedArtistPairs() },
        getLastPlays = recentPlaybackHistory::lastPlayedAtByTasteKey,
        recordRadio = { seed, artists -> artistSimilarityStore.recordRadioBatch(seed, artists) },
            getLocalPlaylists = { localPlaylists.toList() },
        )
    }

    val waveManager = WaveManager(
        scope = viewModelScope,
        repository = repository,
        getAccessToken = { settingsManager.currentAccessToken },
        shouldSkipRecommendedTrack = { track ->
            playlistManager.isTrackOrArtistHidden(track) ||
                aiFilterCoordinator.shouldSkipInWave(track) { likes.isLiked(track) }
        },
        isRecentRepeat = { track ->
            val limit = waveLoopHistoryLimit
            waveLoopProtectionEnabled && recentPlaybackHistory.wasTrackPlayedRecently(track, limit)
        },
        awaitRecentHistory = {
            waveLoopSettingLoaded.await()
            recentPlaybackHistory.awaitLoaded()
        },
        onTrackLiked = { trackId -> playlistManager.likedTrackIds.add(trackId.publicationKey()) },
        onError = { playbackErrorEvents.trySend(it) },
        getMusicStoragePath = { settingsManager.musicStoragePath },
        ourWaveEngineProvider = { ourWaveEngine },
        onStationArtistsLoaded = { artists -> artistSimilarityStore.recordStationBatch(artists) },
        onWaveAnchorSkip = { anchorArtists, skippedArtist ->
            artistSimilarityStore.weakenAnchorEdges(anchorArtists, skippedArtist)
        },
        onWaveAnchorPositive = { anchorTracks, targetTrack, liked ->
            reinforceWaveVibeInGraph(anchorTracks, targetTrack, liked)
        },
        onResetYouTubeAvailability = {
            if (!io.github.audiz.fckcensor.ytmBackground.available) io.github.audiz.fckcensor.ytmBackground.reset()
        },
        canReprobeYouTubeNow = {
            SearchSource.YOUTUBE_MUSIC in MusicServices.current && io.github.audiz.fckcensor.ytmBackground.available
        },
    ).also { manager ->
        manager.attachOurWaveTraceLogger(ourWaveTraceLogger)
        manager.attachAiWaveCoordinator { if (isAiWaveReady) aiWaveCoordinator else null }
    }

    val localMediaManager = LocalMediaManager()

    val customMediaSources: androidx.compose.runtime.snapshots.SnapshotStateList<CustomMediaSource>
        get() = localMediaManager.customSources

    val localMediaStatusMessage: String?
        get() = localMediaManager.statusMessage

    val localTrackResolver = LocalTrackResolver { settingsManager.musicStoragePath }

    val downloadManager = DownloadManager(
        scope = viewModelScope,
        repository = repository,
        localTrackResolver = localTrackResolver,
        getSelectedQuality = { settingsManager.selectedQuality },
        getPlayingTrackId = { playerTrackId },
        getPlayingTrackTitle = { playerTrackTitle },
        getPlayingArtistName = { playerArtistName },
        getPlayingFilePath = { currentPlayingFilePath },
        onUpdatePlayingFilePath = { playbackManager.updateCurrentPlayingFilePath(it) },
        onStopPlayback = { playbackManager.stopPlayback() },
        onTrackDeleted = { trackId, wasPlaying, removePlaylistEntries ->
            val cleanId = trackId.removePrefix("local:")
            // Снимок до удаления: SnapshotStateList меняется ниже, иначе выбор
            // следующего трека зависит от побочных эффектов живого списка.
            val queueBeforeRemoval = trackListNavigation.active.loadedTracks.toList()
            val removedIndex = queueBeforeRemoval.indexOfFirst {
                it.id == trackId || it.realId == trackId ||
                it.id.removePrefix("local:") == cleanId ||
                it.realId?.removePrefix("local:") == cleanId
            }
            val queueTracks = queueBeforeRemoval.filterNot {
                it.id == trackId || it.realId == trackId ||
                it.id.removePrefix("local:") == cleanId ||
                it.realId?.removePrefix("local:") == cleanId
            }

            trackListNavigation.active.removeTrack(trackId)
            if (trackListNavigation.isPreview) trackListCoordinator.removeTrack(trackId)

            if (removePlaylistEntries) playlistManager.removeTrackFileFromAllPlaylists(cleanId)

            if (isWaveMode) {
                if (wasPlaying && playbackManager.isPlayingUpNextTrack) {
                    waveManager.removeTrackFromQueue(trackId, playNextIfCurrent = false)
                    playNextTrack(source = TrackPlaySource.PLAY)
                } else {
                    waveManager.removeTrackFromQueue(trackId, playNextIfCurrent = wasPlaying)
                }
            } else if (wasPlaying) {
                if (queueTracks.isNotEmpty()) {
                    val nextIndex = if (removedIndex != -1) removedIndex.coerceIn(0, queueTracks.size - 1) else 0
                    val nextTrack = queueTracks[nextIndex]
                    playTrack(
                        trackId = nextTrack.id,
                        trackTitle = nextTrack.title,
                        artistName = nextTrack.artists.joinToString { it.name },
                        albumId = nextTrack.albums.firstOrNull()?.id,
                        isManualSelection = false
                    )
                } else {
                    stopPlayback()
                }
            }
        },
        onAllTracksCleared = {
            trackListNavigation.active.clearAll()
            if (trackListNavigation.isPreview) trackListCoordinator.clearAll()
            stopPlayback()
        },
        onError = { errorMessage = it },
        onStatusMessage = ::showMessage,
        onStorageStatusMessage = { storageStatusMessage = it },
        findTrackInfo = { playbackManager.findTrackInfo(it) },
        getPlayingTrackCoverUrl = { playerCoverUri }
    ).also { it.trackLoudnessStore = trackLoudnessStore }

    val playbackSessionManager = PlaybackSessionManager(viewModelScope)

    val playbackManager: PlaybackManager = PlaybackManager(
        scope = viewModelScope,
        repository = repository,
        localTrackResolver = localTrackResolver,
        queueSource = object : PlaybackQueueSource {
            override fun getLoadedTracks(): List<FullTrackInfo> {
                val active = trackListNavigation.active
                // Keep the queue in the same order as the combined likes list, even for SoundCloud alone.
                return if (active.currentScreenTitle == "Мне нравится") {
                    combineFavorites(catalogLikedFullTracks, active.loadedTracks)
                } else {
                    active.loadedTracks
                }
            }
            override fun getSearchTracks(): List<FullTrackInfo> =
                searchResult?.items?.filter { it.type == "track" }?.mapNotNull { it.track?.toFullTrackInfo() } ?: emptyList()
            override suspend fun loadMoreTracks(): Boolean = trackListNavigation.active.loadNextPageChunk()
        },
        waveBridge = waveManager,
        getSelectedQuality = { settingsManager.selectedQuality },
        isRecordToDisk = { downloadManager.recordImmediately },
        onTrackSavedToDisk = { downloadManager.incrementDownloadVersion() },
        onPlaybackConfirmed = { trackId ->
            val info = playbackManager.findTrackInfo(trackId)?.takeIf { PlaybackQueueManager.isSameTrack(it, trackId) }
            val resolvedCover = info?.coverUri?.takeIf { it.isNotBlank() }
                ?: playerCoverUri?.takeIf { it.isNotBlank() }
            val playbackOrigin = when {
                !waveManager.isWaveMode -> io.github.audiz.player.PlaybackHistoryOrigin.USER
                info?.isLocal == true || isLocalTrackId(trackId) ||
                    io.github.audiz.wave.OurWaveSeeds.modeForSeeds(waveManager.currentWaveSeeds) == io.github.audiz.wave.OurWaveMode.OFFLINE ->
                    io.github.audiz.player.PlaybackHistoryOrigin.OFFLINE_WAVE
                else -> io.github.audiz.player.PlaybackHistoryOrigin.ONLINE_WAVE
            }
            recentPlaybackHistory.record(
                trackId = trackId,
                track = info,
                title = playerTrackTitle,
                artist = playerArtistName,
                coverUri = resolvedCover,
                durationMs = playerDurationMs,
                origin = playbackOrigin,
            )
            trackPlayStatsStore.recordPlay(
                trackId = trackId,
                track = info,
                title = playerTrackTitle,
                artist = playerArtistName,
                coverUri = resolvedCover,
                durationMs = playerDurationMs,
            )
            if (latestHistoryCoverUri.isNullOrBlank() && !resolvedCover.isNullOrBlank()) {
                latestHistoryCoverUri = resolvedCover
            }
            extendFlowIfNeeded(trackId)
        },
        onPlaybackOutcome = { trackId, listenedMs, durationMs, completed ->
            recentPlaybackHistory.recordOutcome(trackId, listenedMs, durationMs, completed)
            trackPlayStatsStore.recordOutcome(trackId, listenedMs, durationMs, completed)
            recentPlaybackHistory.latestCoverUri(onlyMeaningfulListens = true)?.let {
                latestHistoryCoverUri = it
            }
        },
        onTrackStarted = { trackId, title, artist, cover, isWave, source ->
            if (source == TrackPlaySource.NEXT && isTracksListVisible && !isPreviewingTrackList) {
                requestScrollToPlayingTrack(trackId)
            }
            if (playbackManager.upNextQueue.state.current?.inserted != true) {
                if (isWave) {
                    playbackSessionManager.recordWave(waveManager.currentWaveTitle, waveManager.currentWaveSeeds)
                }
                playbackSessionManager.updateLastTrack(
                    trackId = trackId,
                    trackTitle = title,
                    artistName = artist,
                    coverUri = cover,
                    durationMs = playbackManager.durationMs,
                    trackInfo = playbackManager.findTrackInfo(trackId)
                )
            }
        },
        onError = { playbackErrorEvents.trySend(it) },
        onTrackMetadataChanged = { track ->
            if (playbackManager.upNextQueue.state.current?.inserted != true) {
                playbackSessionManager.updateTrackMetadata(track)
            }
        }
    ).also {
        it.trackLoudnessStore = trackLoudnessStore
        it.saveAfterListening = { downloadManager.recordAfterListening }
        it.saveListenedTrack = downloadManager::saveListenedTrack
    }

    val playlistManager: PlaylistManager = PlaylistManager(
        scope = viewModelScope,
        repository = repository,
        getMusicStoragePath = { settingsManager.musicStoragePath },
        getAccessToken = { settingsManager.currentAccessToken },
        downloadManager = downloadManager,
        onStatusMessage = ::showMessage,
        onError = { errorMessage = it }
    )

    private val trackListNavigation = TrackListNavigation(createTrackListCoordinator())

    val trackListCoordinator: TrackListCoordinator
        get() = trackListNavigation.displayed

    private fun createTrackListCoordinator(): TrackListCoordinator {
        lateinit var coordinator: TrackListCoordinator
        coordinator = TrackListCoordinator(
            scope = viewModelScope,
            repository = repository,
            playbackManager = playbackManager,
            playbackSessionManager = playbackSessionManager,
            playlistManager = playlistManager,
            localMediaManager = localMediaManager,
            getMusicStoragePath = { settingsManager.musicStoragePath },
            hasActiveSearch = { searchResult != null },
            onPlayTrack = { trackId, trackTitle, artistName, albumId, isManual, isWave, source ->
                playTrack(trackId, trackTitle, artistName, albumId, isManual, isWave, source)
            },
            onSetTracksListVisible = { if (trackListCoordinator === coordinator) isTracksListVisible = it },
            onLoadingChanged = { if (trackListCoordinator === coordinator) isLoading = it },
            onError = {
                if (trackListCoordinator === coordinator) {
                    errorMessage = it
                    if (it != null) queueScrollRequest = null
                }
            },
            getLocalHistoryTracks = {
                recentPlaybackHistory.awaitLoaded()
                val history = recentPlaybackHistory.toUniqueTracksNewestFirst(onlyMeaningfulListens = true)
                registerCatalogTracks(history.filter { io.github.audiz.external.isExternalTrackId(it.id) })
                history
            },
            getAccessToken = { settingsManager.currentAccessToken },
        )
        // Восстановление Deezer-сессий после перезапуска: исполнитель "dz:…"
        // и альбомы с отрицательным id не умеет грузить стандартный restore.
        // wasVisible=false — список был закрыт: грузим данные, но экран не открываем.
        coordinator.deezerRestoreHandler = handler@{ session, wasVisible ->
            when {
                session.type == LastPlaybackType.ARTIST && SoundCloud.id(session.artistId) != null -> {
                    if (SearchSource.SOUNDCLOUD !in MusicServices.enabled) return@handler true
                    loadSoundCloudCollection(SoundCloud.id(session.artistId)!!, false, session.artistName, wasVisible)
                    true
                }
                session.type == LastPlaybackType.ALBUM && session.uuid?.startsWith("yt:") == true -> {
                    if (SearchSource.YOUTUBE_MUSIC !in MusicServices.enabled) return@handler true
                    openYoutubeList(session.uuid!!, session.title.orEmpty(), wasVisible)
                    true
                }
                session.type == LastPlaybackType.ALBUM && SoundCloud.albumId(session.albumId ?: 0L) != null -> {
                    if (SearchSource.SOUNDCLOUD !in MusicServices.enabled) return@handler true
                    loadSoundCloudCollection(SoundCloud.albumId(session.albumId!!)!!, true, session.title, wasVisible)
                    true
                }
                session.type == LastPlaybackType.ARTIST &&
                    session.artistId?.startsWith(DeezerClient.ID_PREFIX) == true -> {
                    if (SearchSource.DEEZER !in MusicServices.current) return@handler true
                    val dzId = DeezerClient.deezerIdOf(session.artistId!!) ?: return@handler false
                    loadDeezerArtist(dzId, session.artistName ?: session.title, showList = wasVisible)
                    true
                }
                session.type == LastPlaybackType.ARTIST &&
                    session.artistId?.startsWith("ytm:") == true -> {
                    if (SearchSource.YOUTUBE_MUSIC !in MusicServices.current) return@handler true
                    loadYtmArtist(
                        session.artistId!!.removePrefix("ytm:"),
                        session.artistName ?: session.title,
                        showList = wasVisible,
                    )
                    true
                }
                session.type == LastPlaybackType.ALBUM &&
                    YtmLikesStore.isYtmMarker(session.albumId ?: 0L) -> {
                    if (SearchSource.YOUTUBE_MUSIC !in MusicServices.current) return@handler true
                    val browseId = YtmLikesStore.browseIdOfMarker(session.albumId!!)
                        ?: return@handler false
                    loadYtmAlbumTracks(browseId, session.title ?: "YouTube Music", showList = wasVisible)
                    true
                }
                session.type == LastPlaybackType.ALBUM && (session.albumId ?: 0L) < 0L -> {
                    if (SearchSource.DEEZER !in MusicServices.current) return@handler true
                    loadDeezerAlbumTracks(-(session.albumId!!), session.title ?: "Deezer", showList = wasVisible)
                    true
                }
                else -> false
            }
        }
        return coordinator
    }

    private fun closeTrackListPreview() {
        val preview = trackListNavigation.closePreview() ?: return
        preview.dispose()
        isLoading = false
    }

    private fun playbackListForNavigation(): TrackListCoordinator {
        queueScrollRequest = null
        closeTrackListPreview()
        return trackListNavigation.active
    }

    var queueScrollRequest by mutableStateOf<TrackListScrollRequest?>(null)
        private set
    private var queueScrollRequestId = 0L

    fun requestScrollToTrack(trackId: String) {
        queueScrollRequest = TrackListScrollRequest(++queueScrollRequestId, trackId)
    }

    private fun requestScrollToPlayingTrack(trackId: String? = playerTrackId ?: currentWaveTrack?.id) {
        if (trackId == null) return
        val isInQueue = displayedTracks.any { PlaybackQueueManager.isSameTrack(it, trackId) } ||
            (!isShowingWaveQueue && allTrackIds.any { PlaybackQueueManager.isSameTrackId(it, trackId) })
        if (isInQueue) {
            requestScrollToTrack(trackId)
        }
    }

    fun consumeQueueScrollRequest(request: TrackListScrollRequest) {
        if (queueScrollRequest == request) queueScrollRequest = null
    }

    val isPreviewingTrackList: Boolean
        get() = trackListNavigation.isPreview

    val isShowingWaveQueue: Boolean
        get() = shouldDisplayWaveQueue(
            isWaveMode = isWaveMode,
            isPreviewingTrackList = isPreviewingTrackList,
            isDownloadedTracksScreen = isDownloadedTracksScreen,
        )

    val showingFavoriteTracks get() = !isShowingWaveQueue && currentScreenTitle == "Мне нравится" && likesTab == 0

    // Spotify owns playback. Its bookmarks belong to the visible list only, never the
    // Media3 queue, the Yandex playlist or a bulk download.
    private val spotifyFavorites get() = if (SpotifyEntry.enabled && SpotifyEntry.client != null)
        spotifyLikes.tracks else emptyList()
    internal val favoriteCatalogCount get() = catalogLikedFullTracks.size + spotifyFavorites.size

    val displayedTracks: List<FullTrackInfo> by derivedStateOf {
        when {
            isShowingWaveQueue -> waveTracks.toList()
            showingFavoriteTracks -> combineFavorites(spotifyFavorites, catalogLikedFullTracks, loadedTracks)
            else -> loadedTracks.toList()
        }
    }

    private fun browseTrackList(session: LastPlaybackSession, load: (TrackListCoordinator) -> Unit) {
        queueScrollRequest = null
        closeTrackListPreview()
        val coordinator = createTrackListCoordinator().apply { isBrowsingPreview = true }
        trackListNavigation.browse(coordinator, session)
        load(coordinator)
    }

    val hasPlaybackQueue: Boolean
        get() = trackListNavigation.active.loadedTracks.isNotEmpty() || (isWaveMode && waveTracks.isNotEmpty())

    val yamSyncManager: io.github.audiz.sync.YamSyncManager = io.github.audiz.sync.YamSyncManager(
        scope = viewModelScope,
        getMusicStoragePath = { settingsManager.musicStoragePath },
        onPlaylistsUpdated = { playlistManager.loadLocalPlaylistsFromDisk() }
    ).apply {
        trackLoudnessStore = this@SearchViewModel.trackLoudnessStore
        artistSimilarityStore = this@SearchViewModel.artistSimilarityStore
        trackPlayStatsStore = this@SearchViewModel.trackPlayStatsStore
        playlistManager.onLocalPlaylistsChanged = {
            invalidateLocalManifestAndRefresh()
        }
    }

    val audioPlayer: AudioPlayer get() = playbackManager.audioPlayer
    val systemMediaControls: SystemMediaControls get() = playbackManager.systemMediaControls

    val playerVolume: Float get() = playbackManager.volume
    fun changeVolume(volume: Float) = playbackManager.changeVolume(volume)

    val playerCrossfadeSeconds: Int get() = playbackManager.crossfadeSeconds
    fun changeCrossfade(seconds: Int) = playbackManager.changeCrossfade(seconds)

    val isYouTubeVolumeNormalizationEnabled: Boolean get() = playbackManager.isYouTubeVolumeNormalizationEnabled
    fun toggleYouTubeVolumeNormalization(enabled: Boolean) = playbackManager.toggleYouTubeVolumeNormalization(enabled)

    val isYandexVolumeNormalizationEnabled: Boolean get() = playbackManager.isYandexVolumeNormalizationEnabled
    fun toggleYandexVolumeNormalization(enabled: Boolean) = playbackManager.toggleYandexVolumeNormalization(enabled)

    val youtubeLoudnessOffsetDb: Float get() = playbackManager.youtubeLoudnessOffsetDb
    fun setYouTubeLoudnessOffsetDb(offsetDb: Float) = playbackManager.updateYouTubeLoudnessOffsetDb(offsetDb)

    val yandexLoudnessOffsetDb: Float get() = playbackManager.yandexLoudnessOffsetDb
    fun setYandexLoudnessOffsetDb(offsetDb: Float) = playbackManager.updateYandexLoudnessOffsetDb(offsetDb)

    val playerTrackId: String? get() = playbackManager.trackId
    internal val playerTrackArtists by derivedStateOf {
        val id = playerTrackId
        if (id == null) {
            currentWaveTrack?.artists.orEmpty()
        } else {
            val waveTrack = currentWaveTrack
            if (waveTrack != null && PlaybackQueueManager.isSameTrack(waveTrack, id) && waveTrack.artists.isNotEmpty()) {
                waveTrack.artists
            } else {
                playbackManager.findTrackInfo(id)?.artists.orEmpty()
            }
        }
    }
    val playerAlbumId: Long? get() = playbackManager.albumId
    val playerIsPlaying: Boolean get() = playbackManager.isPlaying
    val playerIsPaused: Boolean get() = playbackManager.isPaused
    val playerTrackTitle: String get() = playbackManager.trackTitle
    val playerArtistName: String get() = playbackManager.artistName
    val playerDurationMs: Long get() = playbackManager.durationMs
    val playerPositionMs: Long get() = playbackManager.positionMs
    val playerBitrate: Int? get() = playbackManager.bitrate
    val currentPlayingFilePath: String? get() = playbackManager.currentPlayingFilePath
    val playerCoverUri: String?
        get() {
            val id = playerTrackId
            val isLocal = isLocalTrackId(id)
            if (isLocal) {
                return playbackManager.coverUri
                    ?: loadedTracks.firstOrNull { it.id == id }?.coverUri
                    ?: if (isWaveMode) currentWaveTrack?.takeIf { it.id == id }?.coverUri else null
            }
            return playbackManager.coverUri
                ?: getCurrentPlayingTrackInfo()?.coverUri
                ?: if (isWaveMode) currentWaveTrack.forPlayer(id)?.coverUri else null
        }

    val isNextTrackLoading: Boolean get() = playbackManager.isNextLoading
    val isPrevTrackLoading: Boolean get() = playbackManager.isPrevLoading
    val isPlayTrackLoading: Boolean get() = playbackManager.isPlayLoading
    val plannedNextTrack: FullTrackInfo? get() = playbackManager.plannedNextTrack

    fun getCurrentPlayingTrackInfo(): FullTrackInfo? {
        val id = playerTrackId
        if (id != null) {
            val loaded = playbackManager.findTrackInfo(id)
                ?: loadedTracks.firstOrNull { it.id == id || it.realId == id }
            if (loaded != null) return loaded
            if (currentWaveTrack?.id == id) return currentWaveTrack
            val cleanArtist = playerArtistName.ifBlank { "Unknown Artist" }
            val cleanTitle = playerTrackTitle.ifBlank { "Unknown Track" }
            val filePath = currentPlayingFilePath
            val isLocal = isLocalTrackId(id)
            return FullTrackInfo(
                id = id,
                realId = if (isLocal) (filePath ?: id.removePrefix("local:")) else null,
                title = cleanTitle,
                available = true,
                durationMs = playerDurationMs,
                artists = listOf(FullArtistInfo(id = 0L, name = cleanArtist)),
                albums = listOf(FullAlbumInfo(id = playerAlbumId ?: 0L, title = ""))
            )
        }
        if (isWaveMode) {
            return currentWaveTrack ?: plannedNextTrack
        }
        return plannedNextTrack
    }

    internal fun playerActionTrack(): FullTrackInfo? = getCurrentPlayingTrackInfo() ?: currentWaveTrack

    private data class PlayerLibraryState(
        val trackId: String? = null,
        val savedToDisk: Boolean = false,
        val playlistCount: Int = 0,
    )

    private var playerLibraryState by mutableStateOf(PlayerLibraryState())

    internal fun playerUiState(showWavePreview: Boolean): PlayerUiState {
        val trackId = playerTrackId
        val currentWave = currentWaveTrack.forPlayer(trackId)
        val preview = currentWave.takeIf { showWavePreview }
        val isLocal = isLocalTrackId(trackId ?: currentWave?.id)
        val isWave = isWaveMode || (trackId == null && preview != null)
        val wave = currentWaveDisplay.takeIf { isWave }
        val target = playerActionTrack()
        val library = playerLibraryState.takeIf { it.trackId == target?.id }
        return PlayerUiState(
            trackId = trackId ?: currentWave?.id,
            trackArtists = playerTrackArtists,
            trackTitle = playerTrackTitle.ifEmpty { preview?.title ?: "Выберите трек" },
            artistName = playerArtistName.ifEmpty { preview?.artists?.joinToString { it.name }.orEmpty() },
            coverUri = playerCoverUri ?: currentWave?.coverUri.takeIf { isWave },
            isPlaying = playerIsPlaying,
            isPaused = playerIsPaused,
            durationMs = playerDurationMs,
            volume = playerVolume,
            bitrate = playerBitrate,
            bitrateEstimated = playbackManager.bitrateEstimated,
            playbackSource = playbackManager.playbackSource,
            isShuffle = isShuffleEnabled,
            isNextLoading = isNextTrackLoading,
            isPrevLoading = isPrevTrackLoading,
            isPlayLoading = isPlayTrackLoading,
            isFavorite = isCurrentTrackLiked,
            isDisliked = !isLocal && isCurrentTrackDisliked,
            isLocalTrack = isLocal,
            canSaveTrack = trackId != null && !isLocal,
            isSavedToDisk = !isLocal && library?.savedToDisk == true,
            isSavingToDisk = !isLocal && isCurrentTrackSavingToDisk,
            isSharing = isSharingTrack,
            hasTrackCandidate = target != null,
            playlistCount = library?.playlistCount ?: 0,
            isWave = isWave,
            waveSource = waveManager.activeWaveSource,
            isWaveFallback = isWave && waveManager.isWaveFallback,
            waveTitle = wave?.fullTitle,
            waveCompactTitle = wave?.compactTitle,
            waveTags = wave?.tags.orEmpty(),
            isMobile = isMobileUi,
            upNextCount = upNextState.pending.size,
            isSpectrumVisualizerEnabled = isSpectrumVisualizerEnabled,
        )
    }

    init {
        io.github.audiz.fckcensor.TorrentSearch.configureRuTrackerSession {
            loadAppConfig(AppConfigKeys.RUTRACKER_COOKIE).orEmpty()
        }
        io.github.audiz.fckcensor.TorrentSearch.configureRuTrackerUserAgent {
            loadAppConfig(AppConfigKeys.RUTRACKER_USER_AGENT).orEmpty()
        }
        val recoveryPending = loadAppConfig(AppConfigKeys.STARTUP_RECOVERY_PENDING) == "true"
        val earlyCrashCount = loadAppConfig(AppConfigKeys.STARTUP_RECOVERY_CRASHES)?.toIntOrNull() ?: 0
        val recoveryPlan = io.github.audiz.player.startupRecoveryPlan(recoveryPending, earlyCrashCount)
        if (recoveryPending) saveAppConfig(AppConfigKeys.STARTUP_RECOVERY_PENDING, "false")
        if (recoveryPlan.clearTransientPlaybackState) {
            // Только состояние восстановления плеера. Аккаунты, лайки, плейлисты и файлы не трогаем.
            saveAppConfig(AppConfigKeys.LAST_PLAYBACK_SESSION, "")
            saveAppConfig(AppConfigKeys.PLAYER_UP_NEXT, "")
        }
        if (recoveryPlan.skipPlaybackRestore) {
            isTracksListVisible = false
            saveAppConfig(AppConfigKeys.MOBILE_PLAYER_EXPANDED, "false")
            AppLogger.e("SearchViewModel", "Безопасный запуск после аварии: автоматическое восстановление плеера пропущено")
        }
        viewModelScope.launch {
            delay(45_000L)
            saveAppConfig(AppConfigKeys.STARTUP_RECOVERY_CRASHES, "0")
        }
        wallpaperCoordinator.loadInitial()
        viewModelScope.launch {
            snapshotFlow { Triple(playerActionTrack(), playlistsVersion, downloadManager.downloadVersion) }
                .collectLatest { (track) ->
                    playerLibraryState = if (track == null) PlayerLibraryState() else withContext(DispatcherIO) {
                        PlayerLibraryState(
                            trackId = track.id,
                            savedToDisk = !track.isLocal && downloadManager.isTrackDownloaded(
                            track.artists.joinToString { it.name }, track.title, track.id, track.version
                            ),
                            playlistCount = getTrackPlaylistsCount(track),
                        )
                    }
                }
        }
        viewModelScope.launch {
            snapshotFlow { downloadManager.downloadVersion }
                .drop(1)
                .collectLatest {
                    // При альбомном скачивании несколько изменений могут прийти подряд.
                    delay(300)
                    trackListCoordinator.refreshDownloadedTracksIfOpen()
                }
        }
        viewModelScope.launch {
            try {
                val (enabled, savedLimit, scWave) = withContext(DispatcherIO) {
                    val enabled = loadAppConfig(AppConfigKeys.WAVE_LOOP_PROTECTION) == "true"
                    val limit = loadAppConfig(AppConfigKeys.WAVE_LOOP_HISTORY_LIMIT)?.toIntOrNull()
                    val scWave = loadAppConfig(AppConfigKeys.WAVE_SOUNDCLOUD_ENABLED) == "true"
                    Triple(enabled, limit, scWave)
                }
                if (!waveLoopSettingEdited) waveLoopProtectionEnabled = enabled
                if (!waveLoopLimitEdited && savedLimit != null) {
                    waveLoopHistoryLimit = savedLimit.coerceIn(RecentPlaybackHistory.MIN_TRACKS, RecentPlaybackHistory.MAX_TRACKS)
                }
                if (!waveSoundCloudEdited) waveSoundCloudEnabled = scWave
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось загрузить настройку защиты от зацикливания", e)
            } finally {
                waveLoopSettingLoaded.complete(Unit)
            }
        }
        aiFilterCoordinator.loadBundledBlacklist()
        io.github.audiz.ui.CoverImageLoader.repository = repository
        waveManager.attachPlayback(playbackManager)
        playbackManager.isTrackLiked = { id -> isTrackFavorite(id, playlistManager::isTrackLiked) }
        playbackManager.systemMediaControls.setCustomActions(
            onToggleLike = { toggleLikeCurrentTrack() },
            onDislike = { dislikeCurrentTrackAndSkip() }
        )

        loadLocalPlaylistsFromDisk()
        if (currentAccessToken.isNotBlank()) {
            syncLikedTrackIds()
            aiFilterCoordinator.syncLikedArtists()
            loadPersonalPlaylists()
            loadEditorialShowcase()
            loadUserPlaylists()
            refreshLatestHistoryCover()
            loadWaveCatalog()
            launchSafe { settingsManager.checkPlusSubscription() }
        } else {
            loadPersonalPlaylists()
            loadEditorialShowcase()
            loadUserPlaylists()
            loadWaveCatalog()
        }
        viewModelScope.launch {
            if (!recoveryPlan.skipPlaybackRestore) {
                playbackManager.restoreUpNextQueue()
                waveLoopSettingLoaded.await()
                recentPlaybackHistory.awaitLoaded()
                restoreLastPlaybackSession()
            }
        }
    }

    private fun restoreLastPlaybackSession() {
        try {
            val session = playbackSessionManager.loadSession()
            // A personal feed changes between sessions. Only ask for it on explicit selection.
            if (HomeMix.isMixKey(session?.uuid)) {
                isTracksListVisible = false
                return
            }
            val wasTracksListVisible = loadAppConfig(AppConfigKeys.TRACKS_LIST_VISIBLE) == "true"
            val savedWaveStyle = waveManager.loadSavedWaveStyle()

            if (session == null || session.type == LastPlaybackType.WAVE) {
                isTracksListVisible = false
                if (currentAccessToken.isNotBlank() || !session?.lastTrackId.isNullOrBlank()) {
                    val seeds = session?.waveSeeds?.takeIf { it.isNotEmpty() } ?: savedWaveStyle?.seeds ?: emptyList()
                    val title = session?.waveTitle ?: savedWaveStyle?.title
                    waveManager.restoreSession(
                        (session ?: LastPlaybackSession(type = LastPlaybackType.WAVE)).copy(
                            waveTitle = title,
                            waveSeeds = seeds
                        )
                    )
                }
                return
            }

            // Если перед закрытием играл плейлист/диск, но у пользователя сохранен стиль Волны,
            // фоном инициализируем этот стиль (без автоплея), чтобы на Главном экране чип и карточка Волны
            // показывали выбранный стиль, а не сбрасывались на «Главное»
            if (currentAccessToken.isNotBlank() && savedWaveStyle != null && savedWaveStyle.seeds.isNotEmpty() &&
                !OurWaveSeeds.isOurWaveSeeds(savedWaveStyle.seeds)) {
                startThematicWave(savedWaveStyle.title, savedWaveStyle.seeds, autoPlay = false)
            }

            restorePlaylistSession(session, wasTracksListVisible)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            println("SearchViewModel: ⚠️ Ошибка восстановления последней сессии: ${e.message}")
            isTracksListVisible = false
        }
    }

    fun resumeLastSession(session: LastPlaybackSession) {
        if (HomeMix.isMixKey(session.uuid)) {
            HomeMix.fromKey(session.uuid)?.let { recommendations.load(it, preview = true) }
            return
        }
        if (session.type == LastPlaybackType.WAVE) {
            if (waveManager.waveTracks.isNotEmpty()) {
                playWaveTrack(waveManager.waveCurrentIndex)
            } else if (session.waveSeeds.isNotEmpty()) {
                startThematicWave(session.waveTitle, session.waveSeeds, autoPlay = true)
            } else {
                loadInitialWave(autoPlay = true)
            }
        } else {
            playbackListForNavigation().restorePlaylistSession(session, wasTracksListVisible = true)
        }
    }

    private fun restorePlaylistSession(session: LastPlaybackSession, wasTracksListVisible: Boolean = true) {
        if (session.type == LastPlaybackType.WAVE) {
            resumeLastSession(session)
        } else {
            playbackListForNavigation().restorePlaylistSession(session, wasTracksListVisible)
        }
    }

    fun fetchYnisonSession() {
        waveManager.loadInitialWave(autoPlay = false)
    }

    fun loadInitialWave(autoPlay: Boolean = false, source: TrackPlaySource = TrackPlaySource.PLAY) {
        aiFilterCoordinator.syncLikedArtists()
        if (autoPlay) playbackManager.clearUpNextForSelection()
        waveManager.loadInitialWave(autoPlay, source)
    }

    fun playWaveTrack(index: Int = waveCurrentIndex, source: TrackPlaySource = TrackPlaySource.PLAY) {
        playbackManager.clearUpNextForSelection()
        playbackSessionManager.recordWave(waveManager.currentWaveTitle, waveManager.currentWaveSeeds)
        waveManager.playWaveTrack(index, source)
    }

    fun playPrevWaveTrack() {
        playbackSessionManager.recordWave(waveManager.currentWaveTitle, waveManager.currentWaveSeeds)
        waveManager.playPrevWaveTrack()
    }

    fun playNextWaveTrack() {
        playbackSessionManager.recordWave(waveManager.currentWaveTitle, waveManager.currentWaveSeeds)
        waveManager.playNextWaveTrack()
    }

    fun togglePlayPauseWave() {
        waveManager.togglePlayPauseWave()
    }

    fun skipWaveTrack() {
        waveManager.skipWaveTrack()
    }

    fun startThematicWave(
        title: String?,
        seeds: List<String>,
        autoPlay: Boolean = true,
        anchorTrack: FullTrackInfo? = null,
    ) {
        if (!OurWaveSeeds.isOurWaveSeeds(seeds)) {
            aiFilterCoordinator.syncLikedArtists()
            if (autoPlay) playbackManager.clearUpNextForSelection()
            playbackSessionManager.recordWave(title, seeds)
        }
        val resolvedAnchor = anchorTrack
            ?: OurWaveSeeds.extractAnchorTrackId(seeds)?.let { anchorId ->
                playbackManager.findTrackInfo(anchorId)
                    ?: getCurrentPlayingTrackInfo()?.takeIf { it.id == anchorId || it.realId == anchorId }
            }
        waveManager.startThematicWave(title, seeds, autoPlay = autoPlay, anchorTrack = resolvedAnchor)
    }

    fun selectWaveTheme(theme: ThematicWavePreset? = null) {
        if (isWaveLoading) return
        if (isWaveMode && currentWaveSeeds == theme?.seeds.orEmpty()) {
            if (playerIsPaused || !playerIsPlaying) togglePlayPauseWave()
            return
        }
        recommendations.cancel()
        if (theme == null) resetToDefaultWave() else startThematicWave(theme.title, theme.seeds)
    }

    fun loadWaveCatalog(forceRefresh: Boolean = false) {
        waveManager.loadWaveCatalog(forceRefresh = forceRefresh)
    }

    fun startArtistWave(artistId: String, artistName: String) {
        val cleanId = artistId.trim()
        if (cleanId.isBlank() || cleanId == "0") return
        val title = artistName.trim().ifBlank { "Волна по артисту" }
        startThematicWave(title, listOf("artist:$cleanId"))
    }

    fun refreshDefaultThematicWaves() {
        waveManager.refreshDefaultThematicWaves()
    }

    private fun buildCurrentTrackWaveCandidate(): WaveThemeOption? {
        val track = getCurrentPlayingTrackInfo() ?: return null
        val artist = track.artists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() }
        val cleanId = track.id.substringBefore(':').trim()
        val isYandexNumeric = !track.isLocal && cleanId.isNotBlank() && cleanId.toLongOrNull() != null
        val seed = if (isYandexNumeric && currentAccessToken.isNotBlank() && SearchSource.YANDEX in MusicServices.current) {
            "track:$cleanId"
        } else {
            if (SearchSource.YOUTUBE_MUSIC !in MusicServices.current ||
                trackLikeSource(track.id) in listOf(null, TrackLikeSource.SPOTIFY)) return null
            OurWaveSeeds.trackSeed(track.id)
        }
        return WaveThemeOption(
            id = seed,
            title = "Похожее на «${track.title}»",
            seeds = listOf(seed),
            categoryId = "track",
            subtitle = artist,
            isPersonal = true
        )
    }

    private fun buildSuggestedWaveArtists(): List<WaveThemeOption> {
        val result = mutableListOf<WaveThemeOption>()
        val seenIds = mutableSetOf<Long>()
        fun tryAdd(artist: FullArtistInfo) {
            if (artist.id <= 0L || artist.name.isBlank() || !seenIds.add(artist.id)) return
            result.add(
                WaveThemeOption(
                    id = "artist:${artist.id}",
                    title = artist.name,
                    seeds = listOf("artist:${artist.id}"),
                    categoryId = "artist",
                    subtitle = "Похожее на артиста",
                    isPersonal = true
                )
            )
        }
        aiFilterCoordinator.likedArtists.forEach(::tryAdd)
        wavePastTracks.asReversed().forEach { it.artists.forEach(::tryAdd) }
        loadedTracks.take(20).forEach { it.artists.forEach(::tryAdd) }
        return result.take(6)
    }

    /**
     * Подсчитывает веса жанров по недавним волнам, персональным станциям и трекам пользователя
     * для подъёма релевантных жанров вверху настроек волны.
     */
    fun collectGenreAffinityWeights(): Map<String, Int> {
        val weights = mutableMapOf<String, Int>()
        fun addTag(rawTag: String?, weight: Int) {
            val clean = rawTag?.trim()?.lowercase()?.removePrefix("genre:")?.takeIf { it.isNotBlank() } ?: return
            weights[clean] = (weights[clean] ?: 0) + weight
        }

        recentThematicWaves.forEach { preset ->
            preset.seeds.filter { it.startsWith("genre:", ignoreCase = true) }.forEach { addTag(it, 8) }
        }
        personalWaveStations.filter { it.categoryId == "genre" }.forEach { station ->
            station.seeds.filter { it.startsWith("genre:", ignoreCase = true) }.forEach { addTag(it, 5) }
        }
        getCurrentPlayingTrackInfo()?.albums?.forEach { addTag(it.genre, 3) }
        (wavePastTracks + loadedTracks.take(40)).forEach { track ->
            val boost = if (track.id in likedTrackIds || track.realId?.let { it in likedTrackIds } == true) 3 else 1
            track.albums.forEach { addTag(it.genre, boost) }
        }
        return weights
    }

    fun resetToDefaultWave() {
        if (currentAccessToken.isBlank() || SearchSource.YANDEX !in MusicServices.current) return
        playbackManager.clearUpNextForSelection()
        playbackSessionManager.recordWave(null, emptyList())
        waveManager.resetToDefaultWave()
    }

    fun saveNewToken(tokenOrUrl: String, onComplete: ((Boolean) -> Unit)? = null) {
        settingsManager.saveNewToken(tokenOrUrl, onComplete)
    }

    fun saveNewSession(tokenOrCookie: String) {
        settingsManager.saveNewSession(tokenOrCookie)
    }

    fun exchangeTokenForSession(tokenOrUrl: String, onComplete: ((Boolean) -> Unit)? = null) {
        settingsManager.exchangeTokenForSession(tokenOrUrl, onComplete)
    }

    fun saveMusicPath(newPath: String) {
        settingsManager.saveMusicPath(newPath)
    }

    var highlightedTrackId by mutableStateOf<String?>(null)
        private set

    fun highlightTrack(trackId: String) {
        highlightedTrackId = trackId
        viewModelScope.launch {
            delay(4000)
            if (highlightedTrackId == trackId) {
                highlightedTrackId = null
            }
        }
    }

    private val searchCoordinator: io.github.audiz.search.SearchCoordinator by lazy {
        io.github.audiz.search.SearchCoordinator(
            repository = repository,
            localMediaManager = localMediaManager,
            launchSafe = ::launchSafe,
            getMusicStoragePath = { settingsManager.musicStoragePath },
            getAccessToken = { currentAccessToken },
            getLocalPlaylistsSnapshot = { localPlaylists.toList() },
            getUserPlaylistsSnapshot = { userPlaylists.toList() },
            getUserPlaylistTrackIdsSnapshot = { userPlaylistsTrackIds.toMap() },
            onPlayExternalTrackId = ::playTrackByExternalId,
            registerCatalogTracks = ::registerCatalogTracks,
            onError = { errorMessage = it },
            onSearchCleared = {
                if (!trackListNavigation.isPreview) currentOpenUserPlaylist = null
            },
        )
    }

    fun getCachedLocalTracks(): List<FullTrackInfo> = searchCoordinator.getCachedLocalTracks()

    fun getSearchSuggestions(query: String): Flow<List<SearchSuggestion>> =
        if (searchTarget.supportsSuggestions) searchCoordinator.getSearchSuggestions(query) else kotlinx.coroutines.flow.emptyFlow()

    fun selectSearchSuggestion(suggestion: SearchSuggestion) {
        searchCoordinator.cancelSearch()
        searchQuery = suggestion.title
        val playlistRef = suggestion.playlist
        when {
            playlistRef != null -> {
                val targetTrackId = suggestion.localTrack?.id ?: suggestion.track?.id
                openTrackInPlaylist(playlistRef, targetTrackId, suggestion.title)
            }
            suggestion.type == SearchSuggestionType.LOCAL_TRACK -> suggestion.localTrack?.let {
                openLocalTrackInDownloadedList(it)
            } ?: performSearch()
            suggestion.type == SearchSuggestionType.ARTIST -> suggestion.artist?.let {
                loadArtistTracks(it.id, it.name)
            } ?: performSearch()
            else -> performSearch()
        }
    }

    private fun openTrackInPlaylist(
        playlistRef: SuggestionPlaylistRef,
        trackId: String?,
        trackTitle: String,
    ) {
        searchQuery = trackTitle
        clearSearch()
        closeArtistTracks()

        when (playlistRef) {
            is SuggestionPlaylistRef.Local -> openLocalPlaylist(playlistRef.playlist)
            is SuggestionPlaylistRef.Yandex -> loadPlaylist(playlistRef.playlist)
        }

        if (!trackId.isNullOrBlank()) {
            requestScrollToTrack(trackId)
            highlightTrack(trackId)
        }
    }

    fun openLocalTrackInDownloadedList(track: FullTrackInfo) {
        searchQuery = track.title
        clearSearch()
        closeArtistTracks()

        val filePath = (track.realId ?: track.id.removePrefix("local:")).replace('\\', '/')
        val storagePath = settingsManager.musicStoragePath.trim().replace('\\', '/')

        val matchingCustomSource = localMediaManager.customSources.firstOrNull { src ->
            val srcPath = src.path.trim().replace('\\', '/')
            when (src.type) {
                LocalSourceType.FOLDER -> filePath == srcPath || filePath.startsWith(srcPath.trimEnd('/') + "/")
                LocalSourceType.SINGLE_FILE -> filePath.equals(srcPath, ignoreCase = true)
                LocalSourceType.PLAYLIST_FILE -> {
                    localMediaManager.parseM3uFile(src.path).any { it.replace('\\', '/').equals(filePath, ignoreCase = true) }
                }
            }
        }

        val inStoragePath = storagePath.isNotBlank() && (
            filePath == storagePath || filePath.startsWith(storagePath.trimEnd('/') + "/")
        )

        if (matchingCustomSource != null && (!inStoragePath || matchingCustomSource.path.length >= storagePath.length)) {
            when (matchingCustomSource.type) {
                LocalSourceType.FOLDER -> {
                    openFolderPlaylist(
                        folderPath = matchingCustomSource.path,
                        folderName = matchingCustomSource.name,
                        source = matchingCustomSource,
                        restoreTrackId = null,
                        isRecursive = true,
                        origin = TracksListOrigin.HOME
                    )
                }
                else -> {
                    openCustomSource(matchingCustomSource)
                }
            }
        } else {
            loadDownloadedTracksPlaylist()
        }

        requestScrollToTrack(track.id)
        highlightTrack(track.id)
    }

    val spotifyQuery get() = searchCoordinator.spotifyQuery

    fun performSearch() = searchCoordinator.performSearch(searchTarget)

    fun clearSearch() {
        searchTarget = searchTarget.clearQuery()
        searchCoordinator.clearSearch()
    }

    val downloadedAlbums: List<ArtistAlbumBrief> get() = trackListCoordinator.downloadedAlbums

    fun openDownloadedAlbum(albumTitle: String) {
        captureTracksBackTarget()
        playbackListForNavigation().openDownloadedAlbum(albumTitle)
    }

    fun loadDownloadedTracksPlaylist(restoreTrackId: String? = null) {
        if (restoreTrackId == null) {
            browseTrackList(LastPlaybackSession(type = LastPlaybackType.DOWNLOADED, title = "Загруженная музыка")) {
                it.loadDownloadedTracksPlaylist(previewOnly = true)
            }
        } else {
            playbackListForNavigation().loadDownloadedTracksPlaylist(restoreTrackId)
        }
    }

    var likesTab by mutableStateOf(0)
        private set

    fun onLikesTabChange(tab: Int) {
        likesTab = tab.coerceIn(0, 2)
        when (likesTab) {
            0 -> registerCatalogTracks(catalogLikedFullTracks)
            1, 2 -> loadFavoritesTabs()
        }
    }

    internal val trackers by lazy {
        TrackerSearchController(
            scope = viewModelScope,
            storage = { musicStoragePath },
            onSaved = { downloadManager.incrementDownloadVersion() },
            onMessage = { infoMessage = it },
        )
    }

    /** Запрос для поиска раздач на экране исполнителя или альбома. */
    fun torrentQueryForCurrentScreen(): String {
        openedAlbum?.let { album ->
            return listOfNotNull(album.artistName?.takeIf { it.isNotBlank() }, album.title)
                .joinToString(" ")
        }
        return currentScreenTitle.removePrefix("Треки:").trim()
    }

    internal val versionSearch = io.github.audiz.search.VersionSearch(repository) { selectedQuality }

    internal var searchTarget by mutableStateOf(SearchTarget(MusicServices.enabled.first()))
        private set

    internal fun onServicesChanged() {
        if (SearchSource.YOUTUBE_MUSIC !in MusicServices.current) io.github.audiz.fckcensor.ytmBackground.reset()
        HomeMix.entries.filterNot { it.source in MusicServices.enabled }.forEach(recommendations::clearSelection)
        if (searchTarget.source !in MusicServices.enabled) {
            // Switching preferences must never re-submit the query to a different provider.
            clearSearch()
            searchTarget = SearchTarget(MusicServices.enabled.first())
        }
        if (!MusicServices.current.torrents) trackers.close()
    }

    internal fun selectSearchSource(source: SearchSource) {
        if (source != searchTarget.source && source in MusicServices.enabled) changeSearchTarget(SearchTarget(source))
    }

    internal fun selectSearchFilter(filter: SearchFilter) {
        if (filter in searchTarget.filters) changeSearchTarget(searchTarget.copy(filter = filter))
    }

    private fun changeSearchTarget(target: SearchTarget) {
        if (target == searchTarget) return
        // Cancel before reusing the query. A previous catalog must never populate the new one.
        searchCoordinator.resetResults()
        searchTarget = target
        if (searchQuery.isNotBlank()) performSearch()
    }

    internal fun youtubeReleases() = searchCoordinator.youtubeReleases()

    internal fun youtubeRadio(id: String, title: String) {
        val seed = YtmCatalog.videoIdOf(id) ?: return
        openYoutubeList("yt:radio:$seed", "Радио · $title")
    }

    internal fun openSearchPlaylist(playlist: PlaylistInfo) {
        val key = playlist.playlistUuid
        if (key?.startsWith("yt:browse:") == true) openYoutubeList(key, playlist.title)
        else loadPlaylist(playlist)
    }

    internal val recommendations = io.github.audiz.search.HomeRecommendations(
        scope = viewModelScope,
        fromYoutube = { it.toFullTrackInfo() },
        fromDeezer = { it.toFullTrackInfo() },
        onMessage = ::showMessage,
        onTracks = ::showMix,
    )

    private var flowRefill: Job? = null

    private fun extendFlowIfNeeded(id: String) {
        if (playbackSessionManager.currentSession?.uuid != HomeMix.FLOW.key ||
            SearchSource.DEEZER !in MusicServices.enabled || flowRefill?.isActive == true) return
        val queue = trackListNavigation.active
        val index = queue.loadedTracks.indexOfFirst { it.id == id }
        if (index < 0 || queue.loadedTracks.lastIndex - index > 2) return
        flowRefill = viewModelScope.launch {
            try {
                val next = withContext(DispatcherIO) { DeezerGateway.flow().map { it.toFullTrackInfo() } }
                if (queue !== trackListNavigation.active || playbackSessionManager.currentSession?.uuid != HomeMix.FLOW.key ||
                    SearchSource.DEEZER !in MusicServices.enabled) return@launch
                val existing = queue.loadedTracks.mapTo(mutableSetOf()) { it.id }
                val fresh = next.filterNot { it.id in existing }
                if (fresh.isNotEmpty()) {
                    registerCatalogTracks(fresh)
                    queue.appendCustomTracks(fresh)
                    playbackManager.refreshUpNextPreload()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Retry only when a different track starts. A failed refill must not stop playback.
            }
        }
    }

    internal fun playHomeWave() {
        recommendations.cancel()
        if (isWaveLoading) return
        if (waveManager.isOurWaveActive) resetToDefaultWave()
        else if (isWaveMode && currentWaveTrack != null) togglePlayPauseWave()
        else if (currentWaveSeeds.isNotEmpty()) startThematicWave(currentWaveTitle, currentWaveSeeds)
        else resetToDefaultWave()
    }

    internal fun openHomeMix(mix: HomeMix, preview: Boolean = false) {
        val session = playbackSessionManager.currentSession
        if (!isWaveMode && hasPlaybackQueue && playerTrackId != null &&
            session?.uuid == mix.key && session.title == recommendations.title(mix)) {
            recommendations.cancel()
            if (preview) openQueueView() else togglePlayPause()
        } else {
            recommendations.load(mix, preview)
        }
    }

    private fun showMix(mix: HomeMix, tracks: List<FullTrackInfo>, play: FullTrackInfo?) {
        if (tracks.isEmpty() || mix.source !in MusicServices.enabled) return
        registerCatalogTracks(tracks)
        artistAlbums.clear()
        artistAlbumsArtistId = null
        openedYtmArtist = null
        openedDeezerArtist = null
        openedAlbum = null
        val title = recommendations.title(mix)
        val session = LastPlaybackSession(type = LastPlaybackType.ALBUM, uuid = mix.key, title = title)
        browseTrackList(session) { it.loadCustomTracks(tracks, title) }
        if (play != null) {
            playTrackFromDisplayedList(play.id, play.title, play.artists.joinToString { it.name })
            isTracksListVisible = false
        }
    }

    private fun openYoutubeList(key: String, title: String, showList: Boolean = true) {
        if (isLoading) return
        val navGen = deezerNavGeneration
        if (showList) captureTracksBackTarget()
        isLoading = true
        viewModelScope.launch {
            try {
                val rows = withContext(DispatcherIO) {
                    if (key.startsWith("yt:radio:")) YtmDiscovery.radio(key.removePrefix("yt:radio:"))
                    else YtmDiscovery.playlistTracks(key.removePrefix("yt:browse:"))
                }
                if (navGen != deezerNavGeneration) return@launch
                if (rows.isEmpty()) {
                    errorMessage = "YouTube Music не вернул треки"
                    return@launch
                }
                val full = rows.map { it.toFullTrackInfo() }
                registerCatalogTracks(full)
                artistAlbums.clear()
                artistAlbumsArtistId = null
                openedYtmArtist = null
                openedDeezerArtist = null
                openedAlbum = null
                val session = LastPlaybackSession(type = LastPlaybackType.ALBUM, uuid = key, title = title)
                browseTrackList(session) { it.loadCustomTracks(full, title) }
                if (!showList) isTracksListVisible = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorMessage = "Не удалось загрузить список YouTube Music"
            } finally {
                isLoading = false
            }
        }
    }

    /** Альбомы текущего экрана исполнителя (подгружаются из Яндекс Музыки). */
    val artistAlbums = mutableStateListOf<ArtistAlbumBrief>()
    var artistAlbumsLoading by mutableStateOf(false)
        private set
    private var artistAlbumsArtistId: String? = null

    /** Открытый сейчас альбом (для сердечка лайка в шапке экрана альбома). */
    var openedAlbum by mutableStateOf<ArtistAlbumBrief?>(null)
        private set

    // Цель возврата «назад» с экрана альбома: сессия списка, из которого альбом открыли.
    private var tracksBackTarget: LastPlaybackSession? = null

    /**
     * Поколение навигации по спискам: растёт при каждом закрытии экрана треков.
     * Асинхронные загрузки (Deezer) сверяют поколение и не переоткрывают
     * экран, если пользователь успел уйти «назад» во время загрузки.
     */
    private var deezerNavGeneration = 0

    fun consumeTracksBackTarget(): LastPlaybackSession? {
        val session = tracksBackTarget
        tracksBackTarget = null
        return session
    }

    private var restoringTracksBackTarget = false

    fun restoreTracksBackTarget(session: LastPlaybackSession) {
        restoringTracksBackTarget = true
        try {
            restorePlaylistSession(session)
        } finally {
            restoringTracksBackTarget = false
        }
    }

    private fun captureTracksBackTarget() {
        // Во время восстановления родительского Deezer-списка текущая сессия
        // ещё указывает на альбом. Повторный capture создавал цикл «альбом →
        // альбом», поэтому для выхода требовалось много свайпов назад.
        if (!restoringTracksBackTarget && isTracksListVisible) {
            tracksBackTarget = playbackSessionManager.currentSession
        }
    }

    // ---- Любимые исполнители/альбомы (вкладки раздела «Любимые») ----
    val favoriteArtists = mutableStateListOf<FullArtistInfo>()
    val favoriteAlbums = mutableStateListOf<ArtistAlbumBrief>()
    private val albumLikeUpdatesInProgress = mutableSetOf<Long>()

    /**
     * Вкладка «Артисты»: локальные Deezer-лайки (id < 0 — маркер Deezer),
     * затем исполнители Яндекс Музыки. В Яндекс Deezer-лайки не отправляются.
     */
    val combinedFavoriteArtists: List<FullArtistInfo>
        get() = DeezerLikesStore.artists.map { FullArtistInfo(id = -it.id, name = it.name, coverUri = it.pictureUrl) } +
            YtmLikesStore.artists.map {
                FullArtistInfo(id = YtmLikesStore.registerMarker(it.browseId), name = it.name, coverUri = it.pictureUrl)
            } + favoriteArtists

    /** Вкладка «Альбомы»: Deezer и YouTube Music (id < 0), затем альбомы Яндекса. */
    val combinedFavoriteAlbums: List<ArtistAlbumBrief>
        get() = DeezerLikesStore.albums.map {
            ArtistAlbumBrief(id = -it.id, title = it.title, coverUri = it.coverUrl, artistName = it.artistName)
        } + YtmLikesStore.albums.map {
            ArtistAlbumBrief(
                id = YtmLikesStore.registerMarker(it.browseId),
                title = it.title,
                coverUri = it.coverUrl,
                artistName = it.artistName,
            )
        } + CloudLikes.albums + favoriteAlbums

    private val likes by lazy {
        io.github.audiz.likes.LikedTracksStore(playlistManager::isTrackLiked, playlistManager::toggleLike)
    }
    val catalogLikedFullTracks get() = likes.catalogLikedFullTracks

    /** Лайк/анлайк исполнителя из объединённой вкладки: маркеры каталогов → локальные сторы, иначе Яндекс. */
    fun toggleArtistLikeMixed(artist: FullArtistInfo) {
        if (YtmLikesStore.isYtmMarker(artist.id)) {
            val ya = YtmLikesStore.artistByMarker(artist.id) ?: return
            YtmLikesStore.toggleArtist(ya)
        } else if (artist.id < 0L) {
            val dz = DeezerLikesStore.artists.firstOrNull { it.id == -artist.id } ?: return
            DeezerLikesStore.toggleArtist(dz)
        } else {
            toggleArtistLike(artist.id, artist.name)
        }
    }

    /** Открыть исполнителя из объединённой вкладки: маркеры каталогов → их страницы, иначе Яндекс. */
    fun openFavoriteArtistMixed(artist: FullArtistInfo) {
        if (YtmLikesStore.isYtmMarker(artist.id)) {
            val browseId = YtmLikesStore.browseIdOfMarker(artist.id) ?: return
            loadYtmArtist(browseId, artist.name)
        } else if (artist.id < 0L) loadDeezerArtist(-artist.id, artist.name)
        else loadArtistTracks(artist.id.toString(), artist.name)
    }

    var favoritesLoading by mutableStateOf(false)
        private set
    private var favoritesLoaded = false

    fun loadFavoritesTabs(force: Boolean = false) {
        if (favoritesLoading) return
        if (!force && favoritesLoaded) return
        favoritesLoading = true
        viewModelScope.launch {
            try {
                val artists = withContext(DispatcherIO) { repository.playlistsClient.getLikedArtists() }
                val albums = withContext(DispatcherIO) { repository.playlistsClient.getLikedAlbums() }
                favoriteArtists.clear()
                favoriteArtists.addAll(artists)
                favoriteAlbums.clear()
                favoriteAlbums.addAll(albums)
                favoritesLoaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось загрузить любимых исполнителей/альбомы", e)
            } finally {
                favoritesLoading = false
            }
        }
    }

    fun isArtistLiked(id: Long): Boolean = favoriteArtists.any { it.id == id }

    fun isAlbumLiked(id: Long): Boolean =
        if (SoundCloud.albumId(id) != null) CloudLikes.albums.any { it.id == id }
        else if (YtmLikesStore.isYtmMarker(id)) {
            YtmLikesStore.browseIdOfMarker(id)?.let { YtmLikesStore.isAlbumLiked(it) } == true
        } else if (id < 0L) DeezerLikesStore.isAlbumLiked(-id)
        else favoriteAlbums.any { it.id == id }

    fun toggleArtistLike(id: Long, name: String) {
        if (id <= 0L) return
        viewModelScope.launch {
            try {
                if (isArtistLiked(id)) {
                    if (withContext(DispatcherIO) { repository.playlistsClient.unlikeArtist(id) }) {
                        favoriteArtists.removeAll { it.id == id }
                    }
                } else if (withContext(DispatcherIO) { repository.playlistsClient.likeArtist(id) }) {
                    favoriteArtists.add(FullArtistInfo(id = id, name = name))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось изменить лайк исполнителя $id", e)
            }
        }
    }

    fun toggleAlbumLike(album: ArtistAlbumBrief) {
        if (SoundCloud.albumId(album.id) != null) {
            CloudLikes.toggle(album)
            return
        }
        if (YtmLikesStore.isYtmMarker(album.id)) {
            // В объединённом списке удаляем именно сохранённую запись. Реестр
            // маркеров нужен только для нового лайка вне списка избранного.
            val stored = YtmLikesStore.albumByMarker(album.id)
            if (stored != null) {
                YtmLikesStore.toggleAlbum(stored)
                return
            }
            val browseId = YtmLikesStore.browseIdOfMarker(album.id) ?: return
            YtmLikesStore.toggleAlbum(
                YtmLikesStore.YtAlbum(
                    browseId = browseId,
                    title = album.title,
                    artistName = album.artistName ?: openedYtmArtist?.name,
                    coverUrl = album.coverUri,
                )
            )
            return
        }
        if (album.id < 0L) {
            // Deezer-альбом: лайк локальный, не связан с Яндекс Музыкой.
            val deezerId = -album.id
            val stored = DeezerLikesStore.albums.firstOrNull { it.id == deezerId }
            DeezerLikesStore.toggleAlbum(
                stored ?: DeezerLikesStore.DzAlbum(
                    id = deezerId,
                    title = album.title,
                    artistName = album.artistName ?: openedDeezerArtist?.name,
                    coverUrl = album.coverUri
                )
            )
            return
        }
        if (album.id == 0L || !albumLikeUpdatesInProgress.add(album.id)) return
        viewModelScope.launch {
            try {
                val result = toggleYandexAlbumLike(
                    albums = favoriteAlbums,
                    album = album,
                    likeRemote = {
                        withContext(DispatcherIO) { repository.playlistsClient.likeAlbum(album.id) }
                    },
                    unlikeRemote = {
                        withContext(DispatcherIO) { repository.playlistsClient.unlikeAlbum(album.id) }
                    },
                )
                when (result) {
                    AlbumLikeToggleResult.UNLIKE_FAILED ->
                        errorMessage = "Не удалось убрать альбом «${album.title}» из любимых. Он оставлен в списке."
                    AlbumLikeToggleResult.LIKE_FAILED ->
                        errorMessage = "Не удалось добавить альбом «${album.title}» в любимые."
                    else -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось изменить лайк альбома ${album.id}", e)
                errorMessage = "Не удалось изменить лайк альбома «${album.title}»: ${e.message ?: "ошибка сети"}"
            } finally {
                albumLikeUpdatesInProgress.remove(album.id)
            }
        }
    }

    fun loadArtistAlbums(artistId: String) {
        if (artistAlbumsArtistId == artistId && (artistAlbums.isNotEmpty() || artistAlbumsLoading)) return
        artistAlbumsArtistId = artistId
        artistAlbumsLoading = true
        viewModelScope.launch {
            try {
                val albums = withContext(DispatcherIO) { repository.searchClient.getArtistAlbums(artistId) }
                if (artistAlbumsArtistId != artistId) return@launch
                artistAlbums.clear()
                artistAlbums.addAll(albums)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось загрузить альбомы артиста $artistId", e)
            } finally {
                if (artistAlbumsArtistId == artistId) artistAlbumsLoading = false
            }
        }
    }

    fun loadArtistTracks(artistId: String, artistName: String? = null, restoreTrackId: String? = null) {
        SoundCloud.id(artistId)?.let {
            loadSoundCloudCollection(it, album = false, artistName)
            return
        }
        // Исполнитель из каталога Deezer (dz:) — отдельный путь без Яндекса
        if (artistId.startsWith("dz:")) {
            loadDeezerArtist(artistId.removePrefix("dz:").toLongOrNull() ?: return, artistName)
            return
        }
        // Исполнитель из каталога YouTube Music (ytm:<browseId>)
        if (artistId.startsWith("ytm:")) {
            loadYtmArtist(artistId.removePrefix("ytm:"), artistName)
            return
        }
        queueScrollRequest = null
        artistAlbums.clear()
        artistAlbumsArtistId = null
        loadArtistAlbums(artistId)
        if (!favoritesLoaded) loadFavoritesTabs()
        val origin = tracksListOrigin
        if (restoreTrackId != null) {
            playbackListForNavigation().loadArtistTracks(artistId, artistName, restoreTrackId)
            return
        }
        closeTrackListPreview()
        val coordinator = createTrackListCoordinator().apply { isBrowsingPreview = true }
        trackListNavigation.browse(
            coordinator,
            LastPlaybackSession(
                type = LastPlaybackType.ARTIST,
                artistId = artistId,
                artistName = artistName,
                title = if (!artistName.isNullOrBlank()) "Треки: $artistName" else "Треки исполнителя"
            )
        )
        coordinator.loadArtistTracks(artistId, artistName, recordPlaybackSession = false)
        coordinator.tracksListOrigin = if (searchResult != null) TracksListOrigin.SEARCH else origin
    }

    private var spotifyFavoriteJob: Job? = null

    fun playTrackFromDisplayedList(trackId: String, trackTitle: String, artistName: String) {
        spotifyFavoriteJob?.cancel()
        val spotifyId = spotifyTrackId(trackId)
        if (spotifyId != null) {
            val client = SpotifyEntry.client?.takeIf { SpotifyEntry.enabled } ?: return
            if (SpotifyEntry.signedIn == false) return showMessage("Войдите в Spotify в настройках аккаунтов.")
            val row = SpotifyRow("track", spotifyId, trackTitle, artistName, catalogLikeCover(trackId))
            spotifyFavoriteJob = launchSafe {
                SpotifyEntry.message = null
                try {
                    client.select(row.uri, null, row)
                    SpotifyEntry.message?.let(::showMessage)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showMessage(e.message ?: "Не удалось включить трек Spotify.")
                }
            }
            return
        }
        if (trackListNavigation.isPreview) {
            val previousQueue = trackListNavigation.active
            val session = trackListNavigation.selectTrack()
            previousQueue.dispose()
            if (session != null) playbackSessionManager.recordSession(session)
            trackListCoordinator.isBrowsingPreview = false
            playlistManager.currentOpenUserPlaylist = trackListCoordinator.viewedUserPlaylist
            playTrack(trackId, trackTitle, artistName)
        } else {
            val waveIndex = if (isWaveMode) waveTracks.indexOfFirst { PlaybackQueueManager.isSameTrack(it, trackId) } else -1
            if (waveIndex >= 0) playWaveTrack(waveIndex)
            else if (!isShowingWaveQueue) playTrack(trackId, trackTitle, artistName)
        }
    }

    private var artistLookupJob: Job? = null

    fun openCurrentTrackArtist(
        artist: FullArtistInfo? = null,
        onOpened: () -> Unit = {},
    ) {
        val track = getCurrentPlayingTrackInfo() ?: return
        val artistName = artist?.name?.takeIf { it.isNotBlank() } ?: playerArtistName
        artistLookupJob?.cancel()
        artistLookupJob = launchSafe {
            try {
                val resolved = withContext(DispatcherIO) {
                    resolvePlayerArtist(
                        track = track,
                        fallbackName = artistName,
                        getTrackDetails = { repository.getTracksDetails(listOf(it)).result.firstOrNull() },
                        searchArtists = { name ->
                            repository.searchInstant(name).items.mapNotNull { it.artist }
                        },
                        preferredArtist = artist,
                    )
                }
                if (resolved == null) {
                    errorMessage = "Не удалось найти исполнителя «$artistName» в каталоге Яндекс Музыки."
                    return@launchSafe
                }
                loadArtistTracks(resolved.id.toString(), resolved.name)
                tracksListOrigin = TracksListOrigin.MOBILE_PLAYER
                onOpened()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = "Не удалось открыть треки исполнителя: ${e.message}"
            }
        }
    }

    private fun browseOrRestore(
        session: LastPlaybackSession,
        restoreTrackId: String?,
        load: (TrackListCoordinator) -> Unit
    ) {
        // Скоуп-логика удалена: экран альбома сбрасывает «открытый альбом»;
        // loadAlbumTracks выставит его заново после вызова.
        openedAlbum = null
        // Открытие обычного (Яндекс) списка закрывает карточку Deezer-исполнителя
        if (session.type != LastPlaybackType.ARTIST || session.artistId?.startsWith(DeezerClient.ID_PREFIX) != true) {
            openedDeezerArtist = null
        }
        if (restoreTrackId == null) browseTrackList(session, load) else load(playbackListForNavigation())
    }

    fun loadPlaylist(playlist: PlaylistInfo, restoreTrackId: String? = null, origin: TracksListOrigin? = null) = browseOrRestore(
        LastPlaybackSession(type = LastPlaybackType.YANDEX_USER_PLAYLIST, uid = playlist.uid,
            kind = playlist.kind, uuid = playlist.playlistUuid, title = playlist.title), restoreTrackId
    ) { it.loadPlaylist(playlist, restoreTrackId, origin) }

    fun loadAlbumTracks(
        albumId: Long,
        albumTitle: String,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null
    ) {
        SoundCloud.albumId(albumId)?.let {
            loadSoundCloudCollection(it, album = true, albumTitle)
            return
        }
        // Альбом из каталога YouTube Music: маркер → browseId из реестра
        if (YtmLikesStore.isYtmMarker(albumId)) {
            val browseId = YtmLikesStore.browseIdOfMarker(albumId) ?: return
            loadYtmAlbumTracks(browseId, albumTitle)
            return
        }
        // Альбом из каталога Deezer: id отрицательный (−deezerId)
        if (albumId < 0L) {
            loadDeezerAlbumTracks(-albumId, albumTitle)
            return
        }
        // Запоминаем список, из которого открыли альбом, — «назад» вернётся в него
        captureTracksBackTarget()
        // Альбомы артиста относятся к экрану артиста — чистим при открытии альбома
        artistAlbums.clear()
        artistAlbumsArtistId = null
        browseOrRestore(
        LastPlaybackSession(type = LastPlaybackType.ALBUM, albumId = albumId, title = albumTitle), restoreTrackId
    ) { it.loadAlbumTracks(albumId, albumTitle, restoreTrackId, origin) }
        openedAlbum = ArtistAlbumBrief(id = albumId, title = albumTitle)
    }

    // ---- Каталог Deezer (исполнители/альбомы/треки + локальные лайки) ----

    /** Открытый сейчас исполнитель Deezer (для сердечка лайка в шапке). */
    var openedDeezerArtist by mutableStateOf<DeezerLikesStore.DzArtist?>(null)
        private set

    private fun loadSoundCloudCollection(id: Long, album: Boolean, name: String?, showList: Boolean = true) {
        if (isLoading) return
        val generation = deezerNavGeneration
        queueScrollRequest = null
        captureTracksBackTarget()
        artistAlbums.clear()
        artistAlbumsArtistId = null
        artistAlbumsLoading = false
        openedAlbum = null
        openedDeezerArtist = null
        openedYtmArtist = null
        isLoading = true
        viewModelScope.launch {
            try {
                val result = SoundCloud.backend.collection(id, album)
                if (showList && generation != deezerNavGeneration) return@launch
                val full = result.songs.map { it.track }
                check(full.isNotEmpty()) { "В этой подборке нет доступных полных записей SoundCloud" }
                SoundCloud.remember(result.songs)
                registerCatalogTracks(full)
                val title = result.title ?: name ?: "SoundCloud"
                val marker = if (album) SoundCloud.albumMarker(id) else null
                if (marker != null) {
                    val card = result.albums.firstOrNull()
                    openedAlbum = ArtistAlbumBrief(id = marker, title = title, trackCount = full.size,
                        coverUri = card?.coverUri, year = card?.year, artistName = card?.artistName)
                }
                browseTrackList(LastPlaybackSession(
                    type = if (album) LastPlaybackType.ALBUM else LastPlaybackType.ARTIST,
                    artistId = if (album) null else "sc:$id", artistName = if (album) null else title,
                    albumId = marker, title = title,
                )) { it.loadCustomTracks(full, "SoundCloud: $title") }
                if (!showList) isTracksListVisible = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message ?: "Не удалось открыть подборку SoundCloud"
            } finally {
                isLoading = false
            }
        }
    }

    private fun registerCatalogTracks(tracks: List<FullTrackInfo>) {
        tracks.forEach { t ->
            runCatching { io.github.audiz.fckcensor.YtmFallback.registerTrack(t.id, t) }
        }
    }

    /**
     * Экран исполнителя Deezer: топ-треки + альбомы, лайк — локальный.
     * showList=false — фоновое восстановление сессии: данные грузим, экран не открываем.
     */
    fun loadDeezerArtist(dzArtistId: Long, artistName: String?, showList: Boolean = true) {
        if (dzArtistId <= 0L || isLoading) return
        val navGen = deezerNavGeneration
        queueScrollRequest = null
        captureTracksBackTarget()
        artistAlbums.clear()
        artistAlbumsArtistId = "dz:$dzArtistId"
        artistAlbumsLoading = true
        openedAlbum = null
        openedDeezerArtist = null
        isLoading = true
        viewModelScope.launch {
            try {
                val top = withContext(DispatcherIO) { DeezerClient.getArtistTopTracks(dzArtistId) }
                // Карточки релизов — все страницы, порядок как в Deezer:
                // сначала альбомы (новые сверху), затем синглы и EP.
                val albums = withContext(DispatcherIO) {
                    DeezerClient.orderAlbumsLikeDeezer(DeezerClient.getArtistAlbumsAll(dzArtistId))
                }
                // Карточка исполнителя — ради обложки (picture_medium): ни топ-треки,
                // ни список альбомов её не отдают. Не критична, при сбое — без обложки.
                val card = withContext(DispatcherIO) {
                    runCatching { DeezerClient.getArtist(dzArtistId) }.getOrNull()
                }
                if (top.isEmpty() && albums.isEmpty() && card == null) {
                    errorMessage = "Не удалось загрузить исполнителя из Deezer. " +
                        "Проверь, что VPN пускает само приложение YamSync (api.deezer.com)."
                    return@launch
                }
                artistAlbumsLoading = false
                // Пользователь успел уйти «назад», пока грузились данные, — не переоткрываем экран
                if (showList && navGen != deezerNavGeneration) return@launch
                artistAlbums.clear()
                artistAlbums.addAll(albums.map { a ->
                    ArtistAlbumBrief(
                        id = -a.id, // отрицательный id = альбом Deezer
                        title = a.title,
                        year = a.releaseDate?.take(4)?.toIntOrNull(),
                        trackCount = a.nbTracks,
                        coverUri = a.coverUrl,
                        artistName = a.artistName ?: artistName,
                    )
                })
                val name = artistName ?: card?.name ?: top.firstOrNull()?.artistName ?: "Deezer"
                openedDeezerArtist = DeezerLikesStore.DzArtist(dzArtistId, name, card?.pictureUrl)
                // Лечим сохранённый ранее лайк без обложки (v1.6.6 и раньше она терялась)
                card?.pictureUrl?.let { DeezerLikesStore.updateArtistPicture(dzArtistId, it) }
                val tracks = top.map { it.toFullTrackInfo() }
                registerCatalogTracks(tracks)
                // Запоминаем координатор ИМЕННО этой страницы артиста: пока
                // пользователь просто смотрит список, страница — превью, а
                // trackListNavigation.active — чужая играющая очередь. Дописывать
                // дискографию надо в страницу артиста, а не в активную очередь
                // (v1.6.9 писала в active: из «Любимого»/поиска список не рос,
                // а играющая очередь засорялась чужими треками).
                var dzDiscographyTarget: TrackListCoordinator? = null
                browseTrackList(
                    LastPlaybackSession(
                        type = LastPlaybackType.ARTIST,
                        artistId = "dz:$dzArtistId",
                        artistName = name,
                        title = "Deezer: $name",
                    )
                ) { coord ->
                    dzDiscographyTarget = coord
                    coord.loadCustomTracks(tracks, "Deezer: $name")
                }
                if (!showList) isTracksListVisible = false
                // Фоновая догрузка ПОЛНОЙ дискографии: сначала пользователь видит
                // топ-треки (быстро), затем список дописывается всеми треками всех
                // альбомов. Только append в хвост — если пользователь запустил трек
                // со страницы, превью стало активной очередью (тот же координатор),
                // и очередь продолжает играть без переинициализации.
                launchSafe {
                    try {
                        DeezerClient.getArtistAllTracks(dzArtistId) { batch ->
                            val target = dzDiscographyTarget
                            // Пользователь ушёл со страницы или открыл ДРУГОГО
                            // исполнителя — чужие партии в новый список не пишем
                            if (target == null || navGen != deezerNavGeneration || openedDeezerArtist?.id != dzArtistId) {
                                return@getArtistAllTracks
                            }
                            val full = batch.map { it.toFullTrackInfo() }
                            registerCatalogTracks(full)
                            target.appendCustomTracks(full)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.e("SearchViewModel", "Не удалось догрузить дискографию Deezer $dzArtistId", e)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось загрузить исполнителя Deezer $dzArtistId", e)
                errorMessage = "Не удалось загрузить исполнителя из Deezer. Проверь подключение."
            } finally {
                artistAlbumsLoading = false
                isLoading = false
            }
        }
    }

    /** Экран альбома Deezer: трек-лист альбома, лайк — локальный. */
    fun loadDeezerAlbumTracks(dzAlbumId: Long, albumTitle: String, showList: Boolean = true) {
        if (dzAlbumId <= 0L || isLoading) return
        val navGen = deezerNavGeneration
        queueScrollRequest = null
        captureTracksBackTarget()
        artistAlbums.clear()
        artistAlbumsArtistId = null
        openedDeezerArtist = null
        isLoading = true
        viewModelScope.launch {
            try {
                val result = withContext(DispatcherIO) { DeezerClient.getAlbum(dzAlbumId) }
                if (result == null) {
                    errorMessage = "Не удалось загрузить альбом из Deezer. Проверь подключение."
                    return@launch
                }
                // Пользователь успел уйти «назад», пока грузился альбом, — не переоткрываем экран
                if (showList && navGen != deezerNavGeneration) return@launch
                val (album, dzTracks) = result
                val title = album.title.ifBlank { albumTitle }
                openedAlbum = ArtistAlbumBrief(
                    id = -dzAlbumId,
                    title = title,
                    year = album.releaseDate?.take(4)?.toIntOrNull(),
                    trackCount = album.nbTracks,
                    coverUri = album.coverUrl,
                    artistName = album.artistName,
                )
                val tracks = dzTracks.map { it.toFullTrackInfo(album.coverUrl) }
                registerCatalogTracks(tracks)
                browseTrackList(
                    LastPlaybackSession(
                        type = LastPlaybackType.ALBUM,
                        albumId = -dzAlbumId,
                        title = "Deezer: $title",
                    )
                ) { it.loadCustomTracks(tracks, "Deezer: $title") }
                if (!showList) isTracksListVisible = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось загрузить альбом Deezer $dzAlbumId", e)
                errorMessage = "Не удалось загрузить альбом из Deezer. Проверь подключение."
            } finally {
                isLoading = false
            }
        }
    }

    /** Проиграть трек Deezer из любимых (одиночный, контекст уже зарегистрирован). */
    fun playDeezerLikedTrack(track: DeezerLikesStore.DzTrack) {
        val full = FullTrackInfo(
            id = "dz:${track.id}",
            title = track.title,
            durationMs = track.durationMs,
            artists = listOf(FullArtistInfo(id = 0, name = track.artist)),
            coverUri = track.coverUrl,
        )
        registerCatalogTracks(listOf(full))
        playTrack(full.id, track.title, track.artist)
    }

    /** Лайк исполнителя Deezer (локальный, без Яндекса). */
    fun isDeezerArtistLiked(id: Long): Boolean = DeezerLikesStore.artists.any { it.id == id }

    fun toggleDeezerArtistLike() {
        val artist = openedDeezerArtist ?: return
        DeezerLikesStore.toggleArtist(artist)
    }

    // ---- Каталог YouTube Music (исполнители/альбомы/треки + локальные лайки) ----

    /** Открытый сейчас исполнитель YouTube Music (для сердечка лайка в шапке). */
    var openedYtmArtist by mutableStateOf<YtmLikesStore.YtArtist?>(null)
        private set

    /**
     * Экран исполнителя YouTube Music: треки со страницы канала, лайк —
     * локальный (YtmLikesStore), воспроизведение — напрямую с YouTube Music.
     * showList=false — фоновое восстановление сессии.
     */
    fun loadYtmArtist(browseId: String, artistName: String?, showList: Boolean = true) {
        if (browseId.isBlank() || isLoading) return
        val navGen = deezerNavGeneration
        queueScrollRequest = null
        captureTracksBackTarget()
        artistAlbums.clear()
        artistAlbumsArtistId = "ytm:$browseId"
        artistAlbumsLoading = false
        openedAlbum = null
        openedDeezerArtist = null
        openedYtmArtist = null
        isLoading = true
        viewModelScope.launch {
            try {
                val tracks = withContext(DispatcherIO) {
                    io.github.audiz.fckcensor.YtmCatalog.getArtistTracks(browseId)
                }
                val card = withContext(DispatcherIO) {
                    runCatching { io.github.audiz.fckcensor.YtmCatalog.getArtist(browseId) }.getOrNull()
                }
                if (tracks.isEmpty() && card == null) {
                    val reason = io.github.audiz.fckcensor.YtmCatalog.lastError
                    errorMessage = "Не удалось загрузить исполнителя из YouTube Music" +
                        (reason?.let { ": $it" }
                            ?: ". Проверь, что VPN пускает само приложение YamSync.")
                    return@launch
                }
                if (showList && navGen != deezerNavGeneration) return@launch
                val name = artistName ?: card?.name ?: tracks.firstOrNull()?.artistName ?: "YouTube Music"
                openedYtmArtist = YtmLikesStore.YtArtist(browseId, name, card?.pictureUrl)
                artistAlbums.addAll(card?.releases.orEmpty().map { release ->
                    val album = release.albumInfo()
                    ArtistAlbumBrief(id = album.id, title = album.title, coverUri = album.coverUri,
                        artistName = name, year = album.year)
                })
                card?.pictureUrl?.let { YtmLikesStore.updateArtistPicture(browseId, it) }
                val full = tracks.map { it.toFullTrackInfo() }
                registerCatalogTracks(full)
                browseTrackList(
                    LastPlaybackSession(
                        type = LastPlaybackType.ARTIST,
                        artistId = "ytm:$browseId",
                        artistName = name,
                        title = "YouTube Music: $name",
                    )
                ) { coord -> coord.loadCustomTracks(full, "YouTube Music: $name") }
                if (!showList) isTracksListVisible = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось загрузить исполнителя YouTube Music $browseId", e)
                errorMessage = "Не удалось загрузить исполнителя из YouTube Music. Проверь подключение."
            } finally {
                isLoading = false
            }
        }
    }

    /** Альбом YouTube Music: треки по browseId (маркер восстанавливается из реестра). */
    internal fun openRelease(release: io.github.audiz.models.NewReleaseAlbum, origin: TracksListOrigin) {
        val browseId = release.externalBrowseId
        if (browseId != null) {
            if (SearchSource.YOUTUBE_MUSIC in MusicServices.current) loadYtmAlbumTracks(browseId, release.title)
        } else if (SearchSource.YANDEX in MusicServices.current) {
            loadAlbumTracks(release.id, release.title, origin = origin)
        }
    }

    fun loadYtmAlbumTracks(browseId: String, albumTitle: String, showList: Boolean = true) {
        if (browseId.isBlank() || isLoading) return
        val navGen = deezerNavGeneration
        queueScrollRequest = null
        captureTracksBackTarget()
        artistAlbums.clear()
        artistAlbumsArtistId = null
        openedDeezerArtist = null
        openedYtmArtist = null
        isLoading = true
        viewModelScope.launch {
            try {
                val tracks = withContext(DispatcherIO) {
                    io.github.audiz.fckcensor.YtmCatalog.getAlbumTracks(browseId)
                }
                val card = withContext(DispatcherIO) {
                    runCatching { io.github.audiz.fckcensor.YtmCatalog.getAlbum(browseId) }.getOrNull()
                }
                if (tracks.isEmpty() && card == null) {
                    errorMessage = "Не удалось загрузить альбом из YouTube Music. Проверь подключение."
                    return@launch
                }
                if (showList && navGen != deezerNavGeneration) return@launch
                val title = card?.title?.takeIf { it.isNotBlank() } ?: albumTitle
                openedAlbum = ArtistAlbumBrief(
                    id = YtmLikesStore.registerMarker(browseId),
                    title = title,
                    trackCount = tracks.size,
                    coverUri = card?.coverUrl,
                    artistName = card?.artistName,
                )
                val full = tracks.map { it.toFullTrackInfo() }
                registerCatalogTracks(full)
                browseTrackList(
                    LastPlaybackSession(
                        type = LastPlaybackType.ALBUM,
                        albumId = YtmLikesStore.registerMarker(browseId),
                        title = "YouTube Music: $title",
                    )
                ) { it.loadCustomTracks(full, "YouTube Music: $title") }
                if (!showList) isTracksListVisible = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("SearchViewModel", "Не удалось загрузить альбом YouTube Music $browseId", e)
                errorMessage = "Не удалось загрузить альбом из YouTube Music. Проверь подключение."
            } finally {
                isLoading = false
            }
        }
    }

    /** Проиграть трек YouTube Music из любимых (контекст регистрируется сразу). */
    fun playYtmLikedTrack(track: YtmLikesStore.YtTrack) {
        val full = FullTrackInfo(
            id = "${io.github.audiz.fckcensor.YtmCatalog.TRACK_ID_PREFIX}${track.videoId}",
            title = track.title,
            durationMs = track.durationMs,
            artists = listOf(FullArtistInfo(id = 0, name = track.artist)),
            coverUri = track.coverUrl,
        )
        registerCatalogTracks(listOf(full))
        playTrack(full.id, track.title, track.artist)
    }

    /** Лайк исполнителя YouTube Music (локальный, без Яндекса). */
    fun isYtmArtistLiked(browseId: String): Boolean = YtmLikesStore.isArtistLiked(browseId)

    fun toggleYtmArtistLike() {
        val artist = openedYtmArtist ?: return
        YtmLikesStore.toggleArtist(artist)
    }

    fun loadChart(
        chart: io.github.audiz.models.ChartCollection,
        origin: TracksListOrigin? = null,
        restoreTrackId: String? = null
    ) = browseOrRestore(
        LastPlaybackSession(type = LastPlaybackType.YANDEX_CHART, chartId = chart.chartId, title = chart.title),
        restoreTrackId
    ) { it.loadChart(chart.chartId, chart.title, preloadedChart = chart, origin = origin, restoreTrackId = restoreTrackId) }

    fun loadPlaylistTracks(
        uid: Long,
        kind: Long,
        playlistTitle: String? = null,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null
    ) = browseOrRestore(
        LastPlaybackSession(type = LastPlaybackType.YANDEX_USER_PLAYLIST, uid = uid, kind = kind, title = playlistTitle), restoreTrackId
    ) { it.loadPlaylistTracks(uid, kind, playlistTitle, restoreTrackId, origin) }

    fun loadPlaylistByUuid(
        uuid: String,
        playlistTitle: String? = null,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null
    ) = browseOrRestore(
        LastPlaybackSession(type = LastPlaybackType.YANDEX_UUID, uuid = uuid, title = playlistTitle), restoreTrackId
    ) { it.loadPlaylistByUuid(uuid, playlistTitle, restoreTrackId, origin) }

    fun loadLikesPlaylist(restoreTrackId: String? = null) = browseOrRestore(
        LastPlaybackSession(type = LastPlaybackType.YANDEX_LIKES, title = "Мне нравится"), restoreTrackId
    ) {
        // Чужой ряд «Альбомы исполнителя» на экране «Мне нравится» не нужен
        artistAlbums.clear()
        artistAlbumsArtistId = null
        artistAlbumsLoading = false
        it.loadLikesPlaylist(restoreTrackId)
        // Подгружаем любимых исполнителей/альбомы для вкладок экрана «Мне нравится»
        loadFavoritesTabs()
        // Контексты каталоговых лайков — чтобы трек играл по тапу без предварительного поиска
        registerCatalogTracks(catalogLikedFullTracks)
    }

    fun loadHistory(restoreTrackId: String? = null) = browseOrRestore(
        LastPlaybackSession(type = LastPlaybackType.YANDEX_HISTORY, title = "История прослушиваний"), restoreTrackId
    ) { it.loadHistory(restoreTrackId) }

    var latestHistoryCoverUri by mutableStateOf<String?>(null)
        private set

    fun refreshLatestHistoryCover() {
        launchSafe {
            recentPlaybackHistory.awaitLoaded()
            val localCover = recentPlaybackHistory.latestCoverUri(onlyMeaningfulListens = true)
            if (!localCover.isNullOrBlank()) {
                latestHistoryCoverUri = localCover
            }
            if (currentAccessToken.isBlank()) return@launchSafe
            val cover = withContext(DispatcherIO) {
                try {
                    repository.getLatestHistoryCoverUri()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            if (!cover.isNullOrBlank() && latestHistoryCoverUri.isNullOrBlank()) {
                latestHistoryCoverUri = cover
            }
        }
    }

    fun loadPersonalPlaylists() {
        playlistManager.loadPersonalPlaylists()
    }

    fun loadEditorialShowcase(forceRefresh: Boolean = false) {
        playlistManager.loadEditorialShowcase(forceRefresh = forceRefresh)
    }

    fun loadUserPlaylists() {
        playlistManager.loadUserPlaylists()
    }

    fun loadLocalPlaylistsFromDisk() {
        playlistManager.loadLocalPlaylistsFromDisk()
    }

    fun createLocalPlaylist(title: String, description: String = ""): LocalPlaylist {
        return playlistManager.createLocalPlaylist(title, description)
    }

    fun renameLocalPlaylist(playlistId: String, newTitle: String) {
        playlistManager.renameLocalPlaylist(playlistId, newTitle)
    }

    fun deleteLocalPlaylist(playlistId: String, deleteDownloadedTracks: Boolean = false) {
        playlistManager.deleteLocalPlaylist(playlistId, deleteDownloadedTracks)
    }

    fun applyLocalPlaylistRemoval(
        playlistId: String,
        deletePlaylist: Boolean,
        deleteDownloadedTracks: Boolean
    ) {
        playlistManager.applyLocalPlaylistRemoval(playlistId, deletePlaylist, deleteDownloadedTracks)
    }

    /**
     * 🎵 Добавить трек в локальный плейлист.
     * ⚡ Если трек еще не скачан на диск — автоматически скачивает его!
     */
    fun addTrackToLocalPlaylist(playlistId: String, track: FullTrackInfo, onComplete: ((Boolean) -> Unit)? = null) {
        playlistManager.addTrackToLocalPlaylist(playlistId, track, onComplete)
    }

    fun addTrackToYandexPlaylist(playlist: PlaylistInfo, track: FullTrackInfo, onComplete: ((Boolean) -> Unit)? = null) {
        playlistManager.addTrackToYandexPlaylist(playlist, track, onComplete)
    }

    fun removeTrackFromYandexPlaylist(
        playlist: PlaylistInfo,
        track: FullTrackInfo,
        onComplete: ((Boolean) -> Unit)? = null
    ): Job? =
        playlistManager.removeTrackFromYandexPlaylist(
            playlist = playlist,
            track = track,
            onTrackRemoved = { cleanTrackId ->
                if (currentOpenUserPlaylist?.kind == playlist.kind) {
                    trackListCoordinator.removeTrack(cleanTrackId)
                    trackListCoordinator.removeTrack(track.id)
                }
            },
            onComplete = onComplete
        )

    suspend fun loadYandexPlaylistDetails(playlist: PlaylistInfo): io.github.audiz.models.YandexPlaylistDetails? {
        return playlistManager.loadYandexPlaylistDetails(playlist)
    }

    fun isTrackInLocalPlaylist(playlist: LocalPlaylist, track: FullTrackInfo): Boolean {
        return playlistManager.isTrackInLocalPlaylist(playlist, track)
    }

    fun isTrackInAnyPlaylist(track: FullTrackInfo): Boolean {
        return playlistManager.isTrackInAnyPlaylist(track)
    }

    fun getTrackPlaylistsCount(track: FullTrackInfo): Int {
        return playlistManager.getTrackPlaylistsCount(track)
    }

    fun removeTrackFromLocalPlaylist(playlistId: String, track: FullTrackInfo) {
        playlistManager.removeTrackFromLocalPlaylist(
            playlistId = playlistId,
            track = track,
            onTrackRemoved = { cleanPath ->
                val playlist = localPlaylists.firstOrNull { it.id == playlistId }
                if (isDownloadedTracksScreen && currentScreenTitle == playlist?.title) {
                    trackListCoordinator.removeTrackFromLoaded { it.realId == cleanPath || it.id == track.id }
                }
            }
        )
    }

    fun createYandexPlaylist(title: String, onComplete: ((PlaylistInfo?) -> Unit)? = null) {
        playlistManager.createYandexPlaylist(title, onComplete)
    }

    fun renameYandexPlaylist(playlist: PlaylistInfo, newTitle: String, onComplete: ((Boolean) -> Unit)? = null) {
        val oldTitle = playlist.title
        val cleanTitle = newTitle.trim().ifBlank { oldTitle }
        playlistManager.renameYandexPlaylist(playlist, newTitle) { success ->
            if (success) {
                if (currentOpenUserPlaylist?.kind == playlist.kind) {
                    val isOffline = currentScreenTitle.contains("[Офлайн-кеш]")
                    currentScreenTitle = if (isOffline) "$cleanTitle [Офлайн-кеш]" else cleanTitle
                }
            }
            onComplete?.invoke(success)
        }
    }

    fun removeTrackFromLocalPlaylist(playlistId: String, trackPathOrId: String) {
        playlistManager.removeTrackFromLocalPlaylist(
            playlistId = playlistId,
            trackPathOrId = trackPathOrId,
            onTrackRemoved = { cleanPath ->
                val playlist = localPlaylists.firstOrNull { it.id == playlistId }
                if (isDownloadedTracksScreen && currentScreenTitle == playlist?.title) {
                    trackListCoordinator.removeTrackFromLoaded { it.realId == cleanPath || it.id == trackPathOrId }
                }
            }
        )
    }

    /**
     * 📂 Открыть локальный плейлист для просмотра; явный запуск задаётся через autoPlayFirst.
     */
    fun openLocalPlaylist(
        playlist: LocalPlaylist,
        restoreTrackId: String? = null,
        autoPlayFirst: Boolean = false
    ) {
        if (!autoPlayFirst && restoreTrackId == null) {
            browseTrackList(
                LastPlaybackSession(type = LastPlaybackType.LOCAL_PLAYLIST, id = playlist.id, title = playlist.title)
            ) { it.openLocalPlaylist(playlist, previewOnly = true) }
        } else {
            playbackListForNavigation().openLocalPlaylist(playlist, restoreTrackId, autoPlayFirst)
        }
    }

    val activePlaylistDownloadProgress: PlaylistDownloadProgress?
        get() = playlistManager.activeDownloadProgress

    val lastPlaylistDownloadReport: PlaylistDownloadReport?
        get() = playlistManager.lastDownloadReport

    fun dismissPlaylistDownloadReport() {
        playlistManager.dismissDownloadReport()
    }

    val currentTrackListSourceKey: String?
        get() = trackListCoordinator.currentCacheKey

    fun downloadYandexPlaylistToLocal(playlist: PlaylistInfo) {
        playlistManager.downloadYandexPlaylistToLocal(playlist)
    }

    fun downloadCurrentTrackListToLocal() {
        val active = trackListCoordinator
        if (active.isDownloadedTracksScreen) return
        val cleanTitle = active.currentScreenTitle.removeSuffix(" [Офлайн-кеш]").trim().ifBlank { "Мой плейлист" }
        val sourceKey = active.currentCacheKey ?: cleanTitle
        playlistManager.downloadTrackListToLocal(
            title = cleanTitle,
            trackIds = active.allTrackIds.toList(),
            knownTracks = active.loadedTracks.toList(),
            description = active.viewedUserPlaylist?.description ?: "",
            sourceKey = sourceKey
        )
    }

    fun downloadSelectedTracksToLocal(selectedTracks: List<FullTrackInfo>) {
        val active = trackListCoordinator
        if (active.isDownloadedTracksScreen || selectedTracks.isEmpty()) return
        val cleanTitle = active.currentScreenTitle.removeSuffix(" [Офлайн-кеш]").trim().ifBlank { "Мой плейлист" }
        val sourceKey = active.currentCacheKey ?: cleanTitle
        playlistManager.downloadTrackListToLocal(
            title = cleanTitle,
            trackIds = selectedTracks.map { it.id },
            knownTracks = selectedTracks,
            selectionOnly = true,
            description = active.viewedUserPlaylist?.description ?: "",
            sourceKey = sourceKey,
        )
    }

    fun cancelPlaylistDownload() {
        playlistManager.cancelPlaylistDownload()
    }

    fun exportLocalPlaylist(playlistId: String): String {
        return playlistManager.exportLocalPlaylist(playlistId)
    }

    fun addCustomSource(path: String, customName: String? = null): CustomMediaSource? {
        return localMediaManager.addSource(path, customName)
    }

    fun removeCustomSource(id: String) {
        localMediaManager.removeSource(id)
    }

    fun openCustomSource(source: CustomMediaSource, restoreTrackId: String? = null) {
        if (restoreTrackId == null) {
            browseTrackList(LastPlaybackSession(
                type = LastPlaybackType.CUSTOM_SOURCE, sourceId = source.id, path = source.path, title = source.name
            )) { it.openCustomSource(source, previewOnly = true) }
        } else {
            playbackListForNavigation().openCustomSource(source, restoreTrackId)
        }
    }

    fun browseFolder(folderPath: String, rootPath: String? = null): FolderListing {
        return trackListCoordinator.browseFolder(folderPath, rootPath)
    }

    fun playFolder(
        folderPath: String,
        folderName: String,
        source: CustomMediaSource? = null,
        isRecursive: Boolean = true
    ) = playbackListForNavigation().playFolder(folderPath, folderName, source, isRecursive)

    /**
     * 📁 Просмотреть треки папки или восстановить её сессию по restoreTrackId.
     */
    fun openFolderPlaylist(
        folderPath: String,
        folderName: String,
        source: CustomMediaSource? = null,
        restoreTrackId: String? = null,
        isRecursive: Boolean = true,
        origin: TracksListOrigin = if (source != null) TracksListOrigin.FOLDER_BROWSER else TracksListOrigin.HOME
    ) {
        if (restoreTrackId == null) {
            browseTrackList(
                LastPlaybackSession(
                    type = LastPlaybackType.CUSTOM_FOLDER,
                    sourceId = source?.id,
                    path = folderPath,
                    title = folderName,
                    isRecursive = isRecursive
                )
            ) { it.openFolderPlaylist(folderPath, folderName, source, isRecursive = isRecursive, previewOnly = true, origin = origin) }
        } else {
            playbackListForNavigation().openFolderPlaylist(folderPath, folderName, source, restoreTrackId, isRecursive, origin = origin)
        }
    }

    /**
     * 🎵 Воспроизвести отдельный локальный трек и сформировать очередь из треков папки
     */
    fun playSingleLocalTrack(
        track: FullTrackInfo,
        folderTracks: List<FullTrackInfo> = listOf(track),
        folderName: String? = null,
        folderPath: String? = null,
        source: CustomMediaSource? = null
    ) = playbackListForNavigation().playSingleLocalTrack(track, folderTracks, folderName, folderPath, source)

    fun loadNextPage() = trackListCoordinator.loadNextPage()

    fun loadAllRemainingPages() = trackListCoordinator.loadAllRemainingPages()

    internal var cloudDownload by mutableStateOf<FullTrackInfo?>(null)
        private set

    fun downloadTrack(track: FullTrackInfo) {
        val id = SoundCloud.selected(track.id)
        val row = id?.let { SoundCloud.row("sc:$it") }
        if (row?.original == true && row.exportFormat != null &&
            SoundCloud.client?.hasSession() == true && !isTrackDownloaded(track)) {
            cloudDownload = track
        } else saveTrack(track, CloudSave.AUTO)
    }

    internal fun chooseCloudDownload(mode: CloudSave?) {
        val track = cloudDownload ?: return
        cloudDownload = null
        if (mode != null) saveTrack(track, mode)
    }

    private fun saveTrack(track: FullTrackInfo, mode: CloudSave) = downloadManager.downloadTrack(
        track.id, track.title, track.artists.joinToString { it.name }, track.albums.firstOrNull()?.title,
        track.albums.firstOrNull()?.year?.toString(), track.coverUri, track.version, track.durationMs, mode,
    )

    val isAlbumDownloading: Boolean get() = downloadManager.isTrackDownloading && downloadManager.albumDownloadTotal > 0

    private var deezerAlbumDownloadPreparing = false

    fun downloadOpenedDeezerAlbum() {
        val opened = openedAlbum?.takeIf { it.id < 0L } ?: return
        if (deezerAlbumDownloadPreparing || downloadManager.isTrackDownloading) return
        deezerAlbumDownloadPreparing = true
        launchSafe {
            try {
                infoMessage = "Проверяю полный трек-лист альбома…"
                // Не используем усечённый/устаревший loadedTracks: получаем все
                // страницы tracks.next именно для операции скачивания.
                val result = withContext(DispatcherIO) { DeezerClient.getAlbum(-opened.id) }
                if (result == null) {
                    errorMessage = "Не удалось получить полный трек-лист Deezer. Скачивание не начато."
                    return@launchSafe
                }
                val (freshAlbum, dzTracks) = result
                val tracks = dzTracks.map { it.toFullTrackInfo(freshAlbum.coverUrl) }
                if (tracks.isEmpty()) {
                    errorMessage = "Deezer не вернул доступные треки альбома"
                    return@launchSafe
                }
                registerCatalogTracks(tracks)
                playbackManager.releasePreloadedAudioForHeavyDownload()
                downloadManager.downloadAlbum(
                    tracks = tracks,
                    albumTitle = freshAlbum.title.ifBlank { opened.title },
                    year = freshAlbum.releaseDate?.take(4) ?: opened.year?.toString(),
                    coverUri = freshAlbum.coverUrl ?: opened.coverUri,
                )
            } finally {
                infoMessage = null
                deezerAlbumDownloadPreparing = false
            }
        }
    }

    fun saveTrackToCustomFolder(
        track: FullTrackInfo,
        targetDirectory: String,
        customFileName: String? = null,
        onComplete: ((String?) -> Unit)? = null
    ) = downloadManager.saveTrackToCustomFolder(track, targetDirectory, customFileName, onComplete)

    fun saveTrackToFilePath(
        track: FullTrackInfo,
        targetFilePath: String,
        onComplete: ((String?) -> Unit)? = null
    ) = downloadManager.saveTrackToFilePath(track, targetFilePath, onComplete)

    fun deleteTrack(trackId: String, trackTitle: String, artistName: String) {
        val cleanId = trackId.removePrefix("local:")
        val foundTrack = loadedTracks.firstOrNull {
            it.id == trackId || it.realId == trackId ||
            it.id.removePrefix("local:") == cleanId ||
            it.realId?.removePrefix("local:") == cleanId
        }
        val effectiveTrackId: String = when {
            isLocalTrackId(trackId) -> trackId
            !foundTrack?.realId.isNullOrBlank() -> foundTrack!!.realId!!
            foundTrack != null && isLocalTrackId(foundTrack.id) -> foundTrack.id
            else -> trackId
        }
        val playingPath = currentPlayingFilePath?.removePrefix("local:")
        val isCurrentlyPlayingThis = (playerTrackId == trackId || playerTrackId?.removePrefix("local:") == cleanId || playingPath == cleanId)
        val finalTrackId = if (isCurrentlyPlayingThis && playingPath != null && !isLocalTrackId(effectiveTrackId)) {
            playingPath
        } else {
            effectiveTrackId
        }
        val effectiveTitle = trackTitle.ifBlank { foundTrack?.title ?: "" }
        val effectiveArtist = artistName.ifBlank { foundTrack?.artists?.joinToString { it.name } ?: "" }
        downloadManager.deleteTrack(finalTrackId, effectiveTitle, effectiveArtist)
    }

    fun clearPlaylistsCache() = downloadManager.clearPlaylistsCache()

    fun clearAllDownloadedMusic() = downloadManager.clearAllDownloadedMusic()

    fun sanitizeKeepSpaces(input: String): String = downloadManager.sanitizeKeepSpaces(input)

    /**
     * Проверка по индексу новых и старых загрузок
     */
    fun isTrackDownloaded(track: FullTrackInfo) = downloadManager.isTrackDownloaded(
        track.artists.joinToString { it.name }, track.title, track.id, track.version,
    )



    fun closeArtistTracks() {
        queueScrollRequest = null
        deezerNavGeneration++ // отменяет переоткрытие экрана из летящих Deezer-загрузок
        val wasPreview = trackListNavigation.isPreview
        closeTrackListPreview()
        isTracksListVisible = false
        if (!wasPreview) {
            isDownloadedTracksScreen = false
            tracksListOrigin = TracksListOrigin.HOME
            resetBrowsedFolder()
        }
    }

    fun toggleQueueView() {
        queueScrollRequest = null
        val wasPreview = trackListNavigation.isPreview
        closeTrackListPreview()
        if (wasPreview) isTracksListVisible = false
        trackListCoordinator.toggleQueueView(
            isWaveMode = isWaveMode,
            waveTracks = waveTracks,
            waveTitle = currentWaveDisplay?.compactTitle ?: waveManager.currentWaveTitle,
            isTracksListVisible = isTracksListVisible,
            setTracksListVisible = { isTracksListVisible = it }
        )
        if (isTracksListVisible) requestScrollToPlayingTrack()
    }

    fun openQueueView(origin: TracksListOrigin = TracksListOrigin.HOME) {
        queueScrollRequest = null
        closeTrackListPreview()
        trackListCoordinator.openQueueView(
            origin = origin,
            isWaveMode = isWaveMode,
            waveTracks = waveTracks,
            waveTitle = currentWaveDisplay?.compactTitle ?: waveManager.currentWaveTitle
        )
        if (isTracksListVisible) requestScrollToPlayingTrack()
    }

    fun playTrack(
        trackId: String,
        trackTitle: String,
        artistName: String,
        albumId: Long? = null,
        isManualSelection: Boolean = true,
        isWave: Boolean = false,
        source: TrackPlaySource = TrackPlaySource.PLAY,
        coverUriOverride: String? = null,
    ) {
        val cleanId = trackId.removePrefix("local:")
        val candidateCover = coverUriOverride ?: loadedTracks.firstOrNull {
            it.id == trackId || it.realId == trackId ||
            it.id.removePrefix("local:") == cleanId ||
            it.realId?.removePrefix("local:") == cleanId
        }?.coverUri
            ?: searchResult?.items?.firstOrNull {
                it.track?.id == trackId || it.track?.id?.removePrefix("local:") == cleanId
            }?.track?.coverUri
            ?: waveManager.currentWaveTrack?.takeIf {
                it.id == trackId || it.id.removePrefix("local:") == cleanId
            }?.coverUri
        val targetCoverUri = candidateCover?.takeIf { it.isNotBlank() } ?: catalogLikeCover(trackId)

        if (!isWave) {
            waveManager.resetWaveMode()
            playbackSessionManager.updateLastTrack(
                trackId = trackId,
                trackTitle = trackTitle,
                artistName = artistName,
                coverUri = targetCoverUri
            )
        }

        playbackManager.playTrack(
            targetTrackId = trackId,
            targetTrackTitle = trackTitle,
            targetArtistName = artistName,
            targetAlbumId = albumId,
            targetCoverUri = targetCoverUri,
            isManualSelection = isManualSelection,
            isWave = isWave,
            source = source
        )
    }

    /** Запуск трека вне списка: передаём плееру полные метаданные (обложка, длительность). */
    fun playStandaloneTrack(track: FullTrackInfo) {
        playbackManager.standaloneTrack = track
        playTrack(
            trackId = track.id,
            trackTitle = track.title,
            artistName = track.artists.joinToString(", ") { it.name },
            albumId = track.albums.firstOrNull()?.id,
            coverUriOverride = track.coverUri,
        )
    }

    /**
     * Мгновенно запускает выбранный трек с главной, оставаясь на главной,
     * и параллельно загружает источник в активную очередь воспроизведения без открытия экрана списка.
     */
    fun playHomeFreshTrack(
        track: FullTrackInfo, source: io.github.audiz.ui.HomeFreshSource?, tracks: List<FullTrackInfo>,
    ) {
        closeTrackListPreview()
        val active = trackListNavigation.active
        if (source == null) {
            registerCatalogTracks(tracks)
            active.loadCustomTracks(tracks, "Свежие треки", openScreen = false)
            playStandaloneTrack(track)
            return
        }
        val chart = source.chartId?.let { id -> editorialCharts.firstOrNull { it.chartId == id } }
        val expectedCacheKey = if (chart != null) {
            "chart_${chart.chartId.ifBlank { "russia" }}"
        } else {
            when {
                source.kind > 0L && source.uid > 0L -> "playlist_${source.uid}_${source.kind}"
                !source.uuid.isNullOrBlank() -> "playlist_${source.uuid}"
                else -> "playlist_${source.title}"
            }
        }
        val alreadyActiveSource = !active.isDownloadedTracksScreen &&
            active.currentCacheKey == expectedCacheKey &&
            active.loadedTracks.isNotEmpty() &&
            playbackSessionManager.currentSession?.type != LastPlaybackType.WAVE
        if (!alreadyActiveSource) {
            if (chart != null) {
                active.loadChart(
                    chartId = chart.chartId,
                    chartTitle = chart.title,
                    preloadedChart = chart,
                    origin = TracksListOrigin.HOME,
                    openScreen = false,
                    onTracksLoaded = { playbackManager.refreshUpNextPreload() },
                )
            } else {
                val playlist = userPlaylists.firstOrNull {
                    (source.kind > 0L && it.kind == source.kind && it.uid == source.uid) ||
                        (!source.uuid.isNullOrBlank() && it.playlistUuid == source.uuid)
                } ?: source.toPlaylistInfo()
                active.loadPlaylist(
                    playlist = playlist,
                    origin = TracksListOrigin.HOME,
                    openScreen = false,
                    onTracksLoaded = { playbackManager.refreshUpNextPreload() },
                )
            }
        }
        playStandaloneTrack(track)
    }

    fun playStatisticsTrackList(tracks: List<FullTrackInfo>, startTrack: FullTrackInfo? = null) {
        val playable = tracks.filter { isLocalTrackId(it.id) || waveCatalog.available(it) }
        val first = startTrack?.takeIf { it in playable } ?: if (startTrack == null) playable.firstOrNull() else null
        if (first == null) {
            showMessage("Источник трека недоступен")
            return
        }
        closeTrackListPreview()
        registerCatalogTracks(playable)
        trackListNavigation.active.loadCustomTracks(playable, "Статистика прослушиваний", openScreen = false)
        playStandaloneTrack(first)
    }

    fun playTrackByExternalId(trackId: String) =
        playbackListForNavigation().playTrackByExternalId(trackId)

    fun playTrackForceLQ(
        trackId: String,
        trackTitle: String,
        artistName: String,
        source: TrackPlaySource = TrackPlaySource.PLAY
    ) {
        playbackManager.playTrackForceLQ(
            targetTrackId = trackId,
            targetTrackTitle = trackTitle,
            targetArtistName = artistName,
            source = source
        )
    }

    fun togglePlayPause() = playbackManager.togglePlayPause()

    fun stopPlayback() = playbackManager.stopPlayback()

    fun seekPlayer(positionMs: Long) = playbackManager.seekTo(positionMs)

    val upNextState get() = playbackManager.upNextQueue.state
    val upNextContinuationTitle get() = if (isWaveMode) {
        currentWaveDisplay?.compactTitle?.takeIf { it.isNotBlank() } ?: "Моя Волна"
    } else {
        trackListNavigation.active.currentScreenTitle
    }

    fun addToUpNext(track: FullTrackInfo, first: Boolean = false) {
        playbackManager.addToUpNext(track, first)
        showMessage(if (first) "Трек будет играть следующим" else "Трек добавлен в очередь «Далее»")
    }

    fun removeFromUpNext(key: Long) {
        playbackManager.upNextQueue.remove(key)
        playbackManager.refreshUpNextPreload()
    }

    fun moveUpNext(key: Long, offset: Int) {
        playbackManager.upNextQueue.move(key, offset)
        playbackManager.refreshUpNextPreload()
    }

    fun moveUpNextTo(fromIndex: Int, toIndex: Int, refreshPreload: Boolean = true) {
        playbackManager.upNextQueue.moveTo(fromIndex, toIndex)
        if (refreshPreload) {
            playbackManager.refreshUpNextPreload()
        }
    }

    fun finishUpNextReorder() {
        playbackManager.refreshUpNextPreload()
    }

    fun clearUpNext() {
        playbackManager.upNextQueue.clearPending()
        playbackManager.refreshUpNextPreload()
    }

    fun playNextTrack(currentId: String? = playerTrackId, source: TrackPlaySource = TrackPlaySource.NEXT) {
        try {
            playbackManager.playNextTrack(currentId, source)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            AppLogger.e("SearchViewModel", "Ошибка playNextTrack: ${t.message}")
        }
    }

    fun playPrevTrack(currentId: String? = playerTrackId, source: TrackPlaySource = TrackPlaySource.PREV) {
        try {
            playbackManager.playPrevTrack(currentId, source)
        } catch (t: Throwable) {
            AppLogger.e("SearchViewModel", "Ошибка playPrevTrack: ${t.message}")
        }
    }

    val trackDetailsCoordinator: io.github.audiz.player.TrackDetailsCoordinator by lazy {
        io.github.audiz.player.TrackDetailsCoordinator(
            repository = repository,
            downloadManager = downloadManager,
            getActiveTrack = ::playerActionTrack,
            isTranslationEnabled = { isLyricsTranslationEnabled },
            getEditorialCharts = { editorialCharts },
            getLocalPlaylists = { localPlaylists },
            isTrackInLocalPlaylist = ::isTrackInLocalPlaylist,
            getUserPlaylists = { userPlaylists },
            getUserPlaylistsTrackIds = { userPlaylistsTrackIds },
        )
    }

    var tasteStatistics by mutableStateOf<io.github.audiz.wave.TasteStatisticsSnapshot?>(null)
        private set
    var isTasteStatisticsLoading by mutableStateOf(false)
        private set
    var isTasteExporting by mutableStateOf(false)
        private set
    var tasteExportPath by mutableStateOf<String?>(null)
        private set
    var tasteExportMessage by mutableStateOf<String?>(null)
        private set

    private suspend fun <T> collectTasteStatistics(
        basePath: String,
        use: (io.github.audiz.wave.TasteStatisticsSnapshot, Map<String, Map<String, Float>>,
            List<io.github.audiz.player.TrackPlayStatEntry>) -> T,
    ): T {
        val likedEntries = waveLikes()
        trackPlayStatsStore.awaitLoaded()
        artistSimilarityStore.awaitLoaded()
        return withContext(DispatcherIO) {
            val lines = if (basePath.isBlank()) emptyList() else {
                readTextFile(io.github.audiz.wave.OurWaveTraceLogger.storagePath(basePath))
                    ?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toList().orEmpty()
            }
            val edges = artistSimilarityStore.exportEdges()
            val stats = trackPlayStatsStore.exportEntries()
            val snapshot = io.github.audiz.wave.TasteStatisticsBuilder.build(
                likes = likedEntries, trackStats = stats, graphEdges = edges,
                traceLines = lines, nowMs = currentTimeMillis(),
            )
            use(snapshot, edges, stats)
        }
    }

    fun refreshTasteStatistics() {
        if (isTasteStatisticsLoading) return
        isTasteStatisticsLoading = true
        viewModelScope.launch {
            try {
                val snapshot = collectTasteStatistics(settingsManager.musicStoragePath.trim()) { snapshot, _, _ -> snapshot }
                tasteStatistics = snapshot
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w("SearchViewModel", "Не удалось собрать статистику вкуса: ${e.message}")
            } finally {
                isTasteStatisticsLoading = false
            }
        }
    }

    fun exportWaveDiagnostics() {
        if (isTasteExporting) return
        val basePath = settingsManager.musicStoragePath.trim()
        if (basePath.isBlank()) {
            tasteExportMessage = "Не задана папка хранения музыки"
            return
        }
        isTasteExporting = true
        tasteExportMessage = null
        viewModelScope.launch {
            try {
                val exportPath = "${basePath.trimEnd('/', '\\')}/ourwave_profile_export.json"
                val (snapshot, bytesCount, written) = collectTasteStatistics(basePath) { snap, edges, stats ->
                    val json = io.github.audiz.wave.TasteStatisticsBuilder.buildExportJson(
                        snapshot = snap,
                        graphEdges = edges,
                        trackStats = stats,
                        exportedAtMs = currentTimeMillis(),
                    )
                    val ok = writeTextFileAtomic(exportPath, json)
                    Triple(snap, json.encodeToByteArray().size, ok)
                }
                tasteStatistics = snapshot
                if (written) {
                    tasteExportPath = exportPath
                    val kb = (bytesCount / 1024).coerceAtLeast(1)
                    tasteExportMessage = "Сохранено ($kb КБ): $exportPath"
                } else {
                    tasteExportMessage = "Не удалось записать файл $exportPath"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                tasteExportMessage = "Ошибка экспорта: ${e.message}"
            } finally {
                isTasteExporting = false
            }
        }
    }

    val aiWaveSettings: io.github.audiz.ai.AiWaveSettings get() = settingsManager.aiWaveSettings
    val isAiWaveReady: Boolean get() = settingsManager.aiWaveSettings.isReady
    val hasAiCloudStt: Boolean get() = isAiWaveReady && aiSpeechToTextClient.hasSupportedProvider(settingsManager.aiWaveSettings)
    val testingAiProviderId: String? get() = settingsManager.testingAiProviderId
    val aiProviderTestResults: Map<String, io.github.audiz.ai.AiProviderTestResult> get() = settingsManager.aiProviderTestResults
    val aiDailyWaves: List<io.github.audiz.wave.ai.AiDailyWaveCard> get() = aiWaveCoordinator.dailyWaves
    val isAiDailyWavesLoading: Boolean get() = aiWaveCoordinator.isDailyWavesLoading
    val aiDailyWavesError: String? get() = aiWaveCoordinator.dailyWavesError
    val isAiPlanningWave: Boolean get() = aiWaveCoordinator.isPlanningWave
    val aiTokenUsageStatsFlow: kotlinx.coroutines.flow.StateFlow<io.github.audiz.ai.AiTokenUsageStats>
        get() = aiFallbackRouter.usageStats

    private var dailyWavesJob: Job? = null

    private fun onAiProviderSettingsChanged() {
        dailyWavesJob?.cancel()
        aiWaveCoordinator.clearCooldowns()
        if (!isAiWaveReady) waveManager.disableAiWave()
    }

    fun toggleAiWaveEnabled(enabled: Boolean) {
        settingsManager.toggleAiWaveEnabled(enabled)
        onAiProviderSettingsChanged()
    }

    fun toggleAiBatchSanitizer(enabled: Boolean) = settingsManager.toggleAiBatchSanitizer(enabled)

    fun toggleAiSkipRecovery(enabled: Boolean) = settingsManager.toggleAiSkipRecovery(enabled)

    fun toggleAiDailyWaves(enabled: Boolean) {
        if (!enabled) dailyWavesJob?.cancel()
        settingsManager.toggleAiDailyWaves(enabled)
    }

    fun upsertAiProvider(provider: io.github.audiz.ai.AiProviderConfig) {
        settingsManager.upsertAiProvider(provider)
        onAiProviderSettingsChanged()
    }

    fun removeAiProvider(providerId: String) {
        settingsManager.removeAiProvider(providerId)
        onAiProviderSettingsChanged()
    }

    fun toggleAiProviderEnabled(providerId: String, enabled: Boolean) {
        settingsManager.toggleAiProviderEnabled(providerId, enabled)
        onAiProviderSettingsChanged()
    }

    fun moveAiProvider(providerId: String, delta: Int) {
        settingsManager.moveAiProvider(providerId, delta)
        onAiProviderSettingsChanged()
    }

    fun testAiProviderConnection(provider: io.github.audiz.ai.AiProviderConfig) {
        viewModelScope.launch {
            settingsManager.testAiProviderConnection(provider, aiLlmClient)
        }
    }

    fun loadAiDailyWaves(forceRefresh: Boolean = false) {
        if (!isAiWaveReady || !aiWaveSettings.enableDailyWaves || dailyWavesJob?.isActive == true) return
        dailyWavesJob = viewModelScope.launch {
            aiWaveCoordinator.loadDailyWaves(forceRefresh = forceRefresh)
        }
    }

    fun startAiPromptWave(prompt: String) {
        waveManager.startAiPromptWave(prompt = prompt, autoPlay = true)
    }

    fun startAiDailyWave(card: io.github.audiz.wave.ai.AiDailyWaveCard) {
        waveManager.startAiDailyWave(card = card, autoPlay = true)
    }

    suspend fun transcribeVoicePromptWav(wavBytes: ByteArray): Result<String> =
        withContext(DispatcherIO) {
            aiSpeechToTextClient.transcribeWav(wavBytes, settingsManager.aiWaveSettings)
        }

    override fun onCleared() {
        super.onCleared()
        artistSimilarityStore.close()
        ourWaveTraceLogger.close()
        trackPlayStatsStore.close()
        trackLoudnessStore.close()
        playbackManager.release()
    }
}

