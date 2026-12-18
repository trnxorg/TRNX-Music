package io.github.audiz

import io.github.audiz.player.audioLabel
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Waves
import androidx.compose.ui.draw.shadow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.text.font.FontWeight
import io.github.audiz.ui.AppDialog
import io.github.audiz.ui.homeFreshSources
import io.github.audiz.ui.rememberAppNavigationState
import io.github.audiz.ui.SearchInputField
import io.github.audiz.ui.SearchResultsList
import io.github.audiz.ui.rememberSearchResultsState
import io.github.audiz.ui.ArtistTracksList
import io.github.audiz.ui.HomeHub
import io.github.audiz.ui.HomeHeroCoverBackdrop
import io.github.audiz.ui.rememberHeroBackdropProtection
import io.github.audiz.ui.rememberSystemInDarkTheme
import io.github.audiz.ui.rememberCoverBitmap
import io.github.audiz.ui.CollectionsShowcaseScreen
import io.github.audiz.ui.PlaylistsDialog
import io.github.audiz.ui.UpNextDialog
import io.github.audiz.ui.AddToPlaylistDialog
import io.github.audiz.ui.LogsDialog
import io.github.audiz.addons.AiFilterMode
import io.github.audiz.ui.LocalAiBlacklist
import io.github.audiz.ui.LocalBackgroundPattern
import io.github.audiz.ui.LocalCustomWallpaper
import io.github.audiz.ui.LocalWallpaperDim
import io.github.audiz.ui.appWallpaper
import androidx.compose.ui.graphics.Color
import io.github.audiz.ui.PlayerBar
import io.github.audiz.player.PlayerActions
import io.github.audiz.ui.SettingsDialog
import io.github.audiz.ui.SettingsState
import io.github.audiz.ui.SettingsActions
import io.github.audiz.ui.AppAccentColor
import io.github.audiz.ui.buildAppColorScheme
import io.github.audiz.ui.EqualizerDialog
import io.github.audiz.settings.HANDHELD_MODE
import io.github.audiz.settings.hasPlayerPanel
import io.github.audiz.trnx.HandheldPlayerLayout
import io.github.audiz.search.SpotifyEntry
import io.github.audiz.search.spotifyFavorite
import io.github.audiz.search.spotifyLikes
import io.github.audiz.search.MusicServices
import io.github.audiz.search.SearchSource
import io.github.audiz.ui.CarPlayerLayout
import io.github.audiz.ui.SplitPlayerLayout
import io.github.audiz.ui.MobileFullPlayerSheet
import io.github.audiz.ui.clipAboveMiniPlayer
import io.github.audiz.ui.PlayerTrackRemovalDialog
import io.github.audiz.ui.LyricsDialog
import io.github.audiz.ui.TrackInfoDialog
import io.github.audiz.ui.WaveThemesDialog
import io.github.audiz.ui.BackHandler
import io.github.audiz.dsp.EqualizerEngine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Базовая высота фоновой обложки главной (как при открытом баннере обновления, чтобы фон не сжимался после его скрытия). */
private val DEFAULT_HOME_HERO_BACKDROP_HEIGHT = 214.dp

