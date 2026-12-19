package io.github.audiz.wave

import io.github.audiz.trackLikeSource
import io.github.audiz.TrackLikeSource

enum class WaveEngineSource(
    val badgeLabel: String,
    val compactBadgeLabel: String,
    val headerPrefix: String,
) {
    YANDEX(badgeLabel = "Яндекс", compactBadgeLabel = "ЯМ", headerPrefix = "МОЯ ВОЛНА"),
    OUR(badgeLabel = "Наша волна", compactBadgeLabel = "Наша", headerPrefix = "НАША ВОЛНА"),
    OUR_OFFLINE(badgeLabel = "Диск", compactBadgeLabel = "ОФ", headerPrefix = "ОФЛАЙН-ВОЛНА"),
}

fun resolveWaveEngineSource(seeds: List<String>): WaveEngineSource {
    if (!OurWaveSeeds.isOurWaveSeeds(seeds)) return WaveEngineSource.YANDEX
    return when (OurWaveSeeds.modeForSeeds(seeds)) {
        OurWaveMode.OFFLINE -> WaveEngineSource.OUR_OFFLINE
        OurWaveMode.PERSONAL, OurWaveMode.DISCOVER, OurWaveMode.TRACK -> WaveEngineSource.OUR
    }
}

fun resolveTrackSourceShortLabel(trackId: String?, isLocalTrack: Boolean): String? {
    if (isLocalTrack) return "Диск"
    return when (trackLikeSource(trackId)) {
        TrackLikeSource.YANDEX -> "ЯМ"
        TrackLikeSource.YOUTUBE -> "YT"
        TrackLikeSource.DEEZER -> "DZ"
        TrackLikeSource.SOUNDCLOUD -> "SC"
        TrackLikeSource.SPOTIFY -> "Spotify"
        null -> null
    }
}

internal fun isOfflineWaveFallback(seeds: List<String>, trackId: String?): Boolean =
    io.github.audiz.models.isLocalTrackId(trackId) &&
        resolveWaveEngineSource(seeds) == WaveEngineSource.OUR
