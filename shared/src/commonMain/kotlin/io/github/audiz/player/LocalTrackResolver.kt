package io.github.audiz.player

import io.github.audiz.canonicalCatalogId
import io.github.audiz.sanitizeKeepSpaces
import io.github.audiz.localFileExists
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.resolveLocalPath
import io.github.audiz.scanDownloadedTrackPaths
import io.github.audiz.synchronized
import io.github.audiz.fckcensor.YtmFallback

/** TRNX keeps the upstream [numericId] suffix and distinguishes other catalogs and manual choices. */
internal fun downloadKey(trackId: String, override: String? = YtmFallback.getOverride(trackId)): String? {
    val clean = trackId.trim().canonicalCatalogId()
    val key = when {
        clean.startsWith("ytm:") || clean.startsWith("dz:") || clean.startsWith("sc:") ->
            clean.replaceFirst(':', '_').takeIf { it.matches(catalogId) }
        else -> clean.substringBefore(':').takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    } ?: return null
    if (override.isNullOrBlank()) return key
    // Keep case-sensitive video IDs distinct even on case-insensitive cards.
    val source = override.encodeToByteArray().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    return "$key@$source"
}

private val catalogId = Regex("""(?:ytm|dz|sc)_[A-Za-z0-9_-]+""")
private val savedSuffix = Regex("""\s+\[((?:\d+|(?:ytm|dz|sc)_[A-Za-z0-9_-]+)(?:@[0-9a-f]+)?)]\s*$""")
private val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_")
private val ignoredFolders = DownloadPlatform.libraryFolders.map { it.lowercase() }.toSet() + setOf("trnx music", "music", "yandexdownloader", "download", "downloads")

internal fun titleWithoutDownloadId(name: String) = name.replace(savedSuffix, "")

private fun nameKey(artist: String, title: String): String =
    sanitizeKeepSpaces(artist.trim().ifBlank { "Unknown Artist" } + " — " + title.trim()).lowercase()

/** Tagged files are never indexed by name. An ambiguous legacy name is not a match. */
internal class DownloadedIndex {
    private val byKey = mutableMapOf<String, MutableList<String>>()

    fun add(path: String) {
        val raw = path.substringAfterLast('/').substringBeforeLast('.')
        val id = if ("/Torrent/" in path) null else LocalTrackResolver.extractTrackIdSuffix(raw)
        val key = if (id != null) "id:$id" else {
            val delimiter = delimiters.firstOrNull { it in raw }
            val parent = path.substringBeforeLast('/').substringAfterLast('/')
            val artist = if (delimiter != null) raw.substringBefore(delimiter)
                else parent.takeUnless { it.lowercase() in ignoredFolders }.orEmpty()
            val title = if (delimiter == null) raw else raw.substringAfter(delimiter)
            nameKey(artist, title)
        }
        val paths = byKey.getOrPut(key) { mutableListOf() }
        if (path !in paths) paths.add(path)
    }

    fun lookup(id: String?, artist: String, title: String, quality: String): String? {
        val exact = id?.let { byKey["id:$it"] }
        if (exact == null && (id?.contains('@') == true || id?.startsWith("sc_") == true || title.isBlank())) return null
        val paths = exact ?: byKey[nameKey(artist, title)] ?: return null
        if (paths.size == 1) return paths.first()
        // Old releases kept two quality directories. Never guess between
        // different publications that only share a name.
        val legacy = if (quality == "2") "/HQ/" else "/LQ/"
        return paths.singleOrNull { legacy in it }
    }
}

class LocalTrackResolver(val getMusicStoragePath: () -> String) {
    companion object {
        fun sanitizeKeepSpaces(input: String): String = io.github.audiz.sanitizeKeepSpaces(input)

        fun extractTrackIdSuffix(title: String): String? =
            savedSuffix.find(title)?.groupValues?.get(1)

        // File tags and library queries use the same title.
        fun formatTrackTitle(title: String, version: String? = null): String {
            val name = title.trim()
            val suffix = version?.trim()?.takeIf(String::isNotBlank) ?: return name
            if (name.contains("($suffix)", ignoreCase = true) || name.endsWith(" $suffix", ignoreCase = true)) return name
            return "$name ($suffix)"
        }

        private val versionLock = Any()

        @kotlin.concurrent.Volatile
        var globalCacheVersion: Long = 0L
            private set

        fun invalidateAllCaches() {
            synchronized(versionLock) {
                globalCacheVersion++
            }
        }
    }

    private val cacheLock = Any()
    private var generation = -1L
    private var indexedRoot = ""
    private var index = DownloadedIndex()

    fun invalidateCache() = synchronized(cacheLock) { generation = -1L }

    // Only the writer that observed exactly its own invalidation can update the index incrementally.
    internal fun rememberSaved(path: String, beforeWrite: Long) = synchronized(cacheLock) {
        if (generation == beforeWrite && globalCacheVersion == beforeWrite + 1) {
            index.add(path.replace('\\', '/'))
            generation = beforeWrite + 1
        }
    }

    private fun lookup(id: String?, artist: String, title: String, quality: String): String? =
        synchronized(cacheLock) {
            val root = getMusicStoragePath().trim()
            val current = globalCacheVersion
            if (root != indexedRoot || generation != current) {
                val fresh = DownloadedIndex()
                if (root.isNotBlank()) scanDownloadedTrackPaths(root).forEach(fresh::add)
                index = fresh
                indexedRoot = root
                generation = current
            }
            index.lookup(id, artist, title, quality)
        }

    fun findLocalTrackFile(
        trackId: String, artist: String, title: String, selectedQuality: String = "1", version: String? = null,
    ): String? {
        if (isLocalTrackId(trackId) || '/' in trackId || '\\' in trackId) {
            return resolveLocalPath(trackId.removePrefix("local:")).takeIf(::localFileExists)
        }
        return getDownloadedTrackPath(artist, title, version, trackId, selectedQuality)
    }

    fun getDownloadedTrackPathById(trackId: String): String? =
        lookup(downloadKey(trackId), "", "", "1")?.takeIf(::localFileExists)?.let(::resolveLocalPath)

    fun isTrackDownloaded(artist: String, title: String, trackId: String? = null, version: String? = null): Boolean =
        lookup(trackId?.let { downloadKey(it) }, artist, formatTrackTitle(title, version), "1") != null

    fun getDownloadedTrackPath(
        artist: String, title: String, version: String? = null, trackId: String? = null, quality: String = "1",
    ): String? = lookup(trackId?.let { downloadKey(it) }, artist, formatTrackTitle(title, version), quality)
        ?.takeIf(::localFileExists)?.let(::resolveLocalPath)
}
