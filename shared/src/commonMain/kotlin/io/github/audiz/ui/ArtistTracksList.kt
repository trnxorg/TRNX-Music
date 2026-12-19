package io.github.audiz.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.audiz.DeezerLikesStore
import io.github.audiz.core.PortableConcurrentMap
import io.github.audiz.models.ArtistAlbumBrief
import io.github.audiz.models.ChartPositionInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.PlaybackQueueManager
import io.github.audiz.playlist.PlaylistDownloadProgress
import io.github.audiz.tracklist.TrackListScrollRequest
import io.github.audiz.tracklist.TrackListSort
import io.github.audiz.tracklist.TrackListSortField

@Composable
private fun LazyListState.OnBottomReached(buffer: Int = 2, onLoadMore: () -> Unit) {
    val shouldLoadMore = remember(this, buffer) {
        derivedStateOf {
            val layoutInfo = layoutInfo
            val totalItemsNumber = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = (layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) + 1
            totalItemsNumber > 1 && lastVisibleItemIndex >= (totalItemsNumber - buffer)
        }
    }
    LaunchedEffect(this, shouldLoadMore.value) {
        if (shouldLoadMore.value) onLoadMore()
    }
}

/**
 * Сохранённые позиции скролла списков (идентичность экрана → индекс/смещение).
 * Возврат «назад» из альбома снова показывает тот же экран с тем же списком —
 * без этого скролл сбрасывался наверх, хотя данные восстанавливались.
 */
private val savedListScrollPositions = PortableConcurrentMap<String, Pair<Int, Int>>()

internal fun artistAlbumListKey(album: ArtistAlbumBrief): String =
    if (album.id != 0L) {
        "catalog:${album.id}"
    } else {
        // У локальных альбомов нет каталожного id: 0 повторяется у каждого.
        // artist + title уникальны после группировки в buildDownloadedAlbums.
        "local:${album.artistName.orEmpty().lowercase()}\u0000${album.title.lowercase()}"
    }

internal fun playlistTrackCountLabel(count: Int): String {
    val noun = when {
        count % 100 in 11..14 -> "треков"
        count % 10 == 1 -> "трек"
        count % 10 in 2..4 -> "трека"
        else -> "треков"
    }
    return "$count $noun"
}

