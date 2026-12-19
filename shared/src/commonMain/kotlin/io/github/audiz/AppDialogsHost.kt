package io.github.audiz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.player.PlayerActions
import io.github.audiz.player.PlayerUiState
import io.github.audiz.playlist.PlaylistDownloadReport
import io.github.audiz.support.StarPromptManager
import io.github.audiz.ui.AddToPlaylistActions
import io.github.audiz.ui.AddToPlaylistDialog
import io.github.audiz.ui.AddToPlaylistUiState
import io.github.audiz.ui.AppDialog
import io.github.audiz.ui.AppNavigationState
import io.github.audiz.ui.EqualizerDialog
import io.github.audiz.ui.LogsDialog
import io.github.audiz.ui.LyricsDialog
import io.github.audiz.ui.PlayerTrackRemovalDialog
import io.github.audiz.ui.PlaylistsDialog
import io.github.audiz.ui.PlaylistsDialogActions
import io.github.audiz.ui.PlaylistsDialogUiState
import io.github.audiz.ui.SettingsActions
import io.github.audiz.ui.SettingsDialog
import io.github.audiz.ui.SettingsState
import io.github.audiz.ui.TrackInfoDialog
import io.github.audiz.ui.UpNextDialog
import io.github.audiz.ui.WaveThemesActions
import io.github.audiz.ui.WaveThemesDialog
import io.github.audiz.ui.WaveThemesUiState
import io.github.audiz.ui.playlists.DeletePlaylistConfirmDialog
import io.github.audiz.ui.sync.YamSyncDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun AppDialogsHost(
    searchViewModel: SearchViewModel,
    customWallpaper: ImageBitmap?,
    nav: AppNavigationState,
    dialog: AppDialog?,
    onDialogChange: (AppDialog?) -> Unit,
    showYamSyncDialog: Boolean,
    onShowYamSyncDialogChange: (Boolean) -> Unit,
    playerState: PlayerUiState,
    playerActions: PlayerActions,
    isLandscapeMobile: Boolean,
    openPlayingPlaylist: () -> Unit,
    supportScope: CoroutineScope,
    starPromptManager: StarPromptManager,
) {
    val chooseWallpaper = rememberWallpaperPicker(
        onResult = searchViewModel.wallpaperCoordinator::setCustomWallpaper,
        onUnavailable = searchViewModel.wallpaperCoordinator::showWallpaperPickerUnavailable,
    )
    val aiTokenUsage by searchViewModel.aiTokenUsageStatsFlow.collectAsState()
    var openWaveSectionOnShow by remember { mutableStateOf(false) }

    SettingsDialog(
        visible = nav.settingsExpanded,
        openWaveSectionOnShow = openWaveSectionOnShow,
        state = SettingsState(
            isRecordToDiskActive = searchViewModel.isRecordToDiskActive,
            isRecordOnlyListenedActive = searchViewModel.isRecordOnlyListenedActive,
            selectedQuality = searchViewModel.selectedQuality,
            appTheme = searchViewModel.appTheme,
            accentColor = searchViewModel.accentColor,
            accentShade = searchViewModel.accentShade,
            accentTone = searchViewModel.accentTone,
            backgroundPattern = searchViewModel.wallpaperCoordinator.backgroundPattern,
            customWallpaper = customWallpaper,
            isWallpaperImporting = searchViewModel.wallpaperCoordinator.isWallpaperImporting,
            wallpaperImportError = searchViewModel.wallpaperCoordinator.wallpaperImportError,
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
            isYouTubeVolumeNormalizationEnabled = searchViewModel.isYouTubeVolumeNormalizationEnabled,
            isYandexVolumeNormalizationEnabled = searchViewModel.isYandexVolumeNormalizationEnabled,
            youtubeLoudnessOffsetDb = searchViewModel.youtubeLoudnessOffsetDb,
            yandexLoudnessOffsetDb = searchViewModel.yandexLoudnessOffsetDb,
            isUiWatchdogActive = searchViewModel.isUiWatchdogActive,
            hasPlusSubscription = searchViewModel.hasPlusSubscription,
            aiFilterMode = searchViewModel.aiFilterCoordinator.aiFilterMode,
            aiBlacklistVersion = searchViewModel.aiFilterCoordinator.aiBlacklist?.version,
            waveLoopProtectionEnabled = searchViewModel.waveLoopProtectionEnabled,
            waveLoopHistoryLimit = searchViewModel.waveLoopHistoryLimit,
            waveSoundCloudEnabled = searchViewModel.waveSoundCloudEnabled,
            isSpectrumVisualizerEnabled = searchViewModel.isSpectrumVisualizerEnabled,
            isLyricsTranslationEnabled = searchViewModel.isLyricsTranslationEnabled,
            trackTitleMarqueeMode = searchViewModel.trackTitleMarqueeMode,
            isHomeHeroBackdropEnabled = searchViewModel.isHomeHeroBackdropEnabled,
            isHomeHeroCoverPinned = searchViewModel.isHomeHeroCoverPinned,
            canPinHomeHeroCover = searchViewModel.isHomeHeroCoverPinned || !playerState.coverUri.isNullOrBlank(),
            isHomeRowCoversEnabled = searchViewModel.isHomeRowCoversEnabled,
            isHomeRowCoversPinned = searchViewModel.isHomeRowCoversPinned,
            homeLayout = searchViewModel.homeLayout,
            isYouTubeEnabled = searchViewModel.isYouTubeEnabled,
            isSoundCloudEnabled = searchViewModel.isSoundCloudEnabled,
            proxySettings = searchViewModel.proxySettings,
            isTestingProxy = searchViewModel.isTestingProxy,
            proxyTestResult = searchViewModel.proxyTestResult,
            isTestingYouTubeRadio = searchViewModel.isTestingYouTubeRadio,
            youTubeRadioTestResult = searchViewModel.youTubeRadioTestResult,
            tasteStatistics = searchViewModel.tasteStatistics,
            isTasteStatisticsLoading = searchViewModel.isTasteStatisticsLoading,
            isTasteExporting = searchViewModel.isTasteExporting,
            tasteExportPath = searchViewModel.tasteExportPath,
            tasteExportMessage = searchViewModel.tasteExportMessage,
            aiWaveSettings = searchViewModel.aiWaveSettings,
            aiTokenUsageStats = aiTokenUsage,
            testingAiProviderId = searchViewModel.testingAiProviderId,
            aiProviderTestResults = searchViewModel.aiProviderTestResults,
        ),
        actions = SettingsActions(
            onClose = {
                nav.settingsExpanded = false
                openWaveSectionOnShow = false
            },
            onToggleRecordToDisk = { searchViewModel.toggleRecordToDisk(it) },
            onToggleRecordOnlyListened = { searchViewModel.toggleRecordOnlyListened(it) },
            onSaveQuality = { searchViewModel.saveQuality(it) },
            onSaveTheme = { searchViewModel.saveTheme(it) },
            onSaveAccentColor = { searchViewModel.saveAccentColor(it) },
            onChangeAccentShade = { shade, persist -> searchViewModel.updateAccentShade(shade, persist) },
            onChangeAccentTone = { tone, persist -> searchViewModel.updateAccentTone(tone, persist) },
            onSaveBackgroundPattern = searchViewModel.wallpaperCoordinator::saveBackgroundPattern,
            onChooseWallpaper = chooseWallpaper,
            onSaveMusicPath = { searchViewModel.saveMusicPath(it) },
            onSaveToken = { token, onComplete -> searchViewModel.saveNewToken(token, onComplete) },
            onClearAuthStatus = { searchViewModel.authStatusMessage = null },
            onFetchYnisonSession = { searchViewModel.fetchYnisonSession() },
            onClearPlaylistsCache = { searchViewModel.clearPlaylistsCache() },
            onClearAllDownloadedMusic = { searchViewModel.clearAllDownloadedMusic() },
            onOpenEqualizer = { tab ->
                nav.settingsExpanded = false
                onDialogChange(AppDialog.Equalizer(initialTab = tab))
            },
            onOpenLogs = {
                nav.settingsExpanded = false
                onDialogChange(AppDialog.Logs)
            },
            onSaveUiMode = { searchViewModel.saveUiMode(it) },
            onSaveCrossfade = { searchViewModel.changeCrossfade(it) },
            onToggleYouTubeVolumeNormalization = { searchViewModel.toggleYouTubeVolumeNormalization(it) },
            onToggleYandexVolumeNormalization = { searchViewModel.toggleYandexVolumeNormalization(it) },
            onSaveYouTubeLoudnessOffsetDb = { searchViewModel.setYouTubeLoudnessOffsetDb(it) },
            onSaveYandexLoudnessOffsetDb = { searchViewModel.setYandexLoudnessOffsetDb(it) },
            onToggleUiWatchdog = { searchViewModel.toggleUiWatchdog(it) },
            onRefreshPlusSubscription = { searchViewModel.refreshPlusSubscription() },
            onProjectOpened = { supportScope.launch { starPromptManager.complete() } },
            onSaveAiFilterMode = searchViewModel.aiFilterCoordinator::saveMode,
            onToggleWaveLoopProtection = searchViewModel::setWaveLoopProtection,
            onSaveWaveLoopHistoryLimit = searchViewModel::saveWaveLoopHistoryLimit,
            onToggleWaveSoundCloud = searchViewModel::toggleWaveSoundCloud,
            onToggleSpectrumVisualizer = searchViewModel::toggleSpectrumVisualizer,
            onToggleLyricsTranslation = searchViewModel::toggleLyricsTranslation,
            onSaveTrackTitleMarqueeMode = searchViewModel::saveTrackTitleMarqueeMode,
            onToggleHomeHeroBackdrop = searchViewModel::toggleHomeHeroBackdrop,
            onToggleHomeHeroCoverPinned = { pinned ->
                searchViewModel.homeMediaCoordinator.toggleHomeHeroCoverPinned(pinned, playerState.coverUri)
            },
            onToggleHomeRowCovers = searchViewModel::toggleHomeRowCovers,
            onToggleHomeRowCoversPinned = searchViewModel.homeMediaCoordinator::toggleHomeRowCoversPinned,
            onSaveHomeLayout = searchViewModel::saveHomeLayout,
            onToggleYouTube = searchViewModel::setYouTubeEnabled,
            onToggleSoundCloud = searchViewModel::setSoundCloudEnabled,
            onSaveProxySettings = searchViewModel::saveProxySettings,
            onTestProxyConnection = searchViewModel::testProxyConnection,
            onTestYouTubeRadio = searchViewModel::testYouTubeRadio,
            onRefreshTasteStatistics = searchViewModel::refreshTasteStatistics,
            onExportWaveDiagnostics = searchViewModel::exportWaveDiagnostics,
            onPlayTasteTrackList = { tracks, startTrack ->
                searchViewModel.playStatisticsTrackList(tracks, startTrack)
            },
            onToggleTasteTrackLike = searchViewModel::toggleLikeTrack,
            onToggleAiWaveEnabled = searchViewModel::toggleAiWaveEnabled,
            onToggleAiBatchSanitizer = searchViewModel::toggleAiBatchSanitizer,
            onToggleAiSkipRecovery = searchViewModel::toggleAiSkipRecovery,
            onToggleAiDailyWaves = searchViewModel::toggleAiDailyWaves,
            onUpsertAiProvider = searchViewModel::upsertAiProvider,
            onRemoveAiProvider = searchViewModel::removeAiProvider,
            onToggleAiProviderEnabled = searchViewModel::toggleAiProviderEnabled,
            onMoveAiProvider = searchViewModel::moveAiProvider,
            onTestAiProvider = searchViewModel::testAiProviderConnection,
        )
    )

    when (val current = dialog) {
        null -> Unit

        is AppDialog.Equalizer -> EqualizerDialog(
            initialTab = current.initialTab,
            onDismissRequest = { onDialogChange(null) }
        )

        is AppDialog.UpNext -> UpNextDialog(
            state = searchViewModel.upNextState,
            currentTrackTitle = searchViewModel.playerTrackTitle,
            continuationTitle = searchViewModel.upNextContinuationTitle,
            hasPlaybackQueue = searchViewModel.hasPlaybackQueue,
            onMoveTo = { from, to -> searchViewModel.moveUpNextTo(from, to, refreshPreload = false) },
            onFinishReorder = searchViewModel::finishUpNextReorder,
            onMoveBy = searchViewModel::moveUpNext,
            onRemove = searchViewModel::removeFromUpNext,
            onClear = searchViewModel::clearUpNext,
            onDismiss = {
                onDialogChange(null)
                if (current.openedFromPlayer) nav.updateMobilePlayerExpanded(true)
            },
            onOpenPlaylist = openPlayingPlaylist
        )

        AppDialog.MediaLibrary -> PlaylistsDialog(
            state = PlaylistsDialogUiState(
                activeBrowsedFolderSource = searchViewModel.activeBrowsedFolderSource,
                activeBrowsedFolderPath = searchViewModel.activeBrowsedFolderPath,
                customMediaSources = searchViewModel.customMediaSources,
                localPlaylists = searchViewModel.localPlaylists,
                localMediaStatusMessage = searchViewModel.localMediaStatusMessage,
                isMobileUi = searchViewModel.isMobileUi,
                isAuthorized = searchViewModel.currentAccessToken.isNotBlank(),
                isUserPlaylistsLoading = searchViewModel.isUserPlaylistsLoading,
                userPlaylists = searchViewModel.userPlaylists,
                activePlaylistDownloadProgress = searchViewModel.activePlaylistDownloadProgress,
                playerTrackId = searchViewModel.playerTrackId,
                playerIsPlaying = searchViewModel.playerIsPlaying,
                playerIsPaused = searchViewModel.playerIsPaused,
            ),
            actions = PlaylistsDialogActions(
                onResetBrowsedFolder = searchViewModel::resetBrowsedFolder,
                onUpdateBrowsedFolder = { source, path ->
                    searchViewModel.activeBrowsedFolderSource = source
                    searchViewModel.activeBrowsedFolderPath = path
                },
                onBrowseFolder = searchViewModel.localMediaManager::browseFolderAsync,
                onPlayFolder = { path, name, source, recursive ->
                    searchViewModel.playFolder(
                        folderPath = path,
                        folderName = name,
                        source = source,
                        isRecursive = recursive,
                    )
                },
                onTogglePlayPause = searchViewModel::togglePlayPause,
                onPlaySingleLocalTrack = { track, tracks, folderName, folderPath, source ->
                    searchViewModel.playSingleLocalTrack(
                        track = track,
                        folderTracks = tracks,
                        folderName = folderName,
                        folderPath = folderPath,
                        source = source,
                    )
                },
                onAddToUpNext = { track -> searchViewModel.addToUpNext(track) },
                onAddCustomSource = searchViewModel::addCustomSource,
                onRemoveCustomSource = searchViewModel::removeCustomSource,
                onOpenCustomSource = searchViewModel::openCustomSource,
                onCountAvailableTracks = searchViewModel.localMediaManager::countAvailableTracks,
                onExportLocalPlaylist = searchViewModel::exportLocalPlaylist,
                onOpenLocalPlaylist = { playlist ->
                    searchViewModel.openLocalPlaylist(playlist)
                    searchViewModel.tracksListOrigin = TracksListOrigin.MEDIA_LIBRARY
                },
                onCreateLocalPlaylist = { title, desc -> searchViewModel.createLocalPlaylist(title, desc) },
                onRenameLocalPlaylist = searchViewModel::renameLocalPlaylist,
                onApplyLocalPlaylistRemoval = searchViewModel::applyLocalPlaylistRemoval,
                onOpenYandexPlaylist = { playlist ->
                    searchViewModel.loadPlaylist(playlist)
                    searchViewModel.tracksListOrigin = TracksListOrigin.MEDIA_LIBRARY
                },
                onDownloadYandexPlaylist = searchViewModel::downloadYandexPlaylistToLocal,
                onCancelPlaylistDownload = searchViewModel::cancelPlaylistDownload,
                onRenameYandexPlaylist = searchViewModel::renameYandexPlaylist,
            ),
            onDismiss = { onDialogChange(null) },
            selectedTab = nav.mediaLibraryTab,
            onTabSelected = { nav.mediaLibraryTab = it },
            onOpenSync = {
                onDialogChange(null)
                onShowYamSyncDialogChange(true)
            }
        )

        AppDialog.Logs -> LogsDialog(
            onDismiss = { onDialogChange(null) }
        )

        is AppDialog.WaveThemes -> {
            var pausedPlaybackForVoice by remember { mutableStateOf(false) }
            val currentTrackCandidate = searchViewModel.currentWaveTrackCandidate
            val recentKey = searchViewModel.recentThematicWaves.map { it.seeds }
            val personalKey = searchViewModel.personalWaveStations.toList()
            val genreAffinity = remember(
                recentKey,
                personalKey,
                searchViewModel.loadedTracks.size,
                searchViewModel.likedTrackIds.size,
                searchViewModel.wavePastTracks.size,
                currentTrackCandidate?.id,
            ) {
                searchViewModel.collectGenreAffinityWeights()
            }
            WaveThemesDialog(
                state = WaveThemesUiState(
                    recentThematicWaves = searchViewModel.recentThematicWaves,
                    personalWaveStations = searchViewModel.personalWaveStations,
                    suggestedWaveArtists = searchViewModel.suggestedWaveArtists,
                    currentWaveTrackCandidate = currentTrackCandidate,
                    waveCategories = searchViewModel.waveCategories,
                    currentWaveTitle = searchViewModel.currentWaveTitle,
                    currentWaveSeeds = searchViewModel.currentWaveSeeds,
                    activeWaveSource = searchViewModel.activeWaveSource,
                    isWaveFallback = searchViewModel.isWaveFallback,
                    isYouTubeEnabled = searchViewModel.isYouTubeEnabled,
                    isWaveMode = searchViewModel.isWaveMode,
                    isWaveLoading = searchViewModel.isWaveLoading,
                    isWaveCatalogLoading = searchViewModel.isWaveCatalogLoading,
                    canLoadCatalog = searchViewModel.currentAccessToken.isNotBlank(),
                    genreAffinity = genreAffinity,
                    isAiWaveReady = searchViewModel.isAiWaveReady,
                    hasAiCloudStt = searchViewModel.hasAiCloudStt,
                    isAiDailyWavesEnabled = searchViewModel.aiWaveSettings.enableDailyWaves,
                    isAiPlanningWave = searchViewModel.isAiPlanningWave,
                    aiDailyWaves = searchViewModel.aiDailyWaves,
                    isAiDailyWavesLoading = searchViewModel.isAiDailyWavesLoading,
                    aiDailyWavesError = searchViewModel.aiDailyWavesError,
                    initialFocusAiPrompt = current.focusAiPrompt,
                ),
                actions = WaveThemesActions(
                    onLoadCatalog = { forceRefresh -> searchViewModel.loadWaveCatalog(forceRefresh = forceRefresh) },
                    onStartThematicWave = { title, seeds -> searchViewModel.startThematicWave(title, seeds) },
                    onSelectWaveTheme = searchViewModel::selectWaveTheme,
                    onStartAiPromptWave = searchViewModel::startAiPromptWave,
                    onStartAiDailyWave = searchViewModel::startAiDailyWave,
                    onLoadAiDailyWaves = { forceRefresh -> searchViewModel.loadAiDailyWaves(forceRefresh = forceRefresh) },
                    onOpenAiWaveSettings = {
                        openWaveSectionOnShow = true
                        nav.settingsExpanded = true
                    },
                    onTranscribeVoicePrompt = searchViewModel::transcribeVoicePromptWav,
                    onVoiceRecordingChanged = { recording ->
                        if (recording) {
                            if (searchViewModel.playerIsPlaying && !searchViewModel.playerIsPaused) {
                                searchViewModel.togglePlayPause()
                                pausedPlaybackForVoice = true
                            }
                        } else if (pausedPlaybackForVoice) {
                            pausedPlaybackForVoice = false
                            if (searchViewModel.playerIsPlaying && searchViewModel.playerIsPaused) {
                                searchViewModel.togglePlayPause()
                            }
                        }
                    },
                ),
                onDismiss = { onDialogChange(null) },
            )
        }

        AppDialog.Lyrics -> LyricsDialog(
            state = playerState,
            positionProvider = { searchViewModel.playerPositionMs },
            isTranslationEnabled = searchViewModel.isLyricsTranslationEnabled,
            loadLyricsVariants = searchViewModel.trackDetailsCoordinator::loadTrackLyricsVariants,
            translateLyrics = searchViewModel.trackDetailsCoordinator::translateTrackLyrics,
            getSavedOffsetMs = searchViewModel.trackDetailsCoordinator::getLyricsOffsetMs,
            onOffsetChange = searchViewModel.trackDetailsCoordinator::setLyricsOffsetMs,
            getSavedVariantIndex = searchViewModel.trackDetailsCoordinator::getLyricsVariantIndex,
            onVariantIndexChange = searchViewModel.trackDetailsCoordinator::setLyricsVariantIndex,
            onSeek = playerActions.onSeek,
            onPlayPause = playerActions.onPlayPause,
            onDismiss = { onDialogChange(null) },
        )

        AppDialog.TrackInfo -> TrackInfoDialog(
            state = playerState,
            loadTrackInfo = searchViewModel.trackDetailsCoordinator::loadTrackExtendedInfo,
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
                onDialogChange(AppDialog.AddToPlaylist(simTrack))
            },
            onDismiss = { onDialogChange(null) },
        )

        is AppDialog.AddToPlaylist -> AddToPlaylistDialog(
            track = current.track,
            state = AddToPlaylistUiState(
                localPlaylists = searchViewModel.localPlaylists,
                userPlaylists = searchViewModel.userPlaylists,
                userPlaylistsTrackIds = searchViewModel.userPlaylistsTrackIds,
                initialTab = searchViewModel.settingsManager.lastAddToPlaylistTab,
            ),
            actions = AddToPlaylistActions(
                onTabSelected = searchViewModel.settingsManager::saveLastAddToPlaylistTab,
                onAddToUpNext = { track, first -> searchViewModel.addToUpNext(track, first = first) },
                onCreateLocalPlaylist = { title -> searchViewModel.createLocalPlaylist(title) },
                onIsTrackInLocalPlaylist = searchViewModel::isTrackInLocalPlaylist,
                onAddTrackToLocalPlaylist = { id, track -> searchViewModel.addTrackToLocalPlaylist(id, track) },
                onRemoveTrackFromLocalPlaylist = { id, track -> searchViewModel.removeTrackFromLocalPlaylist(id, track) },
                onCreateYandexPlaylist = { title, cb -> searchViewModel.createYandexPlaylist(title, cb) },
                onLoadYandexPlaylistDetails = searchViewModel::loadYandexPlaylistDetails,
                onAddTrackToYandexPlaylist = { pl, track, cb -> searchViewModel.addTrackToYandexPlaylist(pl, track, cb) },
                onRemoveTrackFromYandexPlaylist = { pl, track, cb -> searchViewModel.removeTrackFromYandexPlaylist(pl, track, cb) },
                onSaveTrackToFilePath = { track, path, cb -> searchViewModel.saveTrackToFilePath(track, path) { cb() } },
            ),
            onDismiss = { onDialogChange(null) }
        )

        is AppDialog.PlayerTrackRemoval -> PlayerTrackRemovalDialog(
            track = current.track,
            loadOptions = { searchViewModel.playerTrackRemovalCoordinator.prepare(current.track) },
            onDismiss = { onDialogChange(null) },
            onConfirm = { target, selection ->
                onDialogChange(null)
                searchViewModel.playerTrackRemovalCoordinator.apply(target, selection)
            }
        )

        is AppDialog.DeleteLocalPlaylist -> DeletePlaylistConfirmDialog(
            playlist = current.playlist,
            onDismiss = { onDialogChange(null) },
            onConfirm = { deletePlaylist, deleteAllTracks ->
                onDialogChange(null)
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
            onDismiss = { onDialogChange(null) },
            onConfirm = {
                onDialogChange(null)
                searchViewModel.deleteTrack(
                    trackId = current.trackId,
                    trackTitle = current.title,
                    artistName = current.artist
                )
            }
        )
    }

    if (showYamSyncDialog) {
        YamSyncDialog(
            syncManager = searchViewModel.yamSyncManager,
            onDismiss = { onShowYamSyncDialogChange(false) }
        )
    }

    val downloadReport = searchViewModel.lastPlaylistDownloadReport
    if (downloadReport != null && downloadReport.failedTracks.isNotEmpty()) {
        PlaylistDownloadReportDialog(
            report = downloadReport,
            onDismiss = { searchViewModel.dismissPlaylistDownloadReport() }
        )
    }
}

@Composable
private fun PlaylistDownloadReportDialog(
    report: PlaylistDownloadReport,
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
