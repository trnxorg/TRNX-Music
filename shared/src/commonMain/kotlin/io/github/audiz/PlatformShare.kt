package io.github.audiz

expect fun shareTrackFile(
    filePath: String,
    title: String,
    artist: String,
    trackId: String,
    albumId: Long? = null
)

internal fun buildTrackShareCaption(
    title: String,
    artist: String,
    trackId: String,
    includeLocalLink: Boolean = false
): String = buildString {
    append("🎵 ").append(if (artist.isNotBlank()) "$artist — $title" else title).append("\n")
    if (includeLocalLink) {
        append("▶️ Открыть в TRNX Music: http://127.0.0.1:48293/track/$trackId\n")
    }
    append("🔗 Открыть в TRNX Music: yamsync://track/$trackId\n")
    append("🌐 Яндекс Музыка: https://music.yandex.ru/track/$trackId\n\n")
    append("Слушайте вместе с TRNX Music 🎧\n")
    append("Скачать приложение: https://github.com/trnxorg/TRNX-Music")
}
