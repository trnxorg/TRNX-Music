package io.github.audiz.search

import io.github.audiz.DispatcherIO
import io.github.audiz.fckcensor.TorrentSearch
import io.github.audiz.torrent.TorrentAudioFile
import io.github.audiz.torrent.Trackers
import io.github.audiz.torrent.matchingSongs
import io.github.audiz.torrent.torrentContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class ReleaseCheck(val magnet: String?, matches: List<TorrentAudioFile> = emptyList()) {
    val firstMatch = matches.firstOrNull()
    val count = matches.size
}

internal val TorrentSearch.Result.releaseKey get() = topicId?.let { "topic:$it" } ?: infoHash

internal suspend fun TorrentSearch.Result.prepareFiles(): String =
    topicId?.let { checkNotNull(Trackers.direct).prepare(it) } ?: magnet

/** Request descriptors sequentially, never start a payload download or keep whole discographies in memory. */
internal suspend fun scanReleases(
    releases: List<TorrentSearch.Result>,
    title: String,
    alreadyChecked: Set<String>,
    read: suspend (TorrentSearch.Result, String) -> ReleaseCheck = { release, song ->
        withContext(DispatcherIO) {
            val uri = release.prepareFiles()
            val files = checkNotNull(torrentContents(uri, 8))
            ReleaseCheck(uri, matchingSongs(files, song))
        }
    },
    emit: (String, ReleaseCheck) -> Unit,
) {
    for (release in releases.distinctBy { it.releaseKey }.sortedByDescending { it.seeds }) {
        currentCoroutineContext().ensureActive()
        val key = release.releaseKey
        if (key in alreadyChecked) continue
        val result = try {
            withTimeoutOrNull(12_000) { read(release, title) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        emit(key, result ?: ReleaseCheck(null))
    }
}
