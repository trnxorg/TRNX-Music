package io.github.audiz.search

import io.github.audiz.DispatcherIO
import io.github.audiz.YtmLikesStore
import io.github.audiz.api.MusicRepository
import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmDiscovery
import io.github.audiz.models.AlbumInfo
import io.github.audiz.models.ArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.TypedResult
import io.github.audiz.models.toTrackInfo
import io.github.audiz.soundcloud.SoundCloud
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun YtmCatalog.YtmAlbum.albumInfo(): AlbumInfo {
    val details = musicAlbumDetails(artistName)
    return AlbumInfo(id = YtmLikesStore.registerMarker(browseId), title = title, trackCount = 0,
        year = details.year, artistName = details.artist, coverUri = coverUrl)
}

internal class CatalogSearch(
    private val repository: MusicRepository,
    private val registerCatalogTracks: (List<FullTrackInfo>) -> Unit,
) {
    suspend fun search(target: SearchTarget, query: String): List<TypedResult> {
        if (target.source == SearchSource.SOUNDCLOUD) {
            val result = SoundCloud.backend.search(query)
            SoundCloud.remember(result.songs)
            val full = result.songs.map { it.track }
            registerCatalogTracks(full)
            return result.artists.map { TypedResult("artist", artist = it) } +
                result.albums.map { TypedResult("album", album = it) } +
                full.map { TypedResult("track", track = it.toTrackInfo()) }
        }
        if (target.source == SearchSource.YOUTUBE_VIDEO) {
            val engine = io.github.audiz.fckcensor.YoutubeEngines.installed
            suspend fun builtIn() = withContext(DispatcherIO) {
                io.github.audiz.fckcensor.YtmCatalog.searchTracks(query, officialOnly = false)
            }
            val rows = if (engine == null) builtIn() else if (query.trim().startsWith("http://") ||
                query.trim().startsWith("https://")) {
                engine.search(query)
            } else {
                io.github.audiz.fckcensor.YoutubeRecovery.attempt("Поиск", { engine.search(query) }) { builtIn() }
            }
            val tracks = rows.map { it.toFullTrackInfo().copy(id = "yt:${it.videoId}") }
            registerCatalogTracks(tracks)
            return tracks.map { TypedResult("track", track = it.toTrackInfo()) }
        }
        if (!target.source.hasMusicGroups) {
            return withContext(DispatcherIO) { repository.searchFull(query, target.filter.key) }
        }
        val music = target.source == SearchSource.YOUTUBE_MUSIC
        return coroutineScope {
            // A slow or unavailable category must not discard successful results from the others.
            fun <T> section(load: suspend () -> List<T>) = async(DispatcherIO) {
                try {
                    withTimeoutOrNull(12_000) { load() }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val artists = section {
                if (music) YtmCatalog.searchArtists(query).map {
                    ArtistInfo(id = "${YtmCatalog.TRACK_ID_PREFIX}${it.browseId}", name = it.name, coverUri = it.pictureUrl)
                } else DeezerClient.searchArtists(query).map {
                    ArtistInfo(id = "dz:${it.id}", name = it.name, coverUri = it.pictureUrl)
                }
            }
            val albums = section {
                if (music) YtmCatalog.searchAlbums(query).map { it.albumInfo() } else DeezerClient.searchAlbums(query).map { album ->
                    AlbumInfo(
                        id = -album.id, title = album.title, trackCount = album.nbTracks,
                        year = album.releaseDate?.take(4)?.toIntOrNull(), artistName = album.artistName,
                        coverUri = album.coverUrl,
                    )
                }
            }
            val tracks = section {
                if (music) YtmCatalog.searchTracks(query).map { it.toFullTrackInfo() }
                else DeezerClient.searchTracks(query).map { it.toFullTrackInfo() }
            }
            val playlists = section {
                if (music) YtmDiscovery.playlists(query).map {
                    PlaylistInfo(uid = 0, title = it.title, description = it.artistName, trackCount = 0,
                        playlistUuid = "yt:browse:${it.browseId}", coverUri = it.coverUrl)
                } else emptyList()
            }
            val fullTracks = tracks.await()
            registerCatalogTracks(fullTracks)
            artists.await().map { TypedResult("artist", artist = it) } +
                albums.await().map { TypedResult("album", album = it) } +
                playlists.await().map { TypedResult("playlist", playlist = it) } +
                fullTracks.map { TypedResult("track", track = it.toTrackInfo()) }
        }
    }
}

internal fun DeezerClient.DeezerTrack.toFullTrackInfo(fallbackCover: String? = null): FullTrackInfo =
    FullTrackInfo(
        id = "dz:$id",
        title = title,
        durationMs = durationSec * 1000,
        artists = listOf(FullArtistInfo(id = 0, name = artistName)),
        // Без этого под треком вместо названия альбома отображался прочерк «—»
        albums = albumTitle?.takeIf { it.isNotBlank() }
            ?.let { listOf(FullAlbumInfo(id = 0, title = it)) }
            ?: emptyList(),
        coverUri = coverUrl ?: fallbackCover,
    )

internal fun YtmCatalog.YtmTrack.toFullTrackInfo(): FullTrackInfo =
    FullTrackInfo(
        id = "${YtmCatalog.TRACK_ID_PREFIX}$videoId",
        title = title,
        durationMs = durationSec * 1000,
        artists = listOf(FullArtistInfo(id = 0, name = artistName)),
        albums = albumTitle?.takeIf { it.isNotBlank() }
            ?.let { listOf(FullAlbumInfo(id = 0, title = it)) }
            ?: emptyList(),
        coverUri = coverUrl,
    )
