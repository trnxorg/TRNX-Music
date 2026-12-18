package io.github.audiz.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.models.AlbumInfo
import io.github.audiz.models.YandexMusicResponse
import io.github.audiz.models.TypedResult
import io.github.audiz.models.WaveSearchResultInfo
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.isLocal
import io.github.audiz.player.PlaybackQueueManager
import io.github.audiz.search.SearchFilter
import io.github.audiz.search.SearchResultSections
import io.github.audiz.search.SearchSource

@Composable
internal fun SearchTabsBar(filters: List<SearchFilter>, selected: SearchFilter, onSelect: (SearchFilter) -> Unit) {
    ScrollableTabRow(
        selectedTabIndex = filters.indexOf(selected).coerceAtLeast(0),
        edgePadding = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        filters.forEach { filter ->
            Tab(
                selected = selected == filter,
                onClick = { onSelect(filter) },
                text = { Text(filter.label) },
            )
        }
    }
}

internal class SearchResultsState(val sections: SearchResultSections, val listState: LazyListState) {
    var expanded by mutableStateOf(sections.initiallyExpanded)
}

// Remember the selection and scroll offset while the artist or album screen is open.
@Composable
internal fun rememberSearchResultsState(result: YandexMusicResponse?, source: SearchSource): SearchResultsState {
    val listState = remember(result?.result?.text, source) { LazyListState() }
    return remember(result, source) {
        SearchResultsState(SearchResultSections(result?.result?.results.orEmpty(), source), listState)
    }
}

