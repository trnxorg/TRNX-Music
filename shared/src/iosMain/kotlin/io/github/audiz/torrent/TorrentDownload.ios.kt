package io.github.audiz.torrent

/** В этой сборке загрузка торрентов поддерживается только на Android. */
actual suspend fun torrentDownloadToLibrary(
    magnet: String,
    title: String,
    artist: String,
    storagePath: String,
    selected: TorrentAudioFile?,
    batch: Set<Int>,
): Boolean = false

actual suspend fun torrentDeleteDownload(magnet: String): Boolean = false

internal actual suspend fun torrentContents(magnet: String, timeoutSeconds: Int): List<TorrentAudioFile>? = null
