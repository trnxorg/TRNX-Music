package io.github.audiz.tracklist

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import io.github.audiz.DispatcherIO
import io.github.audiz.TrackPlaySource
import io.github.audiz.TracksListOrigin
import io.github.audiz.api.MusicRepository
import io.github.audiz.getTracksFromLocalPaths
import io.github.audiz.publicationKey
import io.github.audiz.loadPlaylistTracksCache
import io.github.audiz.models.*
import io.github.audiz.player.PlaybackManager
import io.github.audiz.player.PlaybackSessionManager
import io.github.audiz.playlist.PlaylistManager
import io.github.audiz.local.LocalMediaManager
import io.github.audiz.savePlaylistTracksCache
import io.github.audiz.scanDownloadedTracks
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.*

internal fun filterDownloadedAlbumTracks(
    tracks: List<FullTrackInfo>,
    albumTitle: String,
): List<FullTrackInfo> = tracks.filter { track ->
    track.albums.any { album -> album.title.equals(albumTitle, ignoreCase = true) }
}

internal fun buildDownloadedAlbums(tracks: List<FullTrackInfo>): List<ArtistAlbumBrief> = tracks
    .mapNotNull { track ->
        val album = track.albums.firstOrNull()?.title?.trim().orEmpty()
        val generic = album.isBlank() || album.startsWith("Скачано") ||
            album.startsWith("На диске") || album.startsWith("YamSync")
        if (generic) null else Triple(
            track.artists.firstOrNull()?.name.orEmpty(),
            album,
            track,
        )
    }
    .groupBy { (artist, album, _) -> artist.lowercase() to album.lowercase() }
    .values
    .mapNotNull { entries ->
        if (entries.size < 2) return@mapNotNull null
        val first = entries.first()
        ArtistAlbumBrief(
            id = 0L,
            title = first.second,
            trackCount = entries.size,
            coverUri = entries.firstNotNullOfOrNull { it.third.coverUri },
            artistName = first.first.ifBlank { null },
        )
    }
    .sortedBy { it.title.lowercase() }

