package io.github.audiz.torrent

/** Desktop-заглушка: торрент-движок подключён только в Android-сборке. */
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
