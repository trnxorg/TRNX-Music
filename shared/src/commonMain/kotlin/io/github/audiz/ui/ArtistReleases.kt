package io.github.audiz.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.search.*
import io.github.audiz.torrent.TorrentPicker

@Composable
internal fun ArtistReleases(
    track: FullTrackInfo, artist: String, search: VersionSearch, picker: TorrentPicker,
) {
    var showAll by remember { mutableStateOf(false) }
    var requested by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    val batches = remember { mutableStateListOf<VersionBatch>() }
    val checked = remember { mutableStateMapOf<String, ReleaseCheck>() }
    val releases = batches.bySeeds()
    val open = picker.state
    var attempt by remember { mutableStateOf(0) }

    fun request(all: Boolean) {
        if (releases.isEmpty() && !fetching) {
            batches.clear()
            attempt++
        }
        if (!all) checked.filterValues { it.magnet == null }.keys.toList().forEach { checked.remove(it) }
        showAll = all
        requested = true
        scanning = !all
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { request(true) }, enabled = open == null, modifier = Modifier.weight(1f)) {
            Text("Раздачи по исполнителю")
        }
        TextButton(onClick = { request(false) }, enabled = open == null && !scanning, modifier = Modifier.weight(1f)) {
            Text("Поиск по раздачам")
        }
    }
    if (!requested) return
    TorrentPickerDialog(picker)
    LaunchedEffect(artist, attempt) {
        if (batches.isEmpty()) {
            fetching = true
            try {
                runVersionSearch(search.torrentSources(artist)) { batches.add(it) }
            } finally { fetching = false }
        }
    }
    LaunchedEffect(scanning, fetching, releases) {
        if (!scanning || fetching || batches.isEmpty()) return@LaunchedEffect
        scanReleases(releases, track.title, checked.keys.toSet()) { key, result -> checked[key] = result }
        scanning = false
    }
    val found = releases.filter { (checked[it.releaseKey]?.count ?: 0) > 0 }
    val skipped = checked.values.count { it.magnet == null }
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(when {
            fetching -> "Ищем раздачи · $artist"
            releases.isEmpty() -> "Раздач нет · $artist"
            showAll -> "$artist · ${releases.size} раздач"
            else -> "Проверено ${checked.size}/${releases.size} · найдено ${found.size}" +
                if (skipped > 0) " · недоступно $skipped" else ""
        }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        if (scanning || fetching) TextButton(onClick = {
            scanning = false
            if (fetching) {
                requested = false
                batches.clear()
            }
        }) { Text("Стоп") }
    }
    batches.filter { it.error != null }.forEach {
        Text("${it.source} · ${it.error}", style = MaterialTheme.typography.bodySmall)
    }
    for (release in if (showAll) releases else found) {
        val id = release.releaseKey
        val hit = checked[id]
        key(id) {
            Column(Modifier.fillMaxWidth().clickable(enabled = open == null, onClickLabel = "Открыть треки") {
                scanning = false
                picker.open("", release.title, if (showAll) "" else track.title) {
                    hit?.magnet ?: release.prepareFiles()
                }
            }.padding(vertical = 8.dp)) {
                Text(release.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium)
                if (!showAll && hit?.firstMatch != null) {
                    val file = hit.firstMatch
                    val more = if (hit.count > 1) " · ещё ${hit.count - 1}" else ""
                    Row {
                        Text(file.name, modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
                        Text(" · ${fmtSize(file.size)}$more", color = MaterialTheme.colorScheme.primary)
                    }
                }
                val total = if (release.sizeBytes > 0) "раздача ${fmtSize(release.sizeBytes)}" else "размер раздачи неизвестен"
                Text("${release.source} · $total · раздают ${release.seeds}",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
