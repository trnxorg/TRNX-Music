package io.github.audiz.ui

import androidx.compose.material.icons.filled.OpenInNew
import io.github.audiz.soundcloud.SoundCloud
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.audiz.models.FullTrackInfo

/** 1 234 → «1,2 тыс.», 2 811 657 → «2,8 млн». */
internal fun formatCompactCount(value: Long): String = when {
    value >= 1_000_000L -> "${value / 1_000_000L},${(value % 1_000_000L) / 100_000L} млн"
    value >= 10_000L -> "${value / 1_000L} тыс."
    value >= 1_000L -> "${value / 1_000L},${(value % 1_000L) / 100L} тыс."
    else -> value.toString()
}

internal fun formatCompactCount(value: Int): String = formatCompactCount(value.toLong())

@Composable
internal fun searchTypeColor(type: String): Color {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (type) {
        "artist", "album" -> MaterialTheme.colorScheme.primary
        "playlist" -> if (isDark) Color(0xFFFB7185) else Color(0xFFE11D48)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

/**
 * Квадратная обложка компактной строки (исполнитель/альбом/плейлист/трек).
 * Пока картинка грузится или если её нет — иконка типа на нейтральной подложке.
 * Исполнителям — круглая рамка, остальным — скруглённый квадрат.
 */
@Composable
internal fun RowCoverThumb(
    coverUrl: String?,
    type: ContentType,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val bitmap = rememberCoverBitmap(coverUrl, 200)
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(if (type == ContentType.ARTIST) size / 2 else 8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                painter = remember(bitmap) { BitmapPainter(bitmap, filterQuality = FilterQuality.Medium) },
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            ContentTypeIcon(type, modifier = Modifier.size(size / 2))
        }
    }
}

@Composable
internal fun CompactEntityRow(
    title: String,
    typeLabel: String,
    typeColor: Color,
    meta: List<String>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    artistId: String? = null,
    coverUrl: String? = null,
    coverType: ContentType = ContentType.ALBUM,
    titleLines: Int = 1,
    trailing: (@Composable () -> Unit)? = null
) {
    val shape = RoundedCornerShape(14.dp)
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(wallpaperPanelColor(colors.surfaceContainerHigh))
            .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interactions, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RowCoverThumb(coverUrl = coverUrl, type = coverType, size = 44.dp)
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = typeLabel.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = typeColor,
                    maxLines = 1
                )
                AiArtistBadge(artistId)
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = titleLines,
                overflow = TextOverflow.Ellipsis
            )
            val metaText = meta.filter { it.isNotBlank() }.joinToString(" · ")
            if (metaText.isNotEmpty()) {
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            trailing()
            Spacer(modifier = Modifier.width(4.dp))
        }
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
internal fun SearchTrackRow(
    track: FullTrackInfo,
    artists: String,
    state: TrackItemState,
    actions: TrackItemActions,
    isFirst: Boolean,
    isLast: Boolean,
    narrow: Boolean,
    loadThumbnail: Boolean,
) {
    val cloudId = SoundCloud.selected(track.id)
    val cloud = cloudId?.let { SoundCloud.row("sc:$it") }
    val browser = LocalUriHandler.current
    PlaylistTrackRow(
        track = track,
        artists = artists,
        loadThumbnail = loadThumbnail,
        isFirst = isFirst,
        isLast = isLast,
        isActive = state.isActive,
        isPlaying = state.isPlaying,
        chartPosition = null,
        narrow = narrow,
        compact = org.trnx.music.handheld.LocalCompactSearch.current,
        onActivate = if (state.isActive) actions.onTogglePlayPause else actions.onPlay,
        onAddToPlaylist = null,
        onQueue = null,
        onRemove = null,
        extraMenuItems = { dismiss ->
            actions.onAddToPlaylist?.let { add ->
                DropdownMenuItem(
                    text = { Text(if (state.isInPlaylist) "В плейлисте" else "Добавить в плейлист", maxLines = 1) },
                    leadingIcon = {
                        val icon = if (state.isInPlaylist) Icons.AutoMirrored.Filled.PlaylistAddCheck
                            else Icons.AutoMirrored.Filled.PlaylistAdd
                        Icon(icon, contentDescription = null)
                    },
                    onClick = { dismiss(); add() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
            DropdownMenuItem(
                text = {
                    Text(
                        when {
                            state.isDownloading -> "Скачивается…"
                            state.isDownloaded -> "Сохранено на диске"
                            cloudId != null -> "Скачать из SoundCloud"
                            else -> "Скачать"
                        },
                        maxLines = 1,
                    )
                },
                leadingIcon = {
                    Icon(if (state.isDownloaded) Icons.Filled.Check else Icons.Filled.Download, contentDescription = null)
                },
                enabled = !state.isDownloading,
                onClick = { dismiss(); actions.onDownload() },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
            cloud?.permalink?.let { url ->
                DropdownMenuItem(
                    text = { Text("Открыть в SoundCloud") },
                    leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                    onClick = { dismiss(); runCatching { browser.openUri(url) } },
                )
            }
            if (state.isDownloaded && !state.isDownloading) actions.onDelete?.let { delete ->
                DropdownMenuItem(
                    text = { Text("Удалить с диска", color = MaterialTheme.colorScheme.error, maxLines = 1) },
                    leadingIcon = {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    },
                    onClick = { dismiss(); delete() },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }
        },
        trailingContent = if (state.isDownloading) {
            { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) }
        } else null,
        bottomContent = if (state.isActive) {
            {
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    ThinTrackProgressBar(
                        playbackPositionMs = state.playbackPositionMs,
                        playbackDurationMs = state.playbackDurationMs,
                        onSeek = actions.onSeek,
                        isPlaying = state.isPlaying,
                        trackKey = track.id,
                    )
                }
            }
        } else null,
    )
}
