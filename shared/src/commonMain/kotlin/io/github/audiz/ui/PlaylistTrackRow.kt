package io.github.audiz.ui

import io.github.audiz.soundcloud.SoundCloud
import org.trnx.music.handheld.HandheldTrackActions
import org.trnx.music.handheld.handheldTrackMenu
import io.github.audiz.favoriteId
import io.github.audiz.isTrackFavorite
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import io.github.audiz.models.ChartPositionInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.search.spotifyTrackId
import io.github.audiz.LocalAudioFileInfo
import io.github.audiz.DispatcherIO
import io.github.audiz.inspectLocalAudioFile
import kotlinx.coroutines.withContext

internal val LocalLikedTrackIds = compositionLocalOf<Set<String>> { emptySet() }
internal val LocalPlaylistTrackKeys = compositionLocalOf<Set<String>> { emptySet() }
internal val LocalYoutubeRadio = compositionLocalOf<((String, String) -> Unit)?> { null }
internal val LocalToggleTrackLike = compositionLocalOf<((FullTrackInfo) -> Unit)?> { null }

internal fun isTrackLikedInSet(track: FullTrackInfo, likedIds: Set<String>): Boolean {
    return isTrackFavorite(track.favoriteId()) { id ->
        id in likedIds || id.substringBefore(":") in likedIds ||
            track.id in likedIds || track.id.removePrefix("local:").substringBefore(":") in likedIds
    }
}

internal fun isTrackInPlaylistKeys(track: FullTrackInfo, playlistKeys: Set<String>): Boolean {
    if (playlistKeys.isEmpty()) return false
    val normalizedId = track.id.replace('\\', '/')
    val cleanId = normalizedId.removePrefix("local:").substringBefore(":")
    val cleanPathFromId = normalizedId.removePrefix("local:")
    if (normalizedId in playlistKeys || cleanId in playlistKeys || cleanPathFromId in playlistKeys) return true
    val realId = track.realId?.takeIf { it.isNotBlank() }?.replace('\\', '/') ?: return false
    val cleanRealId = realId.removePrefix("local:").substringBefore(":")
    val cleanPathFromReal = realId.removePrefix("local:")
    return realId in playlistKeys || cleanRealId in playlistKeys || cleanPathFromReal in playlistKeys
}

@Composable
internal fun LazyListState.rememberVisiblePlaylistTrackIndices(): State<Set<Int>> = remember(this) {
    derivedStateOf { layoutInfo.visibleItemsInfo.mapTo(hashSetOf()) { it.index } }
}

