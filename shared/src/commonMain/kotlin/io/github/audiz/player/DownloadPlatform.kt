package io.github.audiz.player

import io.github.audiz.fckcensor.YtmFallback

/** Storage follows the selected recording. The owner of its like and the download key stay unchanged. */
internal enum class DownloadPlatform(val folder: String) {
    YANDEX("Яндекс Музыка"),
    DEEZER("Deezer"),
    YOUTUBE_MUSIC("YouTube Music"),
    YOUTUBE("YouTube"),
    SOUNDCLOUD("SoundCloud");

    companion object {
        val folders = entries.map { it.folder }
        val libraryFolders = folders + listOf("HQ", "LQ", "YamSync")

        fun of(trackId: String, selection: String? = YtmFallback.getOverride(trackId)): DownloadPlatform {
            val source = selection?.takeIf { it.isNotBlank() } ?: trackId
            return when {
                source.startsWith("sc:") -> SOUNDCLOUD
                source.startsWith("dz:") || source == YtmFallback.DZ_ORIGINAL_OVERRIDE -> DEEZER
                source.startsWith("ytm:") -> YOUTUBE_MUSIC
                source.startsWith("yt:") -> YOUTUBE
                source.startsWith("ym:") || source == YtmFallback.ORIGINAL_OVERRIDE -> YANDEX
                // Manual YouTube versions are stored as the bare video ID.
                !selection.isNullOrBlank() && source.length == 11 && ':' !in source -> YOUTUBE
                else -> YANDEX
            }
        }
    }
}
