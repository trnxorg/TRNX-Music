package io.github.audiz.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.DeepLinkHandler
import io.github.audiz.DispatcherIO
import io.github.audiz.fckcensor.YtmDiscovery
import io.github.audiz.player.LocalTrackResolver
import io.github.audiz.api.MusicRepository
import io.github.audiz.local.LocalMediaManager
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.LocalSourceType
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.SearchResults
import io.github.audiz.models.TypedResult
import io.github.audiz.models.toTrackInfo
import io.github.audiz.scanDownloadedTracks
import io.github.audiz.synchronized
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal class SearchCoordinator(
    registerCatalogTracks: (List<FullTrackInfo>) -> Unit,
    private val repository: MusicRepository,
    private val localMediaManager: LocalMediaManager,
    private val launchSafe: (suspend CoroutineScope.() -> Unit) -> Job,
    private val getMusicStoragePath: () -> String,
    private val getAccessToken: () -> String,
    private val getLocalPlaylistsSnapshot: () -> List<LocalPlaylist>,
    private val getUserPlaylistsSnapshot: () -> List<PlaylistInfo>,
    private val getUserPlaylistTrackIdsSnapshot: () -> Map<Long, Set<String>>,
    private val onPlayExternalTrackId: (String) -> Unit,
    private val onError: (String?) -> Unit,
    private val onSearchCleared: () -> Unit,
) {
    private val catalogs = CatalogSearch(repository, registerCatalogTracks)
    var spotifyQuery by mutableStateOf<String?>(null)
        private set
    var searchQuery by mutableStateOf("")
    var activeSearchQuery by mutableStateOf<String?>(null)
        private set
    var searchResult by mutableStateOf<SearchResults?>(null)
        private set

    private var searchJob: Job? = null
    private var cachedLocalTracks: List<FullTrackInfo> = emptyList()
    private var cachedLocalTracksKey: String = ""
    private var cachedLocalTracksVersion: Long = -1L
    private val localTracksLock = Any()

    fun getCachedLocalTracks(): List<FullTrackInfo> {
        val storagePath = getMusicStoragePath().trim()
        val sourcesSnapshot = localMediaManager.customSources.toList()
        val currentVersion = LocalTrackResolver.globalCacheVersion
        val currentKey = buildString {
            append(storagePath).append(";")
            for (src in sourcesSnapshot) {
                append(src.id).append(":").append(src.path).append(";")
            }
        }

        synchronized(localTracksLock) {
            if (cachedLocalTracksVersion == currentVersion && cachedLocalTracksKey == currentKey && cachedLocalTracks.isNotEmpty()) {
                return cachedLocalTracks
            }

            val allTracks = mutableListOf<FullTrackInfo>()
            val scannedFolders = mutableSetOf<String>()

            for (src in sourcesSnapshot) {
                try {
                    when (src.type) {
                        LocalSourceType.FOLDER -> {
                            val cleanPath = src.path.trim().replace('\\', '/')
                            if (cleanPath.isNotBlank() && scannedFolders.add(cleanPath)) {
                                allTracks.addAll(scanDownloadedTracks(cleanPath))
                            }
                        }
                        LocalSourceType.SINGLE_FILE,
                        LocalSourceType.PLAYLIST_FILE -> {
                            allTracks.addAll(localMediaManager.getTracksForSource(src))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.e("SearchCoordinator", "Ошибка сканирования источника '${src.name}': ${e.message}")
                }
            }

            val cleanStorage = storagePath.replace('\\', '/')
            if (cleanStorage.isNotBlank()) {
                val alreadyCovered = scannedFolders.any { folder ->
                    cleanStorage == folder || cleanStorage.startsWith(folder.trimEnd('/') + "/")
                }
                if (!alreadyCovered && scannedFolders.add(cleanStorage)) {
                    try {
                        allTracks.addAll(scanDownloadedTracks(cleanStorage))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.e("SearchCoordinator", "Ошибка сканирования storagePath: ${e.message}")
                    }
                }
            }

            val deduplicated = allTracks.distinctBy { it.realId ?: it.id }
            cachedLocalTracks = deduplicated
            cachedLocalTracksKey = currentKey
            cachedLocalTracksVersion = currentVersion
            return deduplicated
        }
    }

    fun getSearchSuggestions(query: String): Flow<List<SearchSuggestion>> {
        val localPlaylistsSnapshot = getLocalPlaylistsSnapshot()
        val userPlaylistsSnapshot = getUserPlaylistsSnapshot()
        val userPlaylistTrackIdsSnapshot = getUserPlaylistTrackIdsSnapshot()
        val accessToken = getAccessToken()
        return flow {
            val text = query.trim()
            if (text.isEmpty() || DeepLinkHandler.extractTrackId(text) != null) return@flow

            val playlistIndex = PlaylistTrackIndex(
                localPlaylists = localPlaylistsSnapshot,
                userPlaylists = userPlaylistsSnapshot,
                userPlaylistsTrackIds = userPlaylistTrackIdsSnapshot,
            )

            val localSuggestions = buildSearchSuggestions(text, emptyList(), getCachedLocalTracks(), playlistIndex)
            emit(localSuggestions)

            if (accessToken.isNotBlank()) {
                val onlineResults = try {
                    repository.searchSuggestions(text).items
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@flow
                }
                if (onlineResults.isNotEmpty()) {
                    val matchedLocalTracks = localSuggestions.mapNotNull { it.localTrack }
                    emit(buildSearchSuggestions(text, onlineResults, matchedLocalTracks, playlistIndex))
                }
            }
        }.flowOn(DispatcherIO)
    }

    fun resetResults() {
        cancelSearch()
        searchResult = null
    }

    internal fun youtubeReleases() {
        resetResults()
        onError(null)
        val title = "Новинки YouTube Music"
        activeSearchQuery = title
        searchJob = launchSafe {
            try {
                val albums = withContext(DispatcherIO) { YtmDiscovery.releases() }
                if (!isActive) return@launchSafe
                val rows = albums.map { TypedResult("album", album = it.albumInfo()) }
                if (rows.isEmpty()) onError("Не удалось получить новинки YouTube Music")
                else searchResult = SearchResults(title, rows)
            } finally {
                if (isActive) activeSearchQuery = null
            }
        }
    }

    fun performSearch(target: SearchTarget) {
        val query = searchQuery.trim()
        if (target.source == SearchSource.SPOTIFY) {
            resetResults()
            onError(null)
            spotifyQuery = query.takeIf { it.isNotBlank() }
            return
        }
        if (query.isBlank() || query == activeSearchQuery) return

        cancelSearch()
        val linkTrackId = target.trackLink(query)
        if (linkTrackId != null) {
            onPlayExternalTrackId(linkTrackId)
            return
        }

        searchResult = null
        onError(null)
        activeSearchQuery = query
        searchJob = launchSafe {
            try {
                if (target.source != SearchSource.LOCAL && target.tab != "all") {
                    val rows = catalogs.search(target, query)
                    if (isActive) searchResult = SearchResults(query, rows)
                    return@launchSafe
                }
                val localResults = withContext(DispatcherIO) {
                    findMatchingLocalTracks(query).map { TypedResult("track", track = it.toTrackInfo()) }
                }
                if (!isActive) return@launchSafe
                if (target.source == SearchSource.LOCAL) {
                    searchResult = SearchResults(query, localResults)
                    return@launchSafe
                }
                if (localResults.isNotEmpty()) {
                    searchResult = SearchResults(query = query, items = localResults)
                }

                val online = withContext(DispatcherIO) {
                    if (getAccessToken().isBlank()) repository.searchFull(query, "all", pageSize = 20)
                    else repository.searchInstant(query).items
                }
                if (!isActive) return@launchSafe
                val localIds = localResults.mapNotNull { it.track?.id?.removePrefix("local:") }.toSet()
                searchResult = SearchResults(query, localResults + online.filterNot { it.track?.id in localIds })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launchSafe
                if (searchResult == null) searchResult = SearchResults(query)
                onError(e.message ?: "Не удалось выполнить поиск")
                AppLogger.e("SearchCoordinator", "Ошибка поиска: ${e.message}")
            } finally {
                if (isActive) activeSearchQuery = null
            }
        }
    }

    fun cancelSearch() {
        spotifyQuery = null
        activeSearchQuery = null
        searchJob?.cancel()
        searchJob = null
    }

    fun clearSearch() {
        cancelSearch()
        searchQuery = ""
        searchResult = null
        onError(null)
        onSearchCleared()
    }

    private fun findMatchingLocalTracks(query: String): List<FullTrackInfo> {
        val text = query.trim()
        if (text.isBlank()) return emptyList()
        val queryWords = text.lowercase().split(" ", "-", "_").filter { it.isNotBlank() }
        return getCachedLocalTracks().filter { t ->
            val title = t.title.lowercase()
            val artists = t.artists.joinToString(" ") { it.name }.lowercase()
            val albums = t.albums.joinToString(" ") { it.title }.lowercase()
            val fileName = (t.realId?.substringAfterLast('/') ?: "").lowercase()

            title.contains(text, ignoreCase = true) ||
                artists.contains(text, ignoreCase = true) ||
                albums.contains(text, ignoreCase = true) ||
                fileName.contains(text, ignoreCase = true) ||
                (queryWords.size > 1 && queryWords.all { w ->
                    title.contains(w) || artists.contains(w) || fileName.contains(w) || albums.contains(w)
                })
        }
    }
}
