package io.github.audiz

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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.zIndex
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.text.font.FontWeight
import io.github.audiz.ui.AppDialog
import io.github.audiz.ui.AppNotificationController
import io.github.audiz.ui.AppNotificationKind
import io.github.audiz.ui.AppNotificationOverlay
import io.github.audiz.ui.classifyNotificationKind
import io.github.audiz.ui.rememberAppNavigationState
import io.github.audiz.ui.SearchInputField
import io.github.audiz.ui.SearchResultsList
import io.github.audiz.ui.ArtistTracksList
import io.github.audiz.ui.HomeHub
import io.github.audiz.ui.HomeHubActions
import io.github.audiz.ui.HomeHubUiState
import io.github.audiz.ui.HomeHeroCoverBackdrop
import io.github.audiz.ui.rememberSystemInDarkTheme
import io.github.audiz.ui.rememberCoverBitmap
import io.github.audiz.ui.CollectionsShowcaseScreen
import io.github.audiz.addons.AiFilterMode
import io.github.audiz.search.SearchSource
import io.github.audiz.ui.LocalAiBlacklist
import io.github.audiz.ui.LocalBackgroundPattern
import io.github.audiz.ui.LocalCustomWallpaper
import io.github.audiz.ui.appWallpaper
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import io.github.audiz.ui.PlayerBar
import io.github.audiz.player.PlayerActions
import io.github.audiz.ui.AppAccentColor
import io.github.audiz.ui.buildAppColorScheme
import io.github.audiz.ui.CarPlayerLayout
import io.github.audiz.ui.SplitPlayerLayout
import io.github.audiz.ui.MobileFullPlayerSheet
import io.github.audiz.ui.clipAboveMiniPlayer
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

    val supportScope = rememberCoroutineScope()
    val starPromptManager = remember { io.github.audiz.support.StarPromptManager() }

    // 🔄 Фоновая проверка новой версии (ошибки сети игнорируются)
    val updateManager = remember { io.github.audiz.update.UpdateManager() }
    LaunchedEffect(updateManager.nextCheckAt) {
        updateManager.nextCheckAt?.let { scheduledAt ->
            delay((scheduledAt - currentTimeMillis()).coerceAtLeast(0L))
        }
        updateManager.checkForUpdates()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        supportScope.launch { updateManager.checkForUpdates() }
    }

    LaunchedEffect(Unit) {
        DeepLinkHandler.pendingTrackId.collect { trackId ->
            if (trackId != null) {
                DeepLinkHandler.consumeTrackId()
                searchViewModel.playTrackByExternalId(trackId)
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

    val accentShade = searchViewModel.accentShade
    val accentTone = searchViewModel.accentTone
    val colors = remember(isDarkTheme, selectedAccent, accentShade, accentTone) {
        buildAppColorScheme(isDarkTheme, selectedAccent, shade = accentShade, tone = accentTone)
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

    val customWallpaper by produceState<ImageBitmap?>(null, searchViewModel.wallpaperCoordinator.customWallpaperBytes) {
        val bytes = searchViewModel.wallpaperCoordinator.customWallpaperBytes
        value = if (bytes == null) {
            null
        } else {
            withContext(DispatcherIO) {
                try {
                    bytes.decodeToImageBitmap()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    CompositionLocalProvider(
        LocalAiBlacklist provides searchViewModel.aiFilterCoordinator.aiBlacklist.takeIf {
            searchViewModel.aiFilterCoordinator.aiFilterMode != AiFilterMode.OFF
        },
        LocalBackgroundPattern provides searchViewModel.wallpaperCoordinator.backgroundPattern,
        LocalCustomWallpaper provides customWallpaper,
        io.github.audiz.ui.LocalTrackTitleMarqueeMode provides searchViewModel.trackTitleMarqueeMode,
        io.github.audiz.ui.LocalLikedTrackIds provides searchViewModel.likedTrackIds,
        io.github.audiz.ui.LocalIsTrackLiked provides { track ->
            searchViewModel.likesRevision
            searchViewModel.isTrackLiked(track)
        },
        io.github.audiz.ui.LocalPlaylistTrackKeys provides playlistTrackKeys,
        io.github.audiz.ui.LocalToggleTrackLike provides searchViewModel::toggleLikeTrack,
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
            val isSearchVisible = searchViewModel.searchResult != null || searchViewModel.activeSearchQuery != null
            val nav = rememberAppNavigationState(
                initialMobilePlayerExpanded = searchViewModel.settingsManager.isMobilePlayerExpanded,
                onPersistMobilePlayerExpanded = searchViewModel.settingsManager::saveMobilePlayerExpanded,
            )
            var appTopInRoot by remember { mutableFloatStateOf(0f) }
            var miniPlayerTopInRoot by remember { mutableStateOf<Float?>(null) }
            val homeScrollState = rememberScrollState()
            val collectionsGridState = rememberLazyGridState()

            var dialog by remember { mutableStateOf<AppDialog?>(null) }
            // Не входит в [dialog]: открывается и по входящей ссылке поверх любого открытого окна.
            var showYamSyncDialog by remember { mutableStateOf(false) }

            val notifications = remember { AppNotificationController() }

            LaunchedEffect(searchViewModel) {
                searchViewModel.messages.collectLatest { message ->
                    val kind = classifyNotificationKind(message)
                    notifications.show(
                        rawMessage = message,
                        kind = kind,
                        onClick = if (kind == AppNotificationKind.ERROR) {
                            { dialog = AppDialog.Logs }
                        } else null,
                    )
                }
            }

            LaunchedEffect(searchViewModel) {
                // Фильтрация по текущему треку уже выполняется в PlaybackManager.
                searchViewModel.playbackManager.streamReadFailures.collectLatest {
                    notifications.show(
                        rawMessage = "Нет связи с аудиосервером — трек не загружается",
                        kind = AppNotificationKind.WARNING,
                        autoDismissMs = 5_500L,
                    )
                }
            }

            LaunchedEffect(searchViewModel) {
                searchViewModel.playbackErrors.collectLatest { message ->
                    notifications.show(
                        rawMessage = message,
                        kind = AppNotificationKind.ERROR,
                        onClick = { dialog = AppDialog.Logs },
                        autoDismissMs = 6_000L,
                    )
                }
            }

            LaunchedEffect(searchViewModel.errorMessage) {
                val error = searchViewModel.errorMessage ?: return@LaunchedEffect
                val isMissingFilesError = error.contains("YamSync", ignoreCase = true) ||
                    error.contains("не найдены на устройстве", ignoreCase = true) ||
                    error.contains("не скачаны", ignoreCase = true)
                notifications.show(
                    rawMessage = error,
                    kind = AppNotificationKind.ERROR,
                    actionLabel = if (isMissingFilesError) "YamSync" else null,
                    onAction = if (isMissingFilesError) {
                        { showYamSyncDialog = true }
                    } else null,
                    onClick = { dialog = AppDialog.Logs },
                    autoDismissMs = 6_500L,
                )
                searchViewModel.errorMessage = null
            }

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
            val isCarUi = searchViewModel.uiMode == "car"
            val isMobileUi = searchViewModel.isMobileUi
            val usesCompactFullPlayer = isCarUi || isLandscapeMobile
            var isCarPanelOpen by remember(isCarUi) { mutableStateOf(false) }

            LaunchedEffect(isLandscapeMobile) {
                if (isLandscapeMobile) {
                    snapshotFlow { searchViewModel.hasPlaybackQueue }.first { it }
                    searchViewModel.openQueueView()
                }
            }

            val playerState = searchViewModel.playerUiState(showWavePreview = !showTracksScreen).copy(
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
                    if (isCarUi) isCarPanelOpen = true
                } else if (isMobileUi && fromPlayer) {
                    searchViewModel.openQueueView(TracksListOrigin.MOBILE_PLAYER)
                    nav.updateMobilePlayerExpanded(false)
                } else {
                    searchViewModel.openQueueView(TracksListOrigin.HOME)
                }
            }

            val playerActions = PlayerActions(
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
                onShareTrack = searchViewModel::shareCurrentTrack,
                onOpenLyrics = { dialog = AppDialog.Lyrics },
                onOpenTrackInfo = { dialog = AppDialog.TrackInfo },
                onAddToPlaylist = {
                    searchViewModel.playerActionTrack()?.let { dialog = AppDialog.AddToPlaylist(it) }
                },
                onToggleFavorite = if (playerState.hasTrackCandidate) {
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
                onOpenWaveThemes = { dialog = AppDialog.WaveThemes() },
                onMobilePlayerDrag = { top ->
                    nav.isDraggingMobilePlayerOpen = true
                    nav.mobilePlayerDragTop = top?.minus(appTopInRoot)
                },
                onMobilePlayerDragEnd = { open ->
                    if (open) nav.updateMobilePlayerExpanded(true)
                    nav.isDraggingMobilePlayerOpen = false
                }
            )

            val mainContent: @Composable () -> Unit = {
                val effectiveHeroCoverUri = searchViewModel.pinnedHomeHeroCoverUri ?: playerState.coverUri
                val loadedHeroCover = rememberCoverBitmap(effectiveHeroCoverUri, size = 600)
                var displayedHeroCover by remember { mutableStateOf(loadedHeroCover) }
                LaunchedEffect(loadedHeroCover, effectiveHeroCoverUri) {
                    if (loadedHeroCover != null) {
                        displayedHeroCover = loadedHeroCover
                    } else if (effectiveHeroCoverUri.isNullOrBlank()) {
                        displayedHeroCover = null
                    }
                }
                val isHomeHeroVisible = !showTracksScreen && !isSearchVisible && !nav.showCollections
                val showHeroCoverBackdrop = isHomeHeroVisible && displayedHeroCover != null &&
                    searchViewModel.isHomeHeroBackdropEnabled
                var mainContentTopInRoot by remember { mutableStateOf(0f) }
                var quickAccessTopInRoot by remember { mutableStateOf<Float?>(null) }
                val density = LocalDensity.current

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { mainContentTopInRoot = it.positionInRoot().y }
                ) {
                    if (isHomeHeroVisible) {
                        val defaultHeightPx = with(density) { DEFAULT_HOME_HERO_BACKDROP_HEIGHT.toPx() }
                        val quickTop = quickAccessTopInRoot
                        val measuredUnscrolledPx = if (quickTop != null) {
                            quickTop - mainContentTopInRoot + homeScrollState.value
                        } else {
                            defaultHeightPx
                        }
                        val unscrolledHeightPx = maxOf(measuredUnscrolledPx, defaultHeightPx)
                        val visibleHeightPx = (unscrolledHeightPx - homeScrollState.value).coerceAtLeast(0f)
                        // key: при переключении настройки состояние анимации фона создаётся заново.
                        key(searchViewModel.isHomeHeroBackdropEnabled) {
                            HomeHeroCoverBackdrop(
                                coverBitmap = displayedHeroCover.takeIf { showHeroCoverBackdrop },
                                heightDp = with(density) { visibleHeightPx.toDp() },
                                unscrolledHeightDp = with(density) { unscrolledHeightPx.toDp() },
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = if (showTracksScreen) 8.dp else 16.dp)
                            .padding(top = if (showTracksScreen) 6.dp else 16.dp)
                    ) {
                        if (!showTracksScreen) {
                            BackHandler(enabled = isSearchVisible || nav.showCollections) {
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
                                            newReleases = searchViewModel.combinedNewReleases,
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
                                                searchViewModel.openNewRelease(release, origin = TracksListOrigin.COLLECTIONS)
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
                                        LaunchedEffect(searchViewModel.editorialPlaylists.size) {
                                            if (searchViewModel.editorialPlaylists.isNotEmpty()) {
                                                searchViewModel.refreshHomeFreshTracks()
                                            }
                                        }
                                        HomeHub(
                                            state = HomeHubUiState(
                                                homeLayout = searchViewModel.homeLayout,
                                                homeFreshTracks = searchViewModel.homeFreshTracks,
                                                canReshuffleHomeFreshTracks = searchViewModel.canReshuffleHomeFreshTracks,
                                                editorialCharts = searchViewModel.editorialCharts,
                                                editorialNewReleases = searchViewModel.combinedNewReleases,
                                                lastSession = searchViewModel.playbackSessionManager.currentSession,
                                                isHomeRowCoversEnabled = searchViewModel.isHomeRowCoversEnabled,
                                                isHomeRowCoversPinned = searchViewModel.isHomeRowCoversPinned,
                                                pinnedHomeQuickCoverUri = searchViewModel.pinnedHomeQuickCoverUri,
                                                pinnedHomeSecondaryCoverUri = searchViewModel.pinnedHomeSecondaryCoverUri,
                                                latestHistoryCoverUri = searchViewModel.latestHistoryCoverUri,
                                                musicStoragePath = searchViewModel.musicStoragePath,
                                                likedTracksCount = searchViewModel.likedTracksCount,
                                                playerTrackId = searchViewModel.playerTrackId,
                                                playerIsPlaying = searchViewModel.playerIsPlaying,
                                                playerIsPaused = searchViewModel.playerIsPaused,
                                                playerCoverUri = searchViewModel.playerCoverUri,
                                                isCurrentTrackLiked = searchViewModel.isCurrentTrackLiked,
                                                isWaveMode = searchViewModel.isWaveMode,
                                                isWaveLoading = searchViewModel.isWaveLoading,
                                                isPlayingUpNextTrack = searchViewModel.playbackManager.isPlayingUpNextTrack,
                                                currentWaveTrack = searchViewModel.currentWaveTrack,
                                                currentWaveSeeds = searchViewModel.currentWaveSeeds,
                                                activeWaveSource = searchViewModel.activeWaveSource,
                                                isWaveFallback = searchViewModel.isWaveFallback,
                                                currentWaveDisplay = searchViewModel.currentWaveDisplay,
                                                currentWaveTitle = searchViewModel.currentWaveTitle,
                                                isAiWaveReady = searchViewModel.isAiWaveReady,
                                                yamSyncConnectionState = searchViewModel.yamSyncManager.connectionState,
                                                customMediaSources = searchViewModel.customMediaSources,
                                                localPlaylists = searchViewModel.localPlaylists,
                                            ),
                                            actions = HomeHubActions(
                                                onFetchPlaylistTracksForHome = searchViewModel.homeMediaCoordinator::fetchPlaylistTracksForHome,
                                                onResolveCurrentLikesCoverUri = searchViewModel.homeMediaCoordinator::resolveCurrentLikesCoverUri,
                                                onResolveCachedHistoryCoverUri = searchViewModel.homeMediaCoordinator::resolveCachedHistoryCoverUri,
                                                onResumeLastSession = searchViewModel::resumeLastSession,
                                                onLoadChart = { chart -> searchViewModel.loadChart(chart, origin = TracksListOrigin.HOME) },
                                                onLoadPlaylist = { playlist -> searchViewModel.loadPlaylist(playlist, origin = TracksListOrigin.HOME) },
                                                onOpenNewRelease = { release -> searchViewModel.openNewRelease(release, origin = TracksListOrigin.HOME) },
                                                onTogglePlayPause = searchViewModel::togglePlayPause,
                                                onPlayHomeFreshTrack = searchViewModel::playHomeFreshTrack,
                                                onReshuffleHomeFreshTracks = searchViewModel::reshuffleHomeFreshTracks,
                                                onAddToUpNext = { track -> searchViewModel.addToUpNext(track) },
                                                onLoadDownloadedTracksPlaylist = { searchViewModel.loadDownloadedTracksPlaylist() },
                                                onLoadLikesPlaylist = { searchViewModel.loadLikesPlaylist() },
                                                onLoadHistory = { searchViewModel.loadHistory() },
                                                onOpenFolderPlaylist = { path, name, source ->
                                                    searchViewModel.openFolderPlaylist(
                                                        path, name, source, isRecursive = true, origin = TracksListOrigin.HOME,
                                                    )
                                                },
                                                onOpenCustomSource = searchViewModel::openCustomSource,
                                                onOpenLocalPlaylist = searchViewModel::openLocalPlaylist,
                                                onAddCustomSource = { path -> searchViewModel.addCustomSource(path) },
                                            ),
                                            scrollState = homeScrollState,
                                            hasHeroCover = showHeroCoverBackdrop,
                                            onAddToPlaylist = { track -> dialog = AppDialog.AddToPlaylist(track) },
                                            onQuickAccessTopInRoot = { quickAccessTopInRoot = it },
                                            onOpenMediaLibrary = {
                                                searchViewModel.resetBrowsedFolder()
                                                dialog = AppDialog.MediaLibrary
                                            },
                                            onOpenDevices = { showYamSyncDialog = true },
                                            onOpenWaveThemes = { dialog = AppDialog.WaveThemes() },
                                            onOpenAiWave = { dialog = AppDialog.WaveThemes(focusAiPrompt = true) },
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

                            Spacer(modifier = Modifier.height(if (isSearchVisible) 8.dp else 16.dp))

                            if (searchViewModel.searchResult != null || searchViewModel.activeSearchQuery != null) {
                                SearchSourceSelectorRow(
                                    selectedSource = searchViewModel.searchSource,
                                    isYouTubeEnabled = searchViewModel.isYouTubeEnabled,
                                    isSoundCloudEnabled = searchViewModel.isSoundCloudEnabled,
                                    onSelectSource = searchViewModel::selectSearchSource,
                                )
                            }

                            searchViewModel.searchResult?.let { response ->
                                SearchResultsList(
                                    result = response,
                                    onArtistClick = { artistId ->
                                        val artistName = response.items.firstOrNull { it.artist?.id == artistId }?.artist?.name
                                        searchViewModel.loadArtistTracks(artistId, artistName)
                                    },
                                    onPlaylistClick = { playlist ->
                                        searchViewModel.loadPlaylist(playlist)
                                    },
                                    onAlbumClick = { albumId, albumTitle ->
                                        searchViewModel.loadAlbumTracks(albumId, albumTitle)
                                    },
                                    isTrackDownloading = searchViewModel.isTrackDownloading,
                                    downloadingTrackId = searchViewModel.downloadingTrackId,
                                    onDownloadTrack = { trackId, trackTitle, artistName ->
                                        searchViewModel.downloadTrack(trackId, trackTitle, artistName)
                                    },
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
                                    isTrackDownloaded = { artist, title -> searchViewModel.isTrackDownloaded(artist, title) },
                                    isTrackInPlaylist = { searchViewModel.isTrackInAnyPlaylist(it) },
                                    onDeleteTrack = { trackId, trackTitle, artistName ->
                                        dialog = AppDialog.DeleteTrack(trackId, trackTitle, artistName)
                                    },
                                    onAddToPlaylist = { track -> dialog = AppDialog.AddToPlaylist(track) },
                                    searchSource = searchViewModel.searchSource,
                                    isYouTubeEnabled = searchViewModel.isYouTubeEnabled,
                                    isSoundCloudEnabled = searchViewModel.isSoundCloudEnabled,
                                    onSelectSearchSource = searchViewModel::selectSearchSource,
                                )
                            }
                        }
                    } else {
                        val isBackGoingToFolderBrowser = searchViewModel.tracksListOrigin == TracksListOrigin.FOLDER_BROWSER && searchViewModel.activeBrowsedFolderSource != null
                        val isBackGoingToMobilePlayer = isMobileUi && searchViewModel.tracksListOrigin == TracksListOrigin.MOBILE_PLAYER

                        val isBackGoingToMediaLibrary = searchViewModel.tracksListOrigin == TracksListOrigin.MEDIA_LIBRARY

                        val goBackFromTracks: () -> Unit = {
                            when {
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
                        BackHandler(enabled = showTracksScreen, onBack = goBackFromTracks)

                        ArtistTracksList(
                            contentPadding = PaddingValues(bottom = if (isCarUi) 0.dp else 16.dp),
                            onQueuePlaylistTrack = { track -> searchViewModel.addToUpNext(track) },
                            onManagePlaylistTrackRemoval = { track -> dialog = AppDialog.PlayerTrackRemoval(track) },
                            isPlaybackQueue = !searchViewModel.isPreviewingTrackList,
                            chartPositions = searchViewModel.chartTrackPositions,
                            scrollToTrackRequest = searchViewModel.queueScrollRequest,
                            onScrollToTrackHandled = searchViewModel::consumeQueueScrollRequest,
                            highlightedTrackId = searchViewModel.highlightedTrackId,
                            tracks = displayedTracks,
                            canLoadMore = !isWaveQueue && searchViewModel.canLoadMore,
                            onLoadMore = { searchViewModel.loadNextPage() },
                            onBackClick = goBackFromTracks,
                            onPlayTrack = { trackId, trackTitle, artistName ->
                                searchViewModel.playTrackFromDisplayedList(trackId, trackTitle, artistName)
                            },
                            playingTrackId = searchViewModel.playerTrackId,
                            isPlaying = searchViewModel.playerIsPlaying,
                            isPaused = searchViewModel.playerIsPaused,
                            onTogglePlayPause = { searchViewModel.togglePlayPause() },
                            totalTracksCount = if (isWaveQueue) displayedTracks.size else searchViewModel.totalTracksCount,
                            isLoading = if (isWaveQueue) searchViewModel.isWaveLoading else searchViewModel.isLoading,
                            isLoadingAllPages = !isWaveQueue && searchViewModel.isLoadingAllPages,
                            onLoadAllClick = { searchViewModel.loadAllRemainingPages() },
                            title = searchViewModel.currentScreenTitle,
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
                            onDownloadAllTracks = if (!isWaveQueue && !searchViewModel.isDownloadedTracksScreen) {
                                { searchViewModel.downloadCurrentTrackListToLocal() }
                            } else null,
                            onDownloadSelectedTracks = if (!isWaveQueue && !searchViewModel.isDownloadedTracksScreen) {
                                { selected -> searchViewModel.downloadSelectedTracksToLocal(selected) }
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
                bottomBar = {
                    if (!usesCompactFullPlayer) Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (isMobileUi) 10.dp else 16.dp)
                            .padding(bottom = if (isMobileUi) 6.dp else 16.dp)
                    ) {
                        io.github.audiz.ui.StarSupportPrompt(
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
                            state = playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
                            actions = playerActions,
                            modifier = if (isMobileUi) {
                                Modifier.onGloballyPositioned { miniPlayerTopInRoot = it.positionInRoot().y }
                            } else Modifier,
                        )
                    }
                }
            ) { paddingValues ->
                if (isCarUi) {
                    CarPlayerLayout(
                        state = playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
                        actions = playerActions,
                        isPanelOpen = isCarPanelOpen,
                        onPanelOpenChange = { isCarPanelOpen = it },
                        modifier = Modifier.padding(paddingValues),
                        content = mainContent,
                    )
                } else if (isLandscapeMobile) {
                    SplitPlayerLayout(
                        state = playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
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
                                state = playerState.copy(currentPositionMs = searchViewModel.playerPositionMs),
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
                                planSwipe = playback::planSwipe,
                                onCommitSwipe = playback::commitSwipe,
                                findSwipeCoverFile = playback::findSwipeCoverFile,
                            )
                        }
                    }
                }
            }

            AppDialogsHost(
                searchViewModel = searchViewModel,
                customWallpaper = customWallpaper,
                nav = nav,
                dialog = dialog,
                onDialogChange = { dialog = it },
                showYamSyncDialog = showYamSyncDialog,
                onShowYamSyncDialogChange = { showYamSyncDialog = it },
                playerState = playerState,
                playerActions = playerActions,
                isLandscapeMobile = isLandscapeMobile,
                openPlayingPlaylist = openPlayingPlaylist,
                supportScope = supportScope,
                starPromptManager = starPromptManager,
            )

            AppNotificationOverlay(
                controller = notifications,
                modifier = Modifier.align(Alignment.TopCenter).zIndex(100f),
            )
            }
        }
        }
    }
}
}

@Composable
private fun SearchSourceSelectorRow(
    selectedSource: SearchSource,
    isYouTubeEnabled: Boolean,
    isSoundCloudEnabled: Boolean,
    onSelectSource: (SearchSource) -> Unit,
) {
    val sources = remember(isYouTubeEnabled, isSoundCloudEnabled) {
        buildList {
            add(SearchSource.YANDEX to "Яндекс")
            if (isSoundCloudEnabled) add(SearchSource.SOUNDCLOUD to "SoundCloud")
            if (isYouTubeEnabled) add(SearchSource.YOUTUBE to "YouTube Music")
            add(SearchSource.LOCAL to "На диске")
        }
    }

    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            sources.forEach { (source, label) ->
                val selected = selectedSource == source
                Surface(
                    onClick = { onSelectSource(source) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    },
                    border = if (selected) null else BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                    ),
                    modifier = Modifier
                        .height(28.dp)
                        .pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
