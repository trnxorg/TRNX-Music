package io.github.audiz.torrent

import io.github.audiz.fckcensor.TorrentSearch

/** Keep libtorrent's original file index even after filtering and sorting. */
data class TorrentAudioFile(val index: Int, val path: String, val size: Long) {
    val folder get() = path.substringBeforeLast('/', "")
    val name get() = path.substringAfterLast('/')

    fun destination(root: String) = "${root.trimEnd('/')}/Torrent/$path"

    fun isSelectable(): Boolean = index >= 0 && size > 0 && TorrentSearch.isAudioFileName(name) &&
        path.split('/').all { part ->
            part.isNotBlank() && part != "." && part != ".." &&
                part.none { it.isISOControl() || it == '\\' || it == ':' }
        }
}

/** Trim the shared release path for display only. Keep disc labels and original file indices. */
internal fun discFolders(files: List<TorrentAudioFile>): Map<String, List<TorrentAudioFile>> {
    val groups = files.groupBy { it.folder }
    if (groups.size < 2) return groups
    var prefix = groups.keys.first().substringBeforeLast('/', "")
    while (prefix.isNotEmpty() && groups.keys.any { !it.startsWith("$prefix/") }) {
        prefix = prefix.substringBeforeLast('/', "")
    }
    return if (prefix.isEmpty()) groups else groups.mapKeys { (folder, _) -> folder.removePrefix("$prefix/") }
}

private fun songWords(value: String) = value.lowercase().replace('ё', 'е')
    .map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
    .split(' ').filter(String::isNotBlank).joinToString(" ")

internal fun matchingSongs(files: List<TorrentAudioFile>, title: String): List<TorrentAudioFile> {
    if (title.isBlank()) return emptyList()
    val words = songWords(title)
    if (words.isEmpty()) return emptyList()
    return files.filter { " $words " in " ${songWords(it.name.substringBeforeLast('.'))} " }
}

internal fun toggleFiles(selection: Set<Int>, files: List<TorrentAudioFile>): Set<Int> {
    val indices = files.map { it.index }.toSet()
    return if (selection.containsAll(indices)) selection - indices else selection + indices
}

internal fun torrentHash(magnet: String): String? =
    Regex("(?:[?&])xt=urn:btih:([0-9a-f]{40})(?:&|$)", RegexOption.IGNORE_CASE)
        .find(magnet)?.groupValues?.get(1)?.lowercase()

/** null indicates a platform without a metadata browser. */
internal expect suspend fun torrentContents(magnet: String, timeoutSeconds: Int = 45): List<TorrentAudioFile>?

expect suspend fun torrentDownloadToLibrary(
    magnet: String,
    title: String,
    artist: String,
    storagePath: String,
    selected: TorrentAudioFile?,
    batch: Set<Int> = emptySet(),
): Boolean

expect suspend fun torrentDeleteDownload(magnet: String): Boolean
