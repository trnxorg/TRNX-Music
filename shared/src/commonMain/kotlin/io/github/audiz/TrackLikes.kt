package io.github.audiz

import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.soundcloud.CloudLikes
import io.github.audiz.soundcloud.SoundCloud

// Likes belong to the catalogue entry, even when the user chose different audio.
internal enum class TrackLikeSource { YANDEX, DEEZER, YOUTUBE, SOUNDCLOUD }

internal fun trackLikeSource(id: String?): TrackLikeSource? = when {
    id.isNullOrBlank() || isLocalTrackId(id) -> null
    id.substringBefore(':').toLongOrNull()?.let { it > 0 } == true -> TrackLikeSource.YANDEX
    DeezerClient.deezerIdOf(id) != null -> TrackLikeSource.DEEZER
    YtmCatalog.videoIdOf(id) != null -> TrackLikeSource.YOUTUBE
    SoundCloud.id(id) != null -> TrackLikeSource.SOUNDCLOUD
    else -> null
}

internal fun FullTrackInfo.favoriteId(): String? {
    val source = trackLikeSource(id)
    if (source == TrackLikeSource.YANDEX && trackLikeSource(realId) == source) return realId
    if (source != null) return id
    return realId?.takeIf { isLocalTrackId(id) && trackLikeSource(it) != null }
}

internal inline fun isTrackFavorite(id: String?, yandex: (String) -> Boolean): Boolean {
    if (id == null) return false
    return when (trackLikeSource(id)) {
        TrackLikeSource.YANDEX -> yandex(id)
        TrackLikeSource.DEEZER -> DeezerLikesStore.isTrackLiked(id)
        TrackLikeSource.YOUTUBE -> YtmLikesStore.isTrackLiked(id)
        TrackLikeSource.SOUNDCLOUD -> CloudLikes.liked(id)
        null -> false
    }
}