@Composable
internal fun SearchResultsList(
    state: SearchResultsState,
    onArtistClick: (String) -> Unit,
    onPlaylistClick: (PlaylistInfo) -> Unit,
    onAlbumClick: ((albumId: Long, albumTitle: String) -> Unit)? = null,
    isTrackDownloading: Boolean,
    downloadingTrackId: String?,
    onDownloadTrack: (FullTrackInfo) -> Unit,
    onPlayTrack: (trackId: String, trackTitle: String, artistName: String) -> Unit,
    onWaveClick: ((WaveSearchResultInfo) -> Unit)? = null,
    playingTrackId: String? = null,
    isPlaying: Boolean = false,
    isPaused: Boolean = false,
    playbackPositionMs: Long = 0L,
    playbackDurationMs: Long = 0L,
    onTogglePlayPause: () -> Unit = {},
    onStopPlayback: () -> Unit = {},
    onSeek: (Long) -> Unit = {},
    isTrackDownloaded: (FullTrackInfo) -> Boolean = { false },
    isTrackInPlaylist: ((FullTrackInfo) -> Boolean)? = null,
    onDeleteTrack: ((trackId: String, trackTitle: String, artistName: String) -> Unit)? = null,
    onAddToPlaylist: ((FullTrackInfo) -> Unit)? = null,
    // Любимые исполнители/альбомы (сердечки в результатах поиска)
    isArtistLiked: (Long) -> Boolean = { false },
    onToggleArtistLike: ((id: Long, name: String) -> Unit)? = null,
    isAlbumLiked: (Long) -> Boolean = { false },
    onToggleAlbumLike: ((AlbumInfo) -> Unit)? = null,
    loading: Boolean = false,
    modifier: Modifier = Modifier
) {
    val listState = state.listState
    val visibleTrackIndices by listState.rememberVisiblePlaylistTrackIndices()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    val handheld = org.trnx.music.handheld.LocalHandheldControls.current != null

    val dismissKeyboard: () -> Unit = {
        keyboardController?.hide()
        // Clearing D-pad focus on selection returns it to the first text field.
        if (!handheld || inputMode.inputMode == androidx.compose.ui.input.InputMode.Touch) {
            focusManager.clearFocus()
        }
    }

    // A D-pad focus move also scrolls the list. Only a touch drag should clear focus.
    val dragging by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) {
        if (dragging) dismissKeyboard()
    }

    val sections = state.sections
    val expanded = state.expanded
    val displayItems = remember(sections, expanded) { sections.visibleRows(expanded) }
    val hasGroups = sections.groups.isNotEmpty()

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val compactSearch = org.trnx.music.handheld.LocalCompactSearch.current
        val narrowRows = compactSearch || maxWidth < 360.dp
        val threeGroups = sections.groups.size > 2
        val compactGroups = narrowRows || (threeGroups && maxWidth < 530.dp)
        val labelsOnly = threeGroups && maxWidth < 390.dp
        val shortArtistLabel = compactSearch && maxWidth < 240.dp
        if (loading && sections.isEmpty) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Поиск…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (!loading && sections.isEmpty) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Ничего не найдено",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (hasGroups) {
                    item(key = "music-groups") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = if (compactSearch) 4.dp else 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            sections.groups.forEach { (group, rows) ->
                                MusicGroupButton(
                                    group = group,
                                    count = rows.size,
                                    expanded = expanded == group,
                                    compact = compactGroups,
                                    labelsOnly = labelsOnly,
                                    shortArtistLabel = shortArtistLabel,
                                    modifier = Modifier.weight(when {
                                        labelsOnly && group == SearchFilter.PLAYLIST -> 1.15f
                                        !labelsOnly && !shortArtistLabel && narrowRows && group == SearchFilter.ARTIST -> 1.25f
                                        else -> 1f
                                    }),
                                    onClick = {
                                        keyboardController?.hide()
                                        state.expanded = if (expanded == group) null else group
                                    },
                                )
                            }
                        }
                    }
                }
                itemsIndexed(displayItems) { index, item ->
                    val firstTrack = displayItems.getOrNull(index - 1)?.type != "track"
                    val lastTrack = displayItems.getOrNull(index + 1)?.type != "track"
                    val listIndex = if (hasGroups) index + 1 else index
                    val loadThumbnail by remember(listIndex, listState, item.type) {
                        derivedStateOf { item.type == "track" && listIndex in visibleTrackIndices }
                    }
                    Column {
                        ResultCard(
                            item = item,
                            onArtistClick = {
                                dismissKeyboard()
                                onArtistClick(it)
                            },
                            onPlaylistClick = {
                                dismissKeyboard()
                                onPlaylistClick(it)
                            },
                            onAlbumClick = onAlbumClick?.let { callback ->
                                { albumId, albumTitle ->
                                    dismissKeyboard()
                                    callback(albumId, albumTitle)
                                }
                            },
                            isTrackDownloading = isTrackDownloading,
                            downloadingTrackId = downloadingTrackId,
                            onDownloadTrack = { track ->
                                dismissKeyboard()
                                onDownloadTrack(track)
                            },
                            onPlayTrack = { trackId, trackTitle, artistName ->
                                dismissKeyboard()
                                onPlayTrack(trackId, trackTitle, artistName)
                            },
                            playingTrackId = playingTrackId,
                            isPlaying = isPlaying,
                            isPaused = isPaused,
                            playbackPositionMs = playbackPositionMs,
                            playbackDurationMs = playbackDurationMs,
                            onTogglePlayPause = onTogglePlayPause,
                            onStopPlayback = onStopPlayback,
                            onSeek = onSeek,
                            isTrackDownloaded = isTrackDownloaded,
                            isTrackInPlaylist = isTrackInPlaylist,
                            onDeleteTrack = onDeleteTrack,
                            isArtistLiked = isArtistLiked,
                            onToggleArtistLike = onToggleArtistLike,
                            isAlbumLiked = isAlbumLiked,
                            onToggleAlbumLike = onToggleAlbumLike,
                            onWaveClick = onWaveClick?.let { callback ->
                                { wave ->
                                    dismissKeyboard()
                                    callback(wave)
                                }
                            },
                            onAddToPlaylist = onAddToPlaylist,
                            firstTrack = firstTrack,
                            lastTrack = lastTrack,
                            narrowTrack = narrowRows,
                            loadTrackThumbnail = loadThumbnail,
                        )
                        if (index < displayItems.lastIndex && (item.type != "track" || lastTrack)) {
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            }
            PlatformScrollbar(state = listState, modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

@Composable
internal fun MusicGroupButton(
    group: SearchFilter,
    count: Int,
    expanded: Boolean,
    compact: Boolean,
    labelsOnly: Boolean,
    modifier: Modifier,
    shortArtistLabel: Boolean = false,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.semantics {
            role = Role.Button
            stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто"
        },
        onClick = onClick,
        interactionSource = interactions,
        shape = RoundedCornerShape(14.dp),
        color = wallpaperPanelColor(if (expanded) colors.primaryContainer else colors.surfaceContainerHigh),
        contentColor = if (expanded) colors.onPrimaryContainer else colors.onSurface,
        border = if (focused) BorderStroke(2.dp, colors.primary) else null,
    ) {
        Row(
            modifier = Modifier.heightIn(min = if (compact) 40.dp else 48.dp).padding(horizontal = when {
                labelsOnly -> 3.dp
                shortArtistLabel -> 5.dp
                compact -> 8.dp
                else -> 12.dp
            }),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
        ) {
            if (!compact) {
                Icon(
                    when (group) {
                        SearchFilter.ARTIST -> Icons.Filled.Person
                        SearchFilter.PLAYLIST -> Icons.Filled.LibraryMusic
                        else -> Icons.Filled.Album
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = if ((labelsOnly || shortArtistLabel) && group == SearchFilter.ARTIST) "Артисты" else group.label,
                textAlign = if (labelsOnly) androidx.compose.ui.text.style.TextAlign.Center else null,
                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!compact) Text(count.toString(), style = MaterialTheme.typography.labelMedium)
            if (!labelsOnly) Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ResultCard(
    item: TypedResult,
    onArtistClick: (String) -> Unit,
    onPlaylistClick: (PlaylistInfo) -> Unit,
    onAlbumClick: ((Long, String) -> Unit)? = null,
    isTrackDownloading: Boolean,
    downloadingTrackId: String?,
    onDownloadTrack: (FullTrackInfo) -> Unit,
    onPlayTrack: (trackId: String, trackTitle: String, artistName: String) -> Unit,
    onWaveClick: ((WaveSearchResultInfo) -> Unit)? = null,
    playingTrackId: String? = null,
    isPlaying: Boolean = false,
    isPaused: Boolean = false,
    playbackPositionMs: Long = 0L,
    playbackDurationMs: Long = 0L,
    onTogglePlayPause: () -> Unit = {},
    onStopPlayback: () -> Unit = {},
    onSeek: (Long) -> Unit = {},
    isTrackDownloaded: (FullTrackInfo) -> Boolean = { false },
    isTrackInPlaylist: ((FullTrackInfo) -> Boolean)? = null,
    onDeleteTrack: ((trackId: String, trackTitle: String, artistName: String) -> Unit)? = null,
    onAddToPlaylist: ((FullTrackInfo) -> Unit)? = null,
    firstTrack: Boolean,
    lastTrack: Boolean,
    narrowTrack: Boolean,
    loadTrackThumbnail: Boolean,
    isArtistLiked: (Long) -> Boolean = { false },
    onToggleArtistLike: ((id: Long, name: String) -> Unit)? = null,
    isAlbumLiked: (Long) -> Boolean = { false },
    onToggleAlbumLike: ((AlbumInfo) -> Unit)? = null,
) {
    val track = item.track
    if (item.type == "track" && track != null) {
        val fullTrack = remember(track) { track.toFullTrackInfo().copy(albums = track.albums) }
        val artistsString = remember(fullTrack) { fullTrack.artists.joinToString { it.name } }
        val isCurrentTrackDownloading = isTrackDownloading && downloadingTrackId == fullTrack.id
        val isCurrentTrackActive = (isPlaying || isPaused) &&
            PlaybackQueueManager.isSameTrack(fullTrack, playingTrackId)
        val isCurrentTrackPlaying = isCurrentTrackActive && isPlaying && !isPaused
        val isDownloaded = fullTrack.isLocal || isTrackDownloaded(fullTrack)
        val isInPlaylist = isTrackInPlaylist?.invoke(fullTrack) ?: false

        SearchTrackRow(
            track = fullTrack,
            artists = artistsString,
            isFirst = firstTrack,
            isLast = lastTrack,
            narrow = narrowTrack,
            loadThumbnail = loadTrackThumbnail,
            state = TrackItemState(
                isDownloading = isCurrentTrackDownloading,
                isActive = isCurrentTrackActive,
                isPlaying = isCurrentTrackPlaying,
                isDownloaded = isDownloaded,
                isInPlaylist = isInPlaylist,
                playbackPositionMs = playbackPositionMs,
                playbackDurationMs = playbackDurationMs,
            ),
            actions = TrackItemActions(
                onPlay = { onPlayTrack(track.id, track.title, artistsString) },
                onTogglePlayPause = onTogglePlayPause,
                onSeek = onSeek,
                onDownload = { onDownloadTrack(fullTrack) },
                onDelete = if (onDeleteTrack != null) {
                    { onDeleteTrack(fullTrack.realId ?: track.id, track.title, artistsString) }
                } else null,
                onAddToPlaylist = if (onAddToPlaylist != null) {
                    { onAddToPlaylist(fullTrack) }
                } else null
            )
        )
        return
    }

    when (item.type) {
        "artist" -> item.artist?.let { artist ->
            val tracksCount = artist.counts?.tracks?.takeIf { it > 0 }
            val artistIdLong = artist.id.toLongOrNull()
            CompactEntityRow(
                title = artist.name,
                artistId = artist.id,
                coverUrl = artist.coverUri,
                coverType = ContentType.ARTIST,
                typeLabel = "Исполнитель",
                typeColor = searchTypeColor("artist"),
                meta = listOf(
                    artist.genres.take(2).joinToString(", ").replaceFirstChar { it.uppercase() },
                    tracksCount?.let { "$it треков" } ?: "",
                    artist.likesCount?.takeIf { it > 0 }?.let { "${formatCompactCount(it)} лайков" } ?: ""
                ),
                onClick = { onArtistClick(artist.id) },
                trailing = if (onToggleArtistLike != null && artistIdLong != null) {
                    {
                        LikeHeart(
                            liked = isArtistLiked(artistIdLong),
                            contentDescription = "Любимый исполнитель",
                        ) { onToggleArtistLike.invoke(artistIdLong, artist.name) }
                    }
                } else null,
            )
        }
        "playlist" -> item.playlist?.let { playlist ->
            CompactEntityRow(
                title = playlist.title.ifBlank { "Без названия" },
                coverUrl = playlist.coverUri,
                coverType = ContentType.PLAYLIST,
                typeLabel = "Плейлист",
                typeColor = searchTypeColor("playlist"),
                meta = listOf(when {
                        playlist.playlistUuid?.startsWith("yt:browse:") == true -> playlist.description.orEmpty()
                        playlist.trackCount > 0 -> playlistTrackCountLabel(playlist.trackCount)
                        else -> ""
                    }),
                onClick = { onPlaylistClick(playlist) }
            )
        }
        "album" -> item.album?.let { album ->
            CompactEntityRow(
                title = album.title.ifBlank { "Без названия" },
                coverUrl = album.coverUri,
                coverType = ContentType.ALBUM,
                titleLines = if (narrowTrack) 2 else 1,
                typeLabel = listOfNotNull("Альбом", album.year?.takeIf { it > 0 }?.toString()).joinToString(" · "),
                typeColor = searchTypeColor("album"),
                meta = listOfNotNull(
                    album.artistName?.takeIf { it.isNotBlank() },
                    album.trackCount.takeIf { it > 0 }?.let(::playlistTrackCountLabel),
                ),
                onClick = { onAlbumClick?.invoke(album.id, album.title) },
                trailing = if (onToggleAlbumLike != null) {
                    {
                        LikeHeart(
                            liked = isAlbumLiked(album.id),
                            contentDescription = "Любимый альбом",
                        ) { onToggleAlbumLike.invoke(album) }
                    }
                } else null,
            )
        }
    }
    if (item.type != "wave") return

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable { item.wave?.let { onWaveClick?.invoke(it) } },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            when (item.type) {
                "wave" -> {
                    val wave = item.wave
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Waves,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = wave?.title ?: "Моя Волна",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val sub = wave?.subTitle ?: "Моя волна по жанру"
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(
                            onClick = { wave?.let { onWaveClick?.invoke(it) } },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Слушать", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LikeHeart(liked: Boolean, contentDescription: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            contentDescription = contentDescription,
            tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}
