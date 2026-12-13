package io.github.audiz.playlist

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.api.generatePlayUuid
import io.github.audiz.currentTimeMillis
import io.github.audiz.download.DownloadManager
import io.github.audiz.download.SavedTrack
import io.github.audiz.download.TrackDownloadFailure
import io.github.audiz.download.downloadFailure
import io.github.audiz.player.downloadKey
import io.github.audiz.exportPlaylistToM3u8
import io.github.audiz.getTracksFromLocalPaths
import io.github.audiz.loadEditorialShowcaseCache
import io.github.audiz.loadLocalPlaylists
import io.github.audiz.loadPersonalPlaylistsCache
import io.github.audiz.loadUserPlaylistsCache
import io.github.audiz.models.ChartCollection
import io.github.audiz.models.EditorialShowcaseData
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.PersonalPlaylistItemData
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.util.AppLogger
import io.github.audiz.models.YandexPlaylistDetails
import io.github.audiz.saveEditorialShowcaseCache
import io.github.audiz.saveLocalPlaylists
import io.github.audiz.savePersonalPlaylistsCache
import io.github.audiz.saveUserPlaylistsCache
import io.github.audiz.deleteTrackFile
import io.github.audiz.localFileExists
import io.github.audiz.resolveLocalPath
import io.github.audiz.player.LocalTrackResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlaylistDownloadProgress(
    val playlistId: String,
    val playlistTitle: String,
    val downloadedCount: Int = 0,
    val totalCount: Int = 0,
    val currentTrackTitle: String = "",
    val skippedCount: Int = 0,
    val isIndeterminate: Boolean = false
)

data class FailedDownloadTrack(
    val trackId: String,
    val artist: String,
    val title: String,
    val reason: String,
    val isPermanent: Boolean = false
)

data class PlaylistDownloadReport(
    val playlistTitle: String,
    val sourceKey: String,
    val totalCount: Int,
    val newlyDownloadedCount: Int,
    val alreadyOnDiskCount: Int,
    val failedTracks: List<FailedDownloadTrack>
)

