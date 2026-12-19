package io.github.audiz.player

import io.github.audiz.DispatcherIO
import io.github.audiz.currentTimeMillis
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.publicationKey
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.readTextFile
import io.github.audiz.synchronized
import io.github.audiz.util.AppLogger
import io.github.audiz.writeTextFileAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class TrackPlayStatsSnapshot(
    val version: Int = 1,
    val entries: List<TrackPlayStatEntry> = emptyList(),
)

internal class TrackPlayStatsStore(
    private val scope: CoroutineScope,
    private val getMusicStoragePath: () -> String,
    private val readStorage: (String) -> String? = ::readTextFile,
    private val writeStorage: (String, String) -> Boolean = ::writeTextFileAtomic,
    private val nowMs: () -> Long = ::currentTimeMillis,
) {
    private val lock = Any()
    private val statsByKey = HashMap<String, TrackPlayStatEntry>()
    private val lastKeyByTrackId = HashMap<String, String>()
    private val outcomeRecordedPlayAtByKey = HashMap<String, Long>()
    private val loadedSignal = CompletableDeferred<Unit>()
    private val pendingWrites = Channel<Unit>(Channel.CONFLATED)

    private var loadedFromPath: String? = null
    private var writerStarted = false

    private fun startWriterIfNeeded() {
        synchronized(lock) {
            if (writerStarted) return
            writerStarted = true
        }
        scope.launch(DispatcherIO) {
            for (signal in pendingWrites) {
                flushNow()
            }
        }
    }

    suspend fun awaitLoaded() = loadedSignal.await()

    fun close() {
        pendingWrites.close()
    }

    private fun resetForPath(path: String?) {
        if (loadedFromPath != null && loadedFromPath != path) {
            statsByKey.clear()
            lastKeyByTrackId.clear()
            outcomeRecordedPlayAtByKey.clear()
        }
        loadedFromPath = path
    }

    suspend fun loadFromDisk(force: Boolean = false) {
        startWriterIfNeeded()
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) {
            synchronized(lock) { resetForPath(null) }
            if (!loadedSignal.isCompleted) loadedSignal.complete(Unit)
            return
        }
        val filePath = storagePath(basePath)
        synchronized(lock) {
            if (!force && loadedFromPath == filePath) {
                if (!loadedSignal.isCompleted) loadedSignal.complete(Unit)
                return
            }
        }

        val parsed = withContext(DispatcherIO) {
            try {
                readStorage(filePath)?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                    compactJson.decodeFromString(TrackPlayStatsSnapshot.serializer(), raw)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Не удалось прочитать $filePath: ${e.message}")
                null
            }
        }

        synchronized(lock) {
            if (getMusicStoragePath().trim() != basePath) return
            resetForPath(filePath)
            if (parsed != null) {
                for (entry in parsed.entries) {
                    if (entry.key.isBlank()) continue
                    val existing = statsByKey[entry.key]
                    if (existing == null || entry.lastPlayedAt >= existing.lastPlayedAt) {
                        statsByKey[entry.key] = entry
                        if (entry.trackId.isNotBlank()) {
                            lastKeyByTrackId[canonicalId(entry.trackId)] = entry.key
                        }
                    }
                }
                pruneLocked()
            }
        }
        if (!loadedSignal.isCompleted) loadedSignal.complete(Unit)
    }

    fun bootstrapFromHistoryIfEmpty(historyEntries: List<PlaybackHistoryEntry>) {
        if (historyEntries.isEmpty()) return
        var changed = false
        synchronized(lock) {
            if (statsByKey.isNotEmpty()) return
            for (h in historyEntries) {
                val cleanId = canonicalId(h.trackId)
                if (cleanId.isBlank()) continue
                val key = h.key.ifBlank { cleanId }
                val ts = h.playedAt.takeIf { it > 0L } ?: nowMs()
                val existing = statsByKey[key]
                val decayed = (existing?.effectiveRecentPlays(ts) ?: 0f) + 1f
                val isCompleted = h.completed || (h.durationMs > 0L && h.listenedMs >= h.durationMs * 0.70)
                val skipCutoff = minOf(60_000L, (h.durationMs * 0.35).toLong().coerceAtLeast(15_000L))
                val isSkip = !isCompleted && h.durationMs > 45_000L && h.listenedMs in 1L..skipCutoff
                val updated = TrackPlayStatEntry(
                    key = key,
                    trackId = cleanId,
                    artist = h.artist.ifBlank { existing?.artist.orEmpty() },
                    title = h.title.ifBlank { existing?.title.orEmpty() },
                    version = h.version ?: existing?.version,
                    album = h.album ?: existing?.album,
                    year = h.year ?: existing?.year,
                    genre = h.genre ?: existing?.genre,
                    coverUri = h.coverUri ?: existing?.coverUri,
                    durationMs = h.durationMs.takeIf { it > 0L } ?: existing?.durationMs ?: 0L,
                    playCount = (existing?.playCount ?: 0) + 1,
                    completedCount = (existing?.completedCount ?: 0) + if (isCompleted) 1 else 0,
                    skipCount = (existing?.skipCount ?: 0) + if (isSkip) 1 else 0,
                    recentSkips = if (isCompleted) 0 else (existing?.recentSkips ?: 0) + if (isSkip) 1 else 0,
                    decayedRecentPlays = decayed,
                    lastPlayedAt = maxOf(existing?.lastPlayedAt ?: 0L, ts),
                    lastCompletedAt = if (isCompleted) maxOf(existing?.lastCompletedAt ?: 0L, ts) else existing?.lastCompletedAt ?: 0L,
                    lastSkippedAt = if (isSkip) maxOf(existing?.lastSkippedAt ?: 0L, ts) else existing?.lastSkippedAt ?: 0L,
                )
                statsByKey[key] = updated
                lastKeyByTrackId[cleanId] = key
                changed = true
            }
            if (changed) pruneLocked()
        }
        if (changed) scheduleFlush()
    }

    fun recordPlay(
        trackId: String,
        track: FullTrackInfo? = null,
        title: String = "",
        artist: String = "",
        coverUri: String? = null,
        durationMs: Long = 0L,
    ) {
        val cleanId = canonicalId(trackId)
        if (cleanId.isBlank()) return
        val resolvedArtists = track?.artists?.map { it.name.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val resolvedArtist = artist.trim().ifBlank { resolvedArtists.joinToString(", ") }
        val resolvedTitle = title.trim().ifBlank { track?.title?.trim().orEmpty() }
        val resolvedVersion = track?.version?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedAlbum = track?.albums?.firstOrNull()?.title?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedYear = track?.albums?.firstOrNull()?.year?.takeIf { it > 1900 }
        val resolvedGenre = track?.albums?.firstOrNull()?.genre?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedCover = coverUri?.trim()?.takeIf { it.isNotEmpty() } ?: track?.coverUri?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedDuration = track?.durationMs?.takeIf { it > 0L } ?: durationMs.coerceAtLeast(0L)
        val key = primaryTasteKey(resolvedArtist, resolvedArtists, resolvedTitle, resolvedVersion) ?: cleanId
        val now = nowMs()

        var changed = false
        synchronized(lock) {
            val existing = statsByKey[key]
            if (existing != null && now - existing.lastPlayedAt in 0L..DUPLICATE_WINDOW_MS) {
                statsByKey[key] = existing.copy(
                    trackId = cleanId,
                    coverUri = existing.coverUri ?: resolvedCover,
                    durationMs = if (existing.durationMs > 0L) existing.durationMs else resolvedDuration,
                    genre = existing.genre ?: resolvedGenre,
                    year = existing.year ?: resolvedYear,
                    album = existing.album ?: resolvedAlbum,
                )
                lastKeyByTrackId[cleanId] = key
                return
            }
            val decayed = (existing?.effectiveRecentPlays(now) ?: 0f) + 1f
            statsByKey[key] = TrackPlayStatEntry(
                key = key,
                trackId = cleanId,
                artist = resolvedArtist.ifBlank { existing?.artist.orEmpty() },
                title = resolvedTitle.ifBlank { existing?.title.orEmpty() },
                version = resolvedVersion ?: existing?.version,
                album = resolvedAlbum ?: existing?.album,
                year = resolvedYear ?: existing?.year,
                genre = resolvedGenre ?: existing?.genre,
                coverUri = resolvedCover ?: existing?.coverUri,
                durationMs = if (resolvedDuration > 0L) resolvedDuration else existing?.durationMs ?: 0L,
                playCount = (existing?.playCount ?: 0) + 1,
                completedCount = existing?.completedCount ?: 0,
                skipCount = existing?.skipCount ?: 0,
                recentSkips = existing?.recentSkips ?: 0,
                decayedRecentPlays = decayed,
                lastPlayedAt = now,
                lastCompletedAt = existing?.lastCompletedAt ?: 0L,
                lastSkippedAt = existing?.lastSkippedAt ?: 0L,
            )
            lastKeyByTrackId[cleanId] = key
            pruneLocked()
            changed = true
        }
        if (changed) scheduleFlush()
    }

    fun recordOutcome(
        trackId: String,
        listenedMs: Long,
        durationMs: Long = 0L,
        completed: Boolean = false,
    ) {
        val cleanId = canonicalId(trackId)
        if (cleanId.isBlank()) return
        val now = nowMs()
        var changed = false
        synchronized(lock) {
            val key = lastKeyByTrackId[cleanId] ?: statsByKey.values.firstOrNull { canonicalId(it.trackId) == cleanId }?.key ?: return
            val existing = statsByKey[key] ?: return
            val effDuration = if (durationMs > 0L) durationMs else existing.durationMs
            val isCompleted = completed || (effDuration > 0L && listenedMs >= effDuration * 0.70)
            val skipCutoff = minOf(60_000L, (effDuration * 0.35).toLong().coerceAtLeast(15_000L))
            val isSkip = !isCompleted && effDuration > 45_000L && listenedMs in 1L..skipCutoff
            if (!isCompleted && !isSkip) return

            val lastRecordedAt = outcomeRecordedPlayAtByKey[key]
            if (lastRecordedAt == existing.lastPlayedAt && existing.lastPlayedAt > 0L) {
                return
            }
            outcomeRecordedPlayAtByKey[key] = existing.lastPlayedAt

            statsByKey[key] = if (isCompleted) {
                existing.copy(
                    durationMs = effDuration,
                    completedCount = existing.completedCount + 1,
                    recentSkips = 0,
                    lastCompletedAt = now,
                )
            } else {
                existing.copy(
                    durationMs = effDuration,
                    skipCount = existing.skipCount + 1,
                    recentSkips = existing.recentSkips + 1,
                    lastSkippedAt = now,
                )
            }
            changed = true
        }
        if (changed) scheduleFlush()
    }

    fun snapshot(): TrackPlayStatsView = synchronized(lock) {
        if (statsByKey.isEmpty()) TrackPlayStatsView.EMPTY
        else TrackPlayStatsView(HashMap(statsByKey))
    }

    fun exportEntries(): List<TrackPlayStatEntry> = synchronized(lock) {
        statsByKey.values.toList()
    }

    fun mergeEntries(remoteEntries: List<TrackPlayStatEntry>): Int {
        if (remoteEntries.isEmpty()) return 0
        var mergedCount = 0
        synchronized(lock) {
            for (remote in remoteEntries) {
                if (remote.key.isBlank()) continue
                val local = statsByKey[remote.key]
                if (local == null) {
                    statsByKey[remote.key] = remote
                    if (remote.trackId.isNotBlank()) {
                        lastKeyByTrackId[canonicalId(remote.trackId)] = remote.key
                    }
                    mergedCount++
                } else {
                    val remoteNewer = remote.lastPlayedAt > local.lastPlayedAt
                    val combined = TrackPlayStatEntry(
                        key = local.key,
                        trackId = if (remoteNewer && remote.trackId.isNotBlank()) remote.trackId else local.trackId,
                        artist = local.artist.ifBlank { remote.artist },
                        title = local.title.ifBlank { remote.title },
                        version = local.version ?: remote.version,
                        album = local.album ?: remote.album,
                        year = local.year ?: remote.year,
                        genre = local.genre ?: remote.genre,
                        coverUri = local.coverUri ?: remote.coverUri,
                        durationMs = if (local.durationMs > 0L) local.durationMs else remote.durationMs,
                        playCount = maxOf(local.playCount, remote.playCount),
                        completedCount = maxOf(local.completedCount, remote.completedCount),
                        skipCount = maxOf(local.skipCount, remote.skipCount),
                        recentSkips = if (remoteNewer) remote.recentSkips else local.recentSkips,
                        decayedRecentPlays = if (remoteNewer) maxOf(remote.decayedRecentPlays, local.effectiveRecentPlays(remote.lastPlayedAt))
                            else maxOf(local.decayedRecentPlays, remote.effectiveRecentPlays(local.lastPlayedAt)),
                        lastPlayedAt = maxOf(local.lastPlayedAt, remote.lastPlayedAt),
                        lastCompletedAt = maxOf(local.lastCompletedAt, remote.lastCompletedAt),
                        lastSkippedAt = maxOf(local.lastSkippedAt, remote.lastSkippedAt),
                    )
                    if (combined != local) {
                        statsByKey[local.key] = combined
                        mergedCount++
                    }
                }
            }
            if (mergedCount > 0) pruneLocked()
        }
        if (mergedCount > 0) scheduleFlush()
        return mergedCount
    }

    private fun pruneLocked() {
        if (statsByKey.size <= MAX_TRACKS) return
        val toDrop = statsByKey.size - MAX_TRACKS
        val weakest = statsByKey.entries
            .sortedWith(compareBy<Map.Entry<String, TrackPlayStatEntry>> { it.value.completedCount }.thenBy { it.value.lastPlayedAt })
            .take(toDrop)
            .map { it.key }
        val removed = weakest.toHashSet()
        lastKeyByTrackId.keys.removeAll { lastKeyByTrackId[it] in removed }
        for (k in weakest) {
            statsByKey.remove(k)
            outcomeRecordedPlayAtByKey.remove(k)
        }
    }

    private fun scheduleFlush() {
        startWriterIfNeeded()
        pendingWrites.trySend(Unit)
    }

    private fun flushNow() {
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) return
        val filePath = storagePath(basePath)
        val snapshot = synchronized(lock) {
            if (filePath != loadedFromPath) return
            TrackPlayStatsSnapshot(version = 1, entries = statsByKey.values.toList())
        }
        try {
            val encoded = compactJson.encodeToString(TrackPlayStatsSnapshot.serializer(), snapshot)
            writeStorage(filePath, encoded)
        } catch (e: Throwable) {
            AppLogger.w(TAG, "Не удалось сохранить $filePath: ${e.message}")
        }
    }

    private fun primaryTasteKey(
        artist: String,
        artists: List<String>,
        title: String,
        version: String?,
    ): String? {
        if (title.isBlank()) return null
        return buildTrackTasteLookupKeys(artist, title, artists, version).firstOrNull()
    }

    private fun canonicalId(trackId: String): String {
        val id = trackId.trim()
        if (id.isBlank()) return ""
        // A saved file must remain playable from its path, even if its name contains an ID.
        if (isLocalTrackId(id) && (id.contains('/') || id.contains('\\'))) return id
        return id.publicationKey()
    }

    companion object {
        private const val TAG = "TrackPlayStatsStore"
        private const val FILE_NAME = "track_play_stats.json"
        private const val MAX_TRACKS = 4_000
        private const val DUPLICATE_WINDOW_MS = 30_000L

        private val compactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        fun storagePath(basePath: String): String {
            val trimmed = basePath.trimEnd('/', '\\')
            return "$trimmed/playlists/$FILE_NAME"
        }
    }
}