@Composable
fun App() {
    val searchViewModel: SearchViewModel = viewModel { SearchViewModel() }

    val trackers = searchViewModel.trackers
    var versionTrack by remember { mutableStateOf<io.github.audiz.models.FullTrackInfo?>(null) }
    val messageHost = remember { SnackbarHostState() }
    LaunchedEffect(searchViewModel) {
        searchViewModel.messages.collectLatest { message ->
            messageHost.currentSnackbarData?.dismiss()
            messageHost.showSnackbar(message, duration = SnackbarDuration.Short)
        }
    }

    val streamWarningHost = remember { SnackbarHostState() }
    LaunchedEffect(searchViewModel) {
        // Фильтрация по текущему треку уже выполняется в PlaybackManager.
        searchViewModel.playbackManager.streamReadFailures.collectLatest {
            streamWarningHost.currentSnackbarData?.dismiss()
            streamWarningHost.showSnackbar(
                "Нет связи с аудиосервером — трек не загружается",
                duration = SnackbarDuration.Long
            )
        }
    }

    LaunchedEffect(searchViewModel) {
        searchViewModel.playbackErrors.collectLatest { message ->
            streamWarningHost.currentSnackbarData?.dismiss()
            streamWarningHost.showSnackbar(message, duration = SnackbarDuration.Long)
        }
    }

    val supportScope = rememberCoroutineScope()
    val starPromptManager = remember { io.github.audiz.support.StarPromptManager() }

    // 🔄 Фоновая проверка новой версии (ошибки сети игнорируются)
    val updateManager = remember { io.github.audiz.update.UpdateManager() }
    // Android now has a distinct package and must not offer upstream YamSync APKs as updates.
    if (!getPlatform().name.startsWith("Android")) {
        LaunchedEffect(updateManager.nextCheckAt) {
            updateManager.nextCheckAt?.let { scheduledAt ->
                delay((scheduledAt - currentTimeMillis()).coerceAtLeast(0L))
            }
            updateManager.checkForUpdates()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            supportScope.launch { updateManager.checkForUpdates() }
        }
    }

    LaunchedEffect(Unit) {
        DeepLinkHandler.pendingTrackId.collect { trackId ->
            if (trackId != null) {
                DeepLinkHandler.consumeTrackId()
                searchViewModel.playTrackByExternalId(trackId)
            }
        }
    }

    // FckCensor: magnet-ссылка открывает поиск до подтверждения пользователем.
    LaunchedEffect(Unit) {
        DeepLinkHandler.pendingMagnet.collect { magnet ->
            if (magnet != null) {
                DeepLinkHandler.consumeMagnet()
                if (MusicServices.current.torrents) trackers.open(magnet)
            }
        }
    }
    
    val systemInDarkTheme = rememberSystemInDarkTheme()
    val isDarkTheme = when (searchViewModel.appTheme) {
        "Light" -> false
        "Dark" -> true
        else -> systemInDarkTheme
    }
    
    val selectedAccent = remember(searchViewModel.accentColor) {
        AppAccentColor.fromKey(searchViewModel.accentColor)
    }

    val backgroundColor = searchViewModel.backgroundColor
    val accentShade = searchViewModel.accentShade
    val accentTone = searchViewModel.accentTone
    val colors = remember(isDarkTheme, selectedAccent, accentShade, accentTone, backgroundColor) {
        buildAppColorScheme(isDarkTheme, selectedAccent, background = backgroundColor, shade = accentShade, tone = accentTone)
    }

    val playlistTrackKeys by remember(searchViewModel) {
        derivedStateOf {
            val keys = HashSet<String>()
            for (ids in searchViewModel.userPlaylistsTrackIds.values) {
                for (id in ids) {
                    keys.add(id)
                    keys.add(id.removePrefix("local:").substringBefore(":"))
                }
            }
            for (playlist in searchViewModel.localPlaylists) {
                for (path in playlist.trackPaths) {
                    val normalized = path.replace('\\', '/')
                    keys.add(normalized)
                    keys.add(normalized.removePrefix("local:"))
                }
            }
            keys
        }
    }

    DisposableEffect(searchViewModel) {
        SpotifyEntry.onSpotifyPlayback = { searchViewModel.playbackManager.pause() }
        onDispose { SpotifyEntry.onSpotifyPlayback = null }
    }

    val handheldControls = if (searchViewModel.uiMode == HANDHELD_MODE) remember {
        val key = "handheld_controls"
        org.trnx.music.handheld.HandheldControls(loadAppConfig(key)) {
            saveAppConfig(key, it)
        }
    } else null

    CompositionLocalProvider(
        org.trnx.music.handheld.LocalHandheldControls provides handheldControls,
        LocalAiBlacklist provides searchViewModel.aiBlacklist.takeIf {
            searchViewModel.aiFilterMode != AiFilterMode.OFF
        },
        LocalBackgroundPattern provides searchViewModel.backgroundPattern,
        LocalCustomWallpaper provides searchViewModel.customWallpaper,
        io.github.audiz.ui.LocalTrackTitleMarqueeMode provides searchViewModel.trackTitleMarqueeMode,
        io.github.audiz.ui.LocalLikedTrackIds provides searchViewModel.likedTrackIds,
        io.github.audiz.ui.LocalPlaylistTrackKeys provides playlistTrackKeys,
        io.github.audiz.ui.LocalYoutubeRadio provides
            (if (SearchSource.YOUTUBE_MUSIC in MusicServices.current) searchViewModel::youtubeRadio else null),
        io.github.audiz.ui.LocalToggleTrackLike provides searchViewModel::toggleLikeTrack,
        LocalWallpaperDim provides searchViewModel.wallpaperDim,
        io.github.audiz.ui.LocalShowVersions provides { track -> versionTrack = track },
    ) {
    MaterialTheme(colorScheme = colors) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
        BoxWithConstraints(Modifier.fillMaxSize().appWallpaper()) {
            val isLandscapeMobile = searchViewModel.uiMode == "mobile" &&
                maxWidth >= 600.dp && maxWidth > maxHeight

            // Открытый для просмотра список остаётся видимым, даже если в нём нет треков.
            val isWaveQueue = searchViewModel.isShowingWaveQueue
            val displayedTracks = searchViewModel.displayedTracks
            val showTracksScreen = searchViewModel.isTracksListVisible &&
                (searchViewModel.isPreviewingTrackList || isWaveQueue || displayedTracks.isNotEmpty() || searchViewModel.isLoading)
            val spotifyQuery = searchViewModel.spotifyQuery
            val isSearchVisible = spotifyQuery != null || searchViewModel.searchResult != null || searchViewModel.activeSearchQuery != null
            val searchResultsState = rememberSearchResultsState(searchViewModel.searchResult, searchViewModel.searchTarget.source)
            val nav = rememberAppNavigationState()
            var appTopInRoot by remember { mutableFloatStateOf(0f) }
            var miniPlayerTopInRoot by remember { mutableStateOf<Float?>(null) }
            val homeScrollState = rememberScrollState()
            val collectionsGridState = rememberLazyGridState()

            var dialog by remember { mutableStateOf<AppDialog?>(null) }
            // Не входит в [dialog]: открывается и по входящей ссылке поверх любого открытого окна.
            var youtubeSettings by remember { mutableStateOf(false) }
            var trackerSettings by remember { mutableStateOf(false) }
            var homeAccount by remember { mutableStateOf<io.github.audiz.search.SearchSource?>(null) }
            var showYamSyncDialog by remember { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                DeepLinkHandler.pendingYamSyncUri.collect { uri ->
                    if (uri != null) {
                        DeepLinkHandler.consumeYamSyncUri()
                        searchViewModel.yamSyncManager.connectToPeer(uri)
                        showYamSyncDialog = true
                    }
                }
            }
            val eqState by EqualizerEngine.state.collectAsState()
            val uiMode = searchViewModel.uiMode
            val hasPanel = hasPlayerPanel(uiMode)
            val isMobileUi = searchViewModel.isMobileUi
            val usesCompactFullPlayer = hasPanel || isLandscapeMobile
            var isPlayerPanelOpen by remember(uiMode) { mutableStateOf(false) }

            LaunchedEffect(isLandscapeMobile) {
                if (isLandscapeMobile) {
                    snapshotFlow { searchViewModel.hasPlaybackQueue }.first { it }
                    searchViewModel.openQueueView()
                }
            }

            val spotify = SpotifyEntry.player
            val playerState = spotify?.copy(isConfigActive = nav.settingsExpanded, isMobile = isMobileUi,
                isFavorite = spotifyLikes.liked(spotify.trackId))
                ?: searchViewModel.playerUiState(showWavePreview = !showTracksScreen).copy(
                isConfigActive = nav.settingsExpanded,
                isEqualizerActive = eqState.isEnabled,
                isQueueOpen = dialog is AppDialog.UpNext || (showTracksScreen && !searchViewModel.isPreviewingTrackList),
            )

            val openPlayingPlaylist: () -> Unit = {
                val upNext = dialog as? AppDialog.UpNext
                val fromPlayer = upNext?.openedFromPlayer ?: nav.isMobilePlayerExpanded
                if (upNext != null) dialog = null
                if (usesCompactFullPlayer) {
                    searchViewModel.openQueueView()
                    if (hasPanel) isPlayerPanelOpen = true
                } else if (isMobileUi && fromPlayer) {
                    searchViewModel.openQueueView(TracksListOrigin.MOBILE_PLAYER)
                    nav.updateMobilePlayerExpanded(false)
                } else {
                    searchViewModel.openQueueView(TracksListOrigin.HOME)
                }
            }

            val playerActions = if (spotify != null) {
                val commands = SpotifyEntry.controls
                val remote = SpotifyEntry.client
                PlayerActions(
                    onToggleFavorite = if (playerState.canToggleFavorite) ({
                        spotify.spotifyFavorite()?.let(searchViewModel::toggleLikeTrack)
                    }) else null,
                    onPlayPause = { remote?.transport(if (spotify.isActivelyPlaying) "PAUSE" else "PLAY") },
                    onNext = if ("NEXT" in commands) ({ remote?.transport("NEXT"); Unit }) else null,
                    onPrev = if ("PREVIOUS" in commands) ({ remote?.transport("PREVIOUS"); Unit }) else null,
                    onSeek = { if ("SEEK" in commands) remote?.transport("SEEK", it) },
                    onConfigClick = { nav.settingsExpanded = !nav.settingsExpanded },
                    onExpandMobilePlayer = { nav.updateMobilePlayerExpanded(true) },
                )
            } else PlayerActions(
                onVolumeChange = { searchViewModel.changeVolume(it) },
                onPlayPause = { searchViewModel.togglePlayPause() },
                onSeek = { searchViewModel.seekPlayer(it) },
                onToggleShuffle = { searchViewModel.toggleShuffle() },
                onNext = { searchViewModel.playNextTrack() },
                onPrev = { searchViewModel.playPrevTrack() },
                onConfigClick = { nav.settingsExpanded = !nav.settingsExpanded },
                onSaveOrManageTrack = {
                    searchViewModel.saveOrManagePlayerTrack { track ->
                        dialog = AppDialog.PlayerTrackRemoval(track)
                    }
                },
                onChooseVersion = if (playerState.hasTrackCandidate && !playerState.isLocalTrack) {
                    { versionTrack = searchViewModel.playerActionTrack() }
                } else null,
                onShareTrack = searchViewModel::shareCurrentTrack,
                onOpenLyrics = { dialog = AppDialog.Lyrics },
                onOpenTrackInfo = { dialog = AppDialog.TrackInfo },
                onAddToPlaylist = {
                    searchViewModel.playerActionTrack()?.let { dialog = AppDialog.AddToPlaylist(it) }
                },
                onToggleFavorite = if (playerState.canToggleFavorite) {
                    searchViewModel::toggleLikeCurrentTrack
                } else null,
                onManageTrackRemoval = {
                    searchViewModel.playerActionTrack()?.let { dialog = AppDialog.PlayerTrackRemoval(it) }
                },
                onOpenEqualizer = {
                    dialog = AppDialog.Equalizer(initialTab = 0)
                },
                onOpenPlayingPlaylist = openPlayingPlaylist.takeIf { searchViewModel.hasPlaybackQueue },
                onOpenQueue = {
                    if (searchViewModel.upNextState.pending.isEmpty()) {
                        openPlayingPlaylist()
                    } else {
                        dialog = AppDialog.UpNext(
                            openedFromPlayer = isMobileUi && !usesCompactFullPlayer && nav.isMobilePlayerExpanded
                        )
                    }
                },
                onOpenArtist = if (playerState.artistName.isNotBlank() || playerState.trackArtists.isNotEmpty()) {
                    { artist ->
                        searchViewModel.openCurrentTrackArtist(artist) {
                            if (!isLandscapeMobile) nav.updateMobilePlayerExpanded(false)
                        }
                    }
                } else null,
                onExpandMobilePlayer = { nav.updateMobilePlayerExpanded(true) },
                onResetWave = { searchViewModel.resetToDefaultWave() },
                onOpenWaveThemes = { dialog = AppDialog.WaveThemes },
                onMobilePlayerDrag = { top ->
                    nav.isDraggingMobilePlayerOpen = true
                    nav.mobilePlayerDragTop = top?.minus(appTopInRoot)
                },
                onMobilePlayerDragEnd = { open ->
                    if (open) nav.updateMobilePlayerExpanded(true)
                    nav.isDraggingMobilePlayerOpen = false
                }
            )

            val settingsVisible = nav.settingsExpanded || trackerSettings || youtubeSettings || homeAccount != null
            val browserVisible = uiMode != HANDHELD_MODE ||
                (isPlayerPanelOpen && !settingsVisible && !trackers.isOpen)
            val mainContent: @Composable () -> Unit = {
                val compactSearch = isSearchVisible && org.trnx.music.handheld.LocalCompactSearch.current
                val isHomeHeroVisible = !showTracksScreen && !isSearchVisible && !nav.showCollections &&
                    searchViewModel.isHomeHeroBackdropEnabled
                val displayedHeroCover = if (isHomeHeroVisible) {
                    val uri = searchViewModel.pinnedHomeHeroCoverUri ?: playerState.coverUri
                    val loaded = rememberCoverBitmap(uri, size = 600)
                    // Keep the previous artwork only while a new cover is loading.
                    var previous by remember { mutableStateOf(loaded) }
                    LaunchedEffect(loaded, uri) {
                        if (loaded != null || uri.isNullOrBlank()) previous = loaded
                    }
                    loaded ?: previous.takeUnless { uri.isNullOrBlank() }
                } else null
                val showHeroCoverBackdrop = displayedHeroCover != null
                var mainContentTopInRoot by remember { mutableStateOf(0f) }
                var mainContentWidthPx by remember { mutableIntStateOf(0) }
                var quickAccessTopInRoot by remember { mutableStateOf<Float?>(null) }
                val density = LocalDensity.current
                val defaultHeightPx = with(density) { DEFAULT_HOME_HERO_BACKDROP_HEIGHT.toPx() }
                val quickTop = quickAccessTopInRoot
                val measuredUnscrolledPx = if (quickTop != null) {
                    quickTop - mainContentTopInRoot + homeScrollState.value
                } else {
                    defaultHeightPx
                }
                val unscrolledHeightPx = maxOf(measuredUnscrolledPx, defaultHeightPx)
                val visibleHeightPx = (unscrolledHeightPx - homeScrollState.value).coerceAtLeast(0f)
                val heroAspect = if (mainContentWidthPx > 0 && unscrolledHeightPx > 1f) {
                    mainContentWidthPx / unscrolledHeightPx
                } else {
                    1.53f
                }
                val heroBackdropProtection = rememberHeroBackdropProtection(
                    bitmap = displayedHeroCover,
                    containerAspect = heroAspect,
                    isDarkTheme = isDarkTheme,
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned {
                            mainContentTopInRoot = it.positionInRoot().y
                            mainContentWidthPx = it.size.width
                        }
                ) {
                    if (isHomeHeroVisible) {
                        HomeHeroCoverBackdrop(
                            coverBitmap = displayedHeroCover,
                            heightDp = with(density) { visibleHeightPx.toDp() },
                            unscrolledHeightDp = with(density) { unscrolledHeightPx.toDp() },
                            backdropProtection = heroBackdropProtection,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = if (showTracksScreen) 8.dp else 16.dp)
                            .padding(top = when {
                                showTracksScreen -> 6.dp
                                compactSearch -> 8.dp
                                else -> 16.dp
                            })
                    ) {
                        if (!showTracksScreen) {
                            BackHandler(enabled = browserVisible && (isSearchVisible || nav.showCollections)) {
                                if (isSearchVisible) searchViewModel.clearSearch() else nav.showCollections = false
                            }
                            Column(modifier = Modifier.fillMaxWidth().weight(1f)) {

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        SearchInputField(
                                            target = searchViewModel.searchTarget,
                                            onSourceChange = searchViewModel::selectSearchSource,
                                            onTorrentClick = {
                                                trackers.open(searchViewModel.searchQuery)
                                            },
                                            query = searchViewModel.searchQuery,
                                            onQueryChange = {
                                                searchViewModel.searchQuery = it
                                                if (it.isBlank()) {
                                                    searchViewModel.clearSearch()
                                                }
                                            },
                                            onSearchClick = { searchViewModel.performSearch() },
                                            onClear = { searchViewModel.clearSearch() },
                                            isLoading = searchViewModel.activeSearchQuery == searchViewModel.searchQuery.trim(),
                                            onSettingsClick = { nav.settingsExpanded = true },
                                            frostedBackdrop = showHeroCoverBackdrop,
                                            loadSuggestions = searchViewModel::getSearchSuggestions,
                                            onSuggestionClick = searchViewModel::selectSearchSuggestion
                                        )
                                    }

                                    io.github.audiz.ui.sync.YamSyncPill(
                                        syncManager = searchViewModel.yamSyncManager,
                                        isCompact = isMobileUi,
                                        onOpenSyncDialog = { showYamSyncDialog = true }
                                    )
                                }

                                val target = searchViewModel.searchTarget
                                if (target.source == io.github.audiz.search.SearchSource.YOUTUBE_MUSIC &&
                                    !isSearchVisible && searchViewModel.searchQuery.isBlank() && !nav.showCollections) {
                                    io.github.audiz.ui.YoutubeDiscoveryBar(searchViewModel)
                                }
                                if (target.showFilters(searchViewModel.searchQuery)) {
                                    io.github.audiz.ui.SearchTabsBar(
                                        filters = target.filters,
                                        selected = target.filter,
                                        onSelect = searchViewModel::selectSearchFilter,
                                    )
                                }

                            AnimatedVisibility(
                                visible = !isSearchVisible,
                                enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()
                            ) {
                                Column(Modifier.padding(top = if (nav.showCollections) 4.dp else 12.dp)) {
                                    if (nav.showCollections) {
                                        CollectionsShowcaseScreen(
                                            personalPlaylists = searchViewModel.personalPlaylists,
                                            charts = searchViewModel.editorialCharts,
                                            editorialPlaylists = searchViewModel.editorialPlaylists,
                                            newReleases = searchViewModel.editorialNewReleases,
                                            isLoading = searchViewModel.isPersonalPlaylistsLoading || searchViewModel.isEditorialShowcaseLoading,
                                            gridState = collectionsGridState,
                                            onBack = { nav.showCollections = false },
                                            onRefresh = {
                                                searchViewModel.loadPersonalPlaylists()
                                                searchViewModel.loadEditorialShowcase(forceRefresh = true)
                                            },
                                            onSelectPersonal = { playlist, title ->
                                                if (playlist.playlistUuid.isNotBlank()) {
                                                    searchViewModel.loadPlaylistByUuid(playlist.playlistUuid, title, origin = TracksListOrigin.COLLECTIONS)
                                                } else {
                                                    searchViewModel.loadPlaylistTracks(playlist.uid, playlist.kind, title, origin = TracksListOrigin.COLLECTIONS)
                                                }
                                            },
                                            onSelectChart = { chart ->
                                                searchViewModel.loadChart(chart, origin = TracksListOrigin.COLLECTIONS)
                                            },
                                            onSelectPlaylist = { playlist ->
                                                searchViewModel.loadPlaylist(playlist, origin = TracksListOrigin.COLLECTIONS)
                                            },
                                            onSelectRelease = { release ->
                                                searchViewModel.loadAlbumTracks(release.id, release.title, origin = TracksListOrigin.COLLECTIONS)
                                            },
                                        )
                                    } else {
                                        updateManager.availableUpdate?.let { update ->
                                            io.github.audiz.ui.UpdateBanner(
                                                update = update,
                                                onDismiss = { updateManager.dismiss() },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            Spacer(modifier = Modifier.height(12.dp))
                                        }
                                        HomeHub(
                                            viewModel = searchViewModel,
                                            onAccount = { homeAccount = it },
                                            scrollState = homeScrollState,
                                            hasHeroCover = showHeroCoverBackdrop,
                                            heroBackdropProtection = heroBackdropProtection,
                                            onAddToPlaylist = { track -> dialog = AppDialog.AddToPlaylist(track) },
                                            onQuickAccessTopInRoot = { quickAccessTopInRoot = it },
                                            onOpenMediaLibrary = {
                                                searchViewModel.resetBrowsedFolder()
                                                dialog = AppDialog.MediaLibrary
                                            },
                                            onOpenDevices = { showYamSyncDialog = true },
                                            onOpenCollections = {
                                                nav.showCollections = true
                                                if (searchViewModel.editorialCharts.isEmpty() &&
                                                    searchViewModel.editorialPlaylists.isEmpty() &&
                                                    searchViewModel.editorialNewReleases.isEmpty()
                                                ) {
                                                    searchViewModel.loadEditorialShowcase()
                                                }
                                                if (searchViewModel.personalPlaylists.isEmpty() &&
                                                    searchViewModel.currentAccessToken.isNotBlank() &&
                                                    !searchViewModel.isPersonalPlaylistsLoading
                                                ) {
                                                    searchViewModel.loadPersonalPlaylists()
                                                }
                                            },
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(if (compactSearch) 8.dp else 16.dp))

                            searchViewModel.errorMessage?.let { error ->
                                val displayText = if (error.startsWith("⚠️")) error else "⚠️ Ошибка: $error"
                                val isMissingFilesError = error.contains("YamSync", ignoreCase = true) ||
                                    error.contains("не найдены на устройстве", ignoreCase = true) ||
                                    error.contains("не скачаны", ignoreCase = true)
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Text(
                                                text = displayText,
                                                color = MaterialTheme.colorScheme.error,
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.weight(1f).clickable { dialog = AppDialog.Logs }
                                            )
                                            IconButton(
                                                onClick = { searchViewModel.errorMessage = null },
                                                modifier = Modifier.size(40.dp).pointerHoverIcon(PointerIcon.Hand)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Close,
                                                    contentDescription = "Закрыть",
                                                    modifier = Modifier.size(16.dp),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "📋 Нажмите на текст, чтобы открыть логи",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontSize = 11.sp,
                                                modifier = Modifier.clickable { dialog = AppDialog.Logs }
                                            )
                                            if (isMissingFilesError) {
                                                TextButton(
                                                    onClick = {
                                                        searchViewModel.errorMessage = null
                                                        showYamSyncDialog = true
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                    modifier = Modifier.height(28.dp)
                                                ) {
                                                    Text("🔄 Открыть YamSync", fontSize = 11.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }

                            // Информационная строка (без ошибки): статусы торрента и пр.
                            searchViewModel.infoMessage?.let { info ->
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = info,
                                            color = MaterialTheme.colorScheme.primary,
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { searchViewModel.infoMessage = null },
                                            modifier = Modifier.size(40.dp).pointerHoverIcon(PointerIcon.Hand)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = "Закрыть",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }

                            if (spotifyQuery != null) {
                                key(spotifyQuery) { io.github.audiz.ui.SpotifyResults(spotifyQuery, searchViewModel::clearSearch) }
                            } else if (isSearchVisible && (searchViewModel.errorMessage == null ||
                                    searchViewModel.searchResult?.result?.results?.isNotEmpty() == true)) {
                                val response = searchViewModel.searchResult
                                SearchResultsList(
                                    state = searchResultsState,
                                    loading = searchViewModel.activeSearchQuery != null,
                                    onArtistClick = { artistId ->
                                        val artistName = response?.result?.results?.firstOrNull { it.artist?.id == artistId }?.artist?.name
                                        searchViewModel.loadArtistTracks(artistId, artistName)
                                    },
                                    onPlaylistClick = searchViewModel::openSearchPlaylist,
                                    onAlbumClick = { albumId, albumTitle ->
                                        searchViewModel.loadAlbumTracks(albumId, albumTitle)
                                    },
                                    isTrackDownloading = searchViewModel.isTrackDownloading,
                                    downloadingTrackId = searchViewModel.downloadingTrackId,
                                    onDownloadTrack = searchViewModel::downloadTrack,
                                    onPlayTrack = { trackId, trackTitle, artistName ->
                                        searchViewModel.playTrack(trackId, trackTitle, artistName)
                                    },
                                    onWaveClick = { wave ->
                                        searchViewModel.startThematicWave(wave.title, wave.seeds)
                                    },
                                    playingTrackId = searchViewModel.playerTrackId,
                                    isPlaying = searchViewModel.playerIsPlaying,
                                    isPaused = searchViewModel.playerIsPaused,
                                    playbackPositionMs = searchViewModel.playerPositionMs,
                                    playbackDurationMs = searchViewModel.playerDurationMs,
                                    onTogglePlayPause = { searchViewModel.togglePlayPause() },
                                    onStopPlayback = { searchViewModel.stopPlayback() },
                                    onSeek = { searchViewModel.seekPlayer(it) },
                                    isTrackDownloaded = searchViewModel::isTrackDownloaded,
                                    isTrackInPlaylist = { searchViewModel.isTrackInAnyPlaylist(it) },
                                    onDeleteTrack = { trackId, trackTitle, artistName ->
                                        dialog = AppDialog.DeleteTrack(trackId, trackTitle, artistName)
                                    },
                                    onAddToPlaylist = { track -> dialog = AppDialog.AddToPlaylist(track) },
                                    isArtistLiked = { id -> searchViewModel.isArtistLiked(id) },
                                    onToggleArtistLike = { id, name -> searchViewModel.toggleArtistLike(id, name) },
                                    isAlbumLiked = { id -> searchViewModel.isAlbumLiked(id) },
                                    onToggleAlbumLike = { album ->
                                        searchViewModel.toggleAlbumLike(
                                            io.github.audiz.models.ArtistAlbumBrief(
                                                id = album.id,
                                                title = album.title,
                                                year = album.year,
                                                trackCount = album.trackCount,
                                                coverUri = album.coverUri,
                                                artistName = album.artistName,
                                            )
                                        )
                                    }
                                )
                            }
                        }
                    } else {
                        val isBackGoingToFolderBrowser = searchViewModel.tracksListOrigin == TracksListOrigin.FOLDER_BROWSER && searchViewModel.activeBrowsedFolderSource != null
                        val isBackGoingToMobilePlayer = isMobileUi && searchViewModel.tracksListOrigin == TracksListOrigin.MOBILE_PLAYER

                        val isBackGoingToMediaLibrary = searchViewModel.tracksListOrigin == TracksListOrigin.MEDIA_LIBRARY

                        val goBackFromTracks: () -> Unit = {
                            // FckCensor: возврат в список, из которого открыли альбом под треком
                            val backTarget = searchViewModel.consumeTracksBackTarget()
                            if (backTarget != null) {
                                searchViewModel.restoreTracksBackTarget(backTarget)
                            } else when {
                                isBackGoingToFolderBrowser -> {
                                    val targetSource = searchViewModel.activeBrowsedFolderSource
                                    val targetPath = searchViewModel.activeBrowsedFolderPath
                                    searchViewModel.closeArtistTracks()
                                    searchViewModel.activeBrowsedFolderSource = targetSource
                                    searchViewModel.activeBrowsedFolderPath = targetPath
                                    dialog = AppDialog.MediaLibrary
                                }
                                isBackGoingToMediaLibrary -> {
                                    searchViewModel.closeArtistTracks()
                                    dialog = AppDialog.MediaLibrary
                                }
                                isBackGoingToMobilePlayer -> {
                                    if (isLandscapeMobile) {
                                        searchViewModel.openQueueView()
                                    } else {
                                        searchViewModel.closeArtistTracks()
                                        nav.updateMobilePlayerExpanded(true)
                                    }
                                }
                                else -> searchViewModel.closeArtistTracks()
                            }
                        }
                        BackHandler(enabled = browserVisible && showTracksScreen, onBack = goBackFromTracks)

                        ArtistTracksList(
                            contentPadding = PaddingValues(bottom = if (hasPanel) 0.dp else 16.dp),
                            onQueuePlaylistTrack = { track -> searchViewModel.addToUpNext(track) },
                            onManagePlaylistTrackRemoval = { track -> dialog = AppDialog.PlayerTrackRemoval(track) },
                            onDownloadTrack = searchViewModel::downloadTrack,
                            isPlaybackQueue = !searchViewModel.isPreviewingTrackList,
                            chartPositions = searchViewModel.chartTrackPositions,
                            scrollToTrackRequest = searchViewModel.queueScrollRequest,
                            onScrollToTrackHandled = searchViewModel::consumeQueueScrollRequest,
                            highlightedTrackId = searchViewModel.highlightedTrackId,
                            // Позиция скролла восстанавливается при возврате из альбома
                            listIdentity = searchViewModel.currentScreenTitle + "#" + searchViewModel.likesTab,
                            tracks = displayedTracks,
                            canLoadMore = !isWaveQueue && searchViewModel.canLoadMore,
                            onLoadMore = { searchViewModel.loadNextPage() },
                            onBackClick = goBackFromTracks,
                            onPlayTrack = { trackId, trackTitle, artistName ->
                                searchViewModel.playTrackFromDisplayedList(trackId, trackTitle, artistName)
                            },
                            playingTrackId = spotify?.trackId ?: searchViewModel.playerTrackId,
                            isPlaying = spotify?.isPlaying ?: searchViewModel.playerIsPlaying,
                            isPaused = spotify?.isPaused ?: searchViewModel.playerIsPaused,
                            onTogglePlayPause = playerActions.onPlayPause,
                            totalTracksCount = when {
                                isWaveQueue -> displayedTracks.size
                                searchViewModel.showingFavoriteTracks -> searchViewModel.totalTracksCount + searchViewModel.favoriteCatalogCount
                                else -> searchViewModel.totalTracksCount
                            },
                            isLoading = if (isWaveQueue) searchViewModel.isWaveLoading else searchViewModel.isLoading,
                            isLoadingAllPages = !isWaveQueue && searchViewModel.isLoadingAllPages,
                            onLoadAllClick = { searchViewModel.loadAllRemainingPages() },
                            title = searchViewModel.currentScreenTitle,
                            // FckCensor: альбомы исполнителя + источник для всего исполнителя
                            artistAlbums = if (searchViewModel.isDownloadedTracksScreen &&
                                searchViewModel.currentScreenTitle == "Загруженная музыка"
                            ) searchViewModel.downloadedAlbums else searchViewModel.artistAlbums,
                            artistAlbumsLoading = searchViewModel.artistAlbumsLoading,
                            onArtistAlbumClick = { albumId, albumTitle ->
                                if (searchViewModel.isDownloadedTracksScreen &&
                                    searchViewModel.currentScreenTitle == "Загруженная музыка"
                                ) searchViewModel.openDownloadedAlbum(albumTitle)
                                else searchViewModel.loadAlbumTracks(albumId, albumTitle)
                            },
                            // FckCensor: сердечко лайка открытого альбома
                            albumLike = searchViewModel.openedAlbum,
                            isAlbumLiked = { id -> searchViewModel.isAlbumLiked(id) },
                            onToggleAlbumLike = searchViewModel.openedAlbum?.let { album ->
                                { searchViewModel.toggleAlbumLike(album) }
                            },
                            onDownloadAlbum = if ((searchViewModel.openedAlbum?.id ?: 0L) < 0L) {
                                { searchViewModel.downloadOpenedDeezerAlbum() }
                            } else null,
                            albumDownloadInProgress = searchViewModel.isAlbumDownloading,
                            // Клик по названию альбома под треком → открыть альбом
                            onAlbumClick = { albumId, albumTitle ->
                                searchViewModel.loadAlbumTracks(albumId, albumTitle)
                            },
                            // Вкладки экрана «Мне нравится»: Треки / Исполнители / Альбомы
                            likesTabsEnabled = searchViewModel.currentScreenTitle == "Мне нравится",
                            likesTab = searchViewModel.likesTab,
                            onLikesTabChange = { searchViewModel.onLikesTabChange(it) },
                            // Deezer-лайки слиты в общие вкладки (id<0 — маркер Deezer)
                            favoriteArtists = searchViewModel.combinedFavoriteArtists,
                            favoriteAlbums = searchViewModel.combinedFavoriteAlbums,
                            favoritesLoading = searchViewModel.favoritesLoading,
                            onOpenFavoriteArtist = { artist ->
                                searchViewModel.openFavoriteArtistMixed(artist)
                            },
                            onOpenFavoriteAlbum = { album ->
                                searchViewModel.loadAlbumTracks(album.id, album.title)
                            },
                            onUnlikeArtist = { artist -> searchViewModel.toggleArtistLikeMixed(artist) },
                            onUnlikeAlbum = { album -> searchViewModel.toggleAlbumLike(album) },
                            // Каталог Deezer: сердечко лайка открытого исполнителя
                            dzArtistLike = searchViewModel.openedDeezerArtist,
                            isDzArtistLiked = { id -> searchViewModel.isDeezerArtistLiked(id) },
                            onToggleDzArtistLike = if (searchViewModel.openedDeezerArtist != null) {
                                { searchViewModel.toggleDeezerArtistLike() }
                            } else null,
                            // Каталог YouTube Music: сердечко лайка открытого исполнителя
                            ytmArtistLike = searchViewModel.openedYtmArtist,
                            isYtmArtistLiked = { bid -> searchViewModel.isYtmArtistLiked(bid) },
                            onToggleYtmArtistLike = if (searchViewModel.openedYtmArtist != null) {
                                { searchViewModel.toggleYtmArtistLike() }
                            } else null,
                            onRefresh = if (!isWaveQueue && searchViewModel.isDownloadedTracksScreen) {
                                {
                                    val currentLocal = searchViewModel.localPlaylists.firstOrNull { it.title == searchViewModel.currentScreenTitle }
                                    if (currentLocal != null) {
                                        searchViewModel.openLocalPlaylist(currentLocal)
                                    } else if (searchViewModel.activeQueueFolderPath != null) {
                                        val session = searchViewModel.playbackSessionManager.currentSession
                                        val isRec = session?.isRecursive ?: true
                                        searchViewModel.openFolderPlaylist(
                                            folderPath = searchViewModel.activeQueueFolderPath!!,
                                            folderName = searchViewModel.activeQueueFolderName ?: searchViewModel.currentScreenTitle,
                                            source = searchViewModel.activeQueueSource,
                                            origin = searchViewModel.tracksListOrigin,
                                            isRecursive = isRec
                                        )
                                    } else {
                                        searchViewModel.loadDownloadedTracksPlaylist()
                                    }
                                }
                            } else null,
                            onAddToPlaylist = { track -> dialog = AppDialog.AddToPlaylist(track) },
                            onArtistClick = { artistId, artistName ->
                                searchViewModel.loadArtistTracks(artistId, artistName)
                            },
                            onStartArtistWave = { artistId, artistName ->
                                searchViewModel.startArtistWave(artistId, artistName)
                            },
                            // FckCensor: торрент — кнопка «С торрента» в шапке экрана,
                            torrentQuery = searchViewModel.torrentQueryForCurrentScreen(),
                            torrentMenuItems = if (!MusicServices.current.torrents) null else { track, dismiss ->
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("Найти на трекерах") },
                                    onClick = {
                                        dismiss()
                                        trackers.searchForTrack(track)
                                    },
                                )
                            },
                            onOpenTorrentSearch = if (!MusicServices.current.torrents) null else { q -> trackers.open(q) },
                            onDownloadAllTracks = if (!isWaveQueue && !searchViewModel.isDownloadedTracksScreen) {
                                { searchViewModel.downloadCurrentTrackListToLocal() }
                            } else null,
                            activeDownloadProgress = searchViewModel.activePlaylistDownloadProgress,
                            onCancelDownload = { searchViewModel.cancelPlaylistDownload() },
                            onDeleteLocalPlaylist = if (!isWaveQueue && searchViewModel.isDownloadedTracksScreen) {
                                searchViewModel.localPlaylists
                                    .firstOrNull { it.title == searchViewModel.currentScreenTitle }
                                    ?.let { localPl -> { dialog = AppDialog.DeleteLocalPlaylist(localPl) } }
                            } else null,
                            sortOrder = searchViewModel.currentTrackListSort,
                            onSelectSortField = if (!isWaveQueue) { field ->
                                searchViewModel.selectTrackListSort(field)
                            } else null
                        )
                    }
                    }
                }
            }

            Box(modifier = Modifier.fillMaxSize().onGloballyPositioned { appTopInRoot = it.positionInRoot().y }) {
            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = { SnackbarHost(messageHost) },
                bottomBar = {
                    if (!usesCompactFullPlayer) Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (isMobileUi) 10.dp else 16.dp)
                            .padding(bottom = if (isMobileUi) 6.dp else 16.dp)
                    ) {
                        io.github.audiz.support.StarSupportPrompt(
                            manager = starPromptManager,
                            // Окна «Далее» и удаления трека из плеера подсказку не скрывают.
                            canShow = !nav.settingsExpanded &&
                                (dialog == null || dialog is AppDialog.UpNext || dialog is AppDialog.PlayerTrackRemoval || dialog is AppDialog.Lyrics || dialog is AppDialog.TrackInfo) &&
                                !showYamSyncDialog && !(isMobileUi && nav.isMobilePlayerExpanded) &&
                                searchViewModel.errorMessage == null && !searchViewModel.isLoading &&
                                !searchViewModel.isPlayTrackLoading,
                            isPlaying = searchViewModel.playerIsPlaying && !searchViewModel.playerIsPaused &&
                                !searchViewModel.isPlayTrackLoading,
                            trackId = searchViewModel.playerTrackId,
                            isLiked = searchViewModel.isCurrentTrackLiked,
                            isSaved = playerState.isLocalTrack || playerState.isSavedToDisk
                        )
                        PlayerBar(
                            state = if (spotify != null) playerState else playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
                            actions = playerActions,
                            modifier = if (isMobileUi) {
                                Modifier.onGloballyPositioned { miniPlayerTopInRoot = it.positionInRoot().y }
                            } else Modifier,
                        )
                    }
                }
            ) { paddingValues ->
                if (uiMode == HANDHELD_MODE) {
                    HandheldPlayerLayout(
                        state = if (spotify != null) playerState else playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
                        actions = playerActions,
                        previous = {
                            if (spotify != null) playerActions.onPrev?.invoke()
                            else searchViewModel.playbackManager.playPrevTrack(restartCurrent = false)
                        },
                        blocked = settingsVisible || trackers.isOpen || searchViewModel.cloudDownload != null ||
                            dialog != null || showYamSyncDialog || versionTrack != null ||
                            searchViewModel.lastPlaylistDownloadReport?.failedTracks?.isNotEmpty() == true,
                        isPanelOpen = isPlayerPanelOpen,
                        onPanelOpenChange = { isPlayerPanelOpen = it },
                        modifier = Modifier.padding(paddingValues),
                        content = mainContent,
                    )
                } else if (uiMode == "car") {
                    CarPlayerLayout(
                        state = if (spotify != null) playerState else playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
                        actions = playerActions,
                        isPanelOpen = isPlayerPanelOpen,
                        onPanelOpenChange = { isPlayerPanelOpen = it },
                        modifier = Modifier.padding(paddingValues),
                        content = mainContent,
                    )
                } else if (isLandscapeMobile) {
                    SplitPlayerLayout(
                        state = if (spotify != null) playerState else playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
                        actions = playerActions,
                        modifier = Modifier.padding(paddingValues),
                        mobileControls = true,
                        content = mainContent,
                    )
                } else {
                    Box(Modifier.fillMaxSize().padding(paddingValues)) { mainContent() }
                }
            }

            if (isMobileUi && !usesCompactFullPlayer) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val heightPx = with(LocalDensity.current) { maxHeight.toPx() }
                    val openingProgress = remember {
                        Animatable(if (nav.isMobilePlayerExpanded) 1f else 0f)
                    }

                    LaunchedEffect(nav.isMobilePlayerExpanded, nav.isDraggingMobilePlayerOpen, heightPx) {
                        if (!nav.isDraggingMobilePlayerOpen) {
                            val draggedTop = nav.mobilePlayerDragTop
                            if (draggedTop != null && heightPx > 0f) {
                                openingProgress.snapTo((1f - draggedTop / heightPx).coerceIn(0f, 1f))
                                nav.mobilePlayerDragTop = null
                            }
                            openingProgress.animateTo(
                                targetValue = if (nav.isMobilePlayerExpanded) 1f else 0f,
                                animationSpec = if (nav.isMobilePlayerExpanded) {
                                    tween(280, easing = FastOutSlowInEasing)
                                } else {
                                    tween(250, easing = FastOutLinearInEasing)
                                }
                            )
                        }
                    }

                    val showFullPlayer by remember {
                        derivedStateOf {
                            nav.isMobilePlayerExpanded || nav.mobilePlayerDragTop != null || openingProgress.value > 0f
                        }
                    }
                    if (showFullPlayer) {
                        val playback = searchViewModel.playbackManager
                        val nextSwipe by remember(playback) { derivedStateOf { playback.planSwipe(previous = false) } }
                        val previousSwipe by remember(playback) { derivedStateOf { playback.planSwipe(previous = true) } }
                        val miniPlayerTop = miniPlayerTopInRoot?.minus(appTopInRoot)
                        val overlayModifier = if (!nav.isMobilePlayerExpanded &&
                            !nav.isDraggingMobilePlayerOpen && miniPlayerTop != null
                        ) Modifier.clipAboveMiniPlayer(miniPlayerTop) else Modifier
                        Box(Modifier.fillMaxSize().then(overlayModifier)) {
                            MobileFullPlayerSheet(
                                state = if (spotify != null) playerState else playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
                                actions = playerActions,
                                onDismiss = { nav.updateMobilePlayerExpanded(false) },
                                modifier = Modifier.offset {
                                    val top = nav.mobilePlayerDragTop ?: if (nav.isDraggingMobilePlayerOpen) {
                                        heightPx
                                    } else {
                                        (1f - openingProgress.value) * heightPx
                                    }
                                    IntOffset(0, top.coerceIn(0f, heightPx).roundToInt())
                                },
                                backHandlerEnabled = nav.isMobilePlayerExpanded,
                                nextSwipe = nextSwipe,
                                previousSwipe = previousSwipe,
                                onCommitSwipe = playback::commitSwipe,
                                findSwipeCoverFile = playback::findSwipeCoverFile,
                            )
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = streamWarningHost,
                modifier = Modifier.align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .widthIn(max = 400.dp),
            ) { warning ->
                val errorColors = MaterialTheme.colorScheme
                Snackbar(
                    shape = RoundedCornerShape(16.dp),
                    containerColor = errorColors.errorContainer,
                    contentColor = errorColors.onErrorContainer,
                    modifier = Modifier.shadow(8.dp, RoundedCornerShape(16.dp)),
                    dismissAction = {
                        IconButton(
                            onClick = warning::dismiss,
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Закрыть уведомление",
                                tint = errorColors.onErrorContainer,
                            )
                        }
                    },
                ) {
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = errorColors.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            warning.visuals.message,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            val chooseWallpaper = rememberWallpaperPicker(
                onResult = searchViewModel::setCustomWallpaper,
                onUnavailable = searchViewModel::showWallpaperPickerUnavailable,
            )
            SettingsDialog(
                visible = settingsVisible,
                fromYoutubeError = youtubeSettings,
                fromHome = homeAccount,
                fromRuTrackerSearch = trackerSettings,
                state = SettingsState(
                    isRecordToDiskActive = searchViewModel.isRecordToDiskActive,
                    selectedQuality = searchViewModel.selectedQuality,
                    appTheme = searchViewModel.appTheme,
                    accentColor = searchViewModel.accentColor,
                    accentShade = searchViewModel.accentShade,
                    accentTone = searchViewModel.accentTone,
                    backgroundPattern = searchViewModel.backgroundPattern,
                    backgroundColor = backgroundColor,
                    wallpaperDim = searchViewModel.wallpaperDim,
                    customWallpaper = searchViewModel.customWallpaper,
                    isWallpaperImporting = searchViewModel.isWallpaperImporting,
                    wallpaperImportError = searchViewModel.wallpaperImportError,
                    musicStoragePath = searchViewModel.musicStoragePath,
                    currentAccessToken = searchViewModel.currentAccessToken,
                    authStatusMessage = searchViewModel.authStatusMessage,
                    isFetchingYnison = searchViewModel.isFetchingYnison,
                    ynisonWaveSessionId = searchViewModel.ynisonWaveSessionId,
                    ynisonHost = searchViewModel.ynisonHost,
                    ynisonError = searchViewModel.ynisonError,
                    storageStatusMessage = searchViewModel.storageStatusMessage,
                    uiMode = searchViewModel.uiMode,
                    crossfadeSeconds = searchViewModel.playerCrossfadeSeconds,
                    isUiWatchdogActive = searchViewModel.isUiWatchdogActive,
                    hasPlusSubscription = searchViewModel.hasPlusSubscription,
                    aiFilterMode = searchViewModel.aiFilterMode,
                    aiBlacklistVersion = searchViewModel.aiBlacklist?.version,
                    fckCensorControl = searchViewModel.fckCensorControl,
                    fckSourcesStatus = searchViewModel.fckSourcesStatus,
                    fckProbeInProgress = searchViewModel.fckProbeInProgress,
                    fckRecentReplacements = searchViewModel.fckRecentReplacements,
                    waveLoopProtectionEnabled = searchViewModel.waveLoopProtectionEnabled,
                    waveLoopHistoryLimit = searchViewModel.waveLoopHistoryLimit,
                    isSpectrumVisualizerEnabled = searchViewModel.isSpectrumVisualizerEnabled,
                    isLyricsTranslationEnabled = searchViewModel.isLyricsTranslationEnabled,
                    trackTitleMarqueeMode = searchViewModel.trackTitleMarqueeMode,
                    isHomeHeroBackdropEnabled = searchViewModel.isHomeHeroBackdropEnabled,
                    isHomeHeroCoverPinned = searchViewModel.isHomeHeroCoverPinned,
                    canPinHomeHeroCover = searchViewModel.isHomeHeroCoverPinned || !playerState.coverUri.isNullOrBlank(),
                    isHomeRowCoversEnabled = searchViewModel.isHomeRowCoversEnabled,
                    isHomeRowCoversPinned = searchViewModel.isHomeRowCoversPinned,
                    homeLayout = searchViewModel.homeLayout,
                    homeFreshSourceKey = searchViewModel.homeFreshSourceKey,
                    homeFreshSources = searchViewModel.homeFreshSources(),
                ),
                actions = SettingsActions(
                    onYoutubeLogout = { searchViewModel.recommendations.clearSelection(io.github.audiz.search.HomeMix.SUPER) },
                    onCloudChanged = { searchViewModel.recommendations.clearSelection(io.github.audiz.search.HomeMix.CLOUD) },
                    onClose = {
                        trackerSettings = false
                        youtubeSettings = false
                        homeAccount = null
                        nav.settingsExpanded = false
                    },
                    onRuTrackerReady = {
                        if (trackerSettings) {
                            trackerSettings = false
                            trackers.retryAfterLogin()
                        }
                    },
                    onToggleRecordToDisk = { searchViewModel.toggleRecordToDisk(it) },
                    onSaveQuality = { searchViewModel.saveQuality(it) },
                    onSaveTheme = { searchViewModel.saveTheme(it) },
                    onSaveAccentColor = { searchViewModel.saveAccentColor(it) },
                    onChangeAccentShade = { shade, persist -> searchViewModel.updateAccentShade(shade, persist) },
                    onChangeAccentTone = { tone, persist -> searchViewModel.updateAccentTone(tone, persist) },
                    onSaveBackgroundPattern = searchViewModel::saveBackgroundPattern,
                    onSaveBackgroundColor = searchViewModel::saveBackgroundColor,
                    onSaveWallpaperDim = searchViewModel::saveWallpaperDim,
                    onChooseWallpaper = chooseWallpaper,
                    onSaveMusicPath = { searchViewModel.saveMusicPath(it) },
                    onSaveToken = { token, onComplete -> searchViewModel.saveNewToken(token, onComplete) },
                    onClearAuthStatus = { searchViewModel.authStatusMessage = null },
                    onFetchYnisonSession = { searchViewModel.fetchYnisonSession() },
                    onClearPlaylistsCache = { searchViewModel.clearPlaylistsCache() },
                    onClearAllDownloadedMusic = { searchViewModel.clearAllDownloadedMusic() },
                    onOpenEqualizer = { tab ->
                        nav.settingsExpanded = false
                        dialog = AppDialog.Equalizer(initialTab = tab)
                    },
                    onOpenLogs = {
                        nav.settingsExpanded = false
                        dialog = AppDialog.Logs
                    },
                    onSaveUiMode = { searchViewModel.saveUiMode(it) },
                    onSaveCrossfade = { searchViewModel.changeCrossfade(it) },
                    onToggleUiWatchdog = { searchViewModel.toggleUiWatchdog(it) },
                    onRefreshPlusSubscription = { searchViewModel.refreshPlusSubscription() },
                    onProjectOpened = { supportScope.launch { starPromptManager.complete() } },
                    onSaveAiFilterMode = searchViewModel::saveAiFilterMode,
                    onSaveFckCensorControl = searchViewModel::saveFckCensorControl,
                    onProbeFckSources = searchViewModel::probeFckSources,
                    onResetFckMatchCache = searchViewModel::resetFckMatchCache,
                    onToggleWaveLoopProtection = searchViewModel::setWaveLoopProtection,
                    onSaveWaveLoopHistoryLimit = searchViewModel::saveWaveLoopHistoryLimit,
                    onToggleSpectrumVisualizer = searchViewModel::toggleSpectrumVisualizer,
                    onToggleLyricsTranslation = searchViewModel::toggleLyricsTranslation,
                    onSaveTrackTitleMarqueeMode = searchViewModel::saveTrackTitleMarqueeMode,
                    onToggleHomeHeroBackdrop = searchViewModel::toggleHomeHeroBackdrop,
                    onToggleHomeHeroCoverPinned = { pinned ->
                        searchViewModel.toggleHomeHeroCoverPinned(pinned, playerState.coverUri)
                    },
                    onToggleHomeRowCovers = searchViewModel::toggleHomeRowCovers,
                    onToggleHomeRowCoversPinned = searchViewModel::toggleHomeRowCoversPinned,
                    onSaveHomeLayout = searchViewModel::saveHomeLayout,
                    onSaveHomeFreshSource = searchViewModel::saveHomeFreshSource,
                    onServicesChanged = searchViewModel::onServicesChanged,
                )
            )

            io.github.audiz.ui.CloudDownloadDialog(searchViewModel)
            when (val current = dialog) {
                null -> Unit

                is AppDialog.Equalizer -> EqualizerDialog(
                    initialTab = current.initialTab,
                    onDismissRequest = { dialog = null }
                )

                is AppDialog.UpNext -> UpNextDialog(
                    viewModel = searchViewModel,
                    onDismiss = {
                        dialog = null
                        if (current.openedFromPlayer) nav.updateMobilePlayerExpanded(true)
                    },
                    onOpenPlaylist = openPlayingPlaylist
                )

                AppDialog.MediaLibrary -> PlaylistsDialog(
                    viewModel = searchViewModel,
                    onDismiss = { dialog = null },
                    selectedTab = nav.mediaLibraryTab,
                    onTabSelected = { nav.mediaLibraryTab = it },
                    onOpenSync = {
                        dialog = null
                        showYamSyncDialog = true
                    }
                )

                AppDialog.Logs -> LogsDialog(
                    onDismiss = { dialog = null }
                )

                AppDialog.WaveThemes -> WaveThemesDialog(
                    viewModel = searchViewModel,
                    onDismiss = { dialog = null }
                )

                AppDialog.Lyrics -> LyricsDialog(
                    state = playerState,
                    positionProvider = { searchViewModel.playerPositionMs },
                    isTranslationEnabled = searchViewModel.isLyricsTranslationEnabled,
                    loadLyricsVariants = searchViewModel::loadTrackLyricsVariants,
                    translateLyrics = searchViewModel::translateTrackLyrics,
                    getSavedOffsetMs = searchViewModel::getLyricsOffsetMs,
                    onOffsetChange = searchViewModel::setLyricsOffsetMs,
                    getSavedVariantIndex = searchViewModel::getLyricsVariantIndex,
                    onVariantIndexChange = searchViewModel::setLyricsVariantIndex,
                    onSeek = playerActions.onSeek,
                    onPlayPause = playerActions.onPlayPause,
                    onDismiss = { dialog = null },
                )

                AppDialog.TrackInfo -> TrackInfoDialog(
                    state = playerState,
                    loadTrackInfo = searchViewModel::loadTrackExtendedInfo,
                    onOpenArtist = playerActions.onOpenArtist,
                    onOpenAlbum = { albumId, albumTitle ->
                        if (!isLandscapeMobile) nav.updateMobilePlayerExpanded(false)
                        searchViewModel.loadAlbumTracks(albumId, albumTitle)
                    },
                    onPlaySimilarTrack = { simTrack ->
                        searchViewModel.playTrack(
                            trackId = simTrack.id,
                            trackTitle = simTrack.title,
                            artistName = simTrack.artists.joinToString(", ") { it.name },
                            albumId = simTrack.albums.firstOrNull()?.id,
                        )
                    },
                    onQueueSimilarTrack = { simTrack ->
                        searchViewModel.addToUpNext(simTrack)
                    },
                    onAddSimilarTrackToPlaylist = { simTrack ->
                        dialog = AppDialog.AddToPlaylist(simTrack)
                    },
                    onDismiss = { dialog = null },
                )

                is AppDialog.AddToPlaylist -> AddToPlaylistDialog(
                    track = current.track,
                    viewModel = searchViewModel,
                    onDismiss = { dialog = null }
                )

                is AppDialog.PlayerTrackRemoval -> PlayerTrackRemovalDialog(
                    track = current.track,
                    loadOptions = { searchViewModel.preparePlayerTrackRemoval(current.track) },
                    onDismiss = { dialog = null },
                    onConfirm = { target, selection ->
                        dialog = null
                        searchViewModel.applyPlayerTrackRemoval(target, selection)
                    }
                )

                is AppDialog.DeleteLocalPlaylist -> io.github.audiz.ui.playlists.DeletePlaylistConfirmDialog(
                    playlist = current.playlist,
                    onDismiss = { dialog = null },
                    onConfirm = { deletePlaylist, deleteAllTracks ->
                        dialog = null
                        searchViewModel.applyLocalPlaylistRemoval(
                            playlistId = current.playlist.id,
                            deletePlaylist = deletePlaylist,
                            deleteDownloadedTracks = deleteAllTracks
                        )
                        if (deletePlaylist && searchViewModel.isDownloadedTracksScreen &&
                            searchViewModel.currentScreenTitle == current.playlist.title
                        ) {
                            searchViewModel.closeArtistTracks()
                        } else if (!deletePlaylist && deleteAllTracks &&
                            searchViewModel.isDownloadedTracksScreen &&
                            searchViewModel.currentScreenTitle == current.playlist.title
                        ) {
                            searchViewModel.openLocalPlaylist(current.playlist.copy(trackPaths = emptyList()))
                        }
                    }
                )

                is AppDialog.DeleteTrack -> DeleteTrackConfirmDialog(
                    target = current,
                    onDismiss = { dialog = null },
                    onConfirm = {
                        dialog = null
                        searchViewModel.deleteTrack(
                            trackId = current.trackId,
                            trackTitle = current.title,
                            artistName = current.artist
                        )
                    }
                )
            }

            if (showYamSyncDialog) {
                io.github.audiz.ui.sync.YamSyncDialog(
                    syncManager = searchViewModel.yamSyncManager,
                    onDismiss = { showYamSyncDialog = false }
                )
            }

            val downloadReport = searchViewModel.lastPlaylistDownloadReport
            if (downloadReport != null && downloadReport.failedTracks.isNotEmpty()) {
                PlaylistDownloadReportDialog(
                    report = downloadReport,
                    onDismiss = { searchViewModel.dismissPlaylistDownloadReport() }
                )
            }

            versionTrack?.let { track ->
                val current = playerState.takeIf { searchViewModel.playerTrackId == track.id }
                io.github.audiz.ui.TrackSourcePickerDialog(
                    track, searchViewModel.versionSearch, current?.audioLabel(), current?.bitrate,
                    picker = trackers.picker,
                ) { versionTrack = null }
            }
            io.github.audiz.ui.YoutubeRetryDialog { youtubeSettings = true }
            if (trackers.isOpen && !trackerSettings && !youtubeSettings) {
                BackHandler(enabled = trackers.picker.state == null, onBack = trackers::close)
                io.github.audiz.ui.TorrentPickerDialog(trackers.picker)
                io.github.audiz.ui.TorrentSearchScreen(
                    query = trackers.query,
                    onQueryChange = trackers::edit,
                    results = trackers.results,
                    searching = trackers.searching,
                    direct = trackers.directRuTracker,
                    quality = trackers.qualityFilter,
                    onTracker = trackers::selectTracker,
                    loginRequired = trackers.loginRequired,
                    onAccount = { trackerSettings = true },
                    error = trackers.error,
                    engineReport = trackers.engineReport,
                    fallbackQuery = trackers.fallbackQuery,
                    onSearch = trackers::search,
                    onDownload = { trackers.chooseFiles(it) },
                    onDelete = { trackers.deleteCache(it) },
                    onDownloadMagnet = { trackers.downloadMagnet(it) },
                    onClose = { trackers.close() },
                )
            }
            }
        }
        }
    }
}
}

@Composable
private fun PlaylistDownloadReportDialog(
    report: io.github.audiz.playlist.PlaylistDownloadReport,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Не удалось скачать: ${report.failedTracks.size}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Плейлист «${report.playlistTitle}»: скачано ${report.newlyDownloadedCount}, уже на диске ${report.alreadyOnDiskCount}, недоступно ${report.failedTracks.size} из ${report.totalCount}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                report.failedTracks.forEach { item ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val label = if (item.artist.isNotBlank()) "${item.artist} — ${item.title}" else item.title
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = item.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
            ) {
                Text("Понятно")
            }
        }
    )
}

@Composable
private fun DeleteTrackConfirmDialog(
    target: AppDialog.DeleteTrack,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val trackDesc = buildString {
        append("«${target.title.ifBlank { "Без названия" }}»")
        if (target.artist.isNotBlank()) {
            append(" (${target.artist})")
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = "Удаление файла с диска",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(
                text = "Вы действительно хотите удалить аудиофайл $trackDesc из памяти устройства? Это действие нельзя отменить.",
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Text("Удалить")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
