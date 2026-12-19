package io.github.audiz

import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.search.spotifyLikes
import io.github.audiz.search.spotifyTrackId
import io.github.audiz.soundcloud.CloudLikes
import io.github.audiz.soundcloud.SoundCloud

// Likes belong to the catalogue entry, even when the user chose different audio.
internal enum class TrackLikeSource { YANDEX, DEEZER, YOUTUBE, SOUNDCLOUD, SPOTIFY }

internal fun trackLikeSource(id: String?): TrackLikeSource? = when {
    id.isNullOrBlank() || isLocalTrackId(id) -> null
    id.substringBefore(':').toLongOrNull()?.let { it > 0 } == true -> TrackLikeSource.YANDEX
    DeezerClient.deezerIdOf(id) != null -> TrackLikeSource.DEEZER
    YtmCatalog.videoIdOf(id) != null -> TrackLikeSource.YOUTUBE
    SoundCloud.id(id) != null -> TrackLikeSource.SOUNDCLOUD
    spotifyTrackId(id) != null -> TrackLikeSource.SPOTIFY
    else -> null
}

internal fun FullTrackInfo.favoriteId(): String? {
    val source = trackLikeSource(id)
    if (source == TrackLikeSource.YANDEX && trackLikeSource(realId) == source) return realId
    if (source != null) return id.canonicalCatalogId()
    return realId?.takeIf { isLocalTrackId(id) && trackLikeSource(it) != null }?.canonicalCatalogId()
}

internal inline fun isTrackFavorite(id: String?, yandex: (String) -> Boolean): Boolean {
    if (id == null) return false
    return when (trackLikeSource(id)) {
        TrackLikeSource.YANDEX -> yandex(id)
        TrackLikeSource.DEEZER -> DeezerLikesStore.isTrackLiked(id)
        TrackLikeSource.YOUTUBE -> YtmLikesStore.isTrackLiked(id)
        TrackLikeSource.SOUNDCLOUD -> CloudLikes.liked(id)
        TrackLikeSource.SPOTIFY -> spotifyLikes.liked(id)
        null -> false
    }
}

// The combined list prepends local favourites to the Yandex queue. Read one
// saved cover without materialising a FullTrackInfo for every favourite.
internal fun catalogLikeCover(id: String): String? = when (trackLikeSource(id)) {
    TrackLikeSource.DEEZER -> {
        val key = DeezerClient.deezerIdOf(id)
        DeezerLikesStore.tracks.firstOrNull { it.id == key }?.coverUrl
    }
    TrackLikeSource.YOUTUBE -> {
        val key = YtmCatalog.videoIdOf(id)
        YtmLikesStore.tracks.firstOrNull { it.videoId == key }?.coverUrl
    }
    TrackLikeSource.SOUNDCLOUD -> CloudLikes.tracks.firstOrNull { it.id == id }?.coverUri
    TrackLikeSource.SPOTIFY -> spotifyLikes.tracks.firstOrNull { it.id == id }?.coverUri
    else -> null
}?.takeIf { it.isNotBlank() }

// A wave can stay in memory while another catalogue is playing. A replacement's
// realId alone never makes it the owner of the playing catalogue entry.
internal fun FullTrackInfo?.forPlayer(id: String?): FullTrackInfo? =
    this?.takeIf { id == null || it.id == id }

internal fun externalLikeMetadata(
    id: String,
    catalog: FullTrackInfo?,
    wave: FullTrackInfo?,
    title: String,
    artist: String,
    durationMs: Long,
    cover: String?,
): FullTrackInfo {
    val info = catalog?.takeIf { it.favoriteId() == id || it.id.removePrefix("local:") == id }
        ?: wave.forPlayer(id)
        ?: FullTrackInfo(id = id, title = title)
    return info.copy(
        id = id,
        title = info.title.ifBlank { title },
        artists = info.artists.filter { it.name.isNotBlank() }.ifEmpty {
            if (artist.isBlank()) emptyList() else listOf(FullArtistInfo(id = 0, name = artist))
        },
        durationMs = info.durationMs.takeIf { it > 0L } ?: durationMs,
        coverUri = info.coverUri?.takeIf { it.isNotBlank() } ?: cover?.takeIf { it.isNotBlank() },
    )
}

// A Yandex album suffix is optional. Other services own the entire identifier.
internal fun String.canonicalCatalogId(): String =
    YtmCatalog.videoIdOf(this)?.let { "ytm:$it" } ?: this

internal fun String.publicationKey(): String {
    val clean = removePrefix("local:")
    val prefix = clean.substringBefore(':')
    return if (prefix.toLongOrNull()?.let { it > 0L } == true) prefix else clean.canonicalCatalogId()
}

internal fun FullTrackInfo.yandexPlaylistId(): String? =
    favoriteId()?.takeIf { trackLikeSource(it) == TrackLikeSource.YANDEX }?.substringBefore(':')

// Preserve the existing order within each store. Audio overrides never change the owner.
internal fun combineFavorites(vararg lists: List<FullTrackInfo>): List<FullTrackInfo> {
    val seen = HashSet<String>()
    return buildList {
        for (list in lists) for (track in list) {
            val id = track.id.canonicalCatalogId()
            if (seen.add(id.publicationKey())) add(if (id == track.id) track else track.copy(id = id))
        }
    }
}