class TrackListCoordinator(
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    private val playbackManager: PlaybackManager,
    private val playbackSessionManager: PlaybackSessionManager,
    private val playlistManager: PlaylistManager,
    private val localMediaManager: LocalMediaManager,
    private val getMusicStoragePath: () -> String,
    private val hasActiveSearch: () -> Boolean,
    private val onPlayTrack: (
        trackId: String,
        trackTitle: String,
        artistName: String,
        albumId: Long?,
        isManualSelection: Boolean,
        isWave: Boolean,
        source: TrackPlaySource
    ) -> Unit,
    private val onSetTracksListVisible: (Boolean) -> Unit,
    private val onLoadingChanged: (Boolean) -> Unit,
    private val onError: (String?) -> Unit,
    private val getLocalHistoryTracks: suspend () -> List<FullTrackInfo> = { emptyList() },
    private val getAccessToken: () -> String = { "" },
) {
    private val coordinatorScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    fun dispose() {
        coordinatorScope.cancel()
    }

    val loadedTracks = mutableStateListOf<FullTrackInfo>()

    var sortOrder by mutableStateOf(TrackListSort())
        private set

    private val originalLoadedTracks = mutableListOf<FullTrackInfo>()

    private fun syncLoadedTracksFromOriginal() {
        val sorted = sortOrder.applyTo(originalLoadedTracks)
        loadedTracks.clear()
        loadedTracks.addAll(sorted)
    }

    private fun replaceTracks(tracks: List<FullTrackInfo>) {
        originalLoadedTracks.clear()
        originalLoadedTracks.addAll(tracks)
        syncLoadedTracksFromOriginal()
    }

    private fun appendTracks(newTracks: List<FullTrackInfo>) {
        if (newTracks.isEmpty()) return
        originalLoadedTracks.addAll(newTracks)
        syncLoadedTracksFromOriginal()
    }

    fun applySortOrder(newSort: TrackListSort) {
        if (originalLoadedTracks.isEmpty() && loadedTracks.isNotEmpty()) {
            originalLoadedTracks.addAll(loadedTracks)
        }
        sortOrder = newSort
        syncLoadedTracksFromOriginal()
    }

    fun selectSortField(field: TrackListSortField) {
        applySortOrder(sortOrder.selectField(field))
    }

    var allTrackIds by mutableStateOf(listOf<String>())
        private set

    val totalTracksCount: Int
        get() = allTrackIds.size.coerceAtLeast(loadedTracks.size)

    var canLoadMore by mutableStateOf(false)
        private set

    var isLoadingAllPages by mutableStateOf(false)
        private set

    var isDownloadedTracksScreen by mutableStateOf(false)

    val downloadedAlbums = mutableStateListOf<ArtistAlbumBrief>()

    var isBrowsingPreview = false
    var viewedUserPlaylist by mutableStateOf<PlaylistInfo?>(null)
        private set
    var chartTrackPositions by mutableStateOf<Map<String, ChartPositionInfo>>(emptyMap())
        private set

    private fun recordSession(session: LastPlaybackSession) {
        if (!isBrowsingPreview) playbackSessionManager.recordSession(session)
    }

    /**
     * Восстановление сессий каталога Deezer (исполнитель "dz:…" / альбом с id<0).
     * Возвращает true, если сессия обработана и стандартный restore не нужен.
     * wasTracksListVisible — был ли список видим при выходе: если нет,
     * восстановление идёт «в фоне», экран не открывается.
     */
    var deezerRestoreHandler: ((session: LastPlaybackSession, wasTracksListVisible: Boolean) -> Boolean)? = null

    var currentScreenTitle by mutableStateOf("Загружено треков")

    var tracksListOrigin by mutableStateOf(TracksListOrigin.HOME)

    var activeBrowsedFolderSource by mutableStateOf<CustomMediaSource?>(null)
    var activeBrowsedFolderPath by mutableStateOf<String?>(null)

    var activeQueueSource by mutableStateOf<CustomMediaSource?>(null)
    var activeQueueFolderPath by mutableStateOf<String?>(null)
    var activeQueueFolderName by mutableStateOf<String?>(null)

    private val pageSize = 100
    private var currentOffset = 0
    private var isChunkLoading = false
    var currentCacheKey: String? by mutableStateOf(null)
        private set
    private var paginationJob: Job? = null
    private var isCoordinatorLoading = false

    fun resetBrowsedFolder() {
        activeBrowsedFolderSource = null
        activeBrowsedFolderPath = null
        tracksListOrigin = TracksListOrigin.HOME
    }

    fun resetPagination() {
        loadedTracks.clear()
        originalLoadedTracks.clear()
        sortOrder = TrackListSort()
        allTrackIds = emptyList()
        chartTrackPositions = emptyMap()
        currentOffset = 0
        canLoadMore = false
        isLoadingAllPages = false
    }

    fun clearAll() {
        loadedTracks.clear()
        originalLoadedTracks.clear()
        sortOrder = TrackListSort()
        allTrackIds = emptyList()
    }

    fun removeTrack(trackId: String) {
        val cleanId = trackId.removePrefix("local:")
        val matcher: (FullTrackInfo) -> Boolean = {
            it.id == trackId || it.realId == trackId ||
            it.id.removePrefix("local:") == cleanId ||
            it.realId?.removePrefix("local:") == cleanId
        }
        originalLoadedTracks.removeAll(matcher)
        loadedTracks.removeAll(matcher)
        allTrackIds = allTrackIds.filter {
            it != trackId && it.removePrefix("local:") != cleanId
        }
    }

    fun removeTrackFromLoaded(predicate: (FullTrackInfo) -> Boolean) {
        originalLoadedTracks.removeAll(predicate)
        loadedTracks.removeAll(predicate)
        allTrackIds = if (originalLoadedTracks.isNotEmpty()) {
            originalLoadedTracks.map { it.id }
        } else {
            loadedTracks.map { it.id }
        }
    }

    /**
     * Экран произвольного списка треков (каталог Deezer): готовый набор
     * без пагинации, кэша и обращений к Яндексу.
     */
    fun loadCustomTracks(tracks: List<FullTrackInfo>, title: String, openScreen: Boolean = true) {
        resetPagination()
        isDownloadedTracksScreen = false
        viewedUserPlaylist = null
        currentScreenTitle = title
        loadedTracks.clear()
        loadedTracks.addAll(tracks)
        allTrackIds = tracks.map { it.id }
        if (!openScreen) currentCacheKey = null
        canLoadMore = false
        if (openScreen) onSetTracksListVisible(true)
    }

    /**
     * Дописать треки в КОНЕЦ произвольного списка (фоновая догрузка полной
     * дискографии Deezer). Только append: порядок и состав уже показанных
     * треков не меняется, поэтому активная очередь воспроизведения (живой
     * вид на loadedTracks) продолжает работать без переинициализации —
     * resolveNext просто видит более длинный список.
     */
    fun appendCustomTracks(tracks: List<FullTrackInfo>) {
        if (tracks.isEmpty()) return
        val existing = loadedTracks.mapTo(HashSet()) { it.id }
        val fresh = tracks.filter { it.id !in existing }
        if (fresh.isEmpty()) return
        loadedTracks.addAll(fresh)
        allTrackIds = loadedTracks.map { it.id }
    }

    private fun launchSafe(block: suspend CoroutineScope.() -> Unit): Job {
        return coordinatorScope.launch(Dispatchers.Main.immediate) {
            try {
                block()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                AppLogger.e("TrackListCoordinator", "❌ Ошибка в корутине: ${t.message}")
            }
        }
    }

    private fun setLoading(loading: Boolean, notifyUi: Boolean = true) {
        isCoordinatorLoading = loading
        if (notifyUi) onLoadingChanged(loading)
    }

    suspend fun loadNextPageChunk(): Boolean {
        if (isChunkLoading) return false
        isChunkLoading = true
        return try {
            val nextChunk = allTrackIds.drop(currentOffset).take(pageSize)
            if (nextChunk.isNotEmpty()) {
                val details = withContext(DispatcherIO) {
                    repository.getTracksDetails(nextChunk)
                }
                val existingIds = originalLoadedTracks.mapTo(HashSet()) { it.id }
                val uniqueNewTracks = details.result.filter { it.id !in existingIds }
                appendTracks(uniqueNewTracks)
                currentOffset += nextChunk.size

                val cleanTitle = currentScreenTitle.removeSuffix(" [Офлайн-кеш]").trim()
                val resolvedCacheKey = currentCacheKey ?: cleanTitle
                if (!isDownloadedTracksScreen && resolvedCacheKey.isNotBlank() && resolvedCacheKey != "Поиск" && resolvedCacheKey != "Результаты поиска") {
                    withContext(DispatcherIO) {
                        savePlaylistTracksCache(getMusicStoragePath(), resolvedCacheKey, originalLoadedTracks.toList())
                    }
                }
                canLoadMore = currentOffset < allTrackIds.size
                true
            } else {
                canLoadMore = false
                false
            }
        } finally {
            isChunkLoading = false
        }
    }

    fun startPagination(
        title: String = "Загружено треков",
        userPlaylist: PlaylistInfo? = null,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null,
        cacheKey: String? = null,
        updatePlaylistContext: Boolean = true,
        openScreen: Boolean = true,
        initialChartPositions: Map<String, ChartPositionInfo> = emptyMap(),
        onTracksLoaded: (() -> Unit)? = null,
        fetchIdsAndTracksBlock: (suspend () -> Pair<List<String>, List<FullTrackInfo>>)? = null,
        fetchIdsBlock: (suspend () -> List<String>)? = null
    ) {
        paginationJob?.cancel()
        isDownloadedTracksScreen = false
        if (openScreen) onSetTracksListVisible(true)
        tracksListOrigin = origin ?: if (hasActiveSearch()) TracksListOrigin.SEARCH else TracksListOrigin.HOME
        viewedUserPlaylist = userPlaylist
        if (updatePlaylistContext && !isBrowsingPreview) playlistManager.currentOpenUserPlaylist = userPlaylist
        currentScreenTitle = title
        val cleanTitle = title.removeSuffix(" [Офлайн-кеш]").trim()
        val resolvedCacheKey = cacheKey ?: cleanTitle
        currentCacheKey = resolvedCacheKey
        activeBrowsedFolderSource = null
        activeBrowsedFolderPath = null
        activeQueueSource = null
        activeQueueFolderPath = null
        activeQueueFolderName = title

        resetPagination()
        chartTrackPositions = initialChartPositions
        setLoading(true, notifyUi = openScreen)

        paginationJob = launchSafe {
            if (openScreen) onError(null)
            yield()
            try {
                if (fetchIdsAndTracksBlock != null) {
                    val (ids, richTracks) = fetchIdsAndTracksBlock()
                    allTrackIds = ids
                    if (title == "Мне нравится") {
                        playlistManager.likedTrackIds.addAll(ids.map { it.publicationKey() })
                    }
                    if (richTracks.isNotEmpty()) {
                        replaceTracks(richTracks)
                        currentOffset = richTracks.size
                        canLoadMore = currentOffset < allTrackIds.size
                        if (resolvedCacheKey.isNotBlank() && resolvedCacheKey != "Поиск" && resolvedCacheKey != "Результаты поиска") {
                            withContext(DispatcherIO) {
                                savePlaylistTracksCache(getMusicStoragePath(), resolvedCacheKey, originalLoadedTracks.toList())
                            }
                        }
                        onTracksLoaded?.invoke()
                    } else if (allTrackIds.isNotEmpty()) {
                        replaceTracks(emptyList())
                        currentOffset = 0
                        loadNextPageChunk()
                        canLoadMore = currentOffset < allTrackIds.size
                        onTracksLoaded?.invoke()
                    } else {
                        if (loadedTracks.isEmpty() && openScreen) {
                            onError("Треков не найдено.")
                        }
                    }
                } else if (fetchIdsBlock != null) {
                    allTrackIds = fetchIdsBlock()
                    if (allTrackIds.isNotEmpty()) {
                        replaceTracks(emptyList())
                        currentOffset = 0
                        loadNextPageChunk()
                        canLoadMore = currentOffset < allTrackIds.size
                        onTracksLoaded?.invoke()
                    } else {
                        if (loadedTracks.isEmpty() && openScreen) {
                            onError("Треков не найдено.")
                        }
                    }
                }

                if (restoreTrackId != null && loadedTracks.isNotEmpty()) {
                    val target = loadedTracks.firstOrNull { it.id == restoreTrackId || it.realId == restoreTrackId }
                    if (target != null) {
                        playbackManager.setInitialTrack(target)
                    } else {
                        try {
                            val detail = withContext(DispatcherIO) {
                                repository.getTracksDetails(listOf(restoreTrackId)).result.firstOrNull()
                            }
                            if (detail != null) {
                                playbackManager.setInitialTrack(detail)
                            }
                        } catch (e: Exception) { if (e is CancellationException) throw e }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                AppLogger.e("TrackListCoordinator", "Ошибка загрузки плейлиста '$cleanTitle': ${e.message}", e)
                if (loadedTracks.isEmpty()) {
                    val fallbackCached = withContext(DispatcherIO) {
                        try {
                            loadPlaylistTracksCache(getMusicStoragePath(), resolvedCacheKey)
                        } catch (e: Throwable) {
                            if (e is CancellationException) throw e
                            emptyList()
                        }
                    }
                    if (fallbackCached.isNotEmpty()) {
                        replaceTracks(fallbackCached)
                        allTrackIds = fallbackCached.map { it.id }
                        if (resolvedCacheKey.startsWith("chart_") && chartTrackPositions.isEmpty()) {
                            chartTrackPositions = buildMap {
                                fallbackCached.forEachIndexed { idx, track ->
                                    put(track.id, ChartPositionInfo(position = idx + 1))
                                }
                            }
                        }
                        currentOffset = fallbackCached.size
                        canLoadMore = false
                        currentScreenTitle = "$cleanTitle [Офлайн-кеш]"
                        onError(null)
                        if (restoreTrackId != null) {
                            val target = fallbackCached.firstOrNull { it.id == restoreTrackId || it.realId == restoreTrackId } ?: fallbackCached.firstOrNull()
                            if (target != null) {
                                playbackManager.setInitialTrack(target)
                            }
                        }
                    } else {
                        if (openScreen) onError("Не удалось подключиться к интернету и нет сохранённого кеша для '$cleanTitle'")
                    }
                }
            } finally {
                setLoading(false, notifyUi = openScreen)
            }
        }
    }

    fun loadNextPage() {
        if (!canLoadMore || isCoordinatorLoading || isChunkLoading) return

        launchSafe {
            setLoading(true)
            try {
                loadNextPageChunk()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val cleanTitle = currentScreenTitle.removeSuffix(" [Офлайн-кеш]").trim()
                val resolvedCacheKey = currentCacheKey ?: cleanTitle
                if (loadedTracks.isEmpty()) {
                    val cached = withContext(DispatcherIO) {
                        loadPlaylistTracksCache(getMusicStoragePath(), resolvedCacheKey)
                    }
                    if (cached.isNotEmpty()) {
                        replaceTracks(cached)
                        allTrackIds = cached.map { it.id }
                        currentOffset = cached.size
                        canLoadMore = false
                        currentScreenTitle = "$cleanTitle [Офлайн-кеш]"
                        onError(null)
                        return@launchSafe
                    }
                }
                onError(e.message ?: e.toString())
            } finally {
                setLoading(false)
            }
        }
    }

    fun loadAllRemainingPages() {
        if (isLoadingAllPages || !canLoadMore) return

        launchSafe {
            isLoadingAllPages = true
            try {
                while (canLoadMore) {
                    loadNextPage()
                    while (isCoordinatorLoading) {
                        delay(60)
                    }
                    delay(50)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                onError("Ошибка при загрузке треков: ${e.message}")
            } finally {
                isLoadingAllPages = false
            }
        }
    }

    fun loadDownloadedTracksPlaylist(restoreTrackId: String? = null, previewOnly: Boolean = false) {
        if (isCoordinatorLoading) return
        currentScreenTitle = "Загруженная музыка"
        isDownloadedTracksScreen = true
        onSetTracksListVisible(true)
        tracksListOrigin = TracksListOrigin.HOME
        if (!previewOnly) playlistManager.currentOpenUserPlaylist = null
        activeBrowsedFolderSource = null
        activeBrowsedFolderPath = null
        activeQueueSource = null
        activeQueueFolderPath = null
        activeQueueFolderName = "Загруженная музыка"
        if (!previewOnly) recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.DOWNLOADED,
                title = "Загруженная музыка",
                lastTrackId = restoreTrackId
            )
        )
        launchSafe {
            setLoading(true)
            onError(null)
            resetPagination()
            try {
                val tracks = withContext(DispatcherIO) {
                    scanDownloadedTracks(getMusicStoragePath())
                }
                downloadedAlbums.clear()
                downloadedAlbums.addAll(buildDownloadedAlbums(tracks))
                if (tracks.isNotEmpty()) {
                    replaceTracks(tracks)
                    allTrackIds = tracks.map { it.id }
                    canLoadMore = false
                    AppLogger.d("TrackListCoordinator", "Загружено с диска ${tracks.size} треков без сетевых запросов")
                    if (!previewOnly && restoreTrackId != null) {
                        val target = tracks.firstOrNull { it.id == restoreTrackId } ?: tracks.firstOrNull()
                        if (target != null) {
                            playbackManager.setInitialTrack(target)
                        }
                    }
                } else {
                    onError("На диске не найдено аудиофайлов в папке:\n${getMusicStoragePath()}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Ошибка чтения файлов с диска: ${e.message}")
                AppLogger.e("TrackListCoordinator", "Ошибка чтения файлов с диска: ${e.message}")
            } finally {
                setLoading(false)
            }
        }
    }

    /** Открытие скачанного альбома строго по локальным файлам, без сети. */
    fun openDownloadedAlbum(albumTitle: String) {
        launchSafe {
            setLoading(true)
            try {
                val all = withContext(DispatcherIO) { scanDownloadedTracks(getMusicStoragePath()) }
                val tracks = filterDownloadedAlbumTracks(all, albumTitle)
                resetPagination()
                downloadedAlbums.clear()
                isDownloadedTracksScreen = true
                currentScreenTitle = "Альбом: $albumTitle"
                loadedTracks.addAll(tracks)
                allTrackIds = tracks.map { it.id }
                onSetTracksListVisible(true)
                if (tracks.isEmpty()) onError("Скачанные треки альбома не найдены")
            } finally {
                setLoading(false)
            }
        }
    }

    /** Обновляет уже открытое скачанное после записи/удаления без сети и смены экрана. */
    fun refreshDownloadedTracksIfOpen() {
        if (isCoordinatorLoading) return
        val albumTitle = when {
            currentScreenTitle == "Загруженная музыка" -> null
            currentScreenTitle.startsWith("Альбом: ") &&
                activeQueueFolderName == "Загруженная музыка" ->
                currentScreenTitle.removePrefix("Альбом: ")
            else -> return
        }
        launchSafe {
            val all = withContext(DispatcherIO) { scanDownloadedTracks(getMusicStoragePath()) }
            // Пользователь мог уйти на другой экран, пока шло чтение диска.
            if (currentScreenTitle == "Загруженная музыка" && albumTitle != null) return@launchSafe
            if (currentScreenTitle != "Альбом: ${albumTitle.orEmpty()}" && albumTitle != null) return@launchSafe
            if (currentScreenTitle != "Загруженная музыка" && albumTitle == null) return@launchSafe
            val visible = if (albumTitle == null) all else filterDownloadedAlbumTracks(all, albumTitle)
            resetPagination()
            if (albumTitle == null) {
                downloadedAlbums.clear()
                downloadedAlbums.addAll(buildDownloadedAlbums(all))
            }
            loadedTracks.addAll(visible)
            allTrackIds = visible.map { it.id }
            canLoadMore = false
            onError(null)
        }
    }

    fun loadArtistTracks(
        artistId: String,
        artistName: String? = null,
        restoreTrackId: String? = null,
        recordPlaybackSession: Boolean = true
    ) {
        val title = if (!artistName.isNullOrBlank()) "Треки: $artistName" else "Треки исполнителя"
        val cacheKey = "artist_$artistId"
        if (recordPlaybackSession) {
            recordSession(
                LastPlaybackSession(
                    type = LastPlaybackType.ARTIST,
                    artistId = artistId,
                    artistName = artistName,
                    title = title,
                    lastTrackId = restoreTrackId
                )
            )
        }
        startPagination(
            title = title,
            cacheKey = cacheKey,
            restoreTrackId = restoreTrackId,
            updatePlaylistContext = recordPlaybackSession,
        ) {
            withContext(DispatcherIO) {
                repository.getTrackIds(artistId).result
            }
        }
    }

    fun loadPlaylist(
        playlist: PlaylistInfo,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null,
        openScreen: Boolean = true,
        onTracksLoaded: (() -> Unit)? = null,
    ) {
        val title = playlist.title.ifBlank { "Плейлист" }
        val isUserPlaylist = playlistManager.userPlaylists.any { it.kind == playlist.kind }
        val kind = playlist.kind
        val uuid = playlist.playlistUuid
        val cacheKey = when {
            kind != null && kind > 0L && playlist.uid > 0L -> "playlist_${playlist.uid}_${kind}"
            !uuid.isNullOrBlank() -> "playlist_$uuid"
            else -> "playlist_${playlist.title}"
        }
        recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.YANDEX_USER_PLAYLIST,
                uid = playlist.uid,
                kind = playlist.kind,
                title = title,
                uuid = playlist.playlistUuid,
                lastTrackId = restoreTrackId
            )
        )
        if (kind != null && kind > 0L && playlist.uid > 0L) {
            startPagination(
                title = title,
                cacheKey = cacheKey,
                origin = origin,
                userPlaylist = if (isUserPlaylist) playlist else null,
                restoreTrackId = restoreTrackId,
                openScreen = openScreen,
                onTracksLoaded = onTracksLoaded,
                fetchIdsAndTracksBlock = {
                    withContext(DispatcherIO) {
                        repository.getPlaylistWithTracksByUidKind(playlist.uid, kind)
                    }
                }
            )
        } else if (!uuid.isNullOrBlank()) {
            startPagination(
                title = title,
                cacheKey = cacheKey,
                origin = origin,
                userPlaylist = if (isUserPlaylist) playlist else null,
                restoreTrackId = restoreTrackId,
                openScreen = openScreen,
                onTracksLoaded = onTracksLoaded,
                fetchIdsAndTracksBlock = {
                    withContext(DispatcherIO) {
                        try {
                            repository.getPlaylistWithTracksByUuid(uuid)
                        } catch (e: Throwable) {
                            if (e is CancellationException) throw e
                            val fallbackKind = playlist.kind ?: 0L
                            repository.getPlaylistWithTracksByUidKind(playlist.uid, fallbackKind)
                        }
                    }
                }
            )
        } else {
            val fallbackKind = kind ?: 0L
            startPagination(
                title = title,
                cacheKey = cacheKey,
                origin = origin,
                userPlaylist = if (isUserPlaylist) playlist else null,
                restoreTrackId = restoreTrackId,
                openScreen = openScreen,
                onTracksLoaded = onTracksLoaded,
                fetchIdsAndTracksBlock = {
                    withContext(DispatcherIO) {
                        repository.getPlaylistWithTracksByUidKind(playlist.uid, fallbackKind)
                    }
                }
            )
        }
    }

    fun loadAlbumTracks(
        albumId: Long,
        albumTitle: String,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null
    ) {
        val title = if (albumTitle.isNotBlank()) "Альбом: $albumTitle" else "Альбом"
        val cacheKey = "album_$albumId"
        recordSession(LastPlaybackSession(type = LastPlaybackType.ALBUM, albumId = albumId, title = albumTitle, lastTrackId = restoreTrackId))
        startPagination(
            title = title,
            cacheKey = cacheKey,
            restoreTrackId = restoreTrackId,
            origin = origin ?: if (hasActiveSearch()) TracksListOrigin.SEARCH else TracksListOrigin.HOME,
            fetchIdsAndTracksBlock = {
                withContext(DispatcherIO) {
                    repository.getAlbumWithTracks(albumId)
                }
            }
        )
    }

    fun loadChart(
        chartId: String,
        chartTitle: String? = null,
        preloadedChart: ChartCollection? = null,
        origin: TracksListOrigin? = null,
        restoreTrackId: String? = null,
        openScreen: Boolean = true,
        onTracksLoaded: (() -> Unit)? = null,
    ) {
        val resolvedChartId = chartId.ifBlank { "russia" }
        val title = chartTitle?.takeIf { it.isNotBlank() } ?: preloadedChart?.title ?: "Чарт"
        val cacheKey = "chart_$resolvedChartId"
        val initialPositions = preloadedChart?.tracks.orEmpty().mapNotNull { entry ->
            entry.chart?.let { entry.track.id to it }
        }.toMap()
        recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.YANDEX_CHART,
                chartId = resolvedChartId,
                title = title,
                lastTrackId = restoreTrackId
            )
        )
        startPagination(
            title = title,
            cacheKey = cacheKey,
            origin = origin,
            restoreTrackId = restoreTrackId,
            openScreen = openScreen,
            initialChartPositions = initialPositions,
            onTracksLoaded = onTracksLoaded,
            fetchIdsAndTracksBlock = {
                val resolvedChart = withContext(DispatcherIO) {
                    val fresh = if (preloadedChart != null && preloadedChart.tracks.size >= 15 && restoreTrackId == null) {
                        preloadedChart
                    } else {
                        repository.getChart(resolvedChartId) ?: preloadedChart
                    }
                    fresh
                }
                if (resolvedChart != null && resolvedChart.tracks.isNotEmpty()) {
                    val positions = resolvedChart.tracks.mapNotNull { entry ->
                        entry.chart?.let { entry.track.id to it }
                    }.toMap()
                    withContext(Dispatchers.Main.immediate) {
                        chartTrackPositions = positions
                    }
                    val richTracks = resolvedChart.tracks.map { it.track }
                    Pair(richTracks.map { it.id }, richTracks)
                } else {
                    val uuid = resolvedChart?.playlistUuid ?: preloadedChart?.playlistUuid.orEmpty()
                    val uid = resolvedChart?.uid ?: preloadedChart?.uid ?: 0L
                    val kind = resolvedChart?.kind ?: preloadedChart?.kind ?: 0L
                    when {
                        uuid.isNotBlank() -> withContext(DispatcherIO) { repository.getPlaylistWithTracksByUuid(uuid) }
                        uid > 0L && kind > 0L -> withContext(DispatcherIO) { repository.getPlaylistWithTracksByUidKind(uid, kind) }
                        else -> throw IllegalStateException("Чарт '$title' временно недоступен")
                    }
                }
            }
        )
    }

    fun loadPlaylistTracks(
        uid: Long,
        kind: Long,
        playlistTitle: String? = null,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null
    ) {
        val title = if (!playlistTitle.isNullOrBlank()) playlistTitle else "Треки плейлиста"
        val cacheKey = "playlist_${uid}_${kind}"
        recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.YANDEX_USER_PLAYLIST,
                uid = uid,
                kind = kind,
                title = title,
                lastTrackId = restoreTrackId
            )
        )
        startPagination(
            title = title,
            cacheKey = cacheKey,
            origin = origin,
            restoreTrackId = restoreTrackId,
            fetchIdsAndTracksBlock = {
                withContext(DispatcherIO) {
                    repository.getPlaylistWithTracksByUidKind(uid, kind)
                }
            }
        )
    }

    fun loadPlaylistByUuid(
        uuid: String,
        playlistTitle: String? = null,
        restoreTrackId: String? = null,
        origin: TracksListOrigin? = null
    ) {
        val title = playlistTitle ?: "Плейлист"
        val cacheKey = "playlist_$uuid"
        recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.YANDEX_UUID,
                uuid = uuid,
                title = title,
                lastTrackId = restoreTrackId
            )
        )
        startPagination(
            title = title,
            cacheKey = cacheKey,
            origin = origin,
            restoreTrackId = restoreTrackId,
            fetchIdsAndTracksBlock = {
                withContext(DispatcherIO) {
                    repository.getPlaylistWithTracksByUuid(uuid)
                }
            }
        )
    }

    fun loadLikesPlaylist(restoreTrackId: String? = null) {
        recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.YANDEX_LIKES,
                title = "Мне нравится",
                lastTrackId = restoreTrackId
            )
        )
        startPagination(
            title = "Мне нравится",
            cacheKey = "likes",
            restoreTrackId = restoreTrackId,
            fetchIdsAndTracksBlock = {
                withContext(DispatcherIO) {
                    val uuid = repository.getLikesPlaylistUuid()
                    repository.getPlaylistWithTracksByUuid(uuid)
                }
            }
        )
    }

    fun loadHistory(restoreTrackId: String? = null) {
        recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.YANDEX_HISTORY,
                title = "История прослушиваний",
                lastTrackId = restoreTrackId
            )
        )
        startPagination(
            title = "История прослушиваний",
            cacheKey = "history",
            restoreTrackId = restoreTrackId,
            fetchIdsAndTracksBlock = {
                val localTracks = getLocalHistoryTracks()
                val yandexIds = if (getAccessToken().isNotBlank()) {
                    try {
                        withContext(DispatcherIO) {
                            repository.getHistoryTrackIds()
                        }
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                val localIdSet = localTracks.mapTo(HashSet(localTracks.size * 2)) { it.id.publicationKey() }
                val extraYandexIds = yandexIds.filter { localIdSet.add(it.publicationKey()) }
                val mergedIds = localTracks.map { it.id } + extraYandexIds
                val initialYandexCount = (pageSize - localTracks.size).coerceAtLeast(0)
                val initialYandexTracks = if (initialYandexCount > 0 && extraYandexIds.isNotEmpty()) {
                    try {
                        withContext(DispatcherIO) {
                            repository.getTracksDetails(extraYandexIds.take(initialYandexCount)).result
                        }
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                mergedIds to (localTracks + initialYandexTracks)
            }
        )
    }

    fun openLocalPlaylist(
        playlist: LocalPlaylist,
        restoreTrackId: String? = null,
        autoPlayFirst: Boolean = false,
        previewOnly: Boolean = false
    ) {
        if (isCoordinatorLoading) return
        if (!previewOnly) {
            recordSession(
                LastPlaybackSession(
                    type = LastPlaybackType.LOCAL_PLAYLIST,
                    id = playlist.id,
                    title = playlist.title,
                    lastTrackId = restoreTrackId
                )
            )
        }
        currentScreenTitle = playlist.title
        isDownloadedTracksScreen = true
        onSetTracksListVisible(true)
        tracksListOrigin = TracksListOrigin.HOME
        if (!previewOnly) playlistManager.currentOpenUserPlaylist = null
        activeBrowsedFolderSource = null
        activeBrowsedFolderPath = null
        activeQueueSource = null
        activeQueueFolderPath = null
        activeQueueFolderName = playlist.title
        launchSafe {
            setLoading(true)
            onError(null)
            resetPagination()
            try {
                val tracks = withContext(DispatcherIO) {
                    getTracksFromLocalPaths(playlist.trackPaths)
                }
                if (tracks.isNotEmpty()) {
                    replaceTracks(tracks)
                    allTrackIds = tracks.map { it.id }
                    canLoadMore = false
                    AppLogger.d("TrackListCoordinator", "Открыт локальный плейлист '${playlist.title}' (${tracks.size} треков)")
                    if (tracks.size < playlist.trackPaths.size) {
                        AppLogger.d("TrackListCoordinator", "Найдено ${tracks.size} из ${playlist.trackPaths.size} треков плейлиста '${playlist.title}'")
                    }
                    if (!previewOnly && autoPlayFirst) {
                        val target = restoreTrackId?.let { rid ->
                            tracks.firstOrNull { it.id == rid || it.realId == rid }
                        } ?: tracks.first()
                        onPlayTrack(
                            target.id,
                            target.title,
                            target.artists.firstOrNull()?.name ?: "",
                            null,
                            true,
                            false,
                            TrackPlaySource.PLAY
                        )
                    } else if (!previewOnly && restoreTrackId != null) {
                        val target = tracks.firstOrNull { it.id == restoreTrackId || it.realId == restoreTrackId } ?: tracks.firstOrNull()
                        if (target != null) {
                            playbackManager.setInitialTrack(target)
                        }
                    } else if (!previewOnly) {
                        val first = tracks.firstOrNull()
                        if (first != null) {
                            playbackManager.setInitialTrack(first)
                        }
                    }
                } else {
                    loadedTracks.clear()
                    allTrackIds = emptyList()
                    if (playlist.trackPaths.isEmpty()) {
                        onError("Плейлист '${playlist.title}' пуст.")
                    } else {
                        onError("В плейлисте '${playlist.title}' ${playlist.trackPaths.size} трек(ов), но файлы еще не скачаны на это устройство. Откройте YamSync («Синхронизация») для быстрой загрузки файлов.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Ошибка чтения плейлиста: ${e.message}")
            } finally {
                setLoading(false)
            }
        }
    }

    fun openCustomSource(source: CustomMediaSource, restoreTrackId: String? = null, previewOnly: Boolean = false) {
        if (isCoordinatorLoading) return
        if (!previewOnly) recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.CUSTOM_SOURCE,
                sourceId = source.id,
                path = source.path,
                title = source.name,
                lastTrackId = restoreTrackId
            )
        )
        currentScreenTitle = source.name
        isDownloadedTracksScreen = true
        onSetTracksListVisible(true)
        tracksListOrigin = TracksListOrigin.HOME
        if (!previewOnly) playlistManager.currentOpenUserPlaylist = null
        val isDir = source.type == LocalSourceType.FOLDER
        activeBrowsedFolderSource = null
        activeBrowsedFolderPath = null
        activeQueueSource = if (isDir) source else null
        activeQueueFolderPath = if (isDir) source.path else null
        activeQueueFolderName = source.name
        launchSafe {
            setLoading(true)
            onError(null)
            resetPagination()
            try {
                val tracks = withContext(DispatcherIO) {
                    localMediaManager.getTracksForSource(source)
                }
                if (tracks.isNotEmpty()) {
                    replaceTracks(tracks)
                    allTrackIds = tracks.map { it.id }
                    canLoadMore = false
                    AppLogger.d("TrackListCoordinator", "Открыт пользовательский источник '${source.name}' (${tracks.size} треков)")
                    if (!previewOnly && restoreTrackId != null) {
                        val target = tracks.firstOrNull { it.id == restoreTrackId || it.realId == restoreTrackId } ?: tracks.firstOrNull()
                        if (target != null) {
                            playbackManager.setInitialTrack(target)
                        }
                    }
                } else {
                    onError("В источнике '${source.name}' нет доступных аудиофайлов.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Ошибка чтения источника: ${e.message}")
            } finally {
                setLoading(false)
            }
        }
    }

    fun browseFolder(folderPath: String, rootPath: String? = null): FolderListing {
        return localMediaManager.browseFolder(folderPath, rootPath)
    }

    fun playFolder(
        folderPath: String,
        folderName: String,
        source: CustomMediaSource? = null,
        isRecursive: Boolean = true
    ) {
        if (isCoordinatorLoading) return
        recordSession(
            LastPlaybackSession(
                type = LastPlaybackType.CUSTOM_FOLDER,
                sourceId = source?.id,
                path = folderPath,
                title = folderName,
                isRecursive = isRecursive
            )
        )
        activeBrowsedFolderSource = source
        activeBrowsedFolderPath = folderPath
        tracksListOrigin = if (source != null) TracksListOrigin.FOLDER_BROWSER else TracksListOrigin.HOME
        activeQueueSource = source
        activeQueueFolderPath = folderPath
        activeQueueFolderName = folderName
        currentScreenTitle = folderName
        isDownloadedTracksScreen = true
        onSetTracksListVisible(true)
        playlistManager.currentOpenUserPlaylist = null
        launchSafe {
            setLoading(true)
            onError(null)
            resetPagination()
            try {
                val tracks = withContext(DispatcherIO) {
                    if (isRecursive) {
                        scanDownloadedTracks(folderPath)
                    } else {
                        localMediaManager.browseFolder(folderPath).tracks
                    }
                }
                if (tracks.isNotEmpty()) {
                    replaceTracks(tracks)
                    allTrackIds = tracks.map { it.id }
                    canLoadMore = false
                    AppLogger.i("TrackListCoordinator", "Запущена папка '$folderName' (рекурсивно: $isRecursive, ${tracks.size} треков)")
                    val first = tracks.first()
                    onPlayTrack(
                        first.id,
                        first.title,
                        first.artists.firstOrNull()?.name ?: "Unknown Artist",
                        first.albums.firstOrNull()?.id,
                        true,
                        false,
                        TrackPlaySource.PLAY
                    )
                } else {
                    onError("В папке '$folderName' нет аудиофайлов.")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                onError("Ошибка чтения папки: ${e.message}")
            } finally {
                setLoading(false)
            }
        }
    }

    fun openFolderPlaylist(
        folderPath: String,
        folderName: String,
        source: CustomMediaSource? = null,
        restoreTrackId: String? = null,
        isRecursive: Boolean = true,
        previewOnly: Boolean = false,
        origin: TracksListOrigin = if (source != null) TracksListOrigin.FOLDER_BROWSER else TracksListOrigin.HOME
    ) {
        if (isCoordinatorLoading) return
        if (!previewOnly) {
            recordSession(
                LastPlaybackSession(
                    type = LastPlaybackType.CUSTOM_FOLDER,
                    sourceId = source?.id,
                    path = folderPath,
                    title = folderName,
                    isRecursive = isRecursive,
                    lastTrackId = restoreTrackId
                )
            )
        }
        activeBrowsedFolderSource = source
        activeBrowsedFolderPath = folderPath
        tracksListOrigin = origin
        activeQueueSource = source
        activeQueueFolderPath = folderPath
        activeQueueFolderName = folderName
        currentScreenTitle = folderName
        isDownloadedTracksScreen = true
        onSetTracksListVisible(true)
        if (!previewOnly) playlistManager.currentOpenUserPlaylist = null
        launchSafe {
            setLoading(true)
            onError(null)
            resetPagination()
            try {
                val tracks = withContext(DispatcherIO) {
                    if (isRecursive) {
                        scanDownloadedTracks(folderPath)
                    } else {
                        localMediaManager.browseFolder(folderPath).tracks
                    }
                }
                if (tracks.isNotEmpty()) {
                    replaceTracks(tracks)
                    allTrackIds = tracks.map { it.id }
                    canLoadMore = false
                    AppLogger.d("TrackListCoordinator", "Восстановлена папка '$folderName' (рекурсивно: $isRecursive, ${tracks.size} треков)")
                    if (!previewOnly && restoreTrackId != null) {
                        val target = tracks.firstOrNull { it.id == restoreTrackId || it.realId == restoreTrackId } ?: tracks.firstOrNull()
                        if (target != null) {
                            playbackManager.setInitialTrack(target)
                        }
                    }
                } else {
                    onError("В папке '$folderName' нет аудиофайлов.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Ошибка чтения папки: ${e.message}")
            } finally {
                setLoading(false)
            }
        }
    }

    fun playSingleLocalTrack(
        track: FullTrackInfo,
        folderTracks: List<FullTrackInfo> = listOf(track),
        folderName: String? = null,
        folderPath: String? = null,
        source: CustomMediaSource? = null
    ) {
        val title = folderName?.takeIf { it.isNotBlank() } ?: track.title
        if (!folderPath.isNullOrBlank()) {
            recordSession(
                LastPlaybackSession(
                    type = LastPlaybackType.CUSTOM_FOLDER,
                    sourceId = source?.id,
                    path = folderPath,
                    title = title,
                    isRecursive = false,
                    lastTrackId = track.id,
                    lastTrackTitle = track.title,
                    lastArtistName = track.artists.firstOrNull()?.name,
                    lastCoverUri = track.coverUri
                )
            )
        } else if (source != null) {
            recordSession(
                LastPlaybackSession(
                    type = LastPlaybackType.CUSTOM_SOURCE,
                    sourceId = source.id,
                    path = source.path,
                    title = source.name,
                    isRecursive = false,
                    lastTrackId = track.id,
                    lastTrackTitle = track.title,
                    lastArtistName = track.artists.firstOrNull()?.name,
                    lastCoverUri = track.coverUri
                )
            )
        }
        currentScreenTitle = title
        activeBrowsedFolderSource = source
        activeBrowsedFolderPath = folderPath
        tracksListOrigin = if (source != null) TracksListOrigin.FOLDER_BROWSER else TracksListOrigin.HOME
        activeQueueSource = source
        activeQueueFolderPath = folderPath
        activeQueueFolderName = title
        isDownloadedTracksScreen = true
        onSetTracksListVisible(true)
        playlistManager.currentOpenUserPlaylist = null
        resetPagination()
        val queue = if (folderTracks.contains(track)) folderTracks else (listOf(track) + folderTracks)
        replaceTracks(queue)
        allTrackIds = queue.map { it.id }
        canLoadMore = false
        onPlayTrack(
            track.id,
            track.title,
            track.artists.firstOrNull()?.name ?: "Unknown Artist",
            track.albums.firstOrNull()?.id,
            true,
            false,
            TrackPlaySource.PLAY
        )
    }

    fun playTrackByExternalId(trackId: String) {
        launchSafe {
            try {
                val response = withContext(DispatcherIO) {
                    repository.getTracksDetails(listOf(trackId))
                }
                val trackInfo = response.result.firstOrNull()
                if (trackInfo != null) {
                    if (loadedTracks.none { it.id == trackInfo.id }) {
                        loadedTracks.add(0, trackInfo)
                    }
                    if (!allTrackIds.contains(trackInfo.id)) {
                        allTrackIds = listOf(trackInfo.id) + allTrackIds
                    }
                    val artistName = trackInfo.artists.firstOrNull()?.name ?: "Unknown Artist"
                    val albumId = trackInfo.albums.firstOrNull()?.id
                    onPlayTrack(
                        trackInfo.id,
                        trackInfo.title,
                        artistName,
                        albumId,
                        true,
                        false,
                        TrackPlaySource.PLAY
                    )
                } else {
                    onError("Трек не найден: $trackId")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                onError("Не удалось загрузить трек: ${e.message}")
            }
        }
    }

    fun restorePlaylistSession(session: LastPlaybackSession, wasTracksListVisible: Boolean = true) {
        if (deezerRestoreHandler?.invoke(session, wasTracksListVisible) == true) return
        when (session.type) {
            LastPlaybackType.DOWNLOADED -> {
                loadDownloadedTracksPlaylist(restoreTrackId = session.lastTrackId)
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.LOCAL_PLAYLIST -> {
                launchSafe {
                    if (playlistManager.localPlaylists.isEmpty()) {
                        val list = withContext(DispatcherIO) {
                            io.github.audiz.loadLocalPlaylists(getMusicStoragePath())
                        }
                        if (list.isNotEmpty()) {
                            playlistManager.localPlaylists.clear()
                            playlistManager.localPlaylists.addAll(list)
                        }
                    }
                    val playlist = playlistManager.localPlaylists.firstOrNull {
                        it.id == session.id || it.title.equals(session.title, ignoreCase = true)
                    }
                    if (playlist != null) {
                        openLocalPlaylist(playlist, restoreTrackId = session.lastTrackId)
                    } else {
                        loadDownloadedTracksPlaylist(restoreTrackId = session.lastTrackId)
                    }
                    if (!wasTracksListVisible) onSetTracksListVisible(false)
                }
            }
            LastPlaybackType.CUSTOM_SOURCE -> {
                val path = session.path
                val source = localMediaManager.customSources.firstOrNull { it.id == session.sourceId || it.path == path }
                if (source != null) {
                    openCustomSource(source, restoreTrackId = session.lastTrackId)
                } else if (!path.isNullOrBlank()) {
                    openFolderPlaylist(
                        folderPath = path,
                        folderName = session.title ?: "Папка",
                        restoreTrackId = session.lastTrackId,
                        isRecursive = session.isRecursive
                    )
                } else {
                    loadDownloadedTracksPlaylist(restoreTrackId = session.lastTrackId)
                }
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.CUSTOM_FOLDER -> {
                val path = session.path
                if (!path.isNullOrBlank()) {
                    val source = localMediaManager.customSources.firstOrNull { it.id == session.sourceId || it.path == path }
                    openFolderPlaylist(
                        folderPath = path,
                        folderName = session.title ?: "Папка",
                        source = source,
                        restoreTrackId = session.lastTrackId,
                        isRecursive = session.isRecursive
                    )
                } else {
                    loadDownloadedTracksPlaylist(restoreTrackId = session.lastTrackId)
                }
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.YANDEX_USER_PLAYLIST -> {
                val kind = session.kind
                val uid = session.uid
                val uuid = session.uuid
                val title = session.title ?: "Плейлист"
                if (kind != null && kind > 0L && uid != null && uid > 0L) {
                    loadPlaylistTracks(uid, kind, title, restoreTrackId = session.lastTrackId)
                } else if (!uuid.isNullOrBlank()) {
                    loadPlaylistByUuid(uuid, title, restoreTrackId = session.lastTrackId)
                } else {
                    loadDownloadedTracksPlaylist(restoreTrackId = session.lastTrackId)
                }
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.YANDEX_UUID -> {
                val uuid = session.uuid
                if (!uuid.isNullOrBlank()) {
                    loadPlaylistByUuid(uuid, session.title, restoreTrackId = session.lastTrackId)
                } else {
                    loadDownloadedTracksPlaylist(restoreTrackId = session.lastTrackId)
                }
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.YANDEX_CHART -> {
                val chartId = session.chartId ?: "russia"
                loadChart(chartId, chartTitle = session.title, restoreTrackId = session.lastTrackId)
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.YANDEX_LIKES -> {
                loadLikesPlaylist(restoreTrackId = session.lastTrackId)
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.YANDEX_HISTORY -> {
                loadHistory(restoreTrackId = session.lastTrackId)
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.ARTIST -> {
                val artistId = session.artistId
                if (!artistId.isNullOrBlank()) {
                    loadArtistTracks(artistId, session.artistName, restoreTrackId = session.lastTrackId)
                } else {
                    loadDownloadedTracksPlaylist(restoreTrackId = session.lastTrackId)
                }
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.ALBUM -> {
                session.albumId?.let { loadAlbumTracks(it, session.title.orEmpty(), session.lastTrackId) }
                if (!wasTracksListVisible) onSetTracksListVisible(false)
            }
            LastPlaybackType.WAVE -> {
                // Волна обрабатывается WaveManager
            }
        }
    }

    fun openQueueView(
        origin: TracksListOrigin = TracksListOrigin.HOME,
        isWaveMode: Boolean = false,
        waveTracks: List<FullTrackInfo> = emptyList(),
        waveTitle: String? = null
    ) {
        if (isWaveMode && waveTracks.isNotEmpty()) {
            // Очередь Волны отображается напрямую из waveTracks через displayedTracks;
            // не копируем её в loadedTracks, чтобы при выходе из Волны не остался статичный клон.
            loadedTracks.clear()
            chartTrackPositions = emptyMap()
            currentScreenTitle = if (!waveTitle.isNullOrBlank()) {
                waveTitle
            } else {
                "Очередь Моей Волны"
            }
            activeBrowsedFolderSource = null
            activeBrowsedFolderPath = null
            playlistManager.currentOpenUserPlaylist = null
            tracksListOrigin = origin
            onSetTracksListVisible(true)
        } else if (loadedTracks.isNotEmpty()) {
            if (activeQueueFolderName != null && (currentScreenTitle.isBlank() || currentScreenTitle == "Загружено треков")) {
                currentScreenTitle = activeQueueFolderName ?: "Очередь воспроизведения"
            }
            tracksListOrigin = origin
            onSetTracksListVisible(true)
        }
    }

    fun toggleQueueView(
        isWaveMode: Boolean = false,
        waveTracks: List<FullTrackInfo> = emptyList(),
        waveTitle: String? = null,
        isTracksListVisible: Boolean,
        setTracksListVisible: (Boolean) -> Unit
    ) {
        if (isTracksListVisible) {
            setTracksListVisible(false)
            tracksListOrigin = TracksListOrigin.HOME
        } else if (isWaveMode && waveTracks.isNotEmpty()) {
            openQueueView(TracksListOrigin.HOME, isWaveMode = true, waveTracks = waveTracks, waveTitle = waveTitle)
        } else if (loadedTracks.isNotEmpty()) {
            if (activeQueueFolderName != null && (currentScreenTitle.isBlank() || currentScreenTitle == "Загружено треков")) {
                currentScreenTitle = activeQueueFolderName ?: "Очередь воспроизведения"
            }
            tracksListOrigin = TracksListOrigin.HOME
            setTracksListVisible(true)
        }
    }
}
