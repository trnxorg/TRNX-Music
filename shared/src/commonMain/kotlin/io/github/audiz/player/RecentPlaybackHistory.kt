package io.github.audiz.player

import io.github.audiz.DispatcherIO
import io.github.audiz.currentTimeMillis
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.likes.parseProviderTrackRef
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.synchronized
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal expect fun readRecentPlaybackHistory(): String?
internal expect fun writeRecentPlaybackHistory(value: String)

internal object PlaybackHistoryOrigin {
    const val USER = "user"
    const val ONLINE_WAVE = "online_wave"
    const val OFFLINE_WAVE = "offline_wave"
}

@Serializable
data class PlaybackHistoryEntry(
    val key: String,
    val trackId: String,
    val artist: String = "",
    val title: String = "",
    val version: String? = null,
    val album: String? = null,
    val year: Int? = null,
    val genre: String? = null,
    val coverUri: String? = null,
    val durationMs: Long = 0L,
    val listenedMs: Long = 0L,
    val completed: Boolean = false,
    val playedAt: Long = 0L,
    val origin: String? = null,
) {
    fun isMeaningfulListen(): Boolean {
        if (completed) return true
        if (durationMs > 0L) {
            val minThreshold = minOf(15_000L, durationMs)
            val threshold = (durationMs * 0.30).toLong().coerceIn(minThreshold, durationMs)
            return listenedMs >= threshold
        }
        return listenedMs >= 30_000L
    }
}

@Serializable
data class PlaybackHistorySnapshot(
    val version: Int = 2,
    val entries: List<PlaybackHistoryEntry> = emptyList(),
)

/**
 * Хранит последние 1 000 подтверждённых запусков воспроизведения с метаданными,
 * временем прослушивания и сигналами дослушивания/раннего скипа.
 */
