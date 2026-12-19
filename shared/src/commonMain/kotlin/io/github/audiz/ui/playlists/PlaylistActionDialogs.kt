package io.github.audiz.ui.playlists

import io.github.audiz.ui.NavigableTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.getPlatformPresetDirectories
import io.github.audiz.isPlatformPickerSupported
import io.github.audiz.launchAudioOrPlaylistFilePicker
import io.github.audiz.launchDirectoryPicker
import io.github.audiz.models.CustomMediaSource
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.PlaylistInfo

@Composable
internal fun AddSourceDialog(
    statusMessage: String?,
    onAddSource: (path: String, customName: String?) -> CustomMediaSource?,
    onDismiss: () -> Unit,
) {
    var sourcePathInput by remember { mutableStateOf("") }
    var sourceCustomName by remember { mutableStateOf("") }
    var sourceError by remember { mutableStateOf<String?>(null) }
    val clipboardManager = LocalClipboardManager.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.CreateNewFolder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text("Источник музыки", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Укажите папку с музыкой, отдельный файл (.mp3, .flac, .m4a) или плейлист (.m3u / .m3u8):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val presets = remember { getPlatformPresetDirectories() }
                if (presets.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        presets.forEach { (label, path) ->
                            Surface(
                                onClick = {
                                    sourcePathInput = path
                                    val folderName = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
                                    sourceCustomName = if (folderName.isNotBlank()) folderName else label.substringAfter(' ').trim()
                                    sourceError = null
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sourcePathInput == path) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (sourcePathInput == path) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                if (isPlatformPickerSupported) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                launchDirectoryPicker { picked ->
                                    if (!picked.isNullOrBlank()) {
                                        sourcePathInput = picked
                                        val folderName = picked.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
                                        sourceCustomName = folderName
                                        sourceError = null
                                    }
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f).pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Выбрать папку", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }

                        OutlinedButton(
                            onClick = {
                                launchAudioOrPlaylistFilePicker { picked ->
                                    if (!picked.isNullOrBlank()) {
                                        sourcePathInput = picked
                                        val fileName = picked.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
                                        sourceCustomName = fileName
                                        sourceError = null
                                    }
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f).pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(Icons.Filled.Audiotrack, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Выбрать файл", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                NavigableTextField(
                    value = sourcePathInput,
                    onValueChange = {
                        sourcePathInput = it
                        sourceError = null
                    },
                    label = { Text("Путь к папке или файлу") },
                    placeholder = { Text("/home/user/Music или C:\\Music\\song.mp3") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val clipText = clipboardManager.getText()?.text
                                if (!clipText.isNullOrBlank()) {
                                    sourcePathInput = clipText.trim()
                                    sourceError = null
                                }
                            },
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                        ) {
                            Icon(Icons.Filled.ContentPaste, contentDescription = "Вставить из буфера")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                NavigableTextField(
                    value = sourceCustomName,
                    onValueChange = { sourceCustomName = it },
                    label = { Text("Название источника (необязательно)") },
                    placeholder = { Text("Моя папка, Любимый альбом...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                val error = sourceError ?: statusMessage
                if (!error.isNullOrBlank() && (error.startsWith("❌") || error.startsWith("⚠️"))) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val path = sourcePathInput.trim()
                    if (path.isNotBlank()) {
                        val added = onAddSource(
                            path,
                            sourceCustomName.trim().ifBlank { null }
                        )
                        if (added != null) {
                            onDismiss()
                        } else {
                            sourceError = statusMessage ?: "Не удалось добавить источник"
                        }
                    }
                },
                enabled = sourcePathInput.isNotBlank()
            ) {
                Text("Добавить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
internal fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, desc: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый локальный плейлист") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NavigableTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Название") },
                    placeholder = { Text("Например: В дорогу, Любимый рок...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                NavigableTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("Описание (необязательно)") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank()) {
                        onCreate(title.trim(), desc.trim())
                    }
                },
                enabled = title.isNotBlank()
            ) {
                Text("Создать")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
internal fun RenameLocalPlaylistDialog(
    playlist: LocalPlaylist,
    onDismiss: () -> Unit,
    onConfirm: (newTitle: String) -> Unit
) {
    var title by remember { mutableStateOf(playlist.title) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Переименовать плейлист") },
        text = {
            NavigableTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Новое название") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank()) {
                        onConfirm(title.trim())
                    }
                },
                enabled = title.isNotBlank()
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
internal fun DeletePlaylistConfirmDialog(
    playlist: LocalPlaylist,
    onDismiss: () -> Unit,
    onConfirm: (deletePlaylist: Boolean, deleteAllTracks: Boolean) -> Unit
) {
    val hasTracks = playlist.trackPaths.isNotEmpty()
    var deletePlaylist by remember(playlist.id) { mutableStateOf(true) }
    var deleteAllTracks by remember(playlist.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.DeleteForever,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = "Что удалить?",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                Text(
                    text = playlist.title.ifBlank { "Без названия" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                PlaylistRemovalCheckboxRow(
                    label = "Удалить плейлист",
                    checked = deletePlaylist,
                    enabled = true,
                    onCheckedChange = { deletePlaylist = it }
                )
                PlaylistRemovalCheckboxRow(
                    label = if (hasTracks) "Удалить все треки (${playlist.trackCount})" else "Удалить все треки",
                    checked = deleteAllTracks,
                    enabled = hasTracks,
                    onCheckedChange = { deleteAllTracks = it }
                )
                if (deleteAllTracks) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Файлы из вашей личной медиатеки и треки других плейлистов затронуты не будут.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = deletePlaylist || deleteAllTracks,
                onClick = { onConfirm(deletePlaylist, deleteAllTracks) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
            ) {
                Text("Удалить")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
            ) {
                Text("Отмена")
            }
        }
    )
}

@Composable
private fun PlaylistRemovalCheckboxRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun RenameYandexPlaylistDialog(
    playlist: PlaylistInfo,
    onDismiss: () -> Unit,
    onConfirm: (newTitle: String) -> Unit
) {
    var title by remember { mutableStateOf(playlist.title) }
    var isRenaming by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = {
            if (!isRenaming) onDismiss()
        },
        title = { Text("Переименовать плейлист Яндекс") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NavigableTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Новое название") },
                    singleLine = true,
                    enabled = !isRenaming,
                    modifier = Modifier.fillMaxWidth()
                )
                if (isRenaming) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Сохранение в Яндекс Музыке...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank()) {
                        isRenaming = true
                        onConfirm(title.trim())
                    }
                },
                enabled = title.isNotBlank() && !isRenaming
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isRenaming
            ) {
                Text("Отмена")
            }
        }
    )
}
