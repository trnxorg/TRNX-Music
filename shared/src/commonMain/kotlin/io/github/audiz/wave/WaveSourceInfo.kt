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
    OUR_DEEZER(badgeLabel = "Deezer", compactBadgeLabel = "DZ", headerPrefix = "НАША ВОЛНА"),
    OUR_SOUNDCLOUD(badgeLabel = "SoundCloud", compactBadgeLabel = "SC", headerPrefix = "НАША ВОЛНА"),
    OUR_OFFLINE(badgeLabel = "Диск", compactBadgeLabel = "ОФ", headerPrefix = "ОФЛАЙН-ВОЛНА"),
    OUR_AI(badgeLabel = "ИИ", compactBadgeLabel = "ИИ", headerPrefix = "ИИ-ВОЛНА"),
}

fun resolveWaveEngineSource(seeds: List<String>): WaveEngineSource {
    if (!OurWaveSeeds.isOurWaveSeeds(seeds)) return WaveEngineSource.YANDEX
    return when (OurWaveSeeds.modeForSeeds(seeds)) {
        OurWaveMode.OFFLINE -> WaveEngineSource.OUR_OFFLINE
        OurWaveMode.AI_PROMPT -> WaveEngineSource.OUR_AI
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

internal fun resolveActiveWaveSource(seeds: List<String>, trackId: String?, station: String?): WaveEngineSource {
    val requested = resolveWaveEngineSource(seeds)
    if (requested != WaveEngineSource.OUR) return requested
    return when {
        io.github.audiz.models.isLocalTrackId(trackId) -> WaveEngineSource.OUR_OFFLINE
        station?.startsWith("sc:") == true -> WaveEngineSource.OUR_SOUNDCLOUD
        station?.startsWith("dz:artist:") == true -> WaveEngineSource.OUR_DEEZER
        else -> requested
    }
}