class PlaylistManager(
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    private val getMusicStoragePath: () -> String,
    private val getAccessToken: () -> String,
    private val downloadManager: DownloadManager,
    private val onStatusMessage: (String) -> Unit = {},
    private val onError: (String) -> Unit = {}
) {
    private val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        AppLogger.e("PlaylistManager", "❌ Uncaught coroutine exception: ${throwable.message}")
    }

    private fun launchSafe(block: suspend CoroutineScope.() -> Unit): Job {
        return scope.launch(Dispatchers.Main + coroutineExceptionHandler) {
            try {
                block()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                AppLogger.e("PlaylistManager", "❌ Error in safe coroutine: ${t.message}")
            }
        }
    }

    var activeDownloadProgress by mutableStateOf<PlaylistDownloadProgress?>(null)
        private set

    var lastDownloadReport by mutableStateOf<PlaylistDownloadReport?>(null)
        private set

    fun dismissDownloadReport() {
        lastDownloadReport = null
    }

    private var activeDownloadJob: Job? = null

    fun cancelPlaylistDownload() {
        val current = activeDownloadProgress
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        activeDownloadProgress = null
        if (current != null) {
            onStatusMessage("⏹️ Скачивание плейлиста '${current.playlistTitle}' отменено")
        }
    }

    val personalPlaylists = mutableStateListOf<PersonalPlaylistItemData>()
    var isPersonalPlaylistsLoading by mutableStateOf(false)
        private set

    val editorialCharts = mutableStateListOf<ChartCollection>()
    val editorialPlaylists = mutableStateListOf<PlaylistInfo>()
    val editorialNewReleases = mutableStateListOf<NewReleaseAlbum>()
    var isEditorialShowcaseLoading by mutableStateOf(false)
        private set
    private var editorialShowcaseJob: Job? = null

    val localPlaylists = mutableStateListOf<LocalPlaylist>()
    var isLocalPlaylistsLoading by mutableStateOf(false)
        private set
    var onLocalPlaylistsChanged: (() -> Unit)? = null

    var playlistsVersion by mutableStateOf(0L)
        private set

    fun notifyPlaylistsChanged() {
        playlistsVersion++
    }

    private fun notifyLocalPlaylistsChanged() {
        notifyPlaylistsChanged()
        onLocalPlaylistsChanged?.invoke()
    }

    val userPlaylists = mutableStateListOf<PlaylistInfo>()
    var isUserPlaylistsLoading by mutableStateOf(false)
        private set
    var currentOpenUserPlaylist by mutableStateOf<PlaylistInfo?>(null)

    val userPlaylistsTrackIds = mutableStateMapOf<Long, Set<String>>()

    val likedTrackIds = mutableStateSetOf<String>()

    val dislikedTrackIds = mutableStateSetOf<String>()

    fun loadPersonalPlaylists() {
        launchSafe {
            isPersonalPlaylistsLoading = true
            try {
                var loadedFromNetwork = false
                val token = getAccessToken()
                val storagePath = getMusicStoragePath()
                if (token.isNotBlank()) {
                    try {
                        val playlists = withContext(DispatcherIO) {
                            repository.getPersonalPlaylists()
                        }
                        if (playlists.isNotEmpty()) {
                            personalPlaylists.clear()
                            personalPlaylists.addAll(playlists)
                            loadedFromNetwork = true
                            AppLogger.d("PlaylistManager", "Загружено персональных плейлистов: ${playlists.size}")
                            withContext(DispatcherIO) {
                                savePersonalPlaylistsCache(storagePath, playlists)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        AppLogger.e("PlaylistManager", "Ошибка загрузки персональных плейлистов: ${e.message}", e)
                    }
                }
                if (!loadedFromNetwork && personalPlaylists.isEmpty()) {
                    try {
                        val cached = withContext(DispatcherIO) {
                            loadPersonalPlaylistsCache(storagePath)
                        }
                        if (cached.isNotEmpty()) {
                            personalPlaylists.clear()
                            personalPlaylists.addAll(cached)
                            AppLogger.d("PlaylistManager", "Загружено персональных плейлистов из кеша: ${cached.size}")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        AppLogger.e("PlaylistManager", "Ошибка загрузки персональных плейлистов из кеша: ${e.message}", e)
                    }
                }
            } finally {
                isPersonalPlaylistsLoading = false
            }
        }
    }

    fun loadEditorialShowcase(forceRefresh: Boolean = false) {
        if (!forceRefresh && editorialShowcaseJob?.isActive == true) return
        editorialShowcaseJob?.cancel()
        editorialShowcaseJob = launchSafe {
            isEditorialShowcaseLoading = true
            try {
                val storagePath = getMusicStoragePath()
                val isCurrentlyEmpty = editorialCharts.isEmpty() && editorialPlaylists.isEmpty() && editorialNewReleases.isEmpty()
                if (isCurrentlyEmpty) {
                    val cached = try {
                        withContext(DispatcherIO) { loadEditorialShowcaseCache(storagePath) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    if (cached != null && !cached.isEmpty) {
                        applyEditorialShowcase(cached)
                    }
                }

                try {
                    val showcase = withContext(DispatcherIO) {
                        repository.getEditorialShowcase()
                    }
                    if (!showcase.isEmpty) {
                        applyEditorialShowcase(showcase)
                        AppLogger.d("PlaylistManager", "Загружена витрина (чартов: ${showcase.charts.size}, плейлистов: ${showcase.newPlaylists.size}, релизов: ${showcase.newReleases.size})")
                        withContext(DispatcherIO) {
                            saveEditorialShowcaseCache(storagePath, showcase)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.e("PlaylistManager", "Ошибка загрузки витрины: ${e.message}", e)
                }
            } finally {
                isEditorialShowcaseLoading = false
            }
        }
    }

    private fun applyEditorialShowcase(showcase: EditorialShowcaseData) {
        if (showcase.charts.isNotEmpty()) {
            editorialCharts.clear()
            editorialCharts.addAll(showcase.charts)
        }
        if (showcase.newPlaylists.isNotEmpty()) {
            editorialPlaylists.clear()
            editorialPlaylists.addAll(showcase.newPlaylists)
        }
        if (showcase.newReleases.isNotEmpty()) {
            editorialNewReleases.clear()
            editorialNewReleases.addAll(showcase.newReleases)
        }
    }

    fun loadUserPlaylists() {
        launchSafe {
            isUserPlaylistsLoading = true
            var loadedFromNetwork = false
            val token = getAccessToken()
            val storagePath = getMusicStoragePath()
            if (token.isNotBlank()) {
                try {
                    val playlists = withContext(DispatcherIO) {
                        repository.getUserPlaylists()
                    }
                    if (playlists.isNotEmpty()) {
                        userPlaylists.clear()
                        userPlaylists.addAll(playlists)
                        loadedFromNetwork = true
                        AppLogger.d("PlaylistManager", "Загружено пользовательских плейлистов из Яндекса: ${playlists.size}")
                        withContext(DispatcherIO) {
                            saveUserPlaylistsCache(storagePath, playlists)
                        }
                        val listCopy = playlists.toList()
                        scope.launch(DispatcherIO) {
                            for (pl in listCopy) {
                                val kind = pl.kind ?: continue
                                if (!userPlaylistsTrackIds.containsKey(kind)) {
                                    try {
                                        val trackIds = repository.getPlaylistTrackIds(pl.uid, kind)
                                        val cleanIds = trackIds.map { it.substringBefore(":") }.toSet()
                                        withContext(Dispatchers.Main) {
                                            userPlaylistsTrackIds[kind] = cleanIds
                                            notifyPlaylistsChanged()
                                        }
                                        delay(250L)
                                    } catch (e: Throwable) {
                                        if (e is CancellationException) throw e
                                        // Игнорируем сбои отдельных плейлистов
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    AppLogger.e("PlaylistManager", "Ошибка загрузки пользовательских плейлистов: ${e.message}", e)
                }
            }
            if (!loadedFromNetwork && userPlaylists.isEmpty()) {
                try {
                    val cached = withContext(DispatcherIO) {
                        loadUserPlaylistsCache(storagePath)
                    }
                    if (cached.isNotEmpty()) {
                        userPlaylists.clear()
                        userPlaylists.addAll(cached)
                        AppLogger.d("PlaylistManager", "Загружено пользовательских плейлистов из кеша: ${cached.size}")
                    }
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    AppLogger.e("PlaylistManager", "Ошибка загрузки пользовательских плейлистов из кеша: ${e.message}", e)
                }
            }
            isUserPlaylistsLoading = false
        }
    }

    fun loadLocalPlaylistsFromDisk() {
        launchSafe {
            isLocalPlaylistsLoading = true
            val storagePath = getMusicStoragePath()
            try {
                val list = withContext(DispatcherIO) {
                    loadLocalPlaylists(storagePath)
                }
                localPlaylists.clear()
                localPlaylists.addAll(list)
                notifyPlaylistsChanged()
                AppLogger.d("PlaylistManager", "Загружено локальных плейлистов: ${list.size}")
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                AppLogger.e("PlaylistManager", "Ошибка загрузки локальных плейлистов: ${e.message}", e)
            } finally {
                isLocalPlaylistsLoading = false
            }
        }
    }

    fun createLocalPlaylist(title: String, description: String = "", sourceKey: String? = null): LocalPlaylist {
        val cleanTitle = title.trim().ifBlank { "Мой плейлист" }
        val cleanSourceKey = sourceKey?.trim()?.takeIf { it.isNotBlank() }
        val now = currentTimeMillis()
        val newPlaylist = LocalPlaylist(
            id = generatePlayUuid(),
            title = cleanTitle,
            description = description.trim(),
            createdAt = now,
            updatedAt = now,
            trackPaths = emptyList(),
            sourceKey = cleanSourceKey
        )
        localPlaylists.add(0, newPlaylist)
        val storagePath = getMusicStoragePath()
        scope.launch(DispatcherIO) {
            saveLocalPlaylists(storagePath, localPlaylists.toList())
            notifyLocalPlaylistsChanged()
        }
        onStatusMessage("✅ Создан плейлист '$cleanTitle'")
        return newPlaylist
    }

    internal fun findOrCreateSyncedLocalPlaylist(
        title: String,
        description: String = "",
        sourceKey: String? = null
    ): LocalPlaylist {
        val cleanTitle = title.removeSuffix(" [Офлайн-кеш]").trim().ifBlank { "Мой плейлист" }
        val cleanKey = sourceKey?.trim()?.takeIf { it.isNotBlank() }

        val byKey = cleanKey?.let { key -> localPlaylists.firstOrNull { it.sourceKey == key } }
        if (byKey != null) return byKey

        val byTitleIdx = localPlaylists.indexOfFirst { it.title.equals(cleanTitle, ignoreCase = true) }
        if (byTitleIdx >= 0) {
            val existing = localPlaylists[byTitleIdx]
            if (cleanKey != null && existing.sourceKey == null) {
                val linked = existing.copy(sourceKey = cleanKey, updatedAt = currentTimeMillis())
                localPlaylists[byTitleIdx] = linked
                return linked
            }
            return existing
        }

        return createLocalPlaylist(cleanTitle, description, sourceKey = cleanKey)
    }

    fun renameLocalPlaylist(playlistId: String, newTitle: String) {
        val idx = localPlaylists.indexOfFirst { it.id == playlistId }
        if (idx < 0) return
        val current = localPlaylists[idx]
        val cleanTitle = newTitle.trim().ifBlank { current.title }
        val updated = current.copy(title = cleanTitle, updatedAt = currentTimeMillis())
        localPlaylists[idx] = updated
        val storagePath = getMusicStoragePath()
        scope.launch(DispatcherIO) {
            saveLocalPlaylists(storagePath, localPlaylists.toList())
            notifyLocalPlaylistsChanged()
        }
        onStatusMessage("✅ Плейлист переименован в '$cleanTitle'")
    }

    /**
     * 🗑️ Удалить локальный плейлист.
     * При [deleteDownloadedTracks] = true удаляет скачанные треки этого плейлиста с диска,
     * но СТРОГО только те, которые находятся в директории приложения (закачки),
     * исключая пользовательскую медиатеку и файлы, используемые в других локальных плейлистах.
     */
    fun deleteLocalPlaylist(playlistId: String, deleteDownloadedTracks: Boolean = true) {
        applyLocalPlaylistRemoval(
            playlistId = playlistId,
            deletePlaylist = true,
            deleteDownloadedTracks = deleteDownloadedTracks
        )
    }

    fun applyLocalPlaylistRemoval(
        playlistId: String,
        deletePlaylist: Boolean,
        deleteDownloadedTracks: Boolean
    ) {
        if (!deletePlaylist && !deleteDownloadedTracks) return
        val targetIndex = localPlaylists.indexOfFirst { it.id == playlistId }
        if (targetIndex < 0) return
        val targetPlaylist = localPlaylists[targetIndex]

        if (deletePlaylist) {
            localPlaylists.removeAll { it.id == playlistId }
        } else {
            localPlaylists[targetIndex] = targetPlaylist.copy(
                trackPaths = emptyList(),
                updatedAt = currentTimeMillis()
            )
        }
        val storagePath = getMusicStoragePath()
        scope.launch(DispatcherIO) {
            saveLocalPlaylists(storagePath, localPlaylists.toList())
            notifyLocalPlaylistsChanged()

            if (deleteDownloadedTracks && targetPlaylist.trackPaths.isNotEmpty()) {
                val rawStorage = storagePath.trim()
                if (rawStorage.isNotBlank()) {
                    val normalizedStorage = resolveLocalPath(rawStorage).replace('\\', '/').trimEnd('/')

                    // 🛡️ Защита: собираем пути треков остальных локальных плейлистов
                    val otherPlaylistsTracks = localPlaylists
                        .filter { it.id != playlistId }
                        .flatMap { it.trackPaths }
                        .mapNotNull { path ->
                            val clean = path.trim()
                                .removePrefix("local:")
                                .removePrefix("file://")
                                .removePrefix("file:")
                                .removeSurrounding("\"")
                                .removeSurrounding("'")
                            val res = resolveLocalPath(clean).replace('\\', '/')
                            if (res.isNotBlank()) res.lowercase() else null
                        }
                        .toSet()

                    var deletedFilesCount = 0

                    for (rawTrackPath in targetPlaylist.trackPaths.distinct()) {
                        try {
                            val cleanTrack = rawTrackPath.trim()
                                .removePrefix("local:")
                                .removePrefix("file://")
                                .removePrefix("file:")
                                .removeSurrounding("\"")
                                .removeSurrounding("'")

                            val resolved = resolveLocalPath(cleanTrack).replace('\\', '/')

                            val candidatePath = when {
                                localFileExists(resolved) -> resolved
                                localFileExists("$normalizedStorage/$cleanTrack") -> "$normalizedStorage/$cleanTrack"
                                else -> null
                            }

                            if (candidatePath != null) {
                                val normCandidate = resolveLocalPath(candidatePath).replace('\\', '/')

                                // 🔒 КРИТИЧЕСКАЯ ЗАЩИТА:
                                // Файл удаляется ТОЛЬКО если он расположен внутри папки закачек приложения!
                                // Файлы из внешней медиатеки пользователя (папки устройства, личная музыка) НИКОГДА не удаляются.
                                val isInsideAppStorage = normCandidate.startsWith("$normalizedStorage/", ignoreCase = true) ||
                                        normCandidate.startsWith("$normalizedStorage\\", ignoreCase = true)

                                // Также не удаляем файл, если он используется в другом оставшемся плейлисте
                                val isUsedInAnotherPlaylist = normCandidate.lowercase() in otherPlaylistsTracks

                                if (isInsideAppStorage && !isUsedInAnotherPlaylist) {
                                    val deleted = deleteTrackFile(
                                        basePath = normalizedStorage,
                                        artist = "",
                                        trackTitle = "",
                                        localFilePath = normCandidate
                                    )
                                    if (deleted) {
                                        deletedFilesCount++
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            AppLogger.e("PlaylistManager", "Ошибка при удалении трека плейлиста: ${e.message}")
                        }
                    }

                    if (deletedFilesCount > 0) {
                        LocalTrackResolver.invalidateAllCaches()
                        downloadManager.incrementDownloadVersion()
                        withContext(Dispatchers.Main) {
                            onStatusMessage(
                                if (deletePlaylist) {
                                    "🗑️ Плейлист и $deletedFilesCount скачанных треков удалены"
                                } else {
                                    "🗑️ Удалено $deletedFilesCount скачанных треков плейлиста"
                                }
                            )
                        }
                        return@launch
                    }
                }
            }

            withContext(Dispatchers.Main) {
                onStatusMessage(
                    if (deletePlaylist) "🗑️ Плейлист удален" else "🗑️ Треки плейлиста очищены"
                )
            }
        }
    }

    /**
     * 🎵 Добавить трек в локальный плейлист.
     * ⚡ Если трек еще не скачан на диск — автоматически скачивает его!
     */
    fun addTrackToLocalPlaylist(playlistId: String, track: FullTrackInfo, onComplete: ((Boolean) -> Unit)? = null) {
        val idx = localPlaylists.indexOfFirst { it.id == playlistId }
        if (idx < 0) {
            onComplete?.invoke(false)
            return
        }
        val playlist = localPlaylists[idx]

        launchSafe {
            onStatusMessage("⏳ Добавление в '${playlist.title}': ${track.title}...")
            val artist = track.artists.firstOrNull()?.name ?: "Unknown Artist"
            val result = downloadManager.ensureTrackFile(
                trackId = track.id,
                trackTitle = track.title,
                artistName = artist,
                albumTitle = track.albums.firstOrNull()?.title,
                year = track.albums.firstOrNull()?.year?.toString(),
                coverUri = track.coverUri,
                version = track.version,
                expectedDurationMs = track.durationMs
            )
            val path = (result as? SavedTrack)?.path
            if (path == null) {
                onStatusMessage("❌ Не удалось сохранить трек на диск")
                onComplete?.invoke(false)
                return@launchSafe
            }

            if (!playlist.trackPaths.contains(path)) {
                val updated = playlist.copy(
                    trackPaths = playlist.trackPaths + path,
                    updatedAt = currentTimeMillis()
                )
                localPlaylists[idx] = updated
                val storagePath = getMusicStoragePath()
                withContext(DispatcherIO) {
                    saveLocalPlaylists(storagePath, localPlaylists.toList())
                    notifyLocalPlaylistsChanged()
                }
                onStatusMessage("✅ Добавлено в '${playlist.title}': ${track.title}")
                onComplete?.invoke(true)
            } else {
                onStatusMessage("ℹ️ Трек уже в плейлисте '${playlist.title}'")
                onComplete?.invoke(true)
            }
        }
    }

    fun removeTrackFromLocalPlaylist(
        playlistId: String,
        trackPathOrId: String,
        onTrackRemoved: ((String) -> Unit)? = null
    ) {
        val idx = localPlaylists.indexOfFirst { it.id == playlistId }
        if (idx < 0) return
        val playlist = localPlaylists[idx]
        val cleanPath = trackPathOrId.removePrefix("local:")
        val updatedList = playlist.trackPaths.filterNot { it == cleanPath || it == trackPathOrId }
        val updated = playlist.copy(trackPaths = updatedList, updatedAt = currentTimeMillis())
        localPlaylists[idx] = updated
        val storagePath = getMusicStoragePath()
        scope.launch(DispatcherIO) {
            saveLocalPlaylists(storagePath, localPlaylists.toList())
            notifyLocalPlaylistsChanged()
        }
        onTrackRemoved?.invoke(cleanPath)
        onStatusMessage("Удалено из плейлиста")
    }

    fun removeTrackFromLocalPlaylist(
        playlistId: String,
        track: FullTrackInfo,
        onTrackRemoved: ((String) -> Unit)? = null
    ) {
        val idx = localPlaylists.indexOfFirst { it.id == playlistId }
        if (idx < 0) return
        val playlist = localPlaylists[idx]
        val cleanPath = (track.realId ?: track.id).removePrefix("local:")
        val rawId = track.id.removePrefix("local:")
        val artist = track.artists.firstOrNull()?.name ?: ""
        val downloadedPath = downloadManager.getDownloadedTrackPath(artist, track.title, track.id, track.version)
        val updatedList = playlist.trackPaths.filterNot { path ->
            path == cleanPath ||
            path == rawId ||
            path == track.id ||
            (downloadedPath != null && path == downloadedPath) ||
            (cleanPath.isNotBlank() && path.endsWith(cleanPath))
        }
        val updated = playlist.copy(trackPaths = updatedList, updatedAt = currentTimeMillis())
        localPlaylists[idx] = updated
        val storagePath = getMusicStoragePath()
        scope.launch(DispatcherIO) {
            saveLocalPlaylists(storagePath, localPlaylists.toList())
            notifyLocalPlaylistsChanged()
        }
        onTrackRemoved?.invoke(cleanPath)
        onStatusMessage("Удалено из плейлиста")
    }

    fun removeTrackFileFromAllPlaylists(trackPathOrId: String) {
        removeTrackFromLocalPlaylists(setOf(trackPathOrId))
    }

    private fun normalizePlaylistPath(path: String): String =
        path.removePrefix("local:").removePrefix("file://").replace('\\', '/')

    internal fun localPlaylistsContaining(trackPaths: Set<String>): Set<String> {
        val keys = trackPaths.mapTo(mutableSetOf(), ::normalizePlaylistPath)
        return localPlaylists.filter { playlist ->
            playlist.trackPaths.any { normalizePlaylistPath(it) in keys }
        }.mapTo(mutableSetOf()) { it.id }
    }

    internal fun removeTrackFromLocalPlaylists(trackPaths: Set<String>, playlistIds: Set<String>? = null) {
        val keys = trackPaths.mapTo(mutableSetOf(), ::normalizePlaylistPath)
        var anyModified = false
        for (i in localPlaylists.indices) {
            val playlist = localPlaylists[i]
            if (playlistIds != null && playlist.id !in playlistIds) continue
            val filtered = playlist.trackPaths.filterNot { normalizePlaylistPath(it) in keys }
            if (filtered.size != playlist.trackPaths.size) {
                localPlaylists[i] = playlist.copy(trackPaths = filtered, updatedAt = currentTimeMillis())
                anyModified = true
            }
        }
        if (anyModified) {
            val storagePath = getMusicStoragePath()
            val updatedPlaylists = localPlaylists.toList()
            launchSafe {
                withContext(DispatcherIO) { saveLocalPlaylists(storagePath, updatedPlaylists) }
                notifyLocalPlaylistsChanged()
            }
        }
    }

    internal fun yandexPlaylistsContaining(trackId: String): List<PlaylistInfo> {
        val cleanId = trackId.substringBefore(':')
        return userPlaylists.filter { playlist ->
            val ids = playlist.kind?.let(userPlaylistsTrackIds::get)
            ids != null && (cleanId in ids || trackId in ids)
        }
    }

    fun createYandexPlaylist(title: String, onComplete: ((PlaylistInfo?) -> Unit)? = null) {
        val cleanTitle = title.trim().ifBlank { "Новый плейлист" }
        launchSafe {
            onStatusMessage("⏳ Создание плейлиста '$cleanTitle' в Яндекс Музыке...")
            val created = repository.createPlaylist(cleanTitle)
            if (created != null) {
                userPlaylists.add(0, created)
                val storagePath = getMusicStoragePath()
                withContext(DispatcherIO) {
                    saveUserPlaylistsCache(storagePath, userPlaylists.toList())
                }
                onStatusMessage("✅ Создан плейлист Яндекс '$cleanTitle'")
                onComplete?.invoke(created)
            } else {
                onStatusMessage("❌ Не удалось создать плейлист в аккаунте")
                onComplete?.invoke(null)
            }
        }
    }

    fun renameYandexPlaylist(playlist: PlaylistInfo, newTitle: String, onComplete: ((Boolean) -> Unit)? = null) {
        val kind = playlist.kind
        if (kind == null) {
            onStatusMessage("❌ Невозможно переименовать данный плейлист (нет kind)")
            onComplete?.invoke(false)
            return
        }
        val cleanTitle = newTitle.trim().ifBlank { playlist.title }
        if (cleanTitle == playlist.title) {
            onComplete?.invoke(true)
            return
        }
        launchSafe {
            onStatusMessage("⏳ Переименование плейлиста в '$cleanTitle'...")
            val updated = repository.renamePlaylist(kind, cleanTitle, playlist.uid)
            if (updated != null) {
                val idx = userPlaylists.indexOfFirst { it.kind == kind }
                val merged = playlist.copy(
                    title = updated.title.ifBlank { cleanTitle },
                    trackCount = if (updated.trackCount > 0) updated.trackCount else playlist.trackCount,
                    coverUri = updated.coverUri ?: playlist.coverUri,
                    description = updated.description ?: playlist.description,
                    revision = if ((updated.revision ?: 0) > 0) updated.revision else playlist.revision
                )
                if (idx >= 0) {
                    userPlaylists[idx] = merged
                }
                val storagePath = getMusicStoragePath()
                withContext(DispatcherIO) {
                    saveUserPlaylistsCache(storagePath, userPlaylists.toList())
                }
                if (currentOpenUserPlaylist?.kind == kind) {
                    currentOpenUserPlaylist = merged
                }
                onStatusMessage("✅ Плейлист переименован в '$cleanTitle'")
                onComplete?.invoke(true)
            } else {
                onStatusMessage("❌ Не удалось переименовать плейлист в Яндекс Музыке")
                onComplete?.invoke(false)
            }
        }
    }

    fun addTrackToYandexPlaylist(playlist: PlaylistInfo, track: FullTrackInfo, onComplete: ((Boolean) -> Unit)? = null) {
        val kind = playlist.kind
        if (kind == null || kind <= 0L) {
            onStatusMessage("❌ Некорректный идентификатор плейлиста")
            onComplete?.invoke(false)
            return
        }

        launchSafe {
            onStatusMessage("⏳ Добавление в плейлист '${playlist.title}': ${track.title}...")

            var cleanTrackId = (track.realId?.ifBlank { null } ?: track.id).removePrefix("local:")
            var albumId = track.albums.firstOrNull()?.id

            if (cleanTrackId.contains(":")) {
                val parts = cleanTrackId.split(":")
                cleanTrackId = parts[0]
                if (albumId == null || albumId <= 0L) {
                    albumId = parts.getOrNull(1)?.toLongOrNull()
                }
            }

            if (cleanTrackId.contains("/") || cleanTrackId.contains("\\") || cleanTrackId.toLongOrNull() == null) {
                try {
                    val query = "${track.artists.firstOrNull()?.name ?: ""} ${track.title}".trim()
                    if (query.isNotBlank()) {
                        val searchResp = repository.searchInstant(query)
                        val foundTrack = searchResp.result?.results?.firstOrNull { it.type == "track" }?.track
                        if (foundTrack != null) {
                            cleanTrackId = foundTrack.id
                        }
                    }
                } catch (e: Exception) {
                    AppLogger.e("PlaylistManager", "Ошибка сопоставления локального трека в Яндекс Музыке: ${e.message}", e)
                }
            }

            if (cleanTrackId.toLongOrNull() == null) {
                onStatusMessage("❌ Трек не найден в каталоге Яндекс Музыки")
                onComplete?.invoke(false)
                return@launchSafe
            }

            val success = repository.addTrackToPlaylist(kind, cleanTrackId, albumId)
            if (success) {
                onStatusMessage("✅ Добавлено в плейлист Яндекс: ${track.title}")
                val rawTrackId = track.id.removePrefix("local:").substringBefore(":")
                val currentIds = userPlaylistsTrackIds[kind] ?: emptySet()
                userPlaylistsTrackIds[kind] = currentIds + cleanTrackId + rawTrackId
                notifyPlaylistsChanged()
                val idx = userPlaylists.indexOfFirst { it.kind == kind }
                if (idx >= 0) {
                    val cur = userPlaylists[idx]
                    userPlaylists[idx] = cur.copy(trackCount = cur.trackCount + 1)
                    val storagePath = getMusicStoragePath()
                    withContext(DispatcherIO) {
                        saveUserPlaylistsCache(storagePath, userPlaylists.toList())
                    }
                }
                onComplete?.invoke(true)
            } else {
                onStatusMessage("❌ Ошибка добавления трека в плейлист Яндекс")
                onComplete?.invoke(false)
            }
        }
    }

    fun removeTrackFromYandexPlaylist(
        playlist: PlaylistInfo,
        track: FullTrackInfo,
        onTrackRemoved: ((String) -> Unit)? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ): Job? {
        val kind = playlist.kind
        if (kind == null || kind <= 0L) {
            onStatusMessage("❌ Некорректный идентификатор плейлиста")
            onComplete?.invoke(false)
            return null
        }

        return launchSafe {
            onStatusMessage("⏳ Удаление из плейлиста '${playlist.title}': ${track.title}...")
            var cleanTrackId = (track.realId?.ifBlank { null } ?: track.id).removePrefix("local:").substringBefore(":")

            if (cleanTrackId.contains("/") || cleanTrackId.contains("\\") || cleanTrackId.toLongOrNull() == null) {
                try {
                    val query = "${track.artists.firstOrNull()?.name ?: ""} ${track.title}".trim()
                    if (query.isNotBlank()) {
                        val searchResp = repository.searchInstant(query)
                        val foundTrack = searchResp.result?.results?.firstOrNull { it.type == "track" }?.track
                        if (foundTrack != null) {
                            cleanTrackId = foundTrack.id
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.e("PlaylistManager", "Ошибка сопоставления трека при удалении: ${e.message}", e)
                }
            }

            val success = withContext(DispatcherIO) { repository.removeTrackFromPlaylist(kind, cleanTrackId) }
            if (success) {
                onStatusMessage("✅ Удалено из плейлиста '${playlist.title}': ${track.title}")
                val rawTrackId = track.id.removePrefix("local:").substringBefore(":")
                val currentIds = userPlaylistsTrackIds[kind] ?: emptySet()
                userPlaylistsTrackIds[kind] = currentIds - cleanTrackId - rawTrackId
                notifyPlaylistsChanged()
                val idx = userPlaylists.indexOfFirst { it.kind == kind }
                if (idx >= 0) {
                    val cur = userPlaylists[idx]
                    val newCount = (cur.trackCount - 1).coerceAtLeast(0)
                    userPlaylists[idx] = cur.copy(trackCount = newCount)
                    val storagePath = getMusicStoragePath()
                    withContext(DispatcherIO) {
                        saveUserPlaylistsCache(storagePath, userPlaylists.toList())
                    }
                }
                onTrackRemoved?.invoke(cleanTrackId)
                onComplete?.invoke(true)
            } else {
                onStatusMessage("❌ Ошибка удаления трека из плейлиста Яндекс")
                onComplete?.invoke(false)
            }
        }
    }

    suspend fun loadYandexPlaylistDetails(playlist: PlaylistInfo): YandexPlaylistDetails? {
        val kind = playlist.kind ?: return null
        val uid = if (playlist.uid > 0L) playlist.uid else (repository.getAccountUid()?.toLongOrNull() ?: 0L)
        val details = repository.getPlaylistDetails(uid, kind)
        if (details != null) {
            val ids = details.tracks.map { it.id.substringBefore(":") }.toSet()
            val current = userPlaylistsTrackIds[kind] ?: emptySet()
            userPlaylistsTrackIds[kind] = current + ids
            notifyPlaylistsChanged()
        }
        return details
    }

    fun isTrackInLocalPlaylist(playlist: LocalPlaylist, track: FullTrackInfo): Boolean {
        val cleanPath = (track.realId ?: track.id).removePrefix("local:")
        val rawId = track.id.removePrefix("local:")

        // 1. Быстрая проверка по памяти (ID и пути) без обращения к диску!
        if (playlist.trackPaths.any { path ->
            path == cleanPath ||
            path == rawId ||
            path == track.id ||
            (cleanPath.isNotBlank() && path.endsWith(cleanPath))
        }) {
            return true
        }

        // 2. Только если по ID не совпало — проверяем совпадение со скачанным файлом
        val artist = track.artists.firstOrNull()?.name ?: ""
        val downloadedPath = downloadManager.getDownloadedTrackPath(artist, track.title, track.id, track.version)
        return downloadedPath != null && playlist.trackPaths.contains(downloadedPath)
    }

    fun isTrackInAnyPlaylist(track: FullTrackInfo): Boolean {
        val cleanTrackId = (track.realId?.ifBlank { null } ?: track.id).removePrefix("local:").substringBefore(":")
        val rawTrackId = track.id.removePrefix("local:").substringBefore(":")

        if (userPlaylistsTrackIds.values.any { ids ->
            ids.contains(cleanTrackId) || ids.contains(rawTrackId) || ids.contains(track.id)
        }) {
            return true
        }

        return localPlaylists.any { isTrackInLocalPlaylist(it, track) }
    }

    fun getTrackPlaylistsCount(track: FullTrackInfo): Int {
        val cleanPath = (track.realId ?: track.id).removePrefix("local:")
        val rawId = track.id.removePrefix("local:")
        val artist = track.artists.firstOrNull()?.name ?: ""
        val downloadedPath = downloadManager.getDownloadedTrackPath(artist, track.title, track.id, track.version)

        var count = 0
        for (playlist in localPlaylists) {
            val matched = playlist.trackPaths.any { path ->
                path == cleanPath ||
                path == rawId ||
                path == track.id ||
                (downloadedPath != null && path == downloadedPath) ||
                (cleanPath.isNotBlank() && path.endsWith(cleanPath))
            }
            if (matched) {
                count++
            }
        }

        val cleanTrackId = (track.realId?.ifBlank { null } ?: track.id).removePrefix("local:").substringBefore(":")
        val rawTrackId = track.id.removePrefix("local:").substringBefore(":")

        for (ids in userPlaylistsTrackIds.values) {
            if (ids.contains(cleanTrackId) || ids.contains(rawTrackId) || ids.contains(track.id)) {
                count++
            }
        }
        return count
    }

    fun downloadYandexPlaylistToLocal(playlist: PlaylistInfo) {
        val sourceKey = when {
            !playlist.playlistUuid.isNullOrBlank() -> "playlist_${playlist.playlistUuid}"
            playlist.kind != null -> "playlist_${playlist.uid}_${playlist.kind}"
            else -> playlist.title
        }
        downloadTrackListToLocal(
            title = playlist.title,
            trackIds = emptyList(),
            knownTracks = emptyList(),
            description = playlist.description ?: "",
            sourceKey = sourceKey,
            fetchTrackIds = {
                val uuid = playlist.playlistUuid
                if (!uuid.isNullOrBlank()) {
                    repository.getPlaylistTrackIdsByUuid(uuid)
                } else {
                    val kind = playlist.kind ?: 0L
                    repository.getPlaylistTrackIds(playlist.uid, kind)
                }
            }
        )
    }

    /**
     * Скачивает все треки списка (Мне нравится, онлайн-плейлист, подборка, чарт, альбом, артист)
     * в привязанный локальный плейлист.
     * Если локальный плейлист для этого источника ещё существует — дополняет его;
     * уже скачанные на диск треки не перезаписываются и не дублируются.
     */
    fun downloadTrackListToLocal(
        title: String,
        trackIds: List<String>,
        knownTracks: List<FullTrackInfo> = emptyList(),
        description: String = "",
        sourceKey: String? = null,
        fetchTrackIds: (suspend () -> List<String>)? = null
    ) {
        if (activeDownloadJob?.isActive == true) {
            onStatusMessage("⚠️ Уже выполняется скачивание другого плейлиста (${activeDownloadProgress?.playlistTitle})")
            return
        }

        val cleanTitle = title.removeSuffix(" [Офлайн-кеш]").trim().ifBlank { "Мой плейлист" }
        val resolvedSourceKey = sourceKey?.trim()?.takeIf { it.isNotBlank() } ?: cleanTitle
        lastDownloadReport = null

        activeDownloadProgress = PlaylistDownloadProgress(
            playlistId = resolvedSourceKey,
            playlistTitle = cleanTitle,
            downloadedCount = 0,
            totalCount = 0,
            currentTrackTitle = "Получение списка треков...",
            skippedCount = 0,
            isIndeterminate = true
        )

        activeDownloadJob = scope.launch(coroutineExceptionHandler) {
            var processedCount = 0
            var newlyDownloadedCount = 0
            var alreadyOnDiskCount = 0
            var skippedCount = 0
            val failedTracks = mutableListOf<FailedDownloadTrack>()
            try {
                onStatusMessage("⏳ Подготовка скачивания '$cleanTitle'...")
                val localPl = findOrCreateSyncedLocalPlaylist(
                    title = cleanTitle,
                    description = description,
                    sourceKey = resolvedSourceKey
                )

                val rawTrackIds = try {
                    if (fetchTrackIds != null) {
                        withContext(DispatcherIO) { fetchTrackIds() }
                    } else if (trackIds.isNotEmpty()) {
                        trackIds
                    } else {
                        knownTracks.map { it.id }
                    }
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    onStatusMessage("❌ Ошибка получения треков плейлиста: ${e.message}")
                    return@launch
                }

                val cleanTrackIdList = mutableListOf<String>()
                val seenTrackIds = mutableSetOf<String>()
                for (raw in rawTrackIds) {
                    val trimmed = raw.trim()
                    if (trimmed.isBlank()) continue
                    val baseId = trimmed.removePrefix("local:").substringBefore(":")
                    if (seenTrackIds.add(baseId)) {
                        cleanTrackIdList.add(trimmed)
                    }
                }

                if (cleanTrackIdList.isEmpty()) {
                    onStatusMessage("ℹ️ В плейлисте нет треков")
                    return@launch
                }

                val totalTracks = cleanTrackIdList.size
                activeDownloadProgress = activeDownloadProgress?.copy(
                    totalCount = totalTracks,
                    isIndeterminate = false,
                    currentTrackTitle = ""
                )
                onStatusMessage("📥 Скачивание '$cleanTitle': 0/$totalTracks")

                val knownTracksMap = mutableMapOf<String, FullTrackInfo>()
                for (track in knownTracks) {
                    val baseId = track.id.removePrefix("local:").substringBefore(":")
                    if (!knownTracksMap.containsKey(baseId)) knownTracksMap[baseId] = track
                    track.realId?.removePrefix("local:")?.substringBefore(":")?.let { realBase ->
                        if (!knownTracksMap.containsKey(realBase)) knownTracksMap[realBase] = track
                    }
                }

                val claimedPathsInRun = mutableSetOf<String>()
                val claimedNameKeysInRun = mutableSetOf<String>()
                val orderedResolvedPaths = mutableListOf<String>()
                val supersededLegacyPaths = mutableSetOf<String>()

                // Ключи "artist::plainTitle" треков без version — для них базовое имя файла (без version) зарезервировано
                val unversionedNameKeys = mutableSetOf<String>()
                fun registerUnversionedKey(track: FullTrackInfo) {
                    if (track.version.isNullOrBlank()) {
                        val artist = track.artists.firstOrNull()?.name ?: "Unknown Artist"
                        val plainKey = "${artist.trim().lowercase()}::${track.title.trim().lowercase()}"
                        unversionedNameKeys.add(plainKey)
                    }
                }
                for (track in knownTracks) {
                    registerUnversionedKey(track)
                }

                data class PendingChunkDownload(
                    val chunkIndex: Int,
                    val rawId: String,
                    val track: FullTrackInfo,
                    val needsIdSuffix: Boolean
                )

                // Скачивание порциями до 10 треков за раз (без N+1 и без перезаписи существующих файлов)
                for (chunk in cleanTrackIdList.chunked(10)) {
                    ensureActive()
                    var detailsFetchError: String? = null
                    try {
                        val missingDetailIds = chunk.filter { rawId ->
                            !rawId.startsWith("local:") &&
                                !knownTracksMap.containsKey(rawId.substringBefore(":"))
                        }
                        if (missingDetailIds.isNotEmpty()) {
                            for (attempt in 1..2) {
                                try {
                                    val detailsResp = withContext(DispatcherIO) {
                                        repository.getTracksDetails(missingDetailIds)
                                    }
                                    for (track in detailsResp.result) {
                                        val baseId = track.id.substringBefore(":")
                                        knownTracksMap[baseId] = track
                                        track.realId?.substringBefore(":")?.let { knownTracksMap[it] = track }
                                        registerUnversionedKey(track)
                                    }
                                    detailsFetchError = null
                                    break
                                } catch (e: Throwable) {
                                    if (e is CancellationException) throw e
                                    detailsFetchError = downloadFailure(e).message
                                    AppLogger.e("PlaylistManager", "Ошибка getTracksDetails (попытка $attempt/2): ${e.message}")
                                    if (attempt < 2) delay(600L)
                                }
                            }
                        }

                        val resolvedChunkPaths = arrayOfNulls<String>(chunk.size)
                        val pendingToDownload = mutableListOf<PendingChunkDownload>()

                        for ((chunkIndex, rawId) in chunk.withIndex()) {
                            ensureActive()
                            val baseId = rawId.removePrefix("local:").substringBefore(":")
                            val track = knownTracksMap[baseId]

                            if (rawId.startsWith("local:")) {
                                val localPath = rawId.removePrefix("local:")
                                val exists = withContext(DispatcherIO) { localFileExists(localPath) }
                                if (exists) {
                                    claimedPathsInRun.add(localPath)
                                    resolvedChunkPaths[chunkIndex] = localPath
                                    alreadyOnDiskCount++
                                } else {
                                    skippedCount++
                                    failedTracks.add(
                                        FailedDownloadTrack(
                                            trackId = baseId,
                                            artist = "",
                                            title = localPath.substringAfterLast('/'),
                                            reason = "Локальный файл не найден на диске",
                                            isPermanent = true
                                        )
                                    )
                                }
                                processedCount++
                                activeDownloadProgress = activeDownloadProgress?.copy(
                                    downloadedCount = processedCount,
                                    skippedCount = skippedCount
                                )
                                continue
                            }

                            if (track == null) {
                                skippedCount++
                                processedCount++
                                failedTracks.add(
                                    FailedDownloadTrack(
                                        trackId = baseId,
                                        artist = "",
                                        title = "Трек #$baseId",
                                        reason = detailsFetchError ?: "Не удалось получить метаданные трека",
                                        isPermanent = false
                                    )
                                )
                                activeDownloadProgress = activeDownloadProgress?.copy(
                                    downloadedCount = processedCount,
                                    skippedCount = skippedCount
                                )
                                continue
                            }

                            val artist = track.artists.firstOrNull()?.name ?: "Unknown Artist"
                            val plainTitle = track.title.trim()
                            val displayTitle = LocalTrackResolver.formatTrackTitle(plainTitle, track.version)
                            val hasDistinctVersionTitle = !displayTitle.equals(plainTitle, ignoreCase = true)
                            val nameKey = "${artist.trim().lowercase()}::${displayTitle.lowercase()}"
                            val plainNameKey = "${artist.trim().lowercase()}::${plainTitle.lowercase()}"

                            val existingById = withContext(DispatcherIO) {
                                downloadManager.localTrackResolver.getDownloadedTrackPathById(track.id)
                            }
                            val pinned = downloadKey(track.id)?.contains('@') == true
                            val existingByName = if (!pinned && existingById == null) {
                                withContext(DispatcherIO) {
                                    downloadManager.getDownloadedTrackPath(artist, displayTitle)
                                }
                            } else null

                            // Обратная совместимость: если трек с version ранее был скачан старым кодом без version в имени,
                            // переиспользуем его (если базовое имя не зарезервировано за треком без version и ещё не занято).
                            val canUseLegacyPlainFile = !pinned && hasDistinctVersionTitle && plainNameKey !in unversionedNameKeys
                            val legacyPlainFile = if (canUseLegacyPlainFile) {
                                withContext(DispatcherIO) {
                                    downloadManager.getDownloadedTrackPath(artist, plainTitle)
                                }
                            } else null

                            val preferredExisting = existingById ?: existingByName
                            val existingFile = when {
                                preferredExisting != null && preferredExisting !in claimedPathsInRun -> {
                                    // Если уже есть новый файл с version, старый legacy-файл без version убираем из дублей плейлиста
                                    if (legacyPlainFile != null && legacyPlainFile != preferredExisting && legacyPlainFile !in claimedPathsInRun) {
                                        supersededLegacyPaths.add(legacyPlainFile)
                                    }
                                    preferredExisting
                                }
                                preferredExisting == null && legacyPlainFile != null && legacyPlainFile !in claimedPathsInRun -> {
                                    legacyPlainFile
                                }
                                else -> preferredExisting ?: legacyPlainFile
                            }

                            if (existingFile != null && existingFile !in claimedPathsInRun) {
                                claimedPathsInRun.add(existingFile)
                                supersededLegacyPaths.remove(existingFile)
                                if (existingById == null) {
                                    claimedNameKeysInRun.add(nameKey)
                                    if (existingFile == legacyPlainFile) {
                                        claimedNameKeysInRun.add(plainNameKey)
                                    }
                                }
                                resolvedChunkPaths[chunkIndex] = existingFile
                                alreadyOnDiskCount++
                                processedCount++
                                activeDownloadProgress = activeDownloadProgress?.copy(
                                    downloadedCount = processedCount,
                                    skippedCount = skippedCount,
                                    currentTrackTitle = "$artist — $displayTitle"
                                )
                            } else {
                                val needsIdSuffix = (existingFile != null && existingFile in claimedPathsInRun) ||
                                    !claimedNameKeysInRun.add(nameKey)
                                pendingToDownload.add(PendingChunkDownload(chunkIndex, rawId, track, needsIdSuffix))
                            }
                        }

                        if (pendingToDownload.isNotEmpty()) {
                            val batchInfoMap = withContext(DispatcherIO) {
                                downloadManager.getBatchTrackDownloadInfo(pendingToDownload.map { it.rawId })
                            }
                            for ((chunkIndex, rawId, track, needsIdSuffix) in pendingToDownload) {
                                ensureActive()
                                val baseId = rawId.substringBefore(":")
                                val artist = track.artists.firstOrNull()?.name ?: "Unknown Artist"
                                val displayTitle = LocalTrackResolver.formatTrackTitle(track.title, track.version)
                                activeDownloadProgress = activeDownloadProgress?.copy(
                                    currentTrackTitle = "$artist — $displayTitle"
                                )

                                val batchInfo = batchInfoMap[baseId] ?: batchInfoMap[rawId] ?: batchInfoMap[track.id]
                                val outcome = withContext(DispatcherIO) {
                                    downloadManager.ensureTrackFile(
                                        trackId = track.id,
                                        trackTitle = track.title,
                                        artistName = artist,
                                        batchInfo = batchInfo,
                                        albumTitle = track.albums.firstOrNull()?.title,
                                        year = track.albums.firstOrNull()?.year?.toString(),
                                        coverUri = track.coverUri,
                                        version = track.version,
                                        requireTrackId = needsIdSuffix,
                                        expectedDurationMs = track.durationMs
                                    )
                                }

                                when (outcome) {
                                    is SavedTrack -> {
                                        claimedPathsInRun.add(outcome.path)
                                        supersededLegacyPaths.remove(outcome.path)
                                        resolvedChunkPaths[chunkIndex] = outcome.path
                                        if (outcome.alreadyPresent) {
                                            alreadyOnDiskCount++
                                        } else {
                                            newlyDownloadedCount++
                                        }
                                    }
                                    is TrackDownloadFailure -> {
                                        skippedCount++
                                        failedTracks.add(
                                            FailedDownloadTrack(
                                                trackId = baseId,
                                                artist = artist,
                                                title = displayTitle,
                                                reason = outcome.message,
                                                isPermanent = !outcome.retryable
                                            )
                                        )
                                    }
                                }
                                processedCount++

                                activeDownloadProgress = activeDownloadProgress?.copy(
                                    downloadedCount = processedCount,
                                    skippedCount = skippedCount
                                )
                                onStatusMessage("📥 Скачивание: $processedCount/$totalTracks ($artist — $displayTitle)")
                            }
                        }

                        var chunkHadResolved = false
                        for (path in resolvedChunkPaths) {
                            if (path != null) {
                                orderedResolvedPaths.add(path)
                                chunkHadResolved = true
                            }
                        }

                        if (chunkHadResolved) {
                            val idx = localPlaylists.indexOfFirst { it.id == localPl.id }
                            if (idx >= 0) {
                                val cur = localPlaylists[idx]
                                val orderedSet = orderedResolvedPaths.toHashSet()
                                val preservedExtra = cur.trackPaths.filter { path ->
                                    path !in orderedSet && (path !in supersededLegacyPaths || path in claimedPathsInRun)
                                }
                                val mergedPaths = (orderedResolvedPaths + preservedExtra).distinct()
                                if (mergedPaths != cur.trackPaths) {
                                    localPlaylists[idx] = cur.copy(
                                        trackPaths = mergedPaths,
                                        updatedAt = currentTimeMillis()
                                    )
                                }
                            }
                        }
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        AppLogger.e("PlaylistManager", "Ошибка пачки скачивания: ${e.message}")
                    }
                }

                if (failedTracks.isNotEmpty()) {
                    lastDownloadReport = PlaylistDownloadReport(
                        playlistTitle = cleanTitle,
                        sourceKey = resolvedSourceKey,
                        totalCount = totalTracks,
                        newlyDownloadedCount = newlyDownloadedCount,
                        alreadyOnDiskCount = alreadyOnDiskCount,
                        failedTracks = failedTracks.toList()
                    )
                }

                val singleFailedHint = if (failedTracks.size == 1) {
                    val f = failedTracks.first()
                    val label = if (f.artist.isNotBlank()) "${f.artist} — ${f.title}" else f.title
                    ": $label (${f.reason})"
                } else ""

                val statusText = when {
                    newlyDownloadedCount == 0 && alreadyOnDiskCount > 0 && skippedCount == 0 ->
                        "✅ Все треки '$cleanTitle' уже скачаны ($alreadyOnDiskCount шт.)"
                    alreadyOnDiskCount > 0 && skippedCount > 0 ->
                        "✅ '$cleanTitle' обновлён (новых: $newlyDownloadedCount, уже были: $alreadyOnDiskCount, недоступно: $skippedCount$singleFailedHint)"
                    alreadyOnDiskCount > 0 ->
                        "✅ '$cleanTitle' обновлён (новых: $newlyDownloadedCount, уже были: $alreadyOnDiskCount)"
                    skippedCount > 0 ->
                        "✅ '$cleanTitle' сохранён ($newlyDownloadedCount скачано, $skippedCount недоступно$singleFailedHint)"
                    else ->
                        "✅ '$cleanTitle' полностью сохранён ($newlyDownloadedCount треков)!"
                }
                onStatusMessage(statusText)
            } catch (e: CancellationException) {
                AppLogger.d("PlaylistManager", "Скачивание плейлиста '$cleanTitle' прервано")
                throw e
            } catch (e: Throwable) {
                onStatusMessage("❌ Ошибка при скачивании плейлиста: ${e.message}")
            } finally {
                withContext(NonCancellable) {
                    val storagePath = getMusicStoragePath()
                    withContext(DispatcherIO) {
                        saveLocalPlaylists(storagePath, localPlaylists.toList())
                        notifyLocalPlaylistsChanged()
                    }
                }
                activeDownloadProgress = null
                activeDownloadJob = null
            }
        }
    }

    fun exportLocalPlaylist(playlistId: String): String {
        val playlist = localPlaylists.firstOrNull { it.id == playlistId } ?: return ""
        val tracks = getTracksFromLocalPaths(playlist.trackPaths)
        val storagePath = getMusicStoragePath()
        val path = exportPlaylistToM3u8(storagePath, playlist, tracks)
        if (path.isNotEmpty()) {
            onStatusMessage("✅ Экспортирован в M3U8: ${playlist.title}")
        }
        return path
    }

    fun isTrackLiked(trackId: String?): Boolean {
        if (trackId.isNullOrBlank()) return false
        val clean = trackId.removePrefix("local:").substringBefore(":")
        if (likedTrackIds.contains(clean) || likedTrackIds.contains(trackId)) return true
        val matched = likedTrackIds.firstOrNull { it.removePrefix("local:").substringBefore(":") == clean }
        if (matched != null) {
            likedTrackIds.add(clean)
            return true
        }
        return false
    }

    fun isTrackDisliked(trackId: String?): Boolean {
        if (trackId.isNullOrBlank()) return false
        val clean = trackId.removePrefix("local:").substringBefore(":")
        if (dislikedTrackIds.contains(clean) || dislikedTrackIds.contains(trackId)) return true
        val matched = dislikedTrackIds.firstOrNull { it.removePrefix("local:").substringBefore(":") == clean }
        if (matched != null) {
            dislikedTrackIds.add(clean)
            return true
        }
        return false
    }

    fun syncLikedTrackIds() {
        if (getAccessToken().isBlank()) return
        launchSafe {
            try {
                val ids = withContext(DispatcherIO) {
                    val uuid = repository.getLikesPlaylistUuid()
                    repository.getPlaylistTrackIdsByUuid(uuid)
                }
                likedTrackIds.clear()
                likedTrackIds.addAll(ids.map { it.removePrefix("local:").substringBefore(":") })
                AppLogger.d("PlaylistManager", "Синхронизировано ${likedTrackIds.size} лайкнутых треков")
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                AppLogger.e("PlaylistManager", "Ошибка синхронизации лайкнутых треков: ${e.message}", e)
            }
        }
    }

    /**
     * Переключить лайк для трека (оптимистичное обновление + запрос на сервер)
     */
    fun toggleLike(trackId: String, albumId: Long? = null) {
        val cleanTrackId = trackId.removePrefix("local:").substringBefore(":")
        val parsedAlbumId = trackId.removePrefix("local:").substringAfter(":", "").toLongOrNull()
        val finalAlbumId = albumId ?: parsedAlbumId
        val trackKey = if (finalAlbumId != null && finalAlbumId > 0) "$cleanTrackId:$finalAlbumId" else cleanTrackId

        val wasLiked = isTrackLiked(trackId)
        val wasDisliked = isTrackDisliked(trackId)

        if (wasLiked) {
            likedTrackIds.remove(cleanTrackId)
            likedTrackIds.remove(trackId)
            val legacy = likedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
            likedTrackIds.removeAll(legacy)
            AppLogger.d("PlaylistManager", "Трек $cleanTrackId удален из лайков (локально)")
        } else {
            likedTrackIds.add(cleanTrackId)
            AppLogger.d("PlaylistManager", "Трек $cleanTrackId добавлен в лайки (локально)")
            if (wasDisliked) {
                dislikedTrackIds.remove(cleanTrackId)
                dislikedTrackIds.remove(trackId)
                val legacyDislikes = dislikedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
                dislikedTrackIds.removeAll(legacyDislikes)
                AppLogger.d("PlaylistManager", "Трек $cleanTrackId удален из дизлайков из-за лайка")
            }
        }

        if (isLocalTrackId(trackId) || getAccessToken().isBlank()) return

        launchSafe {
            if (wasLiked) {
                val success = repository.unlikeTrack(trackKey)
                if (!success) {
                    likedTrackIds.add(cleanTrackId)
                    AppLogger.e("PlaylistManager", "❌ Ошибка изменения статуса лайка на сервере для $trackKey, состояние откатано")
                } else {
                    AppLogger.i("PlaylistManager", "✅ Статус лайка для $trackKey успешно обновлен на сервере")
                }
            } else {
                if (wasDisliked) {
                    repository.undislikeTrack(trackKey)
                }
                val success = repository.likeTrack(trackKey)
                if (!success) {
                    likedTrackIds.remove(cleanTrackId)
                    likedTrackIds.remove(trackId)
                    val legacy = likedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
                    likedTrackIds.removeAll(legacy)
                    if (wasDisliked) {
                        dislikedTrackIds.add(cleanTrackId)
                    }
                    AppLogger.e("PlaylistManager", "❌ Ошибка изменения статуса лайка на сервере для $trackKey, состояние откатано")
                } else {
                    AppLogger.i("PlaylistManager", "✅ Статус лайка для $trackKey успешно обновлен на сервере")
                }
            }
        }
    }

    /**
     * Переключить дизлайк для трека (оптимистичное обновление + запрос на сервер)
     */
    fun toggleDislike(trackId: String, albumId: Long? = null, onDisliked: (() -> Unit)? = null) {
        val cleanTrackId = trackId.removePrefix("local:").substringBefore(":")
        val parsedAlbumId = trackId.removePrefix("local:").substringAfter(":", "").toLongOrNull()
        val finalAlbumId = albumId ?: parsedAlbumId
        val trackKey = if (finalAlbumId != null && finalAlbumId > 0) "$cleanTrackId:$finalAlbumId" else cleanTrackId

        val wasDisliked = isTrackDisliked(trackId)
        val wasLiked = isTrackLiked(trackId)

        if (wasDisliked) {
            dislikedTrackIds.remove(cleanTrackId)
            dislikedTrackIds.remove(trackId)
            val legacy = dislikedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
            dislikedTrackIds.removeAll(legacy)
            AppLogger.d("PlaylistManager", "Трек $cleanTrackId удален из дизлайков (локально)")
        } else {
            dislikedTrackIds.add(cleanTrackId)
            AppLogger.d("PlaylistManager", "Трек $cleanTrackId добавлен в дизлайки (локально)")
            if (wasLiked) {
                likedTrackIds.remove(cleanTrackId)
                likedTrackIds.remove(trackId)
                val legacyLikes = likedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
                likedTrackIds.removeAll(legacyLikes)
                AppLogger.d("PlaylistManager", "Трек $cleanTrackId удален из лайков из-за дизлайка")
            }
        }

        if (!isLocalTrackId(trackId) && getAccessToken().isNotBlank()) {
            launchSafe {
                if (wasDisliked) {
                    val success = repository.undislikeTrack(trackKey)
                    if (!success) {
                        dislikedTrackIds.add(cleanTrackId)
                        AppLogger.e("PlaylistManager", "❌ Ошибка снятия дизлайка на сервере для $trackKey, состояние откатано")
                    } else {
                        AppLogger.i("PlaylistManager", "✅ Статус дизлайка для $trackKey успешно обновлен на сервере (снят)")
                    }
                } else {
                    if (wasLiked) {
                        repository.unlikeTrack(trackKey)
                    }
                    val success = repository.dislikeTrack(trackKey)
                    if (!success) {
                        dislikedTrackIds.remove(cleanTrackId)
                        dislikedTrackIds.remove(trackId)
                        val legacy = dislikedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
                        dislikedTrackIds.removeAll(legacy)
                        if (wasLiked) {
                            likedTrackIds.add(cleanTrackId)
                        }
                        AppLogger.e("PlaylistManager", "❌ Ошибка добавления дизлайка на сервере для $trackKey, состояние откатано")
                    } else {
                        AppLogger.i("PlaylistManager", "✅ Дизлайк для $trackKey успешно отправлен на сервер")
                    }
                }
            }
        }

        if (!wasDisliked) {
            onDisliked?.invoke()
        }
    }

    /**
     * Всегда поставить дизлайк треку (если еще не стоит) и вызвать onDisliked (например, переключение на следующий)
     */
    fun dislikeTrack(trackId: String, albumId: Long? = null, onDisliked: (() -> Unit)? = null) {
        val cleanTrackId = trackId.removePrefix("local:").substringBefore(":")
        val finalAlbumId = albumId ?: trackId.removePrefix("local:").substringAfter(":", "").toLongOrNull()
        val trackKey = if (finalAlbumId != null && finalAlbumId > 0) "$cleanTrackId:$finalAlbumId" else cleanTrackId

        val wasDisliked = isTrackDisliked(trackId)
        val wasLiked = isTrackLiked(trackId)

        if (!wasDisliked) {
            dislikedTrackIds.add(cleanTrackId)
            AppLogger.d("PlaylistManager", "Трек $cleanTrackId добавлен в дизлайки")
            if (wasLiked) {
                likedTrackIds.remove(cleanTrackId)
                likedTrackIds.remove(trackId)
                val legacyLikes = likedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
                likedTrackIds.removeAll(legacyLikes)
            }

            if (!isLocalTrackId(trackId) && getAccessToken().isNotBlank()) {
                launchSafe {
                    if (wasLiked) {
                        repository.unlikeTrack(trackKey)
                    }
                    val success = repository.dislikeTrack(trackKey)
                    if (!success) {
                        dislikedTrackIds.remove(cleanTrackId)
                        dislikedTrackIds.remove(trackId)
                        val legacy = dislikedTrackIds.filter { it.removePrefix("local:").substringBefore(":") == cleanTrackId }
                        dislikedTrackIds.removeAll(legacy)
                        if (wasLiked) {
                            likedTrackIds.add(cleanTrackId)
                        }
                        AppLogger.e("PlaylistManager", "❌ Ошибка добавления дизлайка на сервере для $trackKey, состояние откатано")
                    } else {
                        AppLogger.i("PlaylistManager", "✅ Дизлайк для $trackKey успешно отправлен на сервер")
                    }
                }
            }
        }

        onDisliked?.invoke()
    }
}
