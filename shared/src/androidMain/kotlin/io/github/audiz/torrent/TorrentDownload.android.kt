package io.github.audiz.torrent

import io.github.audiz.fckcensor.TorrentRegistry
import io.github.audiz.player.LocalTrackResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal actual suspend fun torrentContents(magnet: String, timeoutSeconds: Int): List<TorrentAudioFile>? =
    withContext(Dispatchers.IO) { TorrentEngine.contents(magnet, timeoutSeconds) }

actual suspend fun torrentDownloadToLibrary(
    magnet: String,
    title: String,
    artist: String,
    storagePath: String,
    selected: TorrentAudioFile?,
    batch: Set<Int>,
): Boolean = withContext(Dispatchers.IO) {
    require(selected != null && selected.isSelectable())
    val meta = TorrentEngine.open(magnet, selected.index, batch) ?: return@withContext false
    var saved = false
    try {
        check(meta.fileIndex == selected.index && meta.totalSize == selected.size && meta.fileName == selected.name)
        val source = File(meta.filePath)
        if (withTimeoutOrNull(20 * 60_000L) {
                while (!TorrentEngine.isComplete(meta)) delay(750)
                true
            } != true) return@withContext false
        check(source.isFile && source.length() == selected.size) { "Размер файла не совпал" }
        publishTorrentAudio(source, File(storagePath), selected)
        LocalTrackResolver.invalidateAllCaches()
        TorrentRegistry.lastStatus = "Скачано с торрента · ${meta.fileName}"
        saved = true
        true
    } finally {
        if (!saved) TorrentEngine.release(meta.infoHash)
    }
}

actual suspend fun torrentDeleteDownload(magnet: String): Boolean = withContext(Dispatchers.IO) {
    val deleted = TorrentEngine.delete(magnet)
    TorrentRegistry.unregisterMagnet(magnet)
    TorrentRegistry.lastStatus = if (deleted) "Торрент-загрузка удалена" else "Открытая торрент-загрузка не найдена"
    deleted
}
