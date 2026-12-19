package io.github.audiz

import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.player.DownloadPlatform
import io.github.audiz.search.spotifyTrackId
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.player.LocalTrackResolver

expect fun shareTrackFile(
    filePath: String,
    title: String,
    artist: String,
    trackId: String,
    albumId: Long? = null
)

expect suspend fun shareTextAsFile(
    fileName: String,
    content: String,
    chooserTitle: String = "Поделиться файлом"
): Boolean

internal fun sanitizeShareFileName(fileName: String): String {
    val clean = fileName
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        .trim('.', '_')
    return clean.ifBlank { "yamsync-logs.txt" }
}

private val shareVideoId = Regex("[A-Za-z0-9_-]{11}")

internal fun buildTrackShareCaption(
    title: String,
    artist: String,
    trackId: String,
    includeLocalLink: Boolean = false
): String = buildString {
    val cleanTrackTitle = if (artist.isNotBlank()) "$artist — $title" else title
    append("🎵 ").append(cleanTrackTitle).append("\n")

    val id = trackId.trim()
    val resolvedYandexId = when {
        isLocalTrackId(id) -> {
            val path = id.replace('\\', '/')
            val yandex = listOf(DownloadPlatform.YANDEX.folder, "HQ", "LQ", "YamSync")
            val folder = path.split('/').lastOrNull { it in DownloadPlatform.libraryFolders }
            if (folder in yandex) {
                val name = path.substringAfterLast('/').substringBeforeLast('.')
                LocalTrackResolver.extractTrackIdSuffix(name)?.substringBefore('@')?.toLongOrNull()
            } else null
        }
        else -> id.substringBefore(':').toLongOrNull()
    }?.takeIf { it > 0 }
    val youtubeVideoId = YtmCatalog.videoIdOf(id)?.takeIf { shareVideoId.matches(it) }
    val deezerId = DeezerClient.deezerIdOf(id)?.takeIf { it > 0 }
    val spotifyId = spotifyTrackId(id)

    when {
        resolvedYandexId != null -> {
            if (includeLocalLink) {
                append("▶️ Открыть в TRNX Music: http://127.0.0.1:48293/track/$resolvedYandexId\n")
            }
            append("🔗 Открыть в TRNX Music: yamsync://track/$resolvedYandexId\n")
            append("🌐 Яндекс Музыка: https://music.yandex.ru/track/$resolvedYandexId\n")
        }
        youtubeVideoId != null -> {
            append("🌐 YouTube Music: https://music.youtube.com/watch?v=$youtubeVideoId\n")
        }
        deezerId != null -> append("🌐 Deezer: https://www.deezer.com/track/$deezerId\n")
        spotifyId != null -> append("🌐 Spotify: https://open.spotify.com/track/$spotifyId\n")
    }

    append("\n")
    append("Слушайте вместе с TRNX Music 🎧\n")
    append("Скачать приложение: https://github.com/trnxorg/TRNX-Music/releases/latest")
}
