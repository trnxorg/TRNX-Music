package io.github.audiz.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.models.ChartCollection
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.PersonalPlaylistInfo
import io.github.audiz.models.PersonalPlaylistItemData
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.ui.playlists.formatTrackPlural

private const val SHOWCASE_COMPACT_WIDTH_DP = 540

@Composable
internal fun CollectionsShowcaseScreen(
    personalPlaylists: List<PersonalPlaylistItemData>,
    charts: List<ChartCollection>,
    editorialPlaylists: List<PlaylistInfo>,
    newReleases: List<NewReleaseAlbum>,
    isLoading: Boolean,
    gridState: LazyGridState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectPersonal: (PersonalPlaylistInfo, String) -> Unit,
    onSelectChart: (ChartCollection) -> Unit,
    onSelectPlaylist: (PlaylistInfo) -> Unit,
    onSelectRelease: (NewReleaseAlbum) -> Unit,
    modifier: Modifier = Modifier,
) {
    val personalItems = remember(personalPlaylists) {
        personalPlaylists.mapNotNull { item ->
            item.playlist?.takeIf { it.canOpen }?.let { Triple(it, item.displayTitle, item.description) }
        }.distinctBy { it.first.stableKey }
    }
    var showAllEditorialPlaylists by remember { mutableStateOf(false) }
    var showAllNewReleases by remember { mutableStateOf(false) }

    val hasAnyContent = charts.isNotEmpty() || personalItems.isNotEmpty() ||
        editorialPlaylists.isNotEmpty() || newReleases.isNotEmpty()

    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val compact = maxWidth < SHOWCASE_COMPACT_WIDTH_DP.dp
        val columns = if (compact) GridCells.Fixed(2) else GridCells.Adaptive(156.dp)
        val initialLimit = if (compact) 4 else 8
        val visibleEditorialPlaylists = if (showAllEditorialPlaylists) editorialPlaylists else editorialPlaylists.take(initialLimit)
        val visibleNewReleases = if (showAllNewReleases) newReleases else newReleases.take(initialLimit)

        Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TopBarIconButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад",
                    size = 40.dp,
                    outlined = true,
                    onClick = onBack,
                )
                Text(
                    text = "Подборки и чарты",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isLoading) {
                    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                } else {
                    TopBarIconButton(
                        icon = Icons.Filled.Refresh,
                        contentDescription = "Обновить",
                        size = 40.dp,
                        onClick = onRefresh,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            if (!hasAnyContent) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (isLoading) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Подборки и чарты пока недоступны", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(
                                onClick = onRefresh,
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text("Обновить")
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = columns,
                    state = gridState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (charts.isNotEmpty()) {
                        item(key = "header_charts", span = { GridItemSpan(maxLineSpan) }) {
                            ShowcaseSectionHeader(
                                title = "Чарты и топы",
                                icon = Icons.AutoMirrored.Filled.TrendingUp,
                                iconTint = homeIconTint(Color(0xFFE0A4B9))
                            )
                        }
                        items(
                            items = charts,
                            key = { "chart_${it.chartId}" },
                            span = {
                                val spanCount = if (compact || maxLineSpan % 2 != 0) maxLineSpan else maxLineSpan / 2
                                GridItemSpan(spanCount)
                            }
                        ) { chart ->
                            ChartShowcaseCard(chart = chart, onClick = { onSelectChart(chart) })
                        }
                    }

                    if (personalItems.isNotEmpty()) {
                        item(key = "header_personal", span = { GridItemSpan(maxLineSpan) }) {
                            ShowcaseSectionHeader(
                                title = "Для вас",
                                icon = Icons.Filled.Layers,
                                iconTint = homeIconTint(Color(0xFFC3AEDB))
                            )
                        }
                        items(personalItems, key = { "personal_${it.first.stableKey}" }) { (playlist, title, description) ->
                            ShowcaseSquareCard(
                                title = title,
                                subtitle = description?.takeIf { it.isNotBlank() },
                                coverUri = playlist.cover?.uri,
                                fallbackIcon = Icons.Filled.Layers,
                                onClick = { onSelectPersonal(playlist, title) }
                            )
                        }
                    }

                    if (editorialPlaylists.isNotEmpty()) {
                        item(key = "header_new_playlists", span = { GridItemSpan(maxLineSpan) }) {
                            ShowcaseSectionHeader(
                                title = "Новые плейлисты",
                                icon = Icons.AutoMirrored.Filled.QueueMusic,
                                iconTint = homeIconTint(Color(0xFF8CC5CA)),
                                toggleLabel = if (editorialPlaylists.size > initialLimit) {
                                    if (showAllEditorialPlaylists) "Свернуть" else "Все (${editorialPlaylists.size})"
                                } else null,
                                onToggle = { showAllEditorialPlaylists = !showAllEditorialPlaylists }
                            )
                        }
                        items(
                            items = visibleEditorialPlaylists,
                            key = { pl -> "editorial_pl_${pl.playlistUuid?.takeIf(String::isNotBlank) ?: "${pl.uid}:${pl.kind ?: 0L}"}" }
                        ) { playlist ->
                            val subtitle = playlist.description?.takeIf { it.isNotBlank() }
                                ?: playlist.trackCount.takeIf { it > 0 }?.let { "$it ${formatTrackPlural(it)}" }
                            ShowcaseSquareCard(
                                title = playlist.title,
                                subtitle = subtitle,
                                coverUri = playlist.coverUri,
                                fallbackIcon = Icons.AutoMirrored.Filled.QueueMusic,
                                onClick = { onSelectPlaylist(playlist) }
                            )
                        }
                    }

                    if (newReleases.isNotEmpty()) {
                        item(key = "header_new_releases", span = { GridItemSpan(maxLineSpan) }) {
                            ShowcaseSectionHeader(
                                title = "Новые релизы",
                                icon = Icons.Filled.Album,
                                iconTint = homeIconTint(Color(0xFF8AC8AB)),
                                toggleLabel = if (newReleases.size > initialLimit) {
                                    if (showAllNewReleases) "Свернуть" else "Все (${newReleases.size})"
                                } else null,
                                onToggle = { showAllNewReleases = !showAllNewReleases }
                            )
                        }
                        items(visibleNewReleases, key = { "release_${it.externalBrowseId ?: it.id}" }) { release ->
                            ShowcaseSquareCard(
                                title = release.title,
                                subtitle = buildReleaseSubtitle(release),
                                coverUri = release.coverUri,
                                fallbackIcon = Icons.Filled.Album,
                                onClick = { onSelectRelease(release) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShowcaseSectionHeader(
    title: String,
    icon: ImageVector,
    iconTint: Color,
    toggleLabel: String? = null,
    onToggle: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (toggleLabel != null && onToggle != null) {
            Text(
                text = toggleLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onToggle)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun ChartShowcaseCard(chart: ChartCollection, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val cover = rememberCoverBitmap(chart.coverUri, size = 200)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand),
        shape = RoundedCornerShape(14.dp),
        color = wallpaperPanelColor(colors.surfaceContainerLow),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier.size(68.dp).clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                if (cover != null) {
                    Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(
                        Icons.AutoMirrored.Filled.TrendingUp,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = chart.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val previewTracks = chart.tracks.take(3)
                if (previewTracks.isNotEmpty()) {
                    previewTracks.forEachIndexed { idx, entry ->
                        val rank = entry.chart?.position ?: (idx + 1)
                        val artist = entry.track.artists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() }
                        val line = if (artist != null) "$rank. $artist — ${entry.track.title}" else "$rank. ${entry.track.title}"
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    val fallbackText = chart.description?.takeIf { it.isNotBlank() }
                        ?: chart.trackCount.takeIf { it > 0 }?.let { "$it ${formatTrackPlural(it)}" }
                    if (fallbackText != null) {
                        Text(
                            text = fallbackText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ShowcaseSquareCard(
    title: String,
    subtitle: String?,
    coverUri: String?,
    fallbackIcon: ImageVector,
    onClick: () -> Unit
) {
    val cover = rememberCoverBitmap(coverUri, size = 200)
    Column(
        Modifier.clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            if (cover != null) {
                Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(
                    fallbackIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
        Column(
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun buildReleaseSubtitle(release: NewReleaseAlbum): String? {
    val artistText = release.artists.joinToString(", ").takeIf { it.isNotBlank() }
    val typeLabel = when (release.type?.lowercase()) {
        "single" -> "Сингл"
        else -> null
    }
    val yearLabel = release.year?.takeIf { it > 0 }?.toString()
    val service = if (release.externalBrowseId != null) "YouTube Music" else null
    return listOfNotNull(typeLabel, artistText, yearLabel, service)
        .joinToString(" · ")
        .takeIf { it.isNotBlank() }
}
