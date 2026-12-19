package io.github.audiz.local

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.AppConfigKeys
import io.github.audiz.DispatcherIO
import io.github.audiz.api.generatePlayUuid
import io.github.audiz.currentTimeMillis
import io.github.audiz.getTracksFromLocalPaths
import io.github.audiz.isDirectory
import io.github.audiz.loadAppConfig
import io.github.audiz.localFileExists
import io.github.audiz.resolveLocalPath
import io.github.audiz.listFolderContents
import io.github.audiz.models.CustomMediaSource
import io.github.audiz.models.FolderListing
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalSourceType
import io.github.audiz.readTextFile
import io.github.audiz.resolveLocalPath
import io.github.audiz.saveAppConfig
import io.github.audiz.scanDownloadedTracks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import io.github.audiz.util.AppLogger

class LocalMediaManager {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    val customSources = mutableStateListOf<CustomMediaSource>()

    var statusMessage by mutableStateOf<String?>(null)

    companion object {
        val SUPPORTED_AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "mp4", "aac", "opus", "wav", "ogg", "webm")
    }

    init {
        loadCustomSources()
    }

    fun loadCustomSources() {
        try {
            val jsonStr = loadAppConfig(AppConfigKeys.CUSTOM_LOCAL_SOURCES)
            if (!jsonStr.isNullOrBlank()) {
                val list = json.decodeFromString(
                    ListSerializer(CustomMediaSource.serializer()),
                    jsonStr
                )
                customSources.clear()
                customSources.addAll(list)
            }
        } catch (e: Exception) {
            AppLogger.e("LocalMediaManager", "❌ Ошибка загрузки источников: ${e.message}", e)
        }
    }

    private fun saveCustomSources() {
        try {
            val jsonStr = json.encodeToString(
                ListSerializer(CustomMediaSource.serializer()),
                customSources.toList()
            )
            saveAppConfig(AppConfigKeys.CUSTOM_LOCAL_SOURCES, jsonStr)
        } catch (e: Exception) {
            AppLogger.e("LocalMediaManager", "❌ Ошибка сохранения источников: ${e.message}", e)
        }
    }

    fun addSource(rawPath: String, customName: String? = null): CustomMediaSource? {
        val cleanPath = normalizePath(rawPath)
        if (cleanPath.isBlank()) {
            statusMessage = "❌ Укажите путь к файлу или папке"
            return null
        }

        if (customSources.any { it.path.equals(cleanPath, ignoreCase = true) }) {
            statusMessage = "⚠️ Этот источник уже добавлен в список"
            return null
        }

        if (!localFileExists(cleanPath)) {
            statusMessage = "❌ Файл или папка не найдены на устройстве"
            return null
        }

        val source: CustomMediaSource = when {
            isDirectory(cleanPath) -> {
                val tracks = scanDownloadedTracks(cleanPath)
                val folderName = customName?.trim()?.ifBlank { null }
                    ?: cleanPath.trimEnd('/').substringAfterLast('/')
                    .ifBlank { "Папка с музыкой" }

                CustomMediaSource(
                    id = generatePlayUuid(),
                    type = LocalSourceType.FOLDER,
                    name = folderName,
                    path = cleanPath,
                    trackCount = tracks.size,
                    addedAt = currentTimeMillis()
                )
            }

            isM3uPlaylist(cleanPath) -> {
                val paths = parseM3uFile(cleanPath)
                val playlistName = customName?.trim()?.ifBlank { null }
                    ?: cleanPath.substringAfterLast('/').substringBeforeLast('.')
                    .ifBlank { "Плейлист M3U" }

                CustomMediaSource(
                    id = generatePlayUuid(),
                    type = LocalSourceType.PLAYLIST_FILE,
                    name = playlistName,
                    path = cleanPath,
                    trackCount = paths.size,
                    addedAt = currentTimeMillis()
                )
            }

            isAudioFile(cleanPath) -> {
                val fileName = customName?.trim()?.ifBlank { null }
                    ?: cleanPath.substringAfterLast('/')
                    .ifBlank { "Аудиофайл" }

                CustomMediaSource(
                    id = generatePlayUuid(),
                    type = LocalSourceType.SINGLE_FILE,
                    name = fileName,
                    path = cleanPath,
                    trackCount = 1,
                    addedAt = currentTimeMillis()
                )
            }

            else -> {
                statusMessage = "❌ Неподдерживаемый формат (поддерживаются папки, аудиофайлы и M3U)"
                return null
            }
        }

        customSources.add(0, source)
        saveCustomSources()
        statusMessage = "✅ Источник '${source.name}' успешно добавлен!"
        return source
    }

    fun removeSource(id: String) {
        val removed = customSources.removeAll { it.id == id }
        if (removed) {
            saveCustomSources()
            statusMessage = "🗑️ Источник удален"
        }
    }

    fun getTracksForSource(source: CustomMediaSource): List<FullTrackInfo> {
        return when (source.type) {
            LocalSourceType.SINGLE_FILE -> {
                getTracksFromLocalPaths(listOf(source.path))
            }

            LocalSourceType.FOLDER -> {
                scanDownloadedTracks(source.path)
            }

            LocalSourceType.PLAYLIST_FILE -> {
                val paths = parseM3uFile(source.path)
                getTracksFromLocalPaths(paths)
            }
        }
    }

    fun parseM3uFile(m3uPath: String): List<String> {
        val content = readTextFile(m3uPath) ?: return emptyList()
        val dir = m3uPath.replace('\\', '/').substringBeforeLast('/', "")
        return content.removePrefix("\uFEFF").lineSequence()
            .map { it.trim().replace('\\', '/') }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { path ->
                val absolute = path.startsWith('/') || path.getOrNull(1) == ':' && path.getOrNull(2) == '/'
                if (absolute || dir.isEmpty()) path else "$dir/$path"
            }
            .filter(::localFileExists)
            .map(::resolveLocalPath)
            .toList()
    }

    private fun isAudioFile(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in SUPPORTED_AUDIO_EXTENSIONS
    }

    private fun isM3uPlaylist(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext == "m3u" || ext == "m3u8"
    }

    fun browseFolder(folderPath: String, rootPath: String? = null): FolderListing {
        val clean = normalizePath(folderPath)
        val cleanRoot = rootPath?.let { normalizePath(it) }
        return listFolderContents(clean, cleanRoot)
    }

    suspend fun browseFolderAsync(folderPath: String, rootPath: String? = null): FolderListing =
        withContext(DispatcherIO) {
            browseFolder(folderPath, rootPath)
        }

    suspend fun countAvailableTracks(trackPaths: List<String>): Int = withContext(DispatcherIO) {
        try {
            trackPaths.count { path ->
                localFileExists(resolveLocalPath(path)) || run {
                    val fileName = path.substringAfterLast('/').substringAfterLast('\\')
                    fileName.isNotBlank() && localFileExists(resolveLocalPath(fileName))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            0
        }
    }

    private fun normalizePath(path: String): String {
        return path.trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .replace('\\', '/')
    }
}
