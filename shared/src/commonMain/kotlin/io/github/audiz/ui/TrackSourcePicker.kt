package io.github.audiz.ui

import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Surface
import io.github.audiz.search.VersionRow
import io.github.audiz.search.VersionBatch
import io.github.audiz.search.VersionSearch
import io.github.audiz.search.VersionQuery
import io.github.audiz.search.runVersionSearch
import io.github.audiz.search.uniqueTracks
import io.github.audiz.torrent.TorrentPicker
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.CancellationException

internal val LocalShowVersions = androidx.compose.runtime.staticCompositionLocalOf<(FullTrackInfo) -> Unit> { {} }

@Composable
internal fun TrackSourcePickerDialog(
    track: FullTrackInfo,
    search: VersionSearch,
    currentAudio: String? = null,
    currentKbps: Int? = null,
    picker: TorrentPicker,
    onPlayVersion: (FullTrackInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    var inspecting by remember(track.id) { mutableStateOf<VersionRow?>(null) }
    val batches = remember(track.id) { mutableStateListOf<VersionBatch>() }
    val pending = remember(track.id) { mutableStateListOf<String>() }
    var searchAttempt by remember(track.id) { mutableStateOf(0) }
    val standalone = io.github.audiz.search.spotifyTrackId(track.id) != null
    var selected by remember(track.id) { mutableStateOf(if (standalone) null else YtmFallback.getOverride(track.id)) }
    val artist = remember(track.id) { VersionQuery.from(track).artist }
    suspend fun load(sources: List<io.github.audiz.search.VersionLookup>) {
        pending.addAll(sources.map { it.source })
        try {
            runVersionSearch(sources) { result ->
                pending.remove(result.source)
                val index = batches.indexOfFirst { it.source == result.source }
                if (index < 0) batches.add(result)
                else if (result.error == null) batches[index] = result
                else batches[index] = batches[index].copy(error = result.error)
            }
        } finally {
            pending.removeAll(sources.map { it.source }.toSet())
        }
    }
    LaunchedEffect(track.id, searchAttempt) { load(search.sources(track)) }
    inspecting?.let { candidate ->
        VersionQualityDialog(candidate, search, currentAudio, currentKbps, standalone, close = { inspecting = null }) { audio ->
            if (standalone) {
                val song = candidate.track ?: return@VersionQualityDialog
                YtmFallback.registerTrack(song.id, song)
                onPlayVersion(song)
            } else {
                YtmFallback.selectVersion(track.id, audio)
            }
            onDismiss()
        }
        return
    }

    val recordings = batches.uniqueTracks()
    val close = { if (picker.state != null) picker.close() else onDismiss() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        org.trnx.music.handheld.HandheldDialogInput(onBack = close)
        Surface(modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth(.94f),
            shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Другие версии · ${track.title}", modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = close) { Text(if (picker.state == null) "Готово" else "Назад") }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!standalone) Column(Modifier.selectableGroup()) {
                        SourceRow(
                            title = "Как в настройках",
                            subtitle = when {
                                track.id.startsWith("sc:") -> "Полная запись SoundCloud"
                                io.github.audiz.fckcensor.YtmCatalog.isYtmTrackId(track.id) ->
                                    "Напрямую с YouTube Music — без подбора замен"
                                DeezerClient.isDeezerTrackId(track.id) && DeezerGateway.isLoggedIn ->
                                    "Полный трек с Deezer — без подбора замен"
                                DeezerClient.isDeezerTrackId(track.id) ->
                                    "Напрямую с Deezer (превью 30 с) — без подбора замен"
                                else -> "Автозамена только по ID из включённых баз"
                            },
                            checked = selected == null,
                        ) {
                            YtmFallback.setOverride(track.id, null)
                            selected = null
                        }
                        if (DeezerClient.isDeezerTrackId(track.id)) {
                            // Для трека из каталога Deezer «оригинал Яндекса» не
                            // существует — вместо него родная версия с Deezer:
                            // полный трек при входе в аккаунт, иначе превью 30 с.
                            val dzSubtitle = if (DeezerGateway.isLoggedIn)
                                "Полный трек с Deezer · твой аккаунт"
                            else
                                "Превью 30 секунд — для полного трека войди в Deezer в настройках"
                            SourceRow(
                                title = "Оригинал Deezer",
                                subtitle = dzSubtitle,
                                checked = selected == YtmFallback.DZ_ORIGINAL_OVERRIDE,
                            ) {
                                YtmFallback.setOverride(track.id, YtmFallback.DZ_ORIGINAL_OVERRIDE)
                                selected = YtmFallback.DZ_ORIGINAL_OVERRIDE
                            }
                        } else if (!track.id.startsWith("sc:") && !io.github.audiz.fckcensor.YtmCatalog.isYtmTrackId(track.id)) {
                            // У ytm:-трека «оригинала Яндекса» не существует — строка не нужна
                            SourceRow(
                                title = "Оригинал Яндекс Музыки",
                                subtitle = "Играть оригинал для этого трека",
                                checked = selected == YtmFallback.ORIGINAL_OVERRIDE,
                            ) {
                                YtmFallback.setOverride(track.id, YtmFallback.ORIGINAL_OVERRIDE)
                                selected = YtmFallback.ORIGINAL_OVERRIDE
                            }
                        }
                    }


                    if (io.github.audiz.search.MusicServices.current.torrents && artist.isNotEmpty() &&
                        io.github.audiz.getPlatform().name.startsWith("Android")) {
                        androidx.compose.runtime.key(track.id) {
                            ArtistReleases(track, artist, search, picker)
                        }
                    }
                    recordings.forEach { row ->
                        androidx.compose.runtime.key(row.key) {
                            val duration = row.durationSec.takeIf { it > 0 }?.let {
                                "${it / 60}:${(it % 60).toString().padStart(2, '0')}"
                            }
                            val details = listOfNotNull(row.source, duration, row.artist.takeIf { it.isNotBlank() }, row.detail)
                            SourceRow(row.title, details.joinToString(" · "), checked = selected == row.key) {
                                inspecting = row
                            }
                        }
                    }
                    if (pending.isNotEmpty()) {
                        Text("Ищем в ${pending.joinToString()}", style = MaterialTheme.typography.bodySmall)
                    }
                    batches.filter { it.error != null && it.source !in pending }.forEach {
                        Text("${it.source} · ${it.error}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                    if (pending.isEmpty()) {
                        if (recordings.isEmpty() && batches.any { it.error == null }) {
                            Text("Других записей не найдено", style = MaterialTheme.typography.bodyMedium)
                        }
                        TextButton(onClick = { searchAttempt++ }) { Text("Повторить поиск") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceRow(title: String, subtitle: String, checked: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = checked, role = Role.RadioButton, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadioButton(selected = checked, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun VersionQualityDialog(
    candidate: VersionRow,
    search: VersionSearch,
    currentAudio: String?,
    currentKbps: Int?,
    standalone: Boolean,
    close: () -> Unit,
    select: (YtmFallback.VersionAudio) -> Unit,
) {
    var audio by remember(candidate.key) { mutableStateOf<YtmFallback.VersionAudio?>(null) }
    var checking by remember(candidate.key) { mutableStateOf(true) }
    LaunchedEffect(candidate.key) {
        try {
            audio = search.inspect(candidate.key)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            audio = null
        } finally {
            checking = false
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = {
            org.trnx.music.handheld.HandheldDialogInput(onBack = close)
            Text("Сравнить версии")
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(candidate.title, style = MaterialTheme.typography.titleSmall, maxLines = 3)
                Text(candidate.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                currentAudio?.let { Text("Сейчас · $it") }
                val result = audio
                when {
                    checking -> Text("Проверяем аудиодорожку…")
                    result == null && DeezerClient.isDeezerTrackId(candidate.key) && !DeezerGateway.isLoggedIn ->
                        Text("Для полной версии войдите в Deezer в настройках. Превью не заменит песню.")
                    result == null -> Text("Не удалось получить аудио. Текущая версия сохранена.")
                    else -> {
                        val rate = result.kbps ?: if (candidate.durationSec > 0) {
                            result.bytes?.let { (it * 8 / candidate.durationSec / 1000).toInt() }
                        } else null
                        val quality = when {
                            rate == null -> "битрейт неизвестен"
                            result.kbps == null -> "≈$rate кбит/с"
                            else -> "$rate кбит/с"
                        }
                        Text("${candidate.source} · ${result.format} · $quality")
                        if (rate != null && currentKbps != null && rate < currentKbps) {
                            Text("У этой записи битрейт ниже.", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = audio != null && (!standalone || candidate.track != null), onClick = { audio?.let(select) }) {
                Text(if (standalone) "Слушать · ${candidate.source}" else "Выбрать версию")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Назад") } },
    )
}
