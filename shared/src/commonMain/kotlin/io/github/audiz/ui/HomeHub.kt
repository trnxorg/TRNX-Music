@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import org.trnx.music.handheld.handheldHomeAction
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.audiz.DispatcherIO
import io.github.audiz.SearchViewModel
import io.github.audiz.search.MusicServices
import io.github.audiz.search.SearchSource
import io.github.audiz.search.HomeMix
import io.github.audiz.TracksListOrigin
import androidx.compose.ui.unit.sp
import io.github.audiz.isPlatformPickerSupported
import io.github.audiz.launchDirectoryPicker
import kotlinx.coroutines.CancellationException
import io.github.audiz.models.ChartCollection
import io.github.audiz.models.CustomMediaSource
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LastPlaybackSession
import io.github.audiz.models.LastPlaybackType
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.LocalSourceType
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.PersonalPlaylistInfo
import io.github.audiz.models.PersonalPlaylistItemData
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.player.PlaybackQueueManager
import io.github.audiz.sync.YamSyncConnectionState
import io.github.audiz.ui.playlists.formatTrackPlural
import io.github.audiz.wave.WaveDisplayInfo

internal data class HomeHubUiState(
    val homeLayout: HomeLayout,
    val homeFreshSourceKey: String?,
    val homeFreshSources: List<HomeFreshSource>,
    val editorialCharts: List<ChartCollection>,
    val releaseFeed: HomeReleaseFeed,
    val lastSession: LastPlaybackSession?,
    val isHomeRowCoversEnabled: Boolean,
    val isHomeRowCoversPinned: Boolean,
    val pinnedHomeQuickCoverUri: String?,
    val pinnedHomeSecondaryCoverUri: String?,
    val latestHistoryCoverUri: String?,
    val musicStoragePath: String,
    val likedTracksCount: Int,
    val playerTrackId: String?,
    val playerIsPlaying: Boolean,
    val playerIsPaused: Boolean,
    val playerCoverUri: String?,
    val isCurrentTrackLiked: Boolean,
    val isWaveMode: Boolean,
    val isWaveLoading: Boolean,
    val isPlayingUpNextTrack: Boolean,
    val currentWaveTrack: FullTrackInfo?,
    val currentWaveSeeds: List<String>,
    val currentWaveDisplay: WaveDisplayInfo?,
    val currentWaveTitle: String?,
    val yamSyncConnectionState: YamSyncConnectionState,
    val customMediaSources: List<CustomMediaSource>,
    val localPlaylists: List<LocalPlaylist>,
)

internal data class HomeHubActions(
    val onFetchPlaylistTracksForHome: suspend (uuid: String?, uid: Long, kind: Long, limit: Int) -> List<FullTrackInfo>,
    val onResolveCurrentLikesCoverUri: suspend () -> String?,
    val onResolveCachedHistoryCoverUri: suspend () -> String?,
    val onResumeLastSession: (LastPlaybackSession) -> Unit,
    val onLoadChart: (ChartCollection) -> Unit,
    val onLoadPlaylist: (PlaylistInfo) -> Unit,
    val onOpenRelease: (NewReleaseAlbum) -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onPlayHomeFreshTrack: (FullTrackInfo, HomeFreshSource?, List<FullTrackInfo>) -> Unit,
    val onAddToUpNext: (FullTrackInfo) -> Unit,
    val onLoadDownloadedTracksPlaylist: () -> Unit,
    val onLoadLikesPlaylist: () -> Unit,
    val onLoadHistory: () -> Unit,
    val onOpenFolderPlaylist: (path: String, name: String, source: CustomMediaSource) -> Unit,
    val onOpenCustomSource: (CustomMediaSource) -> Unit,
    val onOpenLocalPlaylist: (LocalPlaylist) -> Unit,
    val onAddCustomSource: (path: String) -> Unit,
)

