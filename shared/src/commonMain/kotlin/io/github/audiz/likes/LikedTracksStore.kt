package io.github.audiz.likes

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import io.github.audiz.DeezerLikesStore
import io.github.audiz.TrackLikeSource
import io.github.audiz.YtmLikesStore
import io.github.audiz.combineFavorites
import io.github.audiz.favoriteId
import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.isTrackFavorite
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.search.spotifyLikes
import io.github.audiz.soundcloud.CloudLikes
import io.github.audiz.trackLikeSource

/** Keep service IDs authoritative. Metadata matches are for recommendations only. */
internal class LikedTracksStore(
    private val yandexLiked: (String) -> Boolean,
    private val toggleYandex: (String, Long?) -> Unit,
) {
    fun isLiked(track: FullTrackInfo) = isTrackFavorite(track.favoriteId(), yandexLiked)

    fun toggleLikeTrack(track: FullTrackInfo) {
        val id = track.favoriteId() ?: return
        val album = track.albums.firstOrNull()
        val artist = track.artists.joinToString { it.name }
        when (trackLikeSource(id)) {
            TrackLikeSource.DEEZER -> DeezerLikesStore.toggleTrack(DeezerLikesStore.DzTrack(
                id = DeezerClient.deezerIdOf(id) ?: return, title = track.title, artist = artist,
                durationMs = track.durationMs, coverUrl = track.coverUri, albumTitle = album?.title,
            ))
            TrackLikeSource.YOUTUBE -> YtmLikesStore.toggleTrack(YtmLikesStore.YtTrack(
                videoId = YtmCatalog.videoIdOf(id) ?: return, title = track.title, artist = artist,
                durationMs = track.durationMs, coverUrl = track.coverUri, albumTitle = album?.title,
            ))
            TrackLikeSource.SOUNDCLOUD -> CloudLikes.toggle(track.copy(id = id))
            TrackLikeSource.SPOTIFY -> spotifyLikes.toggle(track)
            TrackLikeSource.YANDEX -> toggleYandex(id, album?.id)
            null -> return
        }
    }

    private fun catalogTrack(
        id: String, title: String, artist: String, duration: Long, cover: String?, album: String?,
    ) = FullTrackInfo(
        id = id,
        title = title,
        durationMs = duration,
        artists = listOf(FullArtistInfo(id = 0, name = artist)),
        albums = album?.takeIf { it.isNotBlank() }?.let { listOf(FullAlbumInfo(id = 0, title = it)) }.orEmpty(),
        coverUri = cover,
    )

    val catalogLikedFullTracks by derivedStateOf {
        val deezer = DeezerLikesStore.tracks.map {
            catalogTrack("dz:${it.id}", it.title, it.artist, it.durationMs, it.coverUrl, it.albumTitle)
        }
        val youtube = YtmLikesStore.tracks.map {
            catalogTrack("${YtmCatalog.TRACK_ID_PREFIX}${it.videoId}", it.title, it.artist, it.durationMs, it.coverUrl, it.albumTitle)
        }
        combineFavorites(deezer, youtube, CloudLikes.tracks)
    }
}
