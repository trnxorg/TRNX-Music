package io.github.audiz.search

import io.github.audiz.DispatcherIO
import io.github.audiz.TrackLikeSource
import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmDiscovery
import io.github.audiz.fckcensor.YtmMatcher
import io.github.audiz.likes.toLikedTrackEntry
import io.github.audiz.loadPlaylistTracksCache
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.LocalTrackResolver
import io.github.audiz.publicationKey
import io.github.audiz.trackLikeSource
import io.github.audiz.wave.WaveRadio
import kotlinx.coroutines.withContext

/** Only recommend sources that this build can play directly. Never open a WebView here. */
internal class TrnxWaveCatalog(
    private val signedInToYandex: () -> Boolean,
    private val register: (List<FullTrackInfo>) -> Unit,
) {
    fun available(track: FullTrackInfo): Boolean = when (trackLikeSource(track.id)) {
        TrackLikeSource.YANDEX -> SearchSource.YANDEX in MusicServices.current && signedInToYandex()
        TrackLikeSource.YOUTUBE -> SearchSource.YOUTUBE_MUSIC in MusicServices.current
        TrackLikeSource.DEEZER -> SearchSource.DEEZER in MusicServices.current && DeezerGateway.isLoggedIn
        TrackLikeSource.SOUNDCLOUD -> SearchSource.SOUNDCLOUD in MusicServices.enabled
        TrackLikeSource.SPOTIFY, null -> false
    }

    suspend fun likes(
        catalog: List<FullTrackInfo>, yandexIds: Set<String>, storagePath: String,
        visibleLikes: List<FullTrackInfo>,
    ) = withContext(DispatcherIO) {
        val yandex = if (yandexIds.isNotEmpty() && signedInToYandex() && SearchSource.YANDEX in MusicServices.current) {
            val ids = yandexIds.mapTo(hashSetOf()) { it.publicationKey() }
            (visibleLikes + loadPlaylistTracksCache(storagePath, "likes")).filter {
                trackLikeSource(it.id) == TrackLikeSource.YANDEX &&
                    (it.id.publicationKey() in ids || it.realId?.publicationKey() in ids)
            }
        } else emptyList()
        (catalog + yandex).asSequence().filter(::available).distinctBy { it.id.publicationKey() }
            .map { it.toLikedTrackEntry() }.toList()
    }

    suspend fun radio(seed: FullTrackInfo): WaveRadio? {
        if (SearchSource.YOUTUBE_MUSIC !in MusicServices.current || !available(seed) ||
            !io.github.audiz.fckcensor.ytmBackground.available) return null
        val radio = withContext(DispatcherIO) {
            val videoId = YtmCatalog.videoIdOf(seed.id) ?: run {
                val artist = seed.artists.firstOrNull()?.name?.trim().orEmpty()
                if (artist.isEmpty() || seed.title.isBlank()) return@withContext null
                val title = LocalTrackResolver.formatTrackTitle(seed.title, seed.version)
                matchRadioSeed(seed, YtmCatalog.searchTracks("$artist $title", limit = 10, officialOnly = true))
                    ?: return@withContext null
            }
            WaveRadio(videoId, YtmDiscovery.radio(videoId).map { it.toFullTrackInfo() })
        } ?: return null
        if (SearchSource.YOUTUBE_MUSIC !in MusicServices.current || radio.tracks.isEmpty()) return null
        register(radio.tracks)
        return radio
    }
}

internal fun matchRadioSeed(seed: FullTrackInfo, rows: List<YtmCatalog.YtmTrack>): String? {
    val artists = seed.artists.map { it.name }.filter { it.isNotBlank() }
    if (artists.isEmpty()) return null
    return YtmMatcher.pickRanked(
        title = LocalTrackResolver.formatTrackTitle(seed.title, seed.version),
        artists = artists,
        durationMs = seed.durationMs,
        candidates = rows.map { YtmMatcher.Candidate(it.videoId, it.title, it.artistName, it.durationSec) },
        strictOnly = true,
        markedLimitOverrideMs = 4_000L,
    ).firstOrNull { YtmMatcher.artistMatches(artists, it.uploader) }?.videoId
}
