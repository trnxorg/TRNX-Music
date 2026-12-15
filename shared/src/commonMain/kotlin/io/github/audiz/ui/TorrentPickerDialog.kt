package io.github.audiz.ui

import io.github.audiz.torrent.matchingSongs
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.ui.state.ToggleableState
import io.github.audiz.torrent.discFolders
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.audiz.fckcensor.TorrentRegistry
import io.github.audiz.torrent.TorrentAudioFile
import io.github.audiz.torrent.TorrentPicker
import io.github.audiz.torrent.toggleFiles
import kotlinx.coroutines.delay

@Composable
internal fun TorrentPickerDialog(picker: TorrentPicker) {
    val state = picker.state ?: return
    Dialog(onDismissRequest = picker::close, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = state !is TorrentPicker.State.Saving
    )) {
        Surface(Modifier.widthIn(max = 620.dp).fillMaxWidth(.94f), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(picker.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state is TorrentPicker.State.Choosing) {
                    FileSelection(state.files, picker)
                } else {
                    org.trnx.music.handheld.HandheldDialogInput(onBack = picker::close)
                    Spacer(Modifier.height(12.dp))
                    when (state) {
                        TorrentPicker.State.Loading -> {
                            Text("Получаю список файлов…")
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        is TorrentPicker.State.Saving -> {
                            val progress by produceState<TorrentRegistry.Progress?>(null, state) {
                                while (true) {
                                    value = TorrentRegistry.lastProgress?.takeIf {
                                        it.infoHash == state.hash && it.fileIndex == state.file.index
                                    }
                                    delay(600)
                                }
                            }
                            Text("Скачивание ${state.number} из ${state.total} · ${progress?.percent ?: 0}%")
                            Text(state.file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            LinearProgressIndicator(progress = { (progress?.percent ?: 0) / 100f },
                                modifier = Modifier.fillMaxWidth())
                        }
                        is TorrentPicker.State.Finished -> Text(state.message,
                            maxLines = 5, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = picker::close, modifier = Modifier.align(Alignment.End)) {
                        Text(if (state is TorrentPicker.State.Finished) "Готово" else "Отменить")
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.FileSelection(files: List<TorrentAudioFile>, picker: TorrentPicker) {
    val matches = remember(files, picker.wantedSong) { matchingSongs(files, picker.wantedSong) }
    var filtered by remember(matches) { mutableStateOf(matches.isNotEmpty() && matches.size < files.size) }
    val visible = if (filtered) matches else files
    val folders = remember(visible) { discFolders(visible) }
    var expanded by remember(visible) {
        mutableStateOf(if (filtered || folders.size == 1) folders.keys.toSet() else emptySet<String>())
    }
    var selected by remember(files) { mutableStateOf(files.singleOrNull()?.let { setOf(it.index) } ?: emptySet()) }
    val total = remember(selected) { files.sumOf { if (it.index in selected) it.size else 0L } }
    if (picker.wantedSong.isNotBlank()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val label = if (matches.isEmpty()) "Совпадений нет · показаны все файлы" else "«${picker.wantedSong}» · ${matches.size}"
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            if (matches.isNotEmpty() && matches.size < files.size) TextButton(onClick = { filtered = !filtered }) {
                Text(if (filtered) "Все файлы" else "Совпадения")
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (selected.isEmpty()) "Выберите треки или альбомы"
            else "Выбрано ${selected.size} из ${files.size} · ${fmtSize(total)}", Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { selected = toggleFiles(selected, visible) }) {
            Text(when {
                visible.all { it.index in selected } -> if (filtered) "Снять видимые" else "Снять все"
                filtered -> "Выбрать видимые"
                else -> "Выбрать все"
            })
        }
    }
    HorizontalDivider()
    LazyColumn(Modifier.weight(1f, fill = false)) {
        for ((folder, tracks) in folders) {
            val open = folder.isEmpty() || folder in expanded
            if (folder.isNotEmpty()) item(key = "folder:$folder") {
                AlbumRow(
                    folder, open, tracks.count { it.index in selected }, tracks.size,
                    onExpand = { expanded = if (open) expanded - folder else expanded + folder },
                    onSelect = { selected = toggleFiles(selected, tracks) },
                )
            }
            if (open) items(tracks, key = { it.index }) { file ->
                FileOption(file.name, fmtSize(file.size), file.index in selected) {
                    selected = toggleFiles(selected, listOf(file))
                }
            }
        }
    }
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = picker::close) { Text("Отмена") }
        Button(onClick = { picker.save(selected) }, enabled = selected.isNotEmpty()) {
            Text(if (selected.isEmpty()) "Скачать" else "Скачать (${selected.size})")
        }
    }
    org.trnx.music.handheld.HandheldDialogInput(
        onBack = picker::close,
        onDownload = if (selected.isNotEmpty()) ({ picker.save(selected) }) else null,
        onToggleAll = { selected = toggleFiles(selected, visible) },
        allSelected = visible.all { it.index in selected },
    )
}

@Composable
private fun AlbumRow(
    folder: String, expanded: Boolean, count: Int, total: Int,
    onExpand: () -> Unit, onSelect: () -> Unit,
) {
    val state = when (count) {
        0 -> ToggleableState.Off
        total -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onExpand),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight,
                if (expanded) "Свернуть" else "Показать треки",
            )
            Text(folder, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary)
            Text("$count/$total", style = MaterialTheme.typography.labelMedium)
        }
        TriStateCheckbox(state, onClick = onSelect, modifier = Modifier.semantics {
            contentDescription = if (count == total) "Снять выбор со всей папки $folder" else "Выбрать всю папку $folder"
        })
    }
}

@Composable
private fun FileOption(label: String, detail: String, checked: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, role = Role.Checkbox, onValueChange = { toggle() })
        .padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium)
        Text(detail, style = MaterialTheme.typography.labelMedium)
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Checkbox(checked, onCheckedChange = null)
        }
    }
}