@Composable
internal fun PlaylistTrackRow(
    track: FullTrackInfo,
    artists: String,
    loadThumbnail: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    isActive: Boolean,
    isPlaying: Boolean,
    chartPosition: ChartPositionInfo?,
    narrow: Boolean,
    onActivate: (() -> Unit)?,
    onAddToPlaylist: (() -> Unit)?,
    onQueue: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    extraMenuItems: (@Composable (dismiss: () -> Unit) -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    bottomContent: (@Composable () -> Unit)? = null,
    isLiked: Boolean = isTrackLikedInSet(track, LocalLikedTrackIds.current),
    isInPlaylist: Boolean = isTrackInPlaylistKeys(track, LocalPlaylistTrackKeys.current),
    onToggleLike: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onAlbumClick: ((albumId: Long, albumTitle: String) -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
    compact: Boolean = false,
    selecting: Boolean = false,
) {
    val toggleLikeFromLocal = LocalToggleTrackLike.current
    val resolvedToggleLike = onToggleLike ?: if (toggleLikeFromLocal != null && track.favoriteId() != null) {
        { toggleLikeFromLocal(track) }
    } else {
        null
    }
    val colors = MaterialTheme.colorScheme
    val corner = 14.dp
    val shape = RoundedCornerShape(
        topStart = if (isFirst) corner else 0.dp,
        topEnd = if (isFirst) corner else 0.dp,
        bottomStart = if (isLast) corner else 0.dp,
        bottomEnd = if (isLast) corner else 0.dp,
    )
    val title = track.title.ifBlank { "Без названия" }
    val spotify = spotifyTrackId(track.id) != null
    val cloud = if (SoundCloud.id(track.id) != null) SoundCloud.row(track.id) else null
    val album = listOfNotNull(cloud?.subtitle, track.albums.firstOrNull()?.title?.takeIf(String::isNotBlank))
        .joinToString(" · ")
    val showVersions = LocalShowVersions.current
    val radio = LocalYoutubeRadio.current?.takeIf { io.github.audiz.fckcensor.YtmCatalog.isYtmTrackId(track.id) }
    var showFileProperties by remember(track.id) { mutableStateOf(false) }
    val localFilePath = track.realId?.takeIf(::isLocalTrackId) ?: track.id.takeIf(::isLocalTrackId)
    val albumId = track.albums.firstOrNull()?.id?.takeIf { it > 0L }

    var focused by remember(track.id) { mutableStateOf(false) }
    val trackMenu = remember(track.id) { mutableStateOf(false) }
    if (!selecting) HandheldTrackActions(focused, trackMenu)
    val playbackModifier = if (onActivate == null) Modifier else Modifier
        .onFocusChanged { focused = it.isFocused }
        .clickable(
            role = Role.Button,
            onClickLabel = if (selecting) "Изменить выбор" else if (isPlaying) "Пауза" else "Воспроизвести",
            onClick = onActivate,
        )
        .pointerHoverIcon(PointerIcon.Hand)

    Column(
        modifier = modifier.fillMaxWidth().clip(shape).background(wallpaperPanelColor(colors.surfaceContainerHigh))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (isActive) colors.primary.copy(alpha = 0.10f) else Color.Transparent)
                .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
                .then(playbackModifier)
                .padding(start = if (leadingContent != null) 4.dp else 12.dp, end = 2.dp)
                .padding(vertical = if (compact) 3.dp else 8.dp)
                .heightIn(min = if (compact) 44.dp else 54.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leadingContent?.invoke()
            PlaylistTrackThumbnail(
                track = track,
                loadThumbnail = loadThumbnail,
                displaySize = when {
                    compact -> 40.dp
                    narrow -> 44.dp
                    else -> 52.dp
                },
                isLiked = isLiked,
                isInPlaylist = isInPlaylist,
            )
            Spacer(Modifier.width(if (narrow) 8.dp else 10.dp))
            Layout(
                modifier = Modifier.weight(1f),
                content = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (chartPosition != null) {
                            ChartPositionBadge(chartPosition)
                        }
                        if (spotify) Icon(SpotifyIcon, "Spotify", Modifier.size(16.dp), tint = colors.primary)
                        Text(
                            text = title,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isActive) colors.primary else colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = artists.ifBlank { "—" },
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        AiTrackBadge(track.id, track.artists)
                    }
                    if (album.isBlank()) Spacer(Modifier.size(0.dp)) else Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = if (albumId != null && onAlbumClick != null) {
                            Modifier.clickable(role = Role.Button, onClickLabel = "Открыть альбом $album") {
                                onAlbumClick.invoke(albumId, album)
                            }
                        } else Modifier,
                    ) {
                        if (narrow) {
                            Icon(
                                if (cloud == null) Icons.Filled.Album else Icons.Filled.Cloud,
                                contentDescription = if (cloud == null) "Альбом" else "SoundCloud",
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        Text(
                            text = album,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (albumId != null && onAlbumClick != null) colors.primary else colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (track.durationMs > 0L) {
                            Text(
                                text = formatTime(track.durationMs),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        trailingContent?.invoke()
                        if (!selecting) PlaylistTrackMenu(
                            menuState = trackMenu,
                            cloudId = SoundCloud.selected(track.id),
                            onRadio = radio?.let { open -> { open(track.id, track.title) } },
                            onAddToPlaylist = onAddToPlaylist.takeUnless { spotify },
                            onQueue = onQueue.takeUnless { spotify },
                            onRemove = onRemove.takeUnless { spotify },
                            isLiked = isLiked,
                            onToggleLike = resolvedToggleLike,
                            extraMenuItems = extraMenuItems.takeUnless { spotify },
                            onChooseSource = if (spotify || isLocalTrackId(track.id)) null else {
                                { showVersions(track) }
                            },
                            onDownload = if (spotify || isLocalTrackId(track.id)) null else onDownload,
                            onShowProperties = localFilePath?.let { { showFileProperties = true } },
                        )
                    }
                },
            ) { measurables, constraints ->
                val (titleLine, artistLine, albumLine, actions) = measurables
                val width = constraints.maxWidth
                val rowConstraints = constraints.copy(minWidth = 0, minHeight = 0)
                val controls = actions.measure(rowConstraints)
                val textWidth = (width - controls.width - 8.dp.roundToPx()).coerceAtLeast(0)
                val wideTextConstraints = rowConstraints.copy(maxWidth = width - 4.dp.roundToPx().coerceAtMost(width))
                val artistConstraints = rowConstraints.copy(maxWidth = textWidth)
                val titlePlaceable = titleLine.measure(if (narrow && album.isNotBlank()) wideTextConstraints else artistConstraints)
                val artistPlaceable = artistLine.measure(artistConstraints)
                val albumPlaceable = albumLine.measure(if (narrow) wideTextConstraints else artistConstraints)
                val metadataHeight = titlePlaceable.height + artistPlaceable.height + albumPlaceable.height
                val height = constraints.constrainHeight(maxOf(metadataHeight, controls.height))
                val textTop = (height - metadataHeight) / 2
                val artistTop = textTop + titlePlaceable.height
                val controlsCenter = if (narrow && album.isNotBlank()) artistTop + artistPlaceable.height / 2 else height / 2
                val controlsTop = (controlsCenter - controls.height / 2).coerceIn(0, (height - controls.height).coerceAtLeast(0))

                layout(width, height) {
                    titlePlaceable.placeRelative(0, textTop)
                    artistPlaceable.placeRelative(0, artistTop)
                    albumPlaceable.placeRelative(0, artistTop + artistPlaceable.height)
                    controls.placeRelative(width - controls.width, controlsTop)
                }
            }
        }
        bottomContent?.invoke()
        if (!isLast) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                color = colors.outlineVariant.copy(alpha = 0.55f),
            )
        }
    }

    if (showFileProperties && localFilePath != null) {
        LocalAudioPropertiesDialog(localFilePath, onDismiss = { showFileProperties = false })
    }
}

private fun formatLocalAudioSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "${formatFixedDecimal(bytes / 1073741824.0, 2)} ГБ"
    bytes >= 1L shl 20 -> "${formatFixedDecimal(bytes / 1048576.0, 2)} МБ"
    bytes >= 1L shl 10 -> "${formatFixedDecimal(bytes / 1024.0, 1)} КБ"
    else -> "$bytes Б"
}

