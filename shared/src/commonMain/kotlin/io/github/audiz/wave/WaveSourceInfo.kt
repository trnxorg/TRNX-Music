package io.github.audiz.wave

import io.github.audiz.external.isSoundCloudTrackId
import io.github.audiz.external.isYouTubeTrackId

enum class WaveEngineSource(
    val badgeLabel: String,
    val compactBadgeLabel: String,
    val headerPrefix: String,
) {
    YANDEX(badgeLabel = "Яндекс", compactBadgeLabel = "ЯМ", headerPrefix = "МОЯ ВОЛНА"),
    OUR_YOUTUBE(badgeLabel = "YouTube", compactBadgeLabel = "YT", headerPrefix = "НАША ВОЛНА"),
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
        OurWaveMode.PERSONAL, OurWaveMode.DISCOVER, OurWaveMode.TRACK -> WaveEngineSource.OUR_YOUTUBE
    }
}

fun resolveTrackSourceShortLabel(trackId: String?, isLocalTrack: Boolean): String? {
    val trimmed = trackId?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return when {
        isLocalTrack || trimmed.startsWith("local:") -> "Диск"
        isYouTubeTrackId(trimmed) -> "YT"
        isSoundCloudTrackId(trimmed) -> "SC"
        trimmed.startsWith("dz:") -> "DZ"
        trimmed.startsWith("liked:") -> null
        else -> "ЯМ"
    }
}
