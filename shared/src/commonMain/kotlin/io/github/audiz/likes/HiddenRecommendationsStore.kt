package io.github.audiz.likes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.DispatcherIO
import io.github.audiz.currentTimeMillis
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
data class HiddenTrackEntry(
    val key: String,
    val artist: String = "",
    val title: String = "",
    val sourceIds: Map<String, String> = emptyMap(),
    val hiddenAt: Long = 0L,
)

@Serializable
data class HiddenArtistEntry(
    val key: String,
    val name: String,
    val hiddenAt: Long = 0L,
)

@Serializable
data class HiddenRecommendationsSnapshot(
    val version: Int = 1,
    val tracks: List<HiddenTrackEntry> = emptyList(),
    val artists: List<HiddenArtistEntry> = emptyList(),
)

internal class HiddenRecommendationsStore(
    private val scope: CoroutineScope,
    private val getMusicStoragePath: () -> String,
    private val readStorage: (String) -> String? = ::readTextFile,
    private val writeStorage: (String, String) -> Boolean = ::writeTextFileAtomic,
    private val nowMs: () -> Long = ::currentTimeMillis,
) {
    private val lock = Any()
    private val tracksByKey = LinkedHashMap<String, HiddenTrackEntry>()
    private val trackKeyBySourceRef = HashMap<String, String>()
    private val trackKeyByLookupTaste = HashMap<String, String>()
    private val artistsByKey = LinkedHashMap<String, HiddenArtistEntry>()
    private val loadedSignal = CompletableDeferred<Unit>()
    private val pendingWrites = Channel<Unit>(Channel.CONFLATED)

    private var loadedFromPath: String? = null
    private var writerStarted = false

    var revision by mutableStateOf(0L)
        private set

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

    suspend fun loadFromDisk(force: Boolean = false) {
        startWriterIfNeeded()
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) {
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
                    compactJson.decodeFromString(HiddenRecommendationsSnapshot.serializer(), raw)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e(TAG, "Не удалось прочитать $filePath: ${e.message}", e)
                null
            }
        }

        var changed = false
        synchronized(lock) {
            loadedFromPath = filePath
            if (parsed != null) {
                for (track in parsed.tracks) {
                    if (track.key.isNotBlank() && track.key !in tracksByKey) {
                        tracksByKey[track.key] = track
                        changed = true
                    }
                }
                for (artist in parsed.artists) {
                    val norm = normalizeTrackTastePart(artist.key.ifBlank { artist.name })
                    if (norm.isNotEmpty() && norm !in artistsByKey) {
                        artistsByKey[norm] = artist.copy(key = norm)
                        changed = true
                    }
                }
                if (changed) rebuildIndicesLocked()
            }
        }
        if (changed) revision++
        if (!loadedSignal.isCompleted) loadedSignal.complete(Unit)
    }

    fun isTrackHidden(track: FullTrackInfo): Boolean {
        revision
        val artists = track.artists.map { it.name }
        val lookupKeys = buildTrackTasteLookupKeys(artists.joinToString(", "), track.title, artists, track.version)
        val refs = listOfNotNull(track.id, track.realId).mapNotNull { parseProviderTrackRef(it)?.qualified }
        return synchronized(lock) {
            refs.any { it in trackKeyBySourceRef } || lookupKeys.any { it in trackKeyByLookupTaste }
        }
    }

    fun isArtistHidden(artistName: String?): Boolean {
        revision
        val norm = artistName?.let(::normalizeTrackTastePart).orEmpty()
        if (norm.isEmpty()) return false
        return synchronized(lock) { norm in artistsByKey }
    }

    fun hasHiddenArtist(track: FullTrackInfo): Boolean {
        revision
        val rawNames = track.artists.flatMap { it.name.split(",") }
        return synchronized(lock) {
            if (artistsByKey.isEmpty()) return@synchronized false
            rawNames.any { raw ->
                val norm = normalizeTrackTastePart(raw)
                norm.isNotEmpty() && norm in artistsByKey
            }
        }
    }

    fun isHiddenFromRecommendations(track: FullTrackInfo): Boolean =
        isTrackHidden(track) || hasHiddenArtist(track)

    fun toggleHiddenTrack(track: FullTrackInfo): Boolean {
        startWriterIfNeeded()
        val artists = track.artists.map { it.name }
        val artistLine = artists.joinToString(", ")
        val lookupKeys = buildTrackTasteLookupKeys(artistLine, track.title, artists, track.version)
        val sourceIds = buildMap {
            parseProviderTrackRef(track.id)?.let { put(it.provider, it.id) }
            parseProviderTrackRef(track.realId)?.let { put(it.provider, it.id) }
        }
        val refs = sourceIds.entries.map { "${it.key}:${it.value}" }

        val nowHidden = synchronized(lock) {
            val existingKey = refs.firstNotNullOfOrNull { trackKeyBySourceRef[it] }
                ?: lookupKeys.firstNotNullOfOrNull { trackKeyByLookupTaste[it] }
            if (existingKey != null) {
                tracksByKey.remove(existingKey)
                rebuildIndicesLocked()
                false
            } else {
                val primaryKey = lookupKeys.firstOrNull() ?: refs.firstOrNull() ?: track.id.trim()
                if (primaryKey.isBlank()) return@synchronized false
                tracksByKey[primaryKey] = HiddenTrackEntry(
                    key = primaryKey,
                    artist = artistLine,
                    title = track.title.trim(),
                    sourceIds = sourceIds,
                    hiddenAt = nowMs(),
                )
                rebuildIndicesLocked()
                true
            }
        }
        revision++
        pendingWrites.trySend(Unit)
        return nowHidden
    }

    fun toggleHiddenArtist(artistName: String): Boolean {
        startWriterIfNeeded()
        val cleanName = artistName.trim()
        val norm = normalizeTrackTastePart(cleanName)
        if (norm.isEmpty()) return false
        val nowHidden = synchronized(lock) {
            if (norm in artistsByKey) {
                artistsByKey.remove(norm)
                false
            } else {
                artistsByKey[norm] = HiddenArtistEntry(
                    key = norm,
                    name = cleanName,
                    hiddenAt = nowMs(),
                )
                true
            }
        }
        revision++
        pendingWrites.trySend(Unit)
        return nowHidden
    }

    fun allHiddenArtists(): List<HiddenArtistEntry> {
        revision
        return synchronized(lock) { artistsByKey.values.sortedByDescending { it.hiddenAt } }
    }

    fun allHiddenTracks(): List<HiddenTrackEntry> {
        revision
        return synchronized(lock) { tracksByKey.values.sortedByDescending { it.hiddenAt } }
    }

    private fun rebuildIndicesLocked() {
        trackKeyBySourceRef.clear()
        trackKeyByLookupTaste.clear()
        for ((key, entry) in tracksByKey) {
            for ((provider, id) in entry.sourceIds) {
                if (provider.isNotBlank() && id.isNotBlank()) {
                    trackKeyBySourceRef["$provider:$id"] = key
                }
            }
            val artists = entry.artist.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            for (lookup in buildTrackTasteLookupKeys(entry.artist, entry.title, artists, null)) {
                trackKeyByLookupTaste[lookup] = key
            }
            if (entry.key.isNotBlank()) {
                trackKeyByLookupTaste[entry.key] = key
            }
        }
    }

    private fun flushNow() {
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) return
        val filePath = storagePath(basePath)
        val snapshot = synchronized(lock) {
            HiddenRecommendationsSnapshot(
                tracks = tracksByKey.values.toList(),
                artists = artistsByKey.values.toList(),
            )
        }
        try {
            val encoded = compactJson.encodeToString(HiddenRecommendationsSnapshot.serializer(), snapshot)
            if (!writeStorage(filePath, encoded)) {
                AppLogger.w(TAG, "Не удалось записать $filePath")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.e(TAG, "Ошибка сохранения $filePath: ${e.message}", e)
        }
    }

    companion object {
        private const val TAG = "HiddenRecommendationsStore"

        fun storagePath(musicStoragePath: String): String {
            val normalized = musicStoragePath.trimEnd('/', '\\')
            return "$normalized/playlists/hidden_recommendations.json"
        }

        private val compactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
            prettyPrint = false
            isLenient = true
        }
    }
}
