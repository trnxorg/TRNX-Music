package io.github.audiz.search

import io.github.audiz.DispatcherIO
import io.github.audiz.soundcloud.SoundCloud
import io.github.audiz.soundcloud.CloudTrack
import kotlin.math.abs
import io.github.audiz.TrackLikeSource
import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.DeezerClient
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
import io.github.audiz.wave.WaveRadioCache
import io.github.audiz.fckcensor.ytmBackground
import io.github.audiz.core.currentTimeMillis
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

    private val youtubeEnabled get() = SearchSource.YOUTUBE_MUSIC in MusicServices.current
    private val cache = WaveRadioCache(::currentTimeMillis, { ytmBackground.generation }) {
        youtubeEnabled && ytmBackground.available
    }

    fun unavailableReason(): String? = when {
        !youtubeEnabled -> "YouTube Music отключён"
        !ytmBackground.available -> "YouTube Music временно недоступен"
        else -> null
    }

    private val deezerEnabled get() = SearchSource.DEEZER in MusicServices.current && DeezerGateway.isLoggedIn
    private val deezerCache = WaveRadioCache(::currentTimeMillis, { ytmBackground.generation }) { deezerEnabled }

    suspend fun deezerRadio(seed: FullTrackInfo): WaveRadio? {
        if (!deezerEnabled || !available(seed)) return null
        val artist = seed.artists.firstOrNull()?.name?.trim().orEmpty()
        if (artist.isEmpty() || artist.equals("Unknown Artist", true)) return null
        val radio = withContext(DispatcherIO) {
            deezerCache.get(
                key = artist.lowercase(),
                knownId = null,
                resolve = {
                    DeezerClient.searchArtists(artist, 3)
                        .firstOrNull { it.id > 0 && artist.equals(it.name.trim(), true) }?.id?.toString()
                },
                load = { id -> DeezerClient.artistRadio(id.toLong()).map { it.toFullTrackInfo() } },
            )
        } ?: return null
        if (!deezerEnabled || !available(seed)) return null
        register(radio.tracks)
        return radio
    }

    private val cloudEnabled get() = SearchSource.SOUNDCLOUD in MusicServices.enabled
    private val cloudCache = WaveRadioCache(::currentTimeMillis, { ytmBackground.generation }) { cloudEnabled }

    suspend fun soundCloudRadio(seed: FullTrackInfo): WaveRadio? {
        val client = SoundCloud.client ?: return null
        if (!cloudEnabled || !available(seed)) return null
        val generation = ytmBackground.generation
        var rows = emptyList<CloudTrack>()
        val radio = withContext(DispatcherIO) {
            cloudCache.get(
                key = seed.id,
                knownId = SoundCloud.id(seed.id)?.toString(),
                resolve = {
                    val artist = seed.artists.firstOrNull()?.name?.trim().orEmpty()
                    if (artist.isBlank() || seed.title.isBlank() || seed.durationMs <= 0L) return@get null
                    val title = LocalTrackResolver.formatTrackTitle(seed.title, seed.version)
                    val found = client.search("$artist $title", songsOnly = true).songs
                    matchCloudSeed(seed, found.map { it.track })
                },
                load = { id ->
                    rows = client.related(id.toLong())
                    rows.map { it.track }
                },
            )
        } ?: return null
        if (!cloudEnabled || !available(seed) || generation != ytmBackground.generation) return null
        if (rows.isNotEmpty()) SoundCloud.remember(rows)
        register(radio.tracks)
        return radio
    }

    suspend fun radio(seed: FullTrackInfo): WaveRadio? {
        if (!youtubeEnabled || !available(seed)) return null
        val generation = ytmBackground.generation
        val radio = withContext(DispatcherIO) {
            if (generation != ytmBackground.generation) return@withContext null
            cache.get(
                key = seed.id,
                knownId = YtmCatalog.videoIdOf(seed.id),
                resolve = {
                    val artist = seed.artists.firstOrNull()?.name?.trim().orEmpty()
                    if (artist.isEmpty() || seed.title.isBlank()) return@get null
                    val title = LocalTrackResolver.formatTrackTitle(seed.title, seed.version)
                    matchRadioSeed(seed, YtmCatalog.searchTracks("$artist $title", limit = 10, officialOnly = true))
                },
                load = { id -> YtmDiscovery.radio(id).map { it.toFullTrackInfo() } },
            )
        } ?: return null
        if (!youtubeEnabled || !available(seed) || generation != ytmBackground.generation) return null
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
        candidates = YtmMatcher.catalogCandidates(rows),
        strictOnly = true,
        markedLimitOverrideMs = 4_000L,
    ).firstOrNull { YtmMatcher.artistMatches(artists, it.uploader) }?.videoId
}

internal fun matchCloudSeed(seed: FullTrackInfo, rows: List<FullTrackInfo>): String? {
    val artist = seed.artists.firstOrNull()?.name?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val title = LocalTrackResolver.formatTrackTitle(seed.title, seed.version).trim()
    if (title.isBlank() || seed.durationMs <= 0L) return null
    return rows.asSequence().filter {
        SoundCloud.id(it.id) != null && it.durationMs > 0L && abs(it.durationMs - seed.durationMs) <= 4_000L &&
            it.artists.any { row -> artist.equals(row.name.trim(), ignoreCase = true) } &&
            title.equals(LocalTrackResolver.formatTrackTitle(it.title, it.version).trim(), ignoreCase = true)
    }.minByOrNull { abs(it.durationMs - seed.durationMs) }?.let { SoundCloud.id(it.id)?.toString() }
}
