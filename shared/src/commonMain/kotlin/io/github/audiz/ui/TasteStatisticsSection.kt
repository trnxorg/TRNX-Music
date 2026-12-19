package io.github.audiz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.wave.*
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TasteStatisticsContent(
    stats: TasteStatisticsSnapshot?,
    isLoading: Boolean,
    isExporting: Boolean,
    exportResultPath: String?,
    exportMessage: String?,
    onRefresh: () -> Unit,
    onExport: () -> Unit,
    onPlayTrackList: (tracks: List<FullTrackInfo>, startTrack: FullTrackInfo?) -> Unit,
    onToggleTrackLike: (FullTrackInfo) -> Unit,
) {
    LaunchedEffect(Unit) {
        if (stats == null && !isLoading) {
            onRefresh()
        }
    }

    if (isLoading && stats == null) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                Text(
                    "Собираем статистику вкуса…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val data = stats ?: TasteStatisticsSnapshot()
    val accent = MaterialTheme.colorScheme.primary

    var showAllArtists by remember { mutableStateOf(false) }
    var showAllSoftLikes by remember { mutableStateOf(false) }
    var showAllTopTracks by remember { mutableStateOf(false) }
    var expandedArtistName by remember { mutableStateOf<String?>(null) }
    // Локальное мгновенное отражение лайков, поставленных прямо со страницы статистики
    val likedOverrides = remember(data) { mutableStateMapOf<String, Boolean>() }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Четыре карточки-метрики (4×1 на широких окнах, 2×2 на узких)
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWide = maxWidth >= 520.dp
            val gap = 8.dp
            val coveragePct = if (data.likedArtistsTotal > 0) {
                (data.likedArtistsCovered * 100) / data.likedArtistsTotal
            } else 0

            val cards = listOf(
                Triple("Дослушано", "${data.totalCompletedPlays}", formatListeningDuration(data.estimatedListeningMinutes)),
                Triple("Любимые", "${data.likesCount}", if (data.softLikesCount > 0) "+${data.softLikesCount} мягких" else "в библиотеке"),
                Triple("Граф вкуса", "${data.graphArtistCount}", if (data.likedArtistsTotal > 0) "покрытие $coveragePct%" else "${data.graphEdgeCount} связей"),
                Triple("Точность волны", data.waveLockedHitRatePercent?.let { "$it%" } ?: "—", if (data.waveEvaluatedTracks > 0) "оценок: ${data.waveEvaluatedTracks}" else "мало данных"),
            )

            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    cards.forEach { (title, value, subtitle) ->
                        StatMetricCard(
                            title = title,
                            value = value,
                            subtitle = subtitle,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    cards.chunked(2).forEach { rowCards ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                        ) {
                            rowCards.forEach { (title, value, subtitle) ->
                                StatMetricCard(
                                    title = title,
                                    value = value,
                                    subtitle = subtitle,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Наша Волна в цифрах (детальная телеметрия)
        if (data.waveEvaluatedTracks > 0 || data.fatiguedTracksCount > 0 || data.rediscoveryTracksCount > 0) {
            StatsCardContainer(title = "Наша Волна в цифрах", icon = Icons.Filled.Waves) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (data.waveExploringHitRatePercent != null || data.waveLockedHitRatePercent != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            WavePhaseMiniBar(
                                label = "Поиск вайба",
                                percent = data.waveExploringHitRatePercent,
                                barColor = accent.copy(alpha = 0.45f),
                                modifier = Modifier.weight(1f),
                            )
                            WavePhaseMiniBar(
                                label = "Вайб пойман",
                                percent = data.waveLockedHitRatePercent,
                                barColor = accent,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        data.waveAvgTimeToVibe?.let { ttv ->
                            val ttvText = if (ttv == ttv.toInt().toFloat()) "${ttv.toInt()}" else "$ttv"
                            StatPillBadge("Вход в вайб: ~$ttvText скип.")
                        }
                        if (data.fatiguedTracksCount > 0) {
                            StatPillBadge("На отдыхе: ${data.fatiguedTracksCount}")
                        }
                        if (data.rediscoveryTracksCount > 0) {
                            StatPillBadge("Давно не слушали: ${data.rediscoveryTracksCount}")
                        }
                        if (data.graphEdgeCount > 0) {
                            StatPillBadge("Связей в графе: ${formatCompactTokens(data.graphEdgeCount)}")
                        }
                    }
                }
            }
        }

        // 2б. ИИ-волна в цифрах (телеметрия из общего трейса)
        if (data.aiTelemetry.hasAnyActivity) {
            AiWaveTelemetryCard(
                ai = data.aiTelemetry,
                accent = accent,
            )
        }

        // 3. Эпохи (Десятилетия)
        if (data.decades.size >= 2) {
            StatsCardContainer(title = "Эпохи", icon = Icons.Filled.History) {
                DecadesHistogram(decades = data.decades, accent = accent)
            }
        }

        // 4. Источники прослушивания
        if (data.sources.isNotEmpty()) {
            StatsCardContainer(title = "Источники прослушивания", icon = Icons.Filled.Public) {
                SourcesStackedBar(sources = data.sources, accent = accent)
            }
        }

        // 5. Музыкальный портрет (Топ жанров)
        if (data.topGenres.isNotEmpty()) {
            StatsCardContainer(title = "Музыкальный портрет", icon = Icons.Filled.PieChart) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    data.topGenres.forEach { genre ->
                        GenreBarRow(genre = genre, accent = accent)
                    }
                }
            }
        }

        // 6. Топ артистов и связи в графе (кликабельно — раскрывает до 10 соседей с %)
        if (data.topArtists.isNotEmpty()) {
            val visibleArtists = if (showAllArtists) data.topArtists else data.topArtists.take(6)
            StatsCardContainer(title = "Топ артистов и связи в графе", icon = Icons.Filled.Hub) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    visibleArtists.forEach { artist ->
                        val isExpanded = expandedArtistName == artist.name
                        ArtistGraphRow(
                            artist = artist,
                            accent = accent,
                            isExpanded = isExpanded,
                            onToggleExpand = {
                                expandedArtistName = if (isExpanded) null else artist.name
                            },
                        )
                    }
                    if (data.topArtists.size > 6) {
                        ExpandToggleLink(
                            expanded = showAllArtists,
                            totalCount = data.topArtists.size,
                            onClick = { showAllArtists = !showAllArtists },
                        )
                    }
                }
            }
        }

        // 7. Мягкие лайки (нравятся, но ещё без лайка) — все треки, клик = играть, сердечко = лайк
        if (data.topSoftLikedTracks.isNotEmpty()) {
            val allSoftTracks = remember(data.topSoftLikedTracks) { data.topSoftLikedTracks.map { it.track } }
            val visibleSoft = if (showAllSoftLikes) data.topSoftLikedTracks else data.topSoftLikedTracks.take(5)
            StatsCardContainer(
                title = "Нравятся, но ещё без лайка (${data.topSoftLikedTracks.size})",
                icon = Icons.Filled.FavoriteBorder,
                headerAction = {
                    TextButton(
                        onClick = { onPlayTrackList(allSoftTracks, allSoftTracks.firstOrNull()) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                        Text("Слушать все", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    visibleSoft.forEachIndexed { idx, track ->
                        val isLiked = likedOverrides[track.track.id] ?: track.isLiked
                        StatTrackRow(
                            index = idx + 1,
                            track = track,
                            isLiked = isLiked,
                            onPlay = { onPlayTrackList(allSoftTracks, track.track) },
                            onToggleLike = {
                                likedOverrides[track.track.id] = !isLiked
                                onToggleTrackLike(track.track)
                            },
                        )
                    }
                    if (data.topSoftLikedTracks.size > 5) {
                        ExpandToggleLink(
                            expanded = showAllSoftLikes,
                            totalCount = data.topSoftLikedTracks.size,
                            onClick = { showAllSoftLikes = !showAllSoftLikes },
                        )
                    }
                }
            }
        }

        // 8. Самые частые треки
        if (data.topTracks.isNotEmpty()) {
            val allTopTracks = remember(data.topTracks) { data.topTracks.map { it.track } }
            val visibleTop = if (showAllTopTracks) data.topTracks else data.topTracks.take(5)
            StatsCardContainer(
                title = "Чаще всего дослушиваете",
                icon = Icons.Filled.Replay,
                headerAction = {
                    TextButton(
                        onClick = { onPlayTrackList(allTopTracks, allTopTracks.firstOrNull()) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                        Text("Слушать все", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    visibleTop.forEachIndexed { idx, track ->
                        val isLiked = likedOverrides[track.track.id] ?: track.isLiked
                        StatTrackRow(
                            index = idx + 1,
                            track = track,
                            isLiked = isLiked,
                            onPlay = { onPlayTrackList(allTopTracks, track.track) },
                            onToggleLike = {
                                likedOverrides[track.track.id] = !isLiked
                                onToggleTrackLike(track.track)
                            },
                        )
                    }
                    if (data.topTracks.size > 5) {
                        ExpandToggleLink(
                            expanded = showAllTopTracks,
                            totalCount = data.topTracks.size,
                            onClick = { showAllTopTracks = !showAllTopTracks },
                        )
                    }
                }
            }
        }

        // 9. Экспорт графа и диагностики Нашей Волны
        StatsCardContainer(title = "Экспорт профиля Нашей Волны", icon = Icons.Filled.FileDownload) {
            val clipboard = LocalClipboardManager.current
            var justCopied by remember { mutableStateOf(false) }
            LaunchedEffect(justCopied) {
                if (justCopied) {
                    delay(2000)
                    justCopied = false
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Выгружает граф схожести, статистику треков, события Нашей Волны и телеметрию ИИ-волны в один JSON-файл (без ключей и путей к файлам) — удобно для анализа подбора треков.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onExport,
                        enabled = !isExporting,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(36.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("Экспортировать JSON", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onRefresh,
                        enabled = !isLoading,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(36.dp).pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Обновить", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                    if (!exportResultPath.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(exportResultPath))
                                justCopied = true
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.height(36.dp).pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(
                                if (justCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (justCopied) "Скопировано" else "Копировать путь", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }
                if (!exportMessage.isNullOrBlank()) {
                    Text(
                        text = exportMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun WavePhaseMiniBar(
    label: String,
    percent: Int?,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = percent?.let { "$it%" } ?: "—",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (percent != null && percent > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((percent / 100f).coerceIn(0.05f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(barColor),
                )
            }
        }
    }
}

@Composable
private fun StatPillBadge(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiWaveTelemetryCard(
    ai: AiWaveTelemetrySummary,
    accent: Color,
) {
    val colors = MaterialTheme.colorScheme
    StatsCardContainer(title = "ИИ-волна в цифрах", icon = Icons.Filled.AutoAwesome) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val hitRateBars = buildList {
                ai.aiWaveHitRatePercent?.let { add(Triple("ИИ-волна", it, accent)) }
                ai.postSanitizeHitRatePercent?.let { add(Triple("После санитара", it, accent.copy(alpha = 0.72f))) }
                ai.postRecoveryHitRatePercent?.let { add(Triple("После 3 скипов", it, colors.secondary)) }
            }
            if (hitRateBars.isNotEmpty()) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    if (maxWidth < 340.dp && hitRateBars.size >= 3) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            hitRateBars.forEach { (label, pct, barColor) ->
                                WavePhaseMiniBar(
                                    label = label,
                                    percent = pct,
                                    barColor = barColor,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            hitRateBars.forEach { (label, pct, barColor) ->
                                WavePhaseMiniBar(
                                    label = label,
                                    percent = pct,
                                    barColor = barColor,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (ai.totalCalls > 0) StatPillBadge("Запросов: ${ai.totalCalls}")
                if (ai.totalTokens > 0) StatPillBadge("Токены: ${formatCompactTokens(ai.totalTokens)}")
                if (ai.avgLatencyMs > 0L) StatPillBadge("Отклик: ~${ai.avgLatencyMs}\u00A0мс")
                if (ai.totalDroppedTracks > 0) StatPillBadge("Отсеяно: ${ai.totalDroppedTracks}")
                if (ai.totalPickedTracks > 0) StatPillBadge("Поднято: ${ai.totalPickedTracks}")
                if (ai.recoveryCalls > 0) StatPillBadge("Смен кластера: ${ai.recoveryCalls}")
                if (ai.dailyCardLaunches > 0) StatPillBadge("Волн дня: ${ai.dailyCardLaunches}")
                if (ai.fallbackSwitches > 0) StatPillBadge("Fallback: ${ai.fallbackSwitches}")
                if (ai.errorCount > 0) StatPillBadge("Ошибок: ${ai.errorCount}")
            }

            if (ai.providers.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ai.providers.forEach { p ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = p.provider,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            Text(
                                text = buildString {
                                    append("${p.calls}\u00A0зап.")
                                    if (p.avgLatencyMs > 0L) append(" · ${p.avgLatencyMs}\u00A0мс")
                                    if (p.totalTokens > 0) append(" · ${formatCompactTokens(p.totalTokens)}")
                                    if (p.errors > 0) append(" · ${p.errors}\u00A0ош.")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (p.errors > 0 && p.calls == 0) colors.error else colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatCompactTokens(tokens: Int): String = when {
    tokens >= 1_000_000 -> "${((tokens / 100_000.0).toInt()) / 10.0}M"
    tokens >= 10_000 -> "${tokens / 1_000}k"
    tokens >= 1_000 -> "${((tokens / 100.0).toInt()) / 10.0}k"
    else -> "$tokens"
}

@Composable
private fun DecadesHistogram(decades: List<TasteDecadeStat>, accent: Color) {
    val barMaxHeight = 56.dp
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        decades.forEach { d ->
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "${d.count}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(barMaxHeight),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.65f)
                            .height((barMaxHeight * d.share.coerceIn(0.10f, 1f)))
                            .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                            .background(accent.copy(alpha = 0.45f + 0.50f * d.share)),
                    )
                }
                Text(
                    text = d.label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourcesStackedBar(sources: List<TasteSourceStat>, accent: Color) {
    val palette = listOf(
        accent,
        accent.copy(alpha = 0.65f),
        MaterialTheme.colorScheme.secondary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.outline,
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            sources.forEachIndexed { idx, src ->
                val weight = src.share.coerceAtLeast(0.03f)
                Box(
                    modifier = Modifier
                        .weight(weight)
                        .fillMaxHeight()
                        .background(palette[idx % palette.size]),
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            sources.forEachIndexed { idx, src ->
                val pct = (src.share * 100f).toInt().coerceAtLeast(1)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(palette[idx % palette.size]),
                    )
                    Text(
                        text = "${src.label} $pct%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandToggleLink(expanded: Boolean, totalCount: Int, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        modifier = Modifier.height(30.dp).pointerHoverIcon(PointerIcon.Hand),
    ) {
        Text(
            text = if (expanded) "Свернуть" else "Показать все ($totalCount)",
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun StatMetricCard(
    title: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatsCardContainer(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    headerAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            headerAction?.invoke()
        }
        content()
    }
}

@Composable
private fun GenreBarRow(genre: TasteGenreStat, accent: Color) {
    val pct = (genre.share * 100f).toInt().coerceIn(1, 100)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = genre.name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(genre.share.coerceIn(0.05f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(accent.copy(alpha = 0.85f)),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistGraphRow(
    artist: TasteArtistStat,
    accent: Color,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val clickable = artist.neighbors.isNotEmpty()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .then(
                if (clickable) {
                    Modifier
                        .clickable(onClick = onToggleExpand)
                        .pointerHoverIcon(PointerIcon.Hand)
                } else {
                    Modifier
                }
            )
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val badges = buildList {
                if (artist.likesCount > 0) add("♥ ${artist.likesCount}")
                if (artist.completedCount > 0) add("▶ ${artist.completedCount}")
            }.joinToString(" · ")
            if (badges.isNotEmpty()) {
                Text(
                    text = badges,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (clickable) {
                Icon(
                    imageVector = if (isExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp).size(15.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(artist.share)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(accent.copy(alpha = 0.75f)),
            )
        }
        if (isExpanded && artist.neighbors.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                artist.neighbors.forEach { nbr ->
                    Text(
                        text = "${nbr.name} · ${nbr.weightPercent}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(accent.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        } else if (artist.topNeighbors.isNotEmpty()) {
            Text(
                text = "Рядом в графе: ${artist.topNeighbors.joinToString(", ")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatTrackRow(
    index: Int,
    track: TasteTrackStat,
    isLiked: Boolean,
    onPlay: () -> Unit,
    onToggleLike: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onPlay)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "$index.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(22.dp),
            maxLines = 1,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onToggleLike)
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            if (isLiked) {
                Icon(
                    imageVector = Icons.Filled.Favorite,
                    contentDescription = "Убрать из любимых",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            } else if (track.softLikeLevel > 0f) {
                SoftFavoriteHeartIcon(
                    level = track.softLikeLevel,
                    contentDescription = "Добавить в любимые",
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.FavoriteBorder,
                    contentDescription = "Добавить в любимые",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Text(
            text = "×${track.completedCount}",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

private fun formatListeningDuration(totalMinutes: Long): String {
    if (totalMinutes <= 0L) return "0 мин"
    val hours = totalMinutes / 60L
    val mins = totalMinutes % 60L
    return when {
        hours > 0L && mins > 0L -> "~$hours ч $mins мин"
        hours > 0L -> "~$hours ч"
        else -> "~$mins мин"
    }
}
