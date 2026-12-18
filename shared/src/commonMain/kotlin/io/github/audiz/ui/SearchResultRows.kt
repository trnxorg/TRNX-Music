package io.github.audiz.ui


import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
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
        "artist" -> if (isDark) Color(0xFFD0BCFF) else Color(0xFF6750A4)
        "playlist" -> if (isDark) Color(0xFFFB7185) else Color(0xFFE11D48)
        "album" -> if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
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
    artistId: String? = null
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(typeColor.copy(alpha = 0.14f))
            .border(0.5.dp, typeColor.copy(alpha = 0.28f), shape)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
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
                maxLines = 1,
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