@Composable
internal fun HomeHub(
    state: HomeHubUiState,
    actions: HomeHubActions,
    waveGrid: @Composable (List<HomeMix>, Modifier) -> Unit,
    cloudShelf: @Composable (Modifier) -> Unit,
    cancelRecommendations: () -> Unit,
    scrollState: ScrollState,
    onOpenMediaLibrary: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenCollections: () -> Unit,
    onAddToPlaylist: ((FullTrackInfo) -> Unit)? = null,
    hasHeroCover: Boolean = false,
    onQuickAccessTopInRoot: (Float?) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    DisposableEffect(Unit) { onDispose { cancelRecommendations() } }
    val layout = state.homeLayout
    val freshTracks = rememberHomeFreshTracks(
        state = state,
        fetchPlaylistTracks = actions.onFetchPlaylistTracksForHome,
        enabled = layout.isVisible(HomeSection.FRESH_TRACKS),
    )
    val lastSession = state.lastSession
    val lastMix = HomeMix.fromKey(lastSession?.uuid)
    val hasContinue = lastSession != null && lastSession.type != LastPlaybackType.WAVE && !state.playerIsPlaying &&
        (lastMix == null || lastMix.source in MusicServices.enabled)
    val hasNewReleases = state.releaseFeed.releases.any { !it.coverUri.isNullOrBlank() }
    val hasLocalLibrary = state.localPlaylists.isNotEmpty() || state.customMediaSources.isNotEmpty() ||
        isPlatformPickerSupported

    val enabled = MusicServices.enabled
    val cards = HomeMix.cards(enabled)
    val sections = layout.visibleSections.filter {
        when (it) {
            HomeSection.WAVE -> cards.isNotEmpty() || SearchSource.LOCAL in enabled
            HomeSection.NEW_RELEASES -> hasNewReleases
            HomeSection.SOUNDCLOUD -> SearchSource.SOUNDCLOUD in enabled
            HomeSection.FRESH_TRACKS -> freshTracks != null
            HomeSection.CONTINUE -> hasContinue
            HomeSection.LOCAL_LIBRARY -> hasLocalLibrary
            else -> true
        }
    }
    // Фон главной тянется от верха экрана до второго по счёту блока, какой бы блок ни был первым.
    val sectionAfterWave = sections.getOrNull(1)
    LaunchedEffect(sectionAfterWave) {
        if (sectionAfterWave == null) onQuickAccessTopInRoot(null)
    }

    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val heroTextShadow = remember(hasHeroCover, isDark, colors.background, density) {
        if (!hasHeroCover) {
            null
        } else {
            val shadowColor = if (isDark) {
                Color.Black.copy(alpha = 0.55f)
            } else {
                colors.background.copy(alpha = 0.60f)
            }
            with(density) {
                Shadow(
                    color = shadowColor,
                    offset = Offset(0f, 0.75.dp.toPx()),
                    blurRadius = 3.dp.toPx(),
                )
            }
        }
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        CompositionLocalProvider(LocalHomeRowCoversEnabled provides state.isHomeRowCoversEnabled) {
            Column(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(scrollState)
                    .padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                sections.forEachIndexed { index, section ->
                    key(section) {
                        val positionModifier = if (section == sectionAfterWave) {
                            Modifier.onGloballyPositioned { coords ->
                                onQuickAccessTopInRoot(coords.positionInRoot().y)
                            }
                        } else {
                            Modifier
                        }
                        CompositionLocalProvider(
                            LocalHeroTextShadow provides if (index <= 1) heroTextShadow else null
                        ) {
                            when (section) {
                                HomeSection.WAVE -> waveGrid(cards, positionModifier)
                                HomeSection.SOUNDCLOUD -> cloudShelf(positionModifier)
                                HomeSection.NEW_RELEASES -> HomeNewReleasesShelf(
                                    editorialNewReleases = state.releaseFeed.releases,
                                    onOpenAlbum = actions.onOpenRelease,
                                    onOpenAll = onOpenCollections,
                                    modifier = positionModifier,
                                )
                                HomeSection.QUICK_ACCESS -> QuickAccessSection(
                                    state = state,
                                    onResolveLikesCoverUri = actions.onResolveCurrentLikesCoverUri,
                                    onLoadDownloaded = actions.onLoadDownloadedTracksPlaylist,
                                    onLoadLikes = actions.onLoadLikesPlaylist,
                                    onOpenCollections = onOpenCollections,
                                    modifier = positionModifier,
                                )
                                HomeSection.FRESH_TRACKS -> freshTracks?.let {
                                    HomeFreshTracksSection(
                                        state = state,
                                        actions = actions,
                                        fresh = it,
                                        onAddToPlaylist = onAddToPlaylist,
                                        modifier = positionModifier,
                                    )
                                }
                                HomeSection.LIBRARY -> Box(positionModifier) {
                                    SecondaryAccessSection(
                                        state = state,
                                        onResolveCachedHistoryCoverUri = actions.onResolveCachedHistoryCoverUri,
                                        onLoadHistory = actions.onLoadHistory,
                                        onOpenMediaLibrary = onOpenMediaLibrary,
                                        onOpenDevices = onOpenDevices,
                                    )
                                }
                                HomeSection.CONTINUE -> if (lastSession != null) {
                                    Box(positionModifier) {
                                        HomeListSurface {
                                            HomeNavigationRow(
                                                title = "Продолжить: ${lastSession.title ?: "Последний плейлист"}",
                                                subtitle = lastSession.lastTrackTitle?.takeIf { it.isNotBlank() },
                                                icon = Icons.Filled.History,
                                                onClick = { actions.onResumeLastSession(lastSession) },
                                            )
                                        }
                                    }
                                }
                                HomeSection.LOCAL_LIBRARY -> Box(positionModifier) {
                                    LocalLibrarySection(
                                        customMediaSources = state.customMediaSources,
                                        localPlaylists = state.localPlaylists,
                                        onOpenFolderPlaylist = actions.onOpenFolderPlaylist,
                                        onOpenCustomSource = actions.onOpenCustomSource,
                                        onOpenLocalPlaylist = actions.onOpenLocalPlaylist,
                                        onAddCustomSource = actions.onAddCustomSource,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private class HomeFreshTracks(val source: HomeFreshSource?, val tracks: List<FullTrackInfo>)

@Composable
private fun rememberHomeFreshTracks(
    state: HomeHubUiState,
    fetchPlaylistTracks: suspend (uuid: String?, uid: Long, kind: Long, limit: Int) -> List<FullTrackInfo>,
    enabled: Boolean,
): HomeFreshTracks? {
    if (!enabled) return null
    val key = state.homeFreshSourceKey ?: return state.releaseFeed.tracks.takeIf { it.isNotEmpty() }?.let {
        HomeFreshTracks(null, it)
    }
    if (SearchSource.YANDEX !in MusicServices.current) return null
    val source = state.homeFreshSources.firstOrNull { it.key == key }
    val chart = source?.chartId?.let { id -> state.editorialCharts.firstOrNull { it.chartId == id } }
    val result by produceState<List<FullTrackInfo>?>(initialValue = null, source?.key, chart?.tracks?.size) {
        if (source == null) {
            value = null
            return@produceState
        }
        value = try {
            if (chart != null && chart.tracks.isNotEmpty()) {
                chart.tracks.take(3).map { it.track }
            } else {
                fetchPlaylistTracks(source.uuid, source.uid, source.kind, 3)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    val tracks = result
    return if (source != null && !tracks.isNullOrEmpty()) HomeFreshTracks(source, tracks) else null
}

@Composable
private fun HomeFreshTracksSection(
    state: HomeHubUiState,
    actions: HomeHubActions,
    fresh: HomeFreshTracks,
    onAddToPlaylist: ((FullTrackInfo) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val source = fresh.source
    Column(modifier = modifier) {
        if (source != null) {
            Box(
                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) {
                        val chart = source.chartId?.let { id -> state.editorialCharts.firstOrNull { it.chartId == id } }
                        if (chart != null) actions.onLoadChart(chart) else actions.onLoadPlaylist(source.toPlaylistInfo())
                    }.pointerHoverIcon(PointerIcon.Hand)
            ) {
                HomeSectionHeading("Свежие треки · ${source.title}")
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { HomeSectionHeading("Свежие треки") }
                state.releaseFeed.shuffle?.let { shuffle ->
                    Box(Modifier.size(36.dp).clip(CircleShape).clickable(role = Role.Button, onClick = shuffle),
                        contentAlignment = Alignment.Center) {
                        ShadowedIcon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Другие треки",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            shadow = LocalHeroTextShadow.current,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val narrow = maxWidth < 360.dp
            Column(modifier = Modifier.fillMaxWidth()) {
                fresh.tracks.forEachIndexed { index, track ->
                    key(track.id) {
                        val artists = track.artists.joinToString(", ") { it.name }
                        val isActive = (state.playerIsPlaying || state.playerIsPaused) &&
                            PlaybackQueueManager.isSameTrack(track, state.playerTrackId)
                        PlaylistTrackRow(
                            track = track,
                            artists = artists,
                            loadThumbnail = true,
                            isFirst = index == 0,
                            isLast = index == fresh.tracks.lastIndex,
                            isActive = isActive,
                            isPlaying = isActive && state.playerIsPlaying && !state.playerIsPaused,
                            chartPosition = null,
                            narrow = narrow,
                            onActivate = {
                                if (isActive) actions.onTogglePlayPause()
                                else actions.onPlayHomeFreshTrack(track, source, fresh.tracks)
                            },
                            onAddToPlaylist = onAddToPlaylist?.let { add -> { add(track) } },
                            onQueue = { actions.onAddToUpNext(track) },
                            onRemove = null,
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun HomeNewReleasesShelf(
    editorialNewReleases: List<NewReleaseAlbum>,
    onOpenAlbum: (NewReleaseAlbum) -> Unit,
    onOpenAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var shuffleSeed by remember { mutableIntStateOf(0) }

    val candidates = remember(editorialNewReleases) {
        val withCovers = editorialNewReleases.filter { !it.coverUri.isNullOrBlank() }
        val topPool = withCovers.take(15)
        if (topPool.size >= 3) topPool else withCovers
    }
    val visibleReleases = remember(candidates, shuffleSeed) {
        candidates.shuffled().take(3)
    }
    if (visibleReleases.isEmpty()) return

    val textShadow = LocalHeroTextShadow.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Новые релизы",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall.copy(shadow = textShadow),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (candidates.size > 3) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { shuffleSeed++ }
                        .pointerHoverIcon(PointerIcon.Hand),
                    contentAlignment = Alignment.Center,
                ) {
                    ShadowedIcon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Другие релизы",
                        tint = colors.onSurfaceVariant,
                        shadow = textShadow,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onOpenAll)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Все",
                    style = MaterialTheme.typography.labelMedium.copy(shadow = textShadow),
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
                ShadowedIcon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    shadow = textShadow,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= 460.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                visibleReleases.forEach { release ->
                    key(release.externalBrowseId ?: release.id) {
                        HomeReleaseMiniCard(
                            title = release.title,
                            artistLine = release.artists.joinToString(", ").ifBlank { null },
                            coverUri = release.coverUri,
                            compactCoverHeight = isWide,
                            onClick = { onOpenAlbum(release) },
                            youtube = release.externalBrowseId != null,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickAccessSection(
    state: HomeHubUiState,
    onResolveLikesCoverUri: suspend () -> String?,
    onLoadDownloaded: () -> Unit,
    onLoadLikes: () -> Unit,
    onOpenCollections: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val storagePath = state.musicStoragePath
    val likedCount = state.likedTracksCount
    val isRowCoversPinned = state.isHomeRowCoversPinned
    val pinnedQuickCoverUri = state.pinnedHomeQuickCoverUri?.takeIf { it.isNotBlank() }

    val resolveLikesCover = LocalHomeRowCoversEnabled.current && !isRowCoversPinned
    val resolvedLikesCoverUri by produceState<String?>(
        initialValue = null,
        key1 = storagePath,
        key2 = likedCount,
        key3 = resolveLikesCover,
    ) {
        if (!resolveLikesCover) {
            value = null
            return@produceState
        }
        value = onResolveLikesCoverUri()
    }
    val quickCoverUri = if (isRowCoversPinned) {
        pinnedQuickCoverUri
    } else {
        resolvedLikesCoverUri
            ?: state.playerCoverUri?.takeIf { it.isNotBlank() && state.isCurrentTrackLiked }
    }

    Column(modifier = modifier) {
        HomeSectionHeading("Быстрый доступ")
        HomeListSurface(coverUri = quickCoverUri) {
            HomeNavigationRow(
                title = "Скачанное",
                icon = Icons.Filled.Download,
                iconTint = homeIconTint(Color(0xFF8AC8AB)),
                onClick = onLoadDownloaded,
            )
            HomeListDivider()
            HomeNavigationRow(
                title = "Любимые",
                icon = Icons.Filled.Favorite,
                iconTint = homeIconTint(Color(0xFFE0A4B9)),
                onClick = onLoadLikes,
            )
            HomeListDivider()
            HomeNavigationRow(
                title = "Подборки и чарты",
                icon = Icons.Filled.Layers,
                iconTint = homeIconTint(Color(0xFFC3AEDB)),
                onClick = onOpenCollections,
            )
        }
    }
}

@Composable
private fun SecondaryAccessSection(
    state: HomeHubUiState,
    onResolveCachedHistoryCoverUri: suspend () -> String?,
    onLoadHistory: () -> Unit,
    onOpenMediaLibrary: () -> Unit,
    onOpenDevices: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val storagePath = state.musicStoragePath
    val deviceStateColor = when (state.yamSyncConnectionState) {
        is YamSyncConnectionState.Connected, is YamSyncConnectionState.Syncing -> colors.primary
        is YamSyncConnectionState.Hosting, is YamSyncConnectionState.Connecting -> colors.tertiary
        is YamSyncConnectionState.Disconnected -> colors.onSurfaceVariant.copy(alpha = 0.4f)
    }

    val isRowCoversPinned = state.isHomeRowCoversPinned
    val resolveHistoryCover = LocalHomeRowCoversEnabled.current && !isRowCoversPinned
    val cachedHistoryCoverUri by produceState<String?>(
        initialValue = null,
        key1 = storagePath,
        key2 = resolveHistoryCover,
    ) {
        if (!resolveHistoryCover || storagePath.isBlank()) {
            value = null
            return@produceState
        }
        value = onResolveCachedHistoryCoverUri()
    }
    val historyCoverUri = if (isRowCoversPinned) {
        state.pinnedHomeSecondaryCoverUri?.takeIf { it.isNotBlank() }
    } else {
        state.latestHistoryCoverUri?.takeIf(String::isNotBlank) ?: cachedHistoryCoverUri
    }

    HomeListSurface(coverUri = historyCoverUri) {
        HomeNavigationRow(
            "Медиатека", Icons.Filled.LibraryMusic, iconTint = homeIconTint(Color(0xFFAEB5E1)),
            onClick = onOpenMediaLibrary,
        )
        HomeListDivider()
        HomeNavigationRow(
            "История", Icons.Filled.History, iconTint = homeIconTint(Color(0xFFD3B88C)),
            onClick = onLoadHistory,
        )
        HomeListDivider()
        HomeNavigationRow(
            "Устройства", Icons.Filled.Devices, iconTint = homeIconTint(Color(0xFF8CC5CA)),
            statusColor = deviceStateColor, onClick = onOpenDevices,
        )
    }
}

@Composable
private fun LocalLibrarySection(
    customMediaSources: List<CustomMediaSource>,
    localPlaylists: List<LocalPlaylist>,
    onOpenFolderPlaylist: (path: String, name: String, source: CustomMediaSource) -> Unit,
    onOpenCustomSource: (CustomMediaSource) -> Unit,
    onOpenLocalPlaylist: (LocalPlaylist) -> Unit,
    onAddCustomSource: (path: String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val folderTint = lerp(colors.onSurfaceVariant, colors.primary, 0.42f)
    val folderBackground = lerp(colors.surfaceContainerLow, colors.primary, 0.065f)
    Column {
        HomeSectionHeading("Папки и плейлисты")
        HomeListSurface {
            customMediaSources.forEachIndexed { index, source ->
                key(source.type, source.id) {
                    if (index > 0) HomeListDivider()
                    val isFolder = source.type == LocalSourceType.FOLDER
                    HomeNavigationRow(
                        title = source.name,
                        icon = when (source.type) {
                            LocalSourceType.FOLDER -> Icons.Filled.Folder
                            LocalSourceType.PLAYLIST_FILE -> Icons.AutoMirrored.Filled.QueueMusic
                            LocalSourceType.SINGLE_FILE -> Icons.Filled.MusicNote
                        },
                        count = source.trackCount.takeIf { source.type == LocalSourceType.PLAYLIST_FILE },
                        iconTint = if (isFolder) folderTint else colors.onSurfaceVariant,
                        background = if (isFolder) folderBackground else Color.Transparent,
                        onClick = {
                            if (isFolder) {
                                onOpenFolderPlaylist(source.path, source.name, source)
                            } else {
                                onOpenCustomSource(source)
                            }
                        },
                    )
                }
            }
            localPlaylists.forEachIndexed { index, playlist ->
                key(playlist.id) {
                    if (index > 0 || customMediaSources.isNotEmpty()) HomeListDivider()
                    HomeNavigationRow(
                        title = playlist.title,
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        count = playlist.trackCount,
                        onClick = { onOpenLocalPlaylist(playlist) },
                    )
                }
            }
            if (isPlatformPickerSupported) {
                if (customMediaSources.isNotEmpty() || localPlaylists.isNotEmpty()) HomeListDivider()
                HomeNavigationRow(
                    title = "Добавить папку",
                    icon = Icons.Filled.Add,
                    onClick = {
                        launchDirectoryPicker { path ->
                            if (!path.isNullOrBlank()) onAddCustomSource(path)
                        }
                    },
                )
            }
        }
    }
}