@Composable
fun ArtistTracksList(
    tracks: List<FullTrackInfo>,
    canLoadMore: Boolean,
    onLoadMore: () -> Unit,
    onBackClick: () -> Unit,
    onPlayTrack: (trackId: String, trackTitle: String, artistName: String) -> Unit,
    playingTrackId: String? = null,
    isPlaying: Boolean = false,
    isPaused: Boolean = false,
    onTogglePlayPause: () -> Unit = {},
    totalTracksCount: Int = tracks.size,
    isLoading: Boolean = false,
    isLoadingAllPages: Boolean = false,
    onLoadAllClick: () -> Unit = {},
    title: String = "Загружено треков",
    onRefresh: (() -> Unit)? = null,
    onAddToPlaylist: ((FullTrackInfo) -> Unit)? = null,
    onArtistClick: ((artistId: String, artistName: String) -> Unit)? = null,
    onStartArtistWave: ((artistId: String, artistName: String) -> Unit)? = null,
    scrollToTrackRequest: TrackListScrollRequest? = null,
    onScrollToTrackHandled: (TrackListScrollRequest) -> Unit = {},
    highlightedTrackId: String? = null,
    isPlaybackQueue: Boolean = true,
    chartPositions: Map<String, ChartPositionInfo> = emptyMap(),
    modifier: Modifier = Modifier,
    // Идентичность экрана для сохранения позиции скролла при навигации
    // «список → альбом → назад». Пустая строка — функция выключена.
    listIdentity: String = "",
    onQueuePlaylistTrack: ((FullTrackInfo) -> Unit)? = null,
    onManagePlaylistTrackRemoval: ((FullTrackInfo) -> Unit)? = null,
    onDownloadAllTracks: (() -> Unit)? = null,
    onDownloadSelectedTracks: ((List<FullTrackInfo>) -> Unit)? = null,
    activeDownloadProgress: PlaylistDownloadProgress? = null,
    onCancelDownload: (() -> Unit)? = null,
    onDeleteLocalPlaylist: (() -> Unit)? = null,
    sortOrder: TrackListSort = TrackListSort(),
    onSelectSortField: ((TrackListSortField) -> Unit)? = null,
    // Пункт «Скачать» в меню трека (включая треки Deezer)
    onDownloadTrack: ((FullTrackInfo) -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(bottom = 16.dp),
    // FckCensor: альбомы исполнителя + выбор источника для всего исполнителя
    artistAlbums: List<ArtistAlbumBrief> = emptyList(),
    artistAlbumsLoading: Boolean = false,
    onArtistAlbumClick: ((albumId: Long, albumTitle: String) -> Unit)? = null,
    // FckCensor: лайк открытого альбома (сердечко в шапке экрана альбома)
    albumLike: ArtistAlbumBrief? = null,
    isAlbumLiked: (Long) -> Boolean = { false },
    onToggleAlbumLike: (() -> Unit)? = null,
    onDownloadAlbum: (() -> Unit)? = null,
    albumDownloadInProgress: Boolean = false,
    // Клик по названию альбома под треком → открыть альбом
    onAlbumClick: ((albumId: Long, albumTitle: String) -> Unit)? = null,
    // Вкладки экрана «Мне нравится»: Треки / Исполнители / Альбомы (синхронизация с Яндексом)
    likesTabsEnabled: Boolean = false,
    likesTab: Int = 0,
    onLikesTabChange: (Int) -> Unit = {},
    favoriteArtists: List<FullArtistInfo> = emptyList(),
    favoriteAlbums: List<ArtistAlbumBrief> = emptyList(),
    favoritesLoading: Boolean = false,
    onOpenFavoriteArtist: ((FullArtistInfo) -> Unit)? = null,
    onOpenFavoriteAlbum: ((ArtistAlbumBrief) -> Unit)? = null,
    onUnlikeArtist: ((FullArtistInfo) -> Unit)? = null,
    onUnlikeAlbum: ((ArtistAlbumBrief) -> Unit)? = null,
    // FckCensor: сердечко лайка открытого исполнителя Deezer (в шапке)
    dzArtistLike: DeezerLikesStore.DzArtist? = null,
    isDzArtistLiked: (Long) -> Boolean = { false },
    onToggleDzArtistLike: (() -> Unit)? = null,
    ytmArtistLike: io.github.audiz.YtmLikesStore.YtArtist? = null,
    isYtmArtistLiked: (String) -> Boolean = { false },
    onToggleYtmArtistLike: (() -> Unit)? = null,
    // FckCensor: запрос для кнопки «С торрента» (исполнитель или альбом на экране)
    torrentQuery: String = "",
    torrentMenuItems: (@Composable (track: FullTrackInfo, dismiss: () -> Unit) -> Unit)? = null,
    onOpenTorrentSearch: ((String) -> Unit)? = null,
) {
    val showAlbums = !likesTabsEnabled && (artistAlbums.isNotEmpty() || artistAlbumsLoading)
    // Only the lazy list counts the album strip. Track indices in the queue stay zero-based.
    val firstTrackIndex = if (showAlbums) 1 else 0
    val listState = key(listIdentity) { rememberLazyListState() }
    val visibleTrackIndices by listState.rememberVisiblePlaylistTrackIndices()
    var showSortDialog by remember { mutableStateOf(false) }
    var lastAppliedSort by remember { mutableStateOf(sortOrder) }
    val tracksTab = !likesTabsEnabled || likesTab == 0
    val selection = remember(listIdentity, title, tracksTab, onDownloadSelectedTracks != null) {
        TrackDownloadSelection()
    }
    val isSelectionMode = selection.active
    BackHandler(enabled = isSelectionMode, onBack = selection::close)
    LaunchedEffect(sortOrder) {
        if (sortOrder != lastAppliedSort) {
            lastAppliedSort = sortOrder
            if (tracks.isNotEmpty()) {
                listState.scrollToItem(0)
            }
        }
    }
    if (tracks.isNotEmpty()) {
        listState.OnBottomReached { if (canLoadMore) onLoadMore() }
    }

    if (listIdentity.isNotBlank()) {
        LaunchedEffect(listIdentity, listState) {
            savedListScrollPositions[listIdentity]?.let { (idx, off) ->
                if (idx == 0 || idx in 0 until (tracks.size + firstTrackIndex)) {
                    listState.scrollToItem(idx, off)
                }
            }
            if (savedListScrollPositions.size > 60) savedListScrollPositions.clear()
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .collect { pos -> savedListScrollPositions[listIdentity] = pos }
        }
    }

    val scrollTargetIndex = scrollToTrackRequest?.let { request ->
        tracks.indexOfFirst { PlaybackQueueManager.isSameTrack(it, request.trackId) }
    } ?: -1
    LaunchedEffect(scrollToTrackRequest, scrollTargetIndex, firstTrackIndex, tracks.size, isLoading, canLoadMore) {
        val request = scrollToTrackRequest ?: return@LaunchedEffect
        when {
            scrollTargetIndex >= 0 -> {
                listState.scrollToItem(firstTrackIndex + scrollTargetIndex)
                onScrollToTrackHandled(request)
            }
            isLoading -> Unit
            canLoadMore -> onLoadMore()
            else -> onScrollToTrackHandled(request)
        }
    }

    val commonArtist = remember(tracks, title) {
        if (tracks.isNotEmpty() && !title.startsWith("Треки:")) {
            val firstArtist = tracks.firstOrNull()?.artists?.firstOrNull()
            if (firstArtist != null && tracks.all { t -> t.artists.any { it.name.equals(firstArtist.name, ignoreCase = true) } }) {
                firstArtist
            } else null
        } else null
    }
    val waveArtist = remember(tracks, title, commonArtist) {
        commonArtist ?: if (title.startsWith("Треки:")) {
            tracks.firstOrNull()?.artists?.firstOrNull { it.id > 0L && it.name.isNotBlank() }
        } else null
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(
                horizontal = 8.dp,
                vertical = 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TopBarIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = if (isSelectionMode) "Отменить выбор" else "Назад",
                size = 40.dp,
                outlined = true,
                onClick = {
                    if (isSelectionMode) selection.close() else onBackClick()
                },
            )
            Spacer(modifier = Modifier.width(8.dp))
            val total = if (totalTracksCount > tracks.size) totalTracksCount else tracks.size
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val countLabel = when {
                    isLoading && tracks.isEmpty() -> "Загрузка…"
                    isLoading -> "Обновление…"
                    tracks.isEmpty() -> "Нет треков"
                    total > tracks.size -> "${tracks.size} из $total"
                    else -> playlistTrackCountLabel(total)
                }
                val catalog = when {
                    title.startsWith("Deezer: ") && (dzArtistLike != null || albumLike != null) -> "Deezer"
                    title.startsWith("SoundCloud: ") && tracks.firstOrNull()?.id?.startsWith("sc:") == true -> "SoundCloud"
                    title.startsWith("YouTube Music: ") && (ytmArtistLike != null || albumLike != null) -> "YouTube Music"
                    else -> null
                }
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = if (catalog != null) title.removePrefix("$catalog: ") else title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (catalog != null) {
                        Text(
                            text = "$catalog · $countLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (catalog == null) {
                    Text(
                        text = "· $countLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val sortBadge = sortOrder.shortBadge()
                if (sortBadge != null && onSelectSortField != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showSortDialog = true }
                            .pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Text(
                            text = sortBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // FckCensor: сердечко лайка открытого исполнителя Deezer
            if (dzArtistLike != null && onToggleDzArtistLike != null) {
                Spacer(modifier = Modifier.width(8.dp))
                LikeHeart(
                    liked = isDzArtistLiked(dzArtistLike.id),
                    contentDescription = if (isDzArtistLiked(dzArtistLike.id)) "Убрать исполнителя из любимых" else "Любимый исполнитель",
                    onClick = onToggleDzArtistLike,
                )
            }

            // FckCensor: сердечко лайка открытого исполнителя YouTube Music
            if (ytmArtistLike != null && onToggleYtmArtistLike != null) {
                Spacer(modifier = Modifier.width(8.dp))
                LikeHeart(
                    liked = isYtmArtistLiked(ytmArtistLike.browseId),
                    contentDescription = if (isYtmArtistLiked(ytmArtistLike.browseId)) "Убрать исполнителя из любимых" else "Любимый исполнитель",
                    onClick = onToggleYtmArtistLike,
                )
            }

            // FckCensor: сердечко лайка открытого альбома (клик по альбому под треком)
            if (albumLike != null && onToggleAlbumLike != null) {
                Spacer(modifier = Modifier.width(8.dp))
                LikeHeart(
                    liked = isAlbumLiked(albumLike.id),
                    contentDescription = if (isAlbumLiked(albumLike.id)) "Убрать альбом из любимых" else "Любимый альбом",
                    onClick = onToggleAlbumLike,
                )
            }

            val hasSortAction = onSelectSortField != null && tracks.size > 1
            val hasDownloadAction = onDownloadAllTracks != null || onDownloadSelectedTracks != null || onDownloadAlbum != null ||
                (onOpenTorrentSearch != null && !likesTabsEnabled)
            val hasArtistAction = commonArtist != null && onArtistClick != null
            val hasWaveAction = waveArtist != null && waveArtist.id > 0L && onStartArtistWave != null
            val hasRefreshAction = onRefresh != null
            val hasLoadAllAction = canLoadMore && total > tracks.size
            val hasDeleteAction = onDeleteLocalPlaylist != null
            val hasMenuActions = hasSortAction || hasDownloadAction || hasArtistAction || hasWaveAction ||
                hasRefreshAction || hasLoadAllAction || hasDeleteAction

            if (hasMenuActions) {
                var menuExpanded by remember { mutableStateOf(false) }
                val cleanTitle = title.removeSuffix(" [Офлайн-кеш]").trim()
                val isDownloadingThisList = activeDownloadProgress != null &&
                    activeDownloadProgress.playlistTitle.equals(cleanTitle, ignoreCase = true)

                Spacer(modifier = Modifier.width(8.dp))
                Box {
                    TopBarIconButton(
                        icon = Icons.Filled.MoreVert,
                        contentDescription = "Меню списка",
                        outlined = true,
                        isLoading = isDownloadingThisList || isLoadingAllPages,
                        onClick = { menuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        if (hasSortAction) {
                            val badge = sortOrder.shortBadge()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (badge != null) "Сортировка · $badge" else "Сортировка",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null) },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                onClick = {
                                    menuExpanded = false
                                    showSortDialog = true
                                }
                            )
                        }
                        if (onOpenTorrentSearch != null && !likesTabsEnabled) {
                            DropdownMenuItem(
                                text = { Text("Найти на трекерах") },
                                leadingIcon = { Icon(Icons.Filled.DownloadForOffline, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenTorrentSearch(torrentQuery)
                                }
                            )
                        }
                        if (onDownloadAlbum != null) {
                            DropdownMenuItem(
                                text = { Text(if (albumDownloadInProgress) "Загрузка альбома…" else "Скачать альбом") },
                                leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                                enabled = !albumDownloadInProgress,
                                onClick = {
                                    menuExpanded = false
                                    onDownloadAlbum()
                                }
                            )
                        } else if (onDownloadAllTracks != null) {
                            if (isDownloadingThisList && onCancelDownload != null) {
                                DropdownMenuItem(
                                    text = { Text("Отменить скачивание", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    leadingIcon = { Icon(Icons.Filled.Close, contentDescription = null) },
                                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                    onClick = {
                                        menuExpanded = false
                                        onCancelDownload()
                                    }
                                )
                            } else {
                                val canStartDownload = (tracks.isNotEmpty() || total > 0) && activeDownloadProgress == null
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (activeDownloadProgress != null) "Идёт другое скачивание…" else "Скачать все треки",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                                    enabled = canStartDownload,
                                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                    onClick = {
                                        menuExpanded = false
                                        onDownloadAllTracks()
                                    }
                                )
                            }
                        }
                        if (tracksTab && onDownloadSelectedTracks != null && !isDownloadingThisList) {
                            val canSelectForDownload = activeDownloadProgress == null && tracks.any { it.canSelectForDownload() }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isSelectionMode) "Выйти из выбора треков" else "Скачать выбранные треки",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = { Icon(Icons.Filled.Checklist, contentDescription = null) },
                                enabled = isSelectionMode || canSelectForDownload,
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                onClick = {
                                    menuExpanded = false
                                    if (isSelectionMode) {
                                        selection.close()
                                    } else {
                                        selection.open()
                                    }
                                }
                            )
                        }

                        if (commonArtist != null && onArtistClick != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Все треки: ${commonArtist.name}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                onClick = {
                                    menuExpanded = false
                                    onArtistClick(commonArtist.id.toString(), commonArtist.name)
                                }
                            )
                        }

                        if (waveArtist != null && waveArtist.id > 0L && onStartArtistWave != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Волна по артисту: ${waveArtist.name}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = { Icon(Icons.Filled.Waves, contentDescription = null) },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                onClick = {
                                    menuExpanded = false
                                    onStartArtistWave(waveArtist.id.toString(), waveArtist.name)
                                }
                            )
                        }

                        if (hasLoadAllAction) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isLoadingAllPages) "Загрузка списка…" else "Прогрузить весь список",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = { Icon(Icons.Filled.UnfoldMore, contentDescription = null) },
                                enabled = !isLoadingAllPages,
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                onClick = {
                                    menuExpanded = false
                                    onLoadAllClick()
                                }
                            )
                        }

                        if (onRefresh != null) {
                            DropdownMenuItem(
                                text = { Text("Обновить список", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                onClick = {
                                    menuExpanded = false
                                    onRefresh()
                                }
                            )
                        }

                        if (onDeleteLocalPlaylist != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Удалить плейлист",
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                onClick = {
                                    menuExpanded = false
                                    onDeleteLocalPlaylist()
                                }
                            )
                        }
                    }
                }
            }
        }

        if (activeDownloadProgress != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val counter = if (activeDownloadProgress.totalCount > 0) {
                            "${activeDownloadProgress.downloadedCount}/${activeDownloadProgress.totalCount}"
                        } else {
                            "…"
                        }
                        val label = buildString {
                            append("Скачивание «${activeDownloadProgress.playlistTitle}» ($counter)")
                            if (activeDownloadProgress.currentTrackTitle.isNotBlank()) {
                                append(" · ")
                                append(activeDownloadProgress.currentTrackTitle)
                            }
                        }
                        Text(
                            text = label,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (onCancelDownload != null) {
                            IconButton(
                                onClick = onCancelDownload,
                                modifier = Modifier.size(24.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Отменить скачивание",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                    if (activeDownloadProgress.isIndeterminate || activeDownloadProgress.totalCount <= 0) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        val fraction = (activeDownloadProgress.downloadedCount.toFloat() / activeDownloadProgress.totalCount.toFloat())
                            .coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Вкладки экрана «Мне нравится»: Треки / Артисты / Альбомы — «шторка» под шапкой
        if (isSelectionMode && onDownloadSelectedTracks != null) {
            TrackSelectionBar(selection, tracks, activeDownloadProgress == null, onDownloadSelectedTracks)
        } else if (likesTabsEnabled) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                TabRow(
                    selectedTabIndex = likesTab.coerceIn(0, 2),
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.primary,
                    divider = {},
                ) {
                    val tabLabels = listOf("Треки", "Артисты", "Альбомы")
                    tabLabels.forEachIndexed { index, label ->
                        Tab(
                            selected = likesTab == index,
                            onClick = { onLikesTabChange(index) },
                            text = {
                                Text(
                                    text = label,
                                    // компактный шрифт: подписи вкладок не обрезаются троеточием
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip,
                                )
                            },
                        )
                    }
                }
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            // Вкладки «Исполнители»/«Альбомы» экрана «Мне нравится» — данные из Яндекс Музыки
            if (likesTabsEnabled && likesTab != 0) {
                LikesFavoritesTab(
                    tab = likesTab,
                    artists = favoriteArtists,
                    albums = favoriteAlbums,
                    loading = favoritesLoading,
                    onOpenArtist = onOpenFavoriteArtist,
                    onOpenAlbum = onOpenFavoriteAlbum,
                    onUnlikeArtist = onUnlikeArtist,
                    onUnlikeAlbum = onUnlikeAlbum,
                    contentPadding = contentPadding,
                )
                return@BoxWithConstraints
            }

            val narrowRows = maxWidth < 360.dp
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().trackSelectionDrag(selection, listState, tracks, firstTrackIndex),
                contentPadding = contentPadding,
            ) {
                if (showAlbums) {
                    item(key = "albums") {
                        Column(Modifier.padding(bottom = 4.dp)) {
                            ArtistAlbumsRow(
                                albums = artistAlbums,
                                loading = artistAlbumsLoading,
                                onAlbumClick = onArtistAlbumClick,
                            )
                        }
                    }
                }
                if (tracks.isEmpty()) {
                    item(key = "empty") {
                        val area = if (showAlbums) Modifier.fillMaxWidth().padding(vertical = 16.dp)
                            else Modifier.fillParentMaxSize()
                        Column(
                            modifier = area,
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                        ) {
                            if (isLoading) CircularProgressIndicator(modifier = Modifier.size(36.dp))
                            Text(
                                text = if (isLoading) "Загрузка треков…" else "Треков не найдено",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    itemsIndexed(tracks, key = { index, track -> "${track.id}_$index" }) { index, track ->
                        val artistsString = track.artists.joinToString { it.name }
                        val isCurrentTrackActive = (isPlaying || isPaused) &&
                            PlaybackQueueManager.isSameTrack(track, playingTrackId)
                        val isCurrentTrackPlaying = isCurrentTrackActive && isPlaying && !isPaused && isPlaybackQueue
                        val isHighlighted = highlightedTrackId != null && PlaybackQueueManager.isSameTrack(track, highlightedTrackId)
                        val isSelected = isSelectionMode && selection.contains(track)
                        val chartPos = chartPositions[track.id] ?: chartPositions[track.id.substringBefore(":")]
                        val rowIndex = firstTrackIndex + index
                        val loadThumbnail by remember(rowIndex, listState) {
                            derivedStateOf { rowIndex in visibleTrackIndices }
                        }
                        PlaylistTrackRow(
                            track = track,
                            artists = artistsString,
                            loadThumbnail = loadThumbnail,
                            isFirst = index == 0,
                            isLast = index == tracks.lastIndex,
                            isActive = isCurrentTrackActive || isHighlighted || isSelected,
                            isPlaying = isCurrentTrackPlaying && !isSelectionMode,
                            chartPosition = chartPos,
                            narrow = narrowRows,
                            selecting = isSelectionMode,
                            leadingContent = if (isSelectionMode) {
                                {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = null,
                                        enabled = track.canSelectForDownload(),
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                    )
                                }
                            } else null,
                            onActivate = if (isSelectionMode && !track.canSelectForDownload()) null else ({
                                if (isSelectionMode) {
                                    selection.toggle(track)
                                } else if (isCurrentTrackActive && isPlaybackQueue) {
                                    onTogglePlayPause()
                                } else {
                                    onPlayTrack(track.id, track.title, artistsString)
                                }
                            }),
                            onAddToPlaylist = onAddToPlaylist?.let { add -> { add(track) } },
                            onQueue = onQueuePlaylistTrack?.let { enqueue -> { enqueue(track) } },
                            onRemove = onManagePlaylistTrackRemoval?.let { remove -> { remove(track) } },
                            extraMenuItems = torrentMenuItems?.let { items ->
                                { dismiss -> items(track, dismiss) }
                            },
                            onAlbumClick = if (isSelectionMode) null else onAlbumClick,
                            onDownload = onDownloadTrack?.let { dl -> { dl(track) } },
                        )
                    }
                    if (canLoadMore) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                }
            }

            PlatformScrollbar(
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                state = listState,
            )
        }
    }

    if (showSortDialog && onSelectSortField != null) {
        TrackListSortDialog(
            currentSort = sortOrder,
            onSelectField = { field -> onSelectSortField(field) },
            onDismiss = { showSortDialog = false }
        )
    }
}

/** Вкладки «Исполнители»/«Альбомы» экрана «Мне нравится» — данные подгружаются из Яндекс Музыки. */
@Composable
private fun LikesFavoritesTab(
    tab: Int,
    artists: List<FullArtistInfo>,
    albums: List<ArtistAlbumBrief>,
    loading: Boolean,
    onOpenArtist: ((FullArtistInfo) -> Unit)?,
    onOpenAlbum: ((ArtistAlbumBrief) -> Unit)?,
    onUnlikeArtist: ((FullArtistInfo) -> Unit)?,
    onUnlikeAlbum: ((ArtistAlbumBrief) -> Unit)?,
    contentPadding: PaddingValues,
) {
    when {
        loading && artists.isEmpty() && albums.isEmpty() -> Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(36.dp),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Загрузка из Яндекс Музыки...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        (tab == 1 && artists.isEmpty()) || (tab == 2 && albums.isEmpty()) -> Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = when (tab) {
                    1 -> "Любимых исполнителей пока нет.\nЛайкни исполнителя в поиске (сердечко в строке)."
                    else -> "Любимых альбомов пока нет.\nЛайкни альбом в поиске (сердечко в строке)."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        else -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            if (tab == 1) {
                items(artists, key = { "artist_${it.id}" }) { artist ->
                    CompactEntityRow(
                        title = artist.name,
                        coverUrl = artist.coverUri,
                        coverType = ContentType.ARTIST,
                        typeLabel = "Исполнитель",
                        typeColor = MaterialTheme.colorScheme.tertiary,
                        meta = emptyList(),
                        onClick = { onOpenArtist?.invoke(artist) },
                        trailing = if (onUnlikeArtist != null) {
                            {
                                LikeHeart(
                                    liked = true,
                                    contentDescription = "Убрать из любимых",
                                ) { onUnlikeArtist.invoke(artist) }
                            }
                        } else null,
                    )
                }
            } else {
                items(albums, key = { "album_${it.id}" }) { album ->
                    CompactEntityRow(
                        title = album.title.ifBlank { "Без названия" },
                        coverUrl = album.coverUri,
                        coverType = ContentType.ALBUM,
                        typeLabel = listOfNotNull(
                            "Альбом",
                            album.year?.takeIf { it > 0 }?.toString(),
                        ).joinToString(" · "),
                        typeColor = MaterialTheme.colorScheme.secondary,
                        meta = listOfNotNull(
                            album.artistName,
                            if (album.trackCount > 0) "${album.trackCount} треков" else null,
                        ),
                        onClick = { onOpenAlbum?.invoke(album) },
                        trailing = if (onUnlikeAlbum != null) {
                            {
                                LikeHeart(
                                    liked = true,
                                    contentDescription = "Убрать из любимых",
                                ) { onUnlikeAlbum.invoke(album) }
                            }
                        } else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtistAlbumsRow(
    albums: List<ArtistAlbumBrief>,
    loading: Boolean,
    onAlbumClick: ((Long, String) -> Unit)?,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Альбомы",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(albums, key = ::artistAlbumListKey) { album ->
                ArtistAlbumCard(album = album, onClick = { onAlbumClick?.invoke(album.id, album.title) })
            }
            if (loading) {
                item {
                    Box(
                        modifier = Modifier.size(width = 120.dp, height = 150.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistAlbumCard(album: ArtistAlbumBrief, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(120.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(116.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            val coverUrl = album.coverUri?.replace("%%", "200")
            // Общий хэлпер с ретраями: раньше карточка альбома делала одну попытку,
            // и сбой CDN/VPN навсегда оставлял букву-заглушку до переоткрытия экрана.
            val artwork = rememberCoverBitmap(coverUrl, 200)
            if (artwork != null) {
                Image(
                    painter = remember(artwork) { BitmapPainter(artwork, filterQuality = FilterQuality.Medium) },
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Text(
                    text = (album.title.firstOrNull() ?: '♪').uppercase(),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = album.title.ifBlank { "Без названия" },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = listOfNotNull(
                album.artistName,
                album.year?.takeIf { it > 0 }?.toString(),
                if (album.trackCount > 0) "${album.trackCount} тр." else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

}

@Composable
private fun TrackListSortDialog(
    currentSort: TrackListSort,
    onSelectField: (TrackListSortField) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        TrackListSortField.DEFAULT to "По умолчанию",
        TrackListSortField.TITLE to "По названию",
        TrackListSortField.ARTIST to "По исполнителю"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Сортировка списка",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                options.forEach { (field, label) ->
                    val isSelected = currentSort.field == field
                    val subtitle = when {
                        isSelected && field == TrackListSortField.DEFAULT -> if (currentSort.ascending) {
                            "Исходный порядок (нажмите ещё раз для обратного)"
                        } else {
                            "Обратный порядок (нажмите ещё раз для исходного)"
                        }
                        isSelected -> if (currentSort.ascending) {
                            "А → Я (нажмите ещё раз для Я → А)"
                        } else {
                            "Я → А (нажмите ещё раз для А → Я)"
                        }
                        field == TrackListSortField.DEFAULT -> "Исходный порядок"
                        else -> null
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectField(field) }
                            .pointerHoverIcon(PointerIcon.Hand)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (subtitle != null) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSelected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = if (currentSort.ascending) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
            ) {
                Text("Готово")
            }
        }
    )
}

