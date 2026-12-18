package io.github.audiz

import androidx.compose.runtime.Composable

expect val isPlatformPickerSupported: Boolean

expect fun pickDirectory(): String?

expect fun pickAudioOrPlaylistFile(): String?

expect fun pickSaveFile(defaultFileName: String, title: String = "Сохранить трек"): String?

expect fun launchDirectoryPicker(onResult: (String?) -> Unit)

expect fun launchAudioOrPlaylistFilePicker(onResult: (String?) -> Unit)

expect fun getPlatformPresetDirectories(): List<Pair<String, String>>

internal const val MAX_TEXT_PICK_BYTES: Long = 2L * 1024 * 1024

@Composable
internal expect fun rememberWallpaperPicker(onResult: (String) -> Unit, onUnavailable: () -> Unit): () -> Unit

@Composable
internal expect fun rememberTextFilePicker(
    title: String = "Выберите файл",
    onResult: (String) -> Unit,
    onError: (String) -> Unit = {},
): () -> Unit