private fun formatFixedDecimal(value: Double, decimals: Int): String {
    val factor = if (decimals == 2) 100L else 10L
    val scaled = kotlin.math.round(value * factor).toLong()
    val whole = scaled / factor
    val fraction = (scaled % factor).toString().padStart(decimals, '0')
    return "$whole.$fraction"
}

@Composable
private fun LocalAudioPropertiesDialog(path: String, onDismiss: () -> Unit) {
    val info by produceState<LocalAudioFileInfo?>(initialValue = null, path) {
        value = withContext(DispatcherIO) { inspectLocalAudioFile(path) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Свойства файла") },
        text = {
            val current = info
            if (current == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Проверяю аудиофайл…")
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Формат: ${current.format.ifBlank { "не распознан" }}")
                    Text("Размер: ${formatLocalAudioSize(current.sizeBytes)}")
                    Text("Длительность: ${if (current.durationMs > 0L) formatTime(current.durationMs) else "не определена"}")
                    Text("Битрейт: ${current.estimatedBitrateKbps?.let { "≈ $it кбит/с (оценка)" } ?: "не определён"}")
                    current.error?.let { Text("Проверка: $it", color = MaterialTheme.colorScheme.error) }
                    if (current.isValid) Text("Проверка: контейнер и длительность читаются")
                    Text(
                        "Оценка рассчитана по размеру всего файла и длительности, включая теги и обложку. " +
                            "Это не гарантированный битрейт исходного аудиопотока.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun PlaylistTrackThumbnail(
    track: FullTrackInfo,
    loadThumbnail: Boolean,
    displaySize: Dp,
    isLiked: Boolean = false,
    isInPlaylist: Boolean = false,
) {
    val thumbnailSize = if (with(LocalDensity.current) { displaySize.roundToPx() } <= 120) 120 else 200
    val coverUri = track.coverUri?.takeIf { it.isNotBlank() }
        ?: track.realId?.takeIf(::isLocalTrackId)
        ?: track.id.takeIf(::isLocalTrackId)
    var bitmap by remember(coverUri, thumbnailSize) {
        mutableStateOf(CoverImageLoader.peek(coverUri, thumbnailSize))
    }
    LaunchedEffect(coverUri, thumbnailSize, loadThumbnail) {
        if (loadThumbnail && bitmap == null && coverUri != null) {
            bitmap = CoverImageLoader.loadTrackThumbnail(coverUri, thumbnailSize)
        }
    }
    Box(
        modifier = Modifier
            .size(displaySize)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val artwork = bitmap
        if (artwork != null) {
            Image(
                painter = remember(artwork) { BitmapPainter(artwork, filterQuality = FilterQuality.Medium) },
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            ContentTypeIcon(ContentType.ALBUM, modifier = Modifier.size(22.dp))
        }
        if (isLiked || isInPlaylist) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(2.dp)
                    .size(14.dp)
                    .background(Color.Black.copy(alpha = 0.62f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isLiked) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = "В любимых",
                        tint = Color(0xFFFF3B5C),
                        modifier = Modifier.size(9.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = "В плейлисте",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistTrackMenu(
    menuState: MutableState<Boolean>,
    cloudId: Long?,
    onRadio: (() -> Unit)?,
    onAddToPlaylist: (() -> Unit)?,
    onQueue: (() -> Unit)?,
    onRemove: (() -> Unit)?,
    isLiked: Boolean,
    onToggleLike: (() -> Unit)?,
    extraMenuItems: (@Composable (dismiss: () -> Unit) -> Unit)?,
    onChooseSource: (() -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
    onShowProperties: (() -> Unit)? = null,
) {
    if (onAddToPlaylist == null && onQueue == null && onRemove == null &&
        onToggleLike == null && extraMenuItems == null && onChooseSource == null && onDownload == null && onShowProperties == null) return

    var expanded by menuState
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(44.dp).pointerHoverIcon(PointerIcon.Hand),
        ) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Действия с треком", modifier = Modifier.size(20.dp))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.handheldTrackMenu { expanded = false },
        ) {
            extraMenuItems?.invoke { expanded = false }
            if (onToggleLike != null) {
                DropdownMenuItem(
                    text = { Text(trackLikeLabel(isLiked), maxLines = 2) },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            contentDescription = null,
                            tint = if (isLiked) Color(0xFFFF3B5C) else LocalContentColor.current,
                        )
                    },
                    onClick = { expanded = false; onToggleLike() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
            if (onDownload != null) {
                DropdownMenuItem(
                    text = { Text(if (cloudId == null) "Скачать" else "Скачать из SoundCloud", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                    onClick = { expanded = false; onDownload() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
            if (onChooseSource != null) {
                DropdownMenuItem(
                    text = { Text("Другие версии…", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Album, contentDescription = null) },
                    onClick = { expanded = false; onChooseSource() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
            if (onShowProperties != null) {
                DropdownMenuItem(
                    text = { Text("Свойства файла", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                    onClick = { expanded = false; onShowProperties() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
            if (onRadio != null) {
                DropdownMenuItem(
                    text = { Text("Радио по треку", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Radio, contentDescription = null) },
                    onClick = { expanded = false; onRadio() },
                )
            }
            if (onAddToPlaylist != null) {
                DropdownMenuItem(
                    text = { Text("Добавить в плейлист", maxLines = 1) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
                    onClick = { expanded = false; onAddToPlaylist() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
            if (onQueue != null) {
                DropdownMenuItem(
                    text = { Text("В очередь", maxLines = 1) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                    onClick = { expanded = false; onQueue() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
            if (onRemove != null) {
                if (onAddToPlaylist != null || onQueue != null || onToggleLike != null) HorizontalDivider()
                val error = MaterialTheme.colorScheme.error
                DropdownMenuItem(
                    text = { Text("Удалить трек…", color = error, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = error) },
                    onClick = { expanded = false; onRemove() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
        }
    }
}

@Composable
private fun ChartPositionBadge(chart: ChartPositionInfo) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "#${chart.position}",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
        val trend = when (chart.progress?.lowercase()) {
            "up" -> (if (chart.shift > 0) "↑${chart.shift}" else "↑") to
                if (isDark) Color(0xFF4ADE80) else Color(0xFF16A34A)
            "down" -> (if (chart.shift > 0) "↓${chart.shift}" else "↓") to MaterialTheme.colorScheme.error
            "new" -> "NEW" to MaterialTheme.colorScheme.primary
            else -> null
        }
        if (trend != null) {
            Text(
                text = trend.first,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = trend.second,
                maxLines = 1
            )
        }
    }
}