internal class RecentPlaybackHistory(
    scope: CoroutineScope,
    private val read: () -> String? = ::readRecentPlaybackHistory,
    private val write: (String) -> Unit = ::writeRecentPlaybackHistory,
    private val nowMs: () -> Long = ::currentTimeMillis,
) {
    private val lock = Any()
    private val plays = ArrayDeque<PlaybackHistoryEntry>()
    private val lastPlayedAt = HashMap<String, Long>()
    private val lastPlayedByTasteKey = HashMap<String, Long>()
    private var playNumber = 0L
    private val loaded = CompletableDeferred<Unit>()
    private val pendingWrites = Channel<Unit>(Channel.CONFLATED)

    init {
        // The caller and the in-memory history share the same scope dispatcher.
        scope.launch {
            val saved = withContext(DispatcherIO) {
                try {
                    parseSavedEntries(read())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.e("RecentPlaybackHistory", "Не удалось открыть историю воспроизведения", e)
                    emptyList()
                }
            }
            if (saved.isNotEmpty()) {
                synchronized(lock) {
                    val earlyPlays = plays.toList()
                    plays.clear()
                    lastPlayedAt.clear()
                    lastPlayedByTasteKey.clear()
                    playNumber = 0L
                    saved.takeLast(MAX_TRACKS).forEach(::appendEntryLocked)
                    earlyPlays.forEach(::appendEntryLocked)
                }
            }
            loaded.complete(Unit)
            for (signal in pendingWrites) {
                val snapshot = synchronized(lock) { PlaybackHistorySnapshot(entries = plays.toList()) }
                withContext(DispatcherIO) {
                    try {
                        write(compactJson.encodeToString(PlaybackHistorySnapshot.serializer(), snapshot))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.e("RecentPlaybackHistory", "Не удалось сохранить историю воспроизведения", e)
                    }
                }
            }
        }
    }

    suspend fun awaitLoaded() = loaded.await()

    fun close() {
        pendingWrites.close()
    }

    fun record(
        trackId: String,
        track: FullTrackInfo? = null,
        title: String = "",
        artist: String = "",
        coverUri: String? = null,
        durationMs: Long = 0L,
        origin: String? = null,
    ) {
        val cleanId = canonicalId(trackId)
        if (cleanId.isBlank()) return

        val resolvedArtists = track?.artists?.map { it.name.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val resolvedArtist = artist.trim().ifBlank { resolvedArtists.joinToString(", ") }
        val resolvedTitle = title.trim().ifBlank { track?.title?.trim().orEmpty() }
        val resolvedVersion = track?.version?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedAlbum = track?.albums?.firstOrNull()?.title?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedYear = track?.albums?.firstOrNull()?.year?.takeIf { it > 0 }
        val resolvedGenre = track?.albums?.firstOrNull()?.genre?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedCover = coverUri?.trim()?.takeIf { it.isNotEmpty() } ?: track?.coverUri?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedDuration = track?.durationMs?.takeIf { it > 0L } ?: durationMs.coerceAtLeast(0L)
        val tasteKey = primaryTasteKey(resolvedArtist, resolvedArtists, resolvedTitle, resolvedVersion) ?: cleanId
        val now = nowMs()

        val entry = PlaybackHistoryEntry(
            key = tasteKey,
            trackId = cleanId,
            artist = resolvedArtist,
            title = resolvedTitle,
            version = resolvedVersion,
            album = resolvedAlbum,
            year = resolvedYear,
            genre = resolvedGenre,
            coverUri = resolvedCover,
            durationMs = resolvedDuration,
            playedAt = now,
            origin = origin,
        )
        synchronized(lock) {
            val last = plays.lastOrNull()
            if (last != null && last.trackId == cleanId && now - last.playedAt in 0L..DUPLICATE_WINDOW_MS) {
                plays[plays.lastIndex] = last.copy(
                    coverUri = last.coverUri ?: resolvedCover,
                    durationMs = if (last.durationMs > 0L) last.durationMs else resolvedDuration,
                )
            } else {
                appendEntryLocked(entry)
            }
        }
        pendingWrites.trySend(Unit)
    }

    fun recordOutcome(
        trackId: String,
        listenedMs: Long,
        durationMs: Long = 0L,
        completed: Boolean = false,
    ) {
        val cleanId = canonicalId(trackId)
        if (cleanId.isBlank()) return
        val changed = synchronized(lock) {
            val targetIdx = plays.indexOfLast { it.trackId == cleanId || canonicalId(it.trackId) == cleanId }
            if (targetIdx < 0) return@synchronized false
            val current = plays[targetIdx]
            val newDuration = if (durationMs > 0L) durationMs else current.durationMs
            val safeListened = listenedMs.coerceAtLeast(current.listenedMs)
            val newCompleted = current.completed || completed
            if (safeListened == current.listenedMs && newDuration == current.durationMs && newCompleted == current.completed) {
                return@synchronized false
            }
            plays[targetIdx] = current.copy(
                durationMs = newDuration,
                listenedMs = safeListened,
                completed = newCompleted,
            )
            true
        }
        if (changed) {
            pendingWrites.trySend(Unit)
        }
    }

    fun wasPlayedRecently(trackId: String, limit: Int): Boolean = synchronized(lock) {
        val lastPlay = lastPlayedAt[canonicalId(trackId)] ?: return@synchronized false
        playNumber - lastPlay < limit
    }

    fun wasTrackPlayedRecently(track: FullTrackInfo, limit: Int): Boolean = synchronized(lock) {
        val idMatched = listOfNotNull(track.id, track.realId).any { candidate ->
            val lastPlay = lastPlayedAt[canonicalId(candidate)] ?: return@any false
            playNumber - lastPlay < limit
        }
        if (idMatched) return@synchronized true
        val artists = track.artists.map { it.name }
        for (lookupKey in buildTrackTasteLookupKeys(artists.joinToString(", "), track.title, artists, track.version)) {
            val lastPlay = lastPlayedByTasteKey[lookupKey]
            if (lastPlay != null && playNumber - lastPlay < limit) {
                return@synchronized true
            }
        }
        false
    }

    fun latestCoverUri(onlyMeaningfulListens: Boolean = false): String? = synchronized(lock) {
        if (onlyMeaningfulListens) {
            for (i in plays.lastIndex downTo 0) {
                val entry = plays[i]
                if (!entry.isMeaningfulListen()) continue
                val uri = entry.coverUri?.takeIf { it.isNotBlank() }
                if (uri != null) return@synchronized uri
            }
        }
        for (i in plays.lastIndex downTo 0) {
            val uri = plays[i].coverUri?.takeIf { it.isNotBlank() }
            if (uri != null) return@synchronized uri
        }
        null
    }

    fun toUniqueTracksNewestFirst(onlyMeaningfulListens: Boolean = false): List<FullTrackInfo> {
        val snapshot = synchronized(lock) { plays.toList() }
        val seenKeys = HashSet<String>(snapshot.size)
        val seenIds = HashSet<String>(snapshot.size)
        val result = ArrayList<FullTrackInfo>(snapshot.size)
        for (i in snapshot.lastIndex downTo 0) {
            val entry = snapshot[i]
            if (entry.title.isBlank()) continue
            if (onlyMeaningfulListens && !entry.isMeaningfulListen()) continue
            val dedupKey = entry.key.ifBlank { entry.trackId }
            if (dedupKey in seenKeys || entry.trackId in seenIds) continue
            seenKeys.add(dedupKey)
            seenIds.add(entry.trackId)
            val artistList = entry.artist.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { FullArtistInfo(id = 0L, name = it) }
            val albumList = if (!entry.album.isNullOrBlank() || entry.year != null || !entry.genre.isNullOrBlank()) {
                listOf(FullAlbumInfo(id = 0L, title = entry.album.orEmpty(), year = entry.year, genre = entry.genre))
            } else emptyList()
            result.add(
                FullTrackInfo(
                    id = entry.trackId,
                    title = entry.title,
                    version = entry.version,
                    available = true,
                    durationMs = entry.durationMs,
                    artists = artistList,
                    albums = albumList,
                    coverUri = entry.coverUri,
                )
            )
        }
        return result
    }

    fun allEntriesSnapshot(): List<PlaybackHistoryEntry> = synchronized(lock) {
        plays.toList()
    }

    fun artistImplicitScores(
        currentNowMs: Long = nowMs(),
        fatiguedTrackKeys: Set<String> = emptySet(),
    ): Map<String, Float> {
        val snapshot = synchronized(lock) { plays.toList() }
        if (snapshot.isEmpty()) return emptyMap()
        val scores = HashMap<String, Float>()
        for (entry in snapshot) {
            if (entry.artist.isBlank()) continue
            val skipCutoffMs = minOf(60_000L, (entry.durationMs * 0.35).toLong().coerceAtLeast(15_000L))
            val isInstantFlick = !entry.completed &&
                entry.durationMs > 45_000L &&
                entry.listenedMs in 1L until INSTANT_FLICK_MS
            val isEarlySkip = !entry.completed &&
                entry.durationMs > 45_000L &&
                (
                    entry.listenedMs in INSTANT_FLICK_MS..skipCutoffMs ||
                        (entry.listenedMs == 0L && entry.playedAt > 0L && currentNowMs - entry.playedAt >= DUPLICATE_WINDOW_MS)
                    )
            val isFatiguedSkip = (isInstantFlick || isEarlySkip) && entry.key.isNotBlank() && entry.key in fatiguedTrackKeys
            val delta = when {
                entry.completed || (entry.durationMs > 0L && entry.listenedMs >= entry.durationMs * 0.75) -> 0.5f
                isFatiguedSkip -> 0f
                isInstantFlick -> -0.15f
                isEarlySkip -> -0.45f
                else -> 0.1f
            }
            val ageDays = ((currentNowMs - entry.playedAt).coerceAtLeast(0L) / 86_400_000f)
            val recencyFactor = if (entry.playedAt > 0L) 1f / (1f + ageDays / 30f) else 0.7f
            for (rawArtist in entry.artist.split(",")) {
                val norm = normalizeTrackTastePart(rawArtist)
                if (norm.isBlank()) continue
                scores[norm] = (scores[norm] ?: 0f) + delta * recencyFactor
            }
        }
        // Ограничиваем долгосрочный диапазон, чтобы серия пролистываний под другое настроение
        // не «убивала» любимых артистов навсегда (для текущего вайба есть OurWaveSessionMood).
        for (entry in scores.entries) {
            entry.setValue(entry.value.coerceIn(MIN_IMPLICIT_ARTIST_SCORE, MAX_IMPLICIT_ARTIST_SCORE))
        }
        return scores
    }

    fun coListenedArtistPairs(maxGapMs: Long = 20 * 60_000L): List<Pair<String, String>> {
        val snapshot = synchronized(lock) { plays.toList() }
        if (snapshot.size < 2) return emptyList()
        val pairs = ArrayList<Pair<String, String>>()
        var prevArtist: String? = null
        var prevPlayedAt = 0L
        for (entry in snapshot) {
            // Исключаем Офлайн-волну, чтобы её собственные рекомендации не замыкались в петлю самообогащения.
            if (entry.origin == PlaybackHistoryOrigin.OFFLINE_WAVE) {
                prevArtist = null
                continue
            }
            val artist = entry.artist.substringBefore(",").trim()
            if (artist.isEmpty()) continue
            val isPositive = entry.completed ||
                (entry.durationMs > 0L && entry.listenedMs >= entry.durationMs * 0.55) ||
                (entry.durationMs <= 0L && entry.listenedMs >= 60_000L)
            if (!isPositive) {
                prevArtist = null
                continue
            }
            if (prevArtist != null &&
                (entry.playedAt <= 0L || prevPlayedAt <= 0L || (entry.playedAt - prevPlayedAt) in 0L..maxGapMs)
            ) {
                pairs.add(prevArtist to artist)
            }
            prevArtist = artist
            prevPlayedAt = entry.playedAt
        }
        return pairs
    }

    fun lastPlayedAtByTasteKey(): Map<String, Long> = synchronized(lock) {
        if (plays.isEmpty()) return@synchronized emptyMap()
        val result = HashMap<String, Long>(plays.size * 2)
        for (entry in plays) {
            val ts = entry.playedAt
            if (ts <= 0L) continue
            if (entry.key.isNotBlank()) {
                val existing = result[entry.key] ?: 0L
                if (ts > existing) result[entry.key] = ts
            }
            if (entry.title.isNotBlank()) {
                for (k in buildTrackTasteLookupKeys(entry.artist, entry.title, emptyList(), entry.version)) {
                    val existing = result[k] ?: 0L
                    if (ts > existing) result[k] = ts
                }
            }
        }
        result
    }

    private fun parseSavedEntries(raw: String?): List<PlaybackHistoryEntry> {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return if (trimmed.startsWith("[")) {
            compactJson.decodeFromString<List<String>>(trimmed).mapNotNull { id ->
                val clean = canonicalId(id)
                clean.takeIf { it.isNotEmpty() }?.let { PlaybackHistoryEntry(key = it, trackId = it) }
            }
        } else {
            compactJson.decodeFromString(PlaybackHistorySnapshot.serializer(), trimmed).entries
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

    private fun appendEntryLocked(entry: PlaybackHistoryEntry) {
        val cleanId = canonicalId(entry.trackId)
        if (cleanId.isBlank()) return
        val normalizedEntry = if (entry.trackId == cleanId) entry else entry.copy(trackId = cleanId)
        if (plays.size == MAX_TRACKS) {
            val oldestPlay = playNumber - plays.size + 1
            val oldest = plays.removeFirst()
            if (lastPlayedAt[oldest.trackId] == oldestPlay) {
                lastPlayedAt.remove(oldest.trackId)
            }
            for (k in entryTasteKeys(oldest)) {
                if (lastPlayedByTasteKey[k] == oldestPlay) {
                    lastPlayedByTasteKey.remove(k)
                }
            }
        }
        plays.addLast(normalizedEntry)
        val seq = ++playNumber
        lastPlayedAt[cleanId] = seq
        for (k in entryTasteKeys(normalizedEntry)) {
            lastPlayedByTasteKey[k] = seq
        }
    }

    private fun entryTasteKeys(entry: PlaybackHistoryEntry): List<String> {
        if (entry.title.isBlank()) return emptyList()
        val artists = entry.artist.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        return buildTrackTasteLookupKeys(entry.artist, entry.title, artists, entry.version)
    }

    private fun canonicalId(trackId: String): String {
        val id = trackId.trim()
        if (id.isBlank()) return ""
        val ref = parseProviderTrackRef(id)
        if (ref != null) {
            return if (ref.provider == "ym") ref.id else ref.qualified
        }
        val catalogId = id.removePrefix("local:").substringBefore(':').toLongOrNull()
        return catalogId?.takeIf { it > 0 }?.toString() ?: id
    }

    companion object {
        const val MIN_TRACKS = 100
        const val MAX_TRACKS = 1_000
        private const val DUPLICATE_WINDOW_MS = 30_000L
        private const val INSTANT_FLICK_MS = 2_500L
        private const val MIN_IMPLICIT_ARTIST_SCORE = -2.5f
        private const val MAX_IMPLICIT_ARTIST_SCORE = 5.0f

        private val compactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            prettyPrint = false
            isLenient = true
        }
    }
}
