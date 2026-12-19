package io.github.audiz.wave

import io.github.audiz.DispatcherIO
import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.readTextFile
import io.github.audiz.synchronized
import io.github.audiz.util.AppLogger
import io.github.audiz.writeTextFileAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.min
import kotlin.math.roundToInt

internal fun normalizeGraphArtist(raw: String): String {
    var s = normalizeTrackTastePart(raw)
    if (s.isEmpty()) return ""
    for (sep in GRAPH_COLLAB_SEPARATORS) {
        val idx = s.indexOf(sep)
        if (idx >= 2) {
            s = s.substring(0, idx).trim()
        }
    }
    var stripped = true
    while (stripped) {
        stripped = false
        for (suffix in GRAPH_CHANNEL_SUFFIXES) {
            if (s.endsWith(suffix) && s.length - suffix.length >= 2) {
                s = s.substring(0, s.length - suffix.length).trim()
                stripped = true
            }
        }
    }
    return s
}

internal fun waveGenreFamily(normGenre: String): String = when {
    "metal" in normGenre -> "metal"
    "rock" in normGenre || normGenre in setOf("alternative", "indie", "punk", "grunge", "postpunk") -> "rock"
    normGenre in setOf("newage", "ambient", "chillout", "relax", "classical", "soundtrack", "neoclassical") -> "ambient_newage"
    normGenre in setOf("electronics", "electronic", "trance", "synthwave", "retrowave", "house", "techno", "dnb", "edm", "dance") -> "electronic"
    normGenre in setOf("pop", "ruspop", "disco", "estrada", "rnb", "soul") -> "pop"
    normGenre in setOf("rap", "hiphop", "rusrap") -> "hiphop"
    else -> normGenre
}

internal fun buildDominantGenreFamilyByArtist(likes: Iterable<LikedTrackEntry>): Map<String, String> {
    val genreCountsByArtist = HashMap<String, MutableMap<String, Int>>()
    for (like in likes) {
        val g = like.genre?.let(::normalizeTrackTastePart)?.takeIf { it.isNotEmpty() } ?: continue
        val family = waveGenreFamily(g)
        val artist = normalizeGraphArtist(like.artist.substringBefore(","))
        if (artist.isEmpty()) continue
        val counts = genreCountsByArtist.getOrPut(artist) { HashMap() }
        counts[family] = (counts[family] ?: 0) + 1
    }
    if (genreCountsByArtist.isEmpty()) return emptyMap()
    val dominantFamilyByArtist = HashMap<String, String>(genreCountsByArtist.size)
    for ((artist, counts) in genreCountsByArtist) {
        counts.maxByOrNull { it.value }?.key?.let { dominantFamilyByArtist[artist] = it }
    }
    return dominantFamilyByArtist
}

private val GRAPH_COLLAB_SEPARATORS = listOf(" featuring ", " feat. ", " feat ", " ft. ", " ft ", " with ")
private val GRAPH_CHANNEL_SUFFIXES = listOf(" - topic", " topic", " official", " vevo")
private val EMPTY_INT_ARRAY = IntArray(0)
private val EMPTY_FLOAT_ARRAY = FloatArray(0)

class ArtistSimilarityGraph private constructor(
    private val artistToId: Map<String, Int>,
    private val idToArtist: Array<String>,
    // Массивы соседей каждого узла отсортированы по убыванию веса — это избавляет от боксинга Float
    // и позволяет мгновенно обрывать 2-hop поиск на пороге TWO_HOP_MIN_EDGE.
    private val neighborIds: Array<IntArray>,
    private val neighborWeights: Array<FloatArray>,
) {
    constructor(adjacency: Map<String, Map<String, Float>>) : this(buildFlatPayload(adjacency))

    private constructor(payload: FlatPayload) : this(
        artistToId = payload.artistToId,
        idToArtist = payload.idToArtist,
        neighborIds = payload.neighborIds,
        neighborWeights = payload.neighborWeights,
    )

    fun similarity(artistA: String, artistB: String): Float {
        val a = normalizeGraphArtist(artistA)
        val b = normalizeGraphArtist(artistB)
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        val idA = artistToId[a] ?: return 0f
        val idB = artistToId[b] ?: return 0f
        val direct = maxOf(findDirectWeight(idA, idB), findDirectWeight(idB, idA))
        if (direct > 0f) return direct
        return computeBoundedTwoHop(idA, idB)
    }

    fun isEmpty(): Boolean = artistToId.isEmpty()

    fun mergedWith(extraEdges: Map<String, Map<String, Float>>): ArtistSimilarityGraph {
        if (extraEdges.isEmpty()) return this
        val merged = HashMap<String, MutableMap<String, Float>>(idToArtist.size + extraEdges.size)
        for (i in idToArtist.indices) {
            val ids = neighborIds[i]
            if (ids.isEmpty()) continue
            val weights = neighborWeights[i]
            val map = HashMap<String, Float>(ids.size * 4 / 3 + 1)
            for (k in ids.indices) {
                map[idToArtist[ids[k]]] = weights[k]
            }
            merged[idToArtist[i]] = map
        }
        for ((rawArtist, neighbors) in extraEdges) {
            val artist = normalizeGraphArtist(rawArtist)
            if (artist.isEmpty()) continue
            val target = merged.getOrPut(artist) { HashMap() }
            for ((rawNeighbor, weight) in neighbors) {
                val neighbor = normalizeGraphArtist(rawNeighbor)
                if (neighbor.isEmpty() || neighbor == artist || !weight.isFinite() || weight <= 0f) continue
                val combined = (target[neighbor] ?: 0f) + weight
                target[neighbor] = min(1f, combined)
            }
        }
        return ArtistSimilarityGraph(merged)
    }

    private fun findDirectWeight(fromId: Int, toId: Int): Float {
        val ids = neighborIds[fromId]
        val weights = neighborWeights[fromId]
        for (i in ids.indices) {
            if (ids[i] == toId) return weights[i]
        }
        return 0f
    }

    // Ограниченный 2-hop только по сильным рёбрам: потолок 0.24f не пробивает строгие жанровые гейты (>= 0.30f),
    // исключая протечку чужих жанров через мультижанровых артистов-хабов, но мягко помогает ранжированию орбиты.
    private fun computeBoundedTwoHop(idA: Int, idB: Int): Float {
        var bestProduct = 0f
        val idsA = neighborIds[idA]
        val weightsA = neighborWeights[idA]
        for (i in idsA.indices) {
            val w1 = weightsA[i]
            if (w1 < TWO_HOP_MIN_EDGE) break
            val mid = idsA[i]
            val w2 = maxOf(findDirectWeight(mid, idB), findDirectWeight(idB, mid))
            if (w2 >= TWO_HOP_MIN_EDGE) {
                val prod = w1 * w2
                if (prod > bestProduct) bestProduct = prod
            }
        }
        val idsB = neighborIds[idB]
        val weightsB = neighborWeights[idB]
        for (j in idsB.indices) {
            val w2 = weightsB[j]
            if (w2 < TWO_HOP_MIN_EDGE) break
            val mid = idsB[j]
            val w1 = maxOf(findDirectWeight(idA, mid), findDirectWeight(mid, idA))
            if (w1 >= TWO_HOP_MIN_EDGE) {
                val prod = w1 * w2
                if (prod > bestProduct) bestProduct = prod
            }
        }
        if (bestProduct <= 0f) return 0f
        return min(TWO_HOP_MAX_SIMILARITY, bestProduct * TWO_HOP_DECAY)
    }

    private class FlatPayload(
        val artistToId: Map<String, Int>,
        val idToArtist: Array<String>,
        val neighborIds: Array<IntArray>,
        val neighborWeights: Array<FloatArray>,
    )

    companion object {
        private const val TWO_HOP_MIN_EDGE = 0.35f
        private const val TWO_HOP_DECAY = 0.35f
        private const val TWO_HOP_MAX_SIMILARITY = 0.24f

        val EMPTY = ArtistSimilarityGraph(
            artistToId = emptyMap(),
            idToArtist = emptyArray(),
            neighborIds = emptyArray(),
            neighborWeights = emptyArray(),
        )

        internal fun fromNormalizedNodes(
            artistToId: Map<String, Int>,
            idToArtist: Array<String>,
            neighborIds: Array<IntArray>,
            neighborWeights: Array<FloatArray>,
        ): ArtistSimilarityGraph = if (artistToId.isEmpty()) {
            EMPTY
        } else {
            ArtistSimilarityGraph(artistToId, idToArtist, neighborIds, neighborWeights)
        }

        private fun buildFlatPayload(adjacency: Map<String, Map<String, Float>>): FlatPayload {
            if (adjacency.isEmpty()) {
                return FlatPayload(emptyMap(), emptyArray(), emptyArray(), emptyArray())
            }
            val normalized = HashMap<String, MutableMap<String, Float>>(adjacency.size)
            val indexMap = HashMap<String, Int>(adjacency.size * 2)
            val artists = ArrayList<String>(adjacency.size)

            fun register(name: String): String {
                val existingIdx = indexMap[name]
                if (existingIdx != null) return artists[existingIdx]
                indexMap[name] = artists.size
                artists.add(name)
                return name
            }

            for ((rawA, rawNeighbors) in adjacency) {
                val a = normalizeGraphArtist(rawA)
                if (a.isEmpty()) continue
                val canonA = register(a)
                val target = normalized.getOrPut(canonA) { HashMap() }
                for ((rawB, w) in rawNeighbors) {
                    if (!w.isFinite() || w <= 0f) continue
                    val b = normalizeGraphArtist(rawB)
                    if (b.isEmpty() || b == canonA) continue
                    val canonB = register(b)
                    val clamped = w.coerceIn(0f, 1f)
                    val prev = target[canonB] ?: 0f
                    if (clamped > prev) target[canonB] = clamped
                }
            }
            if (artists.isEmpty()) {
                return FlatPayload(emptyMap(), emptyArray(), emptyArray(), emptyArray())
            }
            val idToArtist = artists.toTypedArray()
            val allIds = Array(idToArtist.size) { EMPTY_INT_ARRAY }
            val allWeights = Array(idToArtist.size) { EMPTY_FLOAT_ARRAY }

            for (i in idToArtist.indices) {
                val map = normalized[idToArtist[i]]
                if (map.isNullOrEmpty()) continue
                val packed = packSortedNeighbors(map, indexMap)
                allIds[i] = packed.first
                allWeights[i] = packed.second
            }
            return FlatPayload(indexMap, idToArtist, allIds, allWeights)
        }

        internal fun packSortedNeighbors(
            neighbors: Map<String, Float>,
            indexMap: Map<String, Int>,
        ): Pair<IntArray, FloatArray> {
            val size = neighbors.size
            if (size == 0) return EMPTY_INT_ARRAY to EMPTY_FLOAT_ARRAY
            val ids = IntArray(size)
            val weights = FloatArray(size)
            var count = 0
            for ((nbr, w) in neighbors) {
                val idx = indexMap[nbr] ?: continue
                ids[count] = idx
                weights[count] = w
                count++
            }
            if (count == 0) return EMPTY_INT_ARRAY to EMPTY_FLOAT_ARRAY
            val finalIds = if (count == size) ids else ids.copyOf(count)
            val finalWeights = if (count == size) weights else weights.copyOf(count)
            // Insertion sort на коротких массивах (<= 30 соседей) работает без единой аллокации объектов Pair/List.
            for (i in 1 until count) {
                val keyW = finalWeights[i]
                val keyId = finalIds[i]
                var j = i - 1
                while (j >= 0 && finalWeights[j] < keyW) {
                    finalWeights[j + 1] = finalWeights[j]
                    finalIds[j + 1] = finalIds[j]
                    j--
                }
                finalWeights[j + 1] = keyW
                finalIds[j + 1] = keyId
            }
            return finalIds to finalWeights
        }
    }
}

internal object OfflineWaveMetadataTools {

    fun buildPlaylistCoOccurrenceEdges(
        playlists: List<LocalPlaylist>,
        downloadedTracks: List<FullTrackInfo>,
    ): Map<String, Map<String, Float>> {
        if (playlists.isEmpty() || downloadedTracks.isEmpty()) return emptyMap()
        val artistByPath = HashMap<String, String>(downloadedTracks.size * 2)
        for (track in downloadedTracks) {
            val primaryArtist = normalizeGraphArtist(track.artists.firstOrNull()?.name.orEmpty())
            if (primaryArtist.isEmpty()) continue
            val pathFromId = track.id.removePrefix("local:")
            if (pathFromId.isNotBlank()) artistByPath[pathFromId] = primaryArtist
            track.realId?.removePrefix("local:")?.takeIf { it.isNotBlank() }?.let {
                artistByPath[it] = primaryArtist
            }
        }
        if (artistByPath.isEmpty()) return emptyMap()

        val raw = HashMap<String, MutableMap<String, Float>>()
        for (playlist in playlists) {
            if (playlist.sourceKey == "likes" || playlist.sourceKey == "history") continue
            val uniqueArtists = LinkedHashSet<String>()
            for (path in playlist.trackPaths) {
                val clean = path.removePrefix("local:")
                val artist = artistByPath[clean] ?: continue
                uniqueArtists.add(artist)
            }
            if (uniqueArtists.size !in 2..60) continue
            val edgeWeight = (1.6f / uniqueArtists.size.toFloat()).coerceIn(0.12f, 0.45f)
            val list = uniqueArtists.toList()
            for (i in list.indices) {
                val a = list[i]
                val neighborsA = raw.getOrPut(a) { HashMap() }
                for (j in i + 1 until list.size) {
                    val b = list[j]
                    neighborsA[b] = min(1f, (neighborsA[b] ?: 0f) + edgeWeight)
                    val neighborsB = raw.getOrPut(b) { HashMap() }
                    neighborsB[a] = min(1f, (neighborsB[a] ?: 0f) + edgeWeight)
                }
            }
        }
        return raw
    }

    fun buildHistoryCoListeningEdges(
        pairs: List<Pair<String, String>>,
    ): Map<String, Map<String, Float>> {
        if (pairs.isEmpty()) return emptyMap()
        val raw = HashMap<String, MutableMap<String, Float>>()
        for ((rawA, rawB) in pairs) {
            val a = normalizeGraphArtist(rawA)
            val b = normalizeGraphArtist(rawB)
            if (a.isEmpty() || b.isEmpty() || a == b) continue
            val na = raw.getOrPut(a) { HashMap() }
            na[b] = min(1f, (na[b] ?: 0f) + 0.25f)
            val nb = raw.getOrPut(b) { HashMap() }
            nb[a] = min(1f, (nb[a] ?: 0f) + 0.25f)
        }
        return raw
    }

    fun enrichLocalTracksMetadata(
        tracks: List<FullTrackInfo>,
        likes: List<LikedTrackEntry>,
        historyTracks: List<FullTrackInfo>,
    ): List<FullTrackInfo> {
        if (tracks.isEmpty() || (likes.isEmpty() && historyTracks.isEmpty())) return tracks

        data class TrackMeta(val genre: String?, val year: Int?)

        val metaByTasteKey = HashMap<String, TrackMeta>(likes.size * 2 + historyTracks.size)
        val genreCountsByArtist = HashMap<String, MutableMap<String, Int>>()

        fun recordArtistGenre(rawArtist: String, rawGenre: String?) {
            val artist = normalizeTrackTastePart(rawArtist)
            val genre = rawGenre?.trim()?.takeIf { it.isNotEmpty() } ?: return
            if (artist.isEmpty()) return
            val counts = genreCountsByArtist.getOrPut(artist) { HashMap() }
            counts[genre] = (counts[genre] ?: 0) + 1
        }

        for (entry in likes) {
            val g = entry.genre?.trim()?.takeIf { it.isNotEmpty() }
            val y = entry.year?.takeIf { it > 1900 }
            if (g != null || y != null) {
                val meta = TrackMeta(g, y)
                val keys = buildTrackTasteLookupKeys(entry.artist, entry.title, emptyList(), entry.version)
                for (k in keys) {
                    if (k !in metaByTasteKey) metaByTasteKey[k] = meta
                }
                val primary = entry.artist.substringBefore(",")
                recordArtistGenre(primary, g)
            }
        }

        for (hist in historyTracks) {
            val album = hist.albums.firstOrNull()
            val g = album?.genre?.trim()?.takeIf { it.isNotEmpty() }
            val y = album?.year?.takeIf { it > 1900 }
            if (g != null || y != null) {
                val meta = TrackMeta(g, y)
                for (k in OurWaveRanker.trackTasteKeys(hist)) {
                    if (k !in metaByTasteKey) metaByTasteKey[k] = meta
                }
            }
        }

        val dominantGenreByArtist = HashMap<String, String>(genreCountsByArtist.size)
        for ((artist, counts) in genreCountsByArtist) {
            counts.maxByOrNull { it.value }?.key?.let { dominantGenreByArtist[artist] = it }
        }

        return tracks.map { track ->
            val existingAlbum = track.albums.firstOrNull()
            val hasGenre = !existingAlbum?.genre.isNullOrBlank()
            val hasYear = (existingAlbum?.year ?: 0) > 1900
            if (hasGenre && hasYear) return@map track

            var matchedMeta: TrackMeta? = null
            for (k in OurWaveRanker.trackTasteKeys(track)) {
                val found = metaByTasteKey[k]
                if (found != null) {
                    matchedMeta = found
                    break
                }
            }
            val primaryArtist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
            val resolvedGenre = existingAlbum?.genre?.takeIf { it.isNotBlank() }
                ?: matchedMeta?.genre
                ?: dominantGenreByArtist[primaryArtist]
            val resolvedYear = existingAlbum?.year?.takeIf { it > 1900 }
                ?: matchedMeta?.year

            if (resolvedGenre == null && resolvedYear == null) {
                track
            } else {
                val updatedAlbum = if (existingAlbum != null) {
                    existingAlbum.copy(genre = resolvedGenre, year = resolvedYear)
                } else {
                    FullAlbumInfo(id = 0L, title = "", year = resolvedYear, genre = resolvedGenre)
                }
                val updatedAlbums = if (track.albums.isEmpty()) {
                    listOf(updatedAlbum)
                } else {
                    listOf(updatedAlbum) + track.albums.drop(1)
                }
                track.copy(albums = updatedAlbums)
            }
        }
    }
}

// Дефолт version = 1 обязателен при encodeDefaults = false: исторические v1-файлы не содержали поля version,
// а начиная с v2/v3 версия всегда отличается от дефолта и явно сериализуется в JSON.
@Serializable
private data class ArtistSimilaritySnapshot(
    val version: Int = 1,
    val artists: List<String> = emptyList(),
    // В v3 для каждого артиста i хранится плоский IntArray пар [neighborIndex, weightPermille, ...],
    // что устраняет ~80 000 дубликатов строковых ключей при парсинге и уменьшает файл в 3–4 раза.
    val packedEdges: List<IntArray> = emptyList(),
    // Поле чтения legacy-файлов v1 и v2; при сохранении v3 остаётся пустым и не пишется на диск.
    val edges: Map<String, Map<String, Float>> = emptyMap(),
)

internal class ArtistSimilarityStore(
    private val scope: CoroutineScope,
    private val getMusicStoragePath: () -> String,
    private val readStorage: (String) -> String? = ::readTextFile,
    private val writeStorage: (String, String) -> Boolean = ::writeTextFileAtomic,
    private val coreArtistsProvider: () -> Set<String> = ::emptySet,
    private val writeDebounceMs: Long = DEFAULT_WRITE_DEBOUNCE_MS,
) {
    private class ArtistNode(
        val neighbors: HashMap<String, Float> = HashMap(),
        var lastTouchedGen: Long = 0L,
    )

    private val lock = Any()
    private val nodes = HashMap<String, ArtistNode>()
    private val canonicalStrings = HashMap<String, String>()
    private val loadedSignal = CompletableDeferred<Unit>()
    private val pendingWrites = Channel<Unit>(Channel.CONFLATED)

    private var touchGeneration: Long = 0L
    private var cachedSnapshot: ArtistSimilarityGraph? = null
    private var dirtyForDisk = false
    private var loadedFromPath: String? = null
    private var writerStarted = false

    private fun startWriterIfNeeded() {
        synchronized(lock) {
            if (writerStarted) return
            writerStarted = true
        }
        scope.launch(DispatcherIO) {
            for (signal in pendingWrites) {
                if (writeDebounceMs > 0L) {
                    delay(writeDebounceMs)
                    pendingWrites.tryReceive()
                }
                flushIfDirty()
            }
        }
    }

    suspend fun awaitLoaded() = loadedSignal.await()

    fun close() {
        pendingWrites.close()
        flushIfDirty()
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
                    compactJson.decodeFromString(ArtistSimilaritySnapshot.serializer(), raw)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Не удалось прочитать $filePath: ${e.message}")
                null
            }
        }

        val protectedCore = if (parsed != null) resolveNormalizedCoreArtists() else emptySet()
        var migrated = false
        synchronized(lock) {
            if (force || (loadedFromPath != null && loadedFromPath != filePath)) {
                nodes.clear()
                canonicalStrings.clear()
                touchGeneration = 0L
            }
            loadedFromPath = filePath
            if (parsed != null) {
                if (parsed.version >= CURRENT_VERSION && parsed.artists.isNotEmpty()) {
                    loadPackedV3Locked(parsed)
                } else if (parsed.edges.isNotEmpty()) {
                    migrated = true
                    val scale = if (parsed.version < 2) V1_TO_V2_DEFLATION_SCALE else 1f
                    loadLegacyEdgesLocked(parsed.edges, scale)
                } else if (parsed.version < CURRENT_VERSION) {
                    migrated = true
                }
                trimAllNeighborsLocked()
                pruneArtistsLocked(protectedCore, maxArtists = MAX_ARTISTS)
                cachedSnapshot = null
            }
        }
        if (migrated) scheduleFlush()
        if (!loadedSignal.isCompleted) loadedSignal.complete(Unit)
    }

    private fun loadPackedV3Locked(parsed: ArtistSimilaritySnapshot) {
        val rawArtists = parsed.artists
        val resolved = Array(rawArtists.size) { idx ->
            val norm = normalizeGraphArtist(rawArtists[idx])
            if (norm.isEmpty()) "" else internLocked(norm)
        }
        val limit = min(resolved.size, parsed.packedEdges.size)
        for (i in 0 until limit) {
            val a = resolved[i]
            if (a.isEmpty()) continue
            val packed = parsed.packedEdges[i]
            if (packed.size < 2) continue
            var nodeA: ArtistNode? = null
            var k = 0
            while (k + 1 < packed.size) {
                val nbrIdx = packed[k]
                val permille = packed[k + 1]
                k += 2
                if (nbrIdx !in resolved.indices) continue
                val b = resolved[nbrIdx]
                if (b.isEmpty() || b == a) continue
                val weight = roundWeight(permille / 1000f)
                if (weight >= MIN_EDGE_WEIGHT) {
                    val target = nodeA ?: nodes.getOrPut(a) { ArtistNode() }.also { nodeA = it }
                    val prev = target.neighbors[b] ?: 0f
                    if (weight > prev) target.neighbors[b] = weight
                }
            }
        }
    }

    private fun loadLegacyEdgesLocked(
        legacyEdges: Map<String, Map<String, Float>>,
        scale: Float,
    ) {
        for ((rawA, neighbors) in legacyEdges) {
            val normA = normalizeGraphArtist(rawA)
            if (normA.isEmpty()) continue
            val a = internLocked(normA)
            var nodeA: ArtistNode? = null
            for ((rawB, w) in neighbors) {
                if (!w.isFinite() || w <= 0f) continue
                val normB = normalizeGraphArtist(rawB)
                if (normB.isEmpty() || normB == a) continue
                val adjusted = roundWeight(w.coerceIn(0f, 1f) * scale)
                if (adjusted >= MIN_EDGE_WEIGHT) {
                    val b = internLocked(normB)
                    val target = nodeA ?: nodes.getOrPut(a) { ArtistNode() }.also { nodeA = it }
                    val prev = target.neighbors[b] ?: 0f
                    if (adjusted > prev) target.neighbors[b] = adjusted
                }
            }
        }
    }

    fun recordRadioBatch(
        seedArtist: String,
        candidateArtists: Collection<String>,
        weightScaleForCandidate: ((String) -> Float)? = null,
    ) {
        val seed = normalizeGraphArtist(seedArtist)
        if (seed.isEmpty() || candidateArtists.isEmpty()) return
        val firstRankByArtist = LinkedHashMap<String, Int>()
        var idx = 0
        for (raw in candidateArtists) {
            val norm = normalizeGraphArtist(raw)
            if (norm.isNotEmpty() && norm != seed && norm !in firstRankByArtist) {
                firstRankByArtist[norm] = idx
            }
            idx++
        }
        if (firstRankByArtist.isEmpty()) return

        var changed = false
        var needsArtistPrune = false
        synchronized(lock) {
            val gen = ++touchGeneration
            val touched = HashSet<String>(firstRankByArtist.size + 1)
            for ((cand, rank) in firstRankByArtist) {
                val rankIncrement = when {
                    rank < 3 -> RADIO_EDGE_TOP_INCREMENT
                    rank < 7 -> RADIO_EDGE_MID_INCREMENT
                    rank < 12 -> RADIO_EDGE_LOW_INCREMENT
                    else -> RADIO_EDGE_TAIL_INCREMENT
                }
                val scale = weightScaleForCandidate?.invoke(cand)?.coerceIn(0.15f, 1f) ?: 1f
                if (addBidirectionalEdgeLocked(seed, cand, rankIncrement * scale, gen, touched)) {
                    changed = true
                }
            }
            if (changed) {
                trimNeighborsForLocked(touched)
                cachedSnapshot = null
                needsArtistPrune = nodes.size > PRUNE_TRIGGER_ARTISTS
            }
        }
        if (needsArtistPrune) {
            pruneArtistsWithCore()
        }
        if (changed) scheduleFlush()
    }

    fun reinforcePositiveVibe(
        anchorArtists: Collection<String>,
        targetArtist: String,
        liked: Boolean,
        weightScaleForAnchor: ((anchorNorm: String, targetNorm: String) -> Float)? = null,
    ) {
        val target = normalizeGraphArtist(targetArtist)
        if (target.isEmpty() || anchorArtists.isEmpty()) return
        val baseIncrement = if (liked) LOCKED_LIKE_INCREMENT else LOCKED_COMPLETE_INCREMENT
        val uniqueAnchors = LinkedHashSet<String>(anchorArtists.size)
        for (raw in anchorArtists) {
            val norm = normalizeGraphArtist(raw)
            if (norm.isNotEmpty() && norm != target) uniqueAnchors.add(norm)
        }
        if (uniqueAnchors.isEmpty()) return

        var changed = false
        var needsArtistPrune = false
        synchronized(lock) {
            val gen = ++touchGeneration
            val touched = HashSet<String>(uniqueAnchors.size + 1)
            for (anchor in uniqueAnchors) {
                val scale = weightScaleForAnchor?.invoke(anchor, target)?.coerceIn(0.15f, 1f) ?: 1f
                if (addBidirectionalEdgeLocked(anchor, target, baseIncrement * scale, gen, touched)) {
                    changed = true
                }
            }
            if (changed) {
                trimNeighborsForLocked(touched)
                cachedSnapshot = null
                needsArtistPrune = nodes.size > PRUNE_TRIGGER_ARTISTS
            }
        }
        if (needsArtistPrune) {
            pruneArtistsWithCore()
        }
        if (changed) scheduleFlush()
    }

    fun weakenEdge(anchorArtist: String, skippedArtist: String, factor: Float = SKIP_WEAKEN_FACTOR) {
        weakenAnchorEdges(listOf(anchorArtist), skippedArtist, factor)
    }

    fun weakenAnchorEdges(
        anchorArtists: Collection<String>,
        skippedArtist: String,
        factor: Float = SKIP_WEAKEN_FACTOR,
    ) {
        val skipped = normalizeGraphArtist(skippedArtist)
        if (skipped.isEmpty() || anchorArtists.isEmpty()) return
        val clampedFactor = factor.coerceIn(0.1f, 0.95f)
        var changed = false
        synchronized(lock) {
            for (rawAnchor in anchorArtists) {
                val anchor = normalizeGraphArtist(rawAnchor)
                if (anchor.isEmpty() || anchor == skipped) continue
                if (weakenDirectedLocked(anchor, skipped, clampedFactor)) changed = true
                if (weakenDirectedLocked(skipped, anchor, clampedFactor)) changed = true
            }
            if (changed) cachedSnapshot = null
        }
        if (changed) scheduleFlush()
    }

    private fun weakenDirectedLocked(from: String, to: String, factor: Float): Boolean {
        val node = nodes[from] ?: return false
        val prev = node.neighbors[to] ?: return false
        val next = roundWeight(prev * factor)
        if (next < MIN_EDGE_WEIGHT) {
            node.neighbors.remove(to)
            if (node.neighbors.isEmpty()) {
                nodes.remove(from)
                removeCanonicalIfOrphanedLocked(from)
            }
            return true
        }
        node.neighbors[to] = next
        return prev - next > 0.005f
    }

    fun recordStationBatch(artistsInOrder: List<String>) {
        val cleaned = artistsInOrder
            .map(::normalizeGraphArtist)
            .filter { it.isNotEmpty() }
        if (cleaned.size < 2) return

        var changed = false
        var needsArtistPrune = false
        synchronized(lock) {
            val gen = ++touchGeneration
            val touched = HashSet<String>(cleaned.size)
            for (i in 0 until cleaned.lastIndex) {
                val a = cleaned[i]
                val b = cleaned[i + 1]
                if (a != b && addBidirectionalEdgeLocked(a, b, STATION_EDGE_INCREMENT, gen, touched)) {
                    changed = true
                }
            }
            if (changed) {
                trimNeighborsForLocked(touched)
                cachedSnapshot = null
                needsArtistPrune = nodes.size > PRUNE_TRIGGER_ARTISTS
            }
        }
        if (needsArtistPrune) {
            pruneArtistsWithCore()
        }
        if (changed) scheduleFlush()
    }

    fun snapshotGraph(): ArtistSimilarityGraph = synchronized(lock) {
        cachedSnapshot?.let { return@synchronized it }
        if (nodes.isEmpty()) {
            cachedSnapshot = ArtistSimilarityGraph.EMPTY
            return@synchronized ArtistSimilarityGraph.EMPTY
        }
        val indexMap = HashMap<String, Int>(nodes.size * 4 / 3 + 1)
        val artists = ArrayList<String>(nodes.size)

        fun register(canonName: String) {
            if (canonName !in indexMap) {
                indexMap[canonName] = artists.size
                artists.add(canonName)
            }
        }

        for ((artist, node) in nodes) {
            if (node.neighbors.isEmpty()) continue
            register(artist)
            for (nbr in node.neighbors.keys) {
                register(nbr)
            }
        }
        if (artists.isEmpty()) {
            cachedSnapshot = ArtistSimilarityGraph.EMPTY
            return@synchronized ArtistSimilarityGraph.EMPTY
        }
        val idToArtist = artists.toTypedArray()
        val neighborIds = Array(idToArtist.size) { EMPTY_INT_ARRAY }
        val neighborWeights = Array(idToArtist.size) { EMPTY_FLOAT_ARRAY }
        for (i in idToArtist.indices) {
            val node = nodes[idToArtist[i]] ?: continue
            if (node.neighbors.isEmpty()) continue
            val packed = ArtistSimilarityGraph.packSortedNeighbors(node.neighbors, indexMap)
            neighborIds[i] = packed.first
            neighborWeights[i] = packed.second
        }
        ArtistSimilarityGraph.fromNormalizedNodes(indexMap, idToArtist, neighborIds, neighborWeights)
            .also { cachedSnapshot = it }
    }

    fun artistCount(): Int = synchronized(lock) { nodes.count { it.value.neighbors.isNotEmpty() } }

    fun exportEdges(): Map<String, Map<String, Float>> = synchronized(lock) {
        val copy = LinkedHashMap<String, Map<String, Float>>(nodes.size)
        for ((artist, node) in nodes) {
            if (node.neighbors.isNotEmpty()) {
                copy[artist] = HashMap(node.neighbors)
            }
        }
        copy
    }

    fun mergeEdges(remoteEdges: Map<String, Map<String, Float>>): Int {
        if (remoteEdges.isEmpty()) return 0
        val protectedCore = resolveNormalizedCoreArtists()
        var updatedCount = 0
        synchronized(lock) {
            val gen = ++touchGeneration
            val touched = HashSet<String>()
            for ((rawA, neighbors) in remoteEdges) {
                val normA = normalizeGraphArtist(rawA)
                if (normA.isEmpty()) continue
                val a = internLocked(normA)
                var nodeA: ArtistNode? = null
                for ((rawB, w) in neighbors) {
                    if (!w.isFinite() || w <= 0f) continue
                    val normB = normalizeGraphArtist(rawB)
                    if (normB.isEmpty() || normB == a) continue
                    val clamped = roundWeight(w.coerceIn(0f, 1f))
                    if (clamped < MIN_EDGE_WEIGHT) continue
                    val b = internLocked(normB)
                    val target = nodeA ?: nodes.getOrPut(a) { ArtistNode() }.also { nodeA = it }
                    val prev = target.neighbors[b] ?: 0f
                    if (clamped - prev > 0.005f) {
                        target.neighbors[b] = clamped
                        target.lastTouchedGen = gen
                        touched.add(a)
                        updatedCount++
                    }
                }
            }
            if (updatedCount > 0) {
                trimNeighborsForLocked(touched)
                pruneArtistsLocked(protectedCore, maxArtists = MAX_ARTISTS)
                cachedSnapshot = null
            }
        }
        if (updatedCount > 0) scheduleFlush()
        return updatedCount
    }

    private fun addBidirectionalEdgeLocked(
        normA: String,
        normB: String,
        increment: Float,
        gen: Long,
        touched: MutableSet<String>,
    ): Boolean {
        if (increment <= 0f) return false
        val a = internLocked(normA)
        val b = internLocked(normB)
        val updatedA = updateDirectedLocked(a, b, increment, gen, touched)
        val updatedB = updateDirectedLocked(b, a, increment, gen, touched)
        if (!updatedA && !updatedB) {
            removeCanonicalIfOrphanedLocked(a)
            removeCanonicalIfOrphanedLocked(b)
        }
        return updatedA || updatedB
    }

    private fun updateDirectedLocked(
        from: String,
        to: String,
        increment: Float,
        gen: Long,
        touched: MutableSet<String>,
    ): Boolean {
        val existingNode = nodes[from]
        val prev = existingNode?.neighbors?.get(to) ?: 0f
        val next = roundWeight(prev + (1f - prev) * increment)
        // Не создаём узлы-однодневки для слабых хвостов радио (< MIN_EDGE_WEIGHT), которые раньше забивали
        // лимит артистов в памяти, хотя всё равно отбрасывались бы при следующей загрузке с диска.
        if (next < MIN_EDGE_WEIGHT) return false
        val node = existingNode ?: ArtistNode().also { nodes[from] = it }
        val changed = next - prev > 0.005f
        node.neighbors[to] = next
        node.lastTouchedGen = gen
        touched.add(from)
        return changed
    }

    // Запрашиваем coreArtistsProvider строго вне lock, чтобы исключить вложенный захват локов с LikedTracksStore/TrackPlayStatsStore.
    private fun pruneArtistsWithCore() {
        val protectedCore = resolveNormalizedCoreArtists()
        synchronized(lock) {
            if (nodes.size > MAX_ARTISTS) {
                pruneArtistsLocked(protectedCore, maxArtists = MAX_ARTISTS)
                cachedSnapshot = null
            }
        }
    }

    private fun resolveNormalizedCoreArtists(): Set<String> {
        val raw = try {
            coreArtistsProvider()
        } catch (_: Throwable) {
            emptySet()
        }
        if (raw.isEmpty()) return emptySet()
        val result = HashSet<String>(raw.size)
        for (name in raw) {
            val norm = normalizeGraphArtist(name)
            if (norm.isNotEmpty()) result.add(norm)
        }
        return result
    }

    private fun pruneArtistsLocked(protectedCore: Set<String>, maxArtists: Int) {
        val emptyKeys = nodes.entries.filter { it.value.neighbors.isEmpty() }.map { it.key }
        for (k in emptyKeys) {
            nodes.remove(k)
        }
        if (nodes.size <= maxArtists) return
        val toDropCount = nodes.size - maxArtists
        val currentGen = touchGeneration
        val weakestKeys = nodes.entries
            .map { (artist, node) ->
                artist to retentionScoreLocked(artist, node, currentGen, protectedCore)
            }
            .sortedBy { it.second }
            .take(toDropCount)
            .mapTo(HashSet(toDropCount * 4 / 3 + 1)) { it.first }

        for (dropped in weakestKeys) {
            nodes.remove(dropped)
        }
        val becameEmpty = ArrayList<String>()
        for ((artist, node) in nodes) {
            for (dropped in weakestKeys) {
                node.neighbors.remove(dropped)
            }
            if (node.neighbors.isEmpty()) {
                becameEmpty.add(artist)
            }
        }
        for (orphan in becameEmpty) {
            nodes.remove(orphan)
        }
        rebuildCanonicalPoolLocked()
    }

    // Ядро вкуса (лайки + мягкие лайки) защищено от вытеснения радио-периферией, а свежие узлы получают
    // временный бонус выживания, чтобы новые артисты успевали набрать связи за несколько батчей.
    private fun retentionScoreLocked(
        artist: String,
        node: ArtistNode,
        currentGen: Long,
        protectedCore: Set<String>,
    ): Float {
        var score = 0f
        for (w in node.neighbors.values) {
            score += w
        }
        if (artist in protectedCore) {
            score += CORE_ARTIST_RETENTION_BOOST
        }
        if (node.lastTouchedGen > 0L && currentGen >= node.lastTouchedGen) {
            val age = currentGen - node.lastTouchedGen
            if (age < NEWCOMER_GRACE_GENERATIONS) {
                val freshness = 1f - age.toFloat() / NEWCOMER_GRACE_GENERATIONS.toFloat()
                score += NEWCOMER_MAX_BONUS * freshness
            }
        }
        return score
    }

    private fun trimAllNeighborsLocked() {
        for (node in nodes.values) {
            trimNodeNeighborsLocked(node)
        }
    }

    private fun trimNeighborsForLocked(touchedArtists: Set<String>) {
        for (artist in touchedArtists) {
            val node = nodes[artist] ?: continue
            trimNodeNeighborsLocked(node)
        }
    }

    private fun trimNodeNeighborsLocked(node: ArtistNode) {
        val neighbors = node.neighbors
        if (neighbors.size <= MAX_NEIGHBORS_PER_ARTIST) return
        // Материализуем пары до clear(): в Kotlin/Native Map.Entry ссылается на backing map
        // и после clear() падает с ConcurrentModificationException.
        val top = neighbors.entries
            .map { it.key to it.value }
            .sortedByDescending { it.second }
            .take(MAX_NEIGHBORS_PER_ARTIST)
        neighbors.clear()
        for ((k, v) in top) {
            neighbors[k] = v
        }
    }

    private fun internLocked(norm: String): String = canonicalStrings.getOrPut(norm) { norm }

    private fun removeCanonicalIfOrphanedLocked(artist: String) {
        if (artist in nodes) return
        for (node in nodes.values) {
            if (artist in node.neighbors) return
        }
        canonicalStrings.remove(artist)
    }

    private fun rebuildCanonicalPoolLocked() {
        canonicalStrings.clear()
        for ((artist, node) in nodes) {
            canonicalStrings[artist] = artist
            for (nbr in node.neighbors.keys) {
                canonicalStrings[nbr] = nbr
            }
        }
    }

    private fun scheduleFlush() {
        synchronized(lock) {
            dirtyForDisk = true
        }
        startWriterIfNeeded()
        pendingWrites.trySend(Unit)
    }

    private fun flushIfDirty() {
        val basePath = getMusicStoragePath().trim()
        if (basePath.isBlank()) return
        val snapshot = synchronized(lock) {
            if (!dirtyForDisk) return
            dirtyForDisk = false
            buildCompactSnapshotLocked()
        }
        val filePath = storagePath(basePath)
        try {
            val encoded = compactJson.encodeToString(ArtistSimilaritySnapshot.serializer(), snapshot)
            if (!writeStorage(filePath, encoded)) {
                synchronized(lock) { dirtyForDisk = true }
            }
        } catch (e: Throwable) {
            synchronized(lock) { dirtyForDisk = true }
            AppLogger.w(TAG, "Не удалось сохранить $filePath: ${e.message}")
        }
    }

    private fun buildCompactSnapshotLocked(): ArtistSimilaritySnapshot {
        if (nodes.isEmpty()) {
            return ArtistSimilaritySnapshot(version = CURRENT_VERSION)
        }
        val indexMap = HashMap<String, Int>(nodes.size * 4 / 3 + 1)
        val artists = ArrayList<String>(nodes.size)

        fun register(name: String) {
            if (name !in indexMap) {
                indexMap[name] = artists.size
                artists.add(name)
            }
        }

        for ((artist, node) in nodes) {
            if (node.neighbors.isEmpty()) continue
            register(artist)
            for (nbr in node.neighbors.keys) {
                register(nbr)
            }
        }
        if (artists.isEmpty()) {
            return ArtistSimilaritySnapshot(version = CURRENT_VERSION)
        }
        val packedList = ArrayList<IntArray>(artists.size)
        for (i in artists.indices) {
            val node = nodes[artists[i]]
            if (node == null || node.neighbors.isEmpty()) {
                packedList.add(EMPTY_INT_ARRAY)
                continue
            }
            val packed = IntArray(node.neighbors.size * 2)
            var pos = 0
            for ((nbr, w) in node.neighbors) {
                val nbrIdx = indexMap[nbr] ?: continue
                val permille = (w * 1000f).roundToInt().coerceIn(1, 1000)
                packed[pos++] = nbrIdx
                packed[pos++] = permille
            }
            packedList.add(if (pos == packed.size) packed else packed.copyOf(pos))
        }
        return ArtistSimilaritySnapshot(
            version = CURRENT_VERSION,
            artists = artists,
            packedEdges = packedList,
        )
    }

    companion object {
        private const val TAG = "ArtistSimilarityStore"
        private const val FILE_NAME = "artist_similarity.json"
        internal const val CURRENT_VERSION = 3
        internal const val MAX_ARTISTS = 3_200
        internal const val PRUNE_TRIGGER_ARTISTS = 3_360
        internal const val MAX_NEIGHBORS_PER_ARTIST = 30

        private const val DEFAULT_WRITE_DEBOUNCE_MS = 1_500L
        private const val V1_TO_V2_DEFLATION_SCALE = 0.65f
        private const val RADIO_EDGE_TOP_INCREMENT = 0.24f
        private const val RADIO_EDGE_MID_INCREMENT = 0.14f
        private const val RADIO_EDGE_LOW_INCREMENT = 0.08f
        private const val RADIO_EDGE_TAIL_INCREMENT = 0.04f
        private const val STATION_EDGE_INCREMENT = 0.14f
        private const val LOCKED_COMPLETE_INCREMENT = 0.10f
        private const val LOCKED_LIKE_INCREMENT = 0.18f
        private const val SKIP_WEAKEN_FACTOR = 0.78f
        private const val MIN_EDGE_WEIGHT = 0.08f
        private const val CORE_ARTIST_RETENTION_BOOST = 1_000f
        private const val NEWCOMER_GRACE_GENERATIONS = 24L
        private const val NEWCOMER_MAX_BONUS = 0.45f

        private val compactJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        private fun roundWeight(value: Float): Float =
            (value.coerceIn(0f, 1f) * 1000f).roundToInt() / 1000f

        fun storagePath(basePath: String): String {
            val trimmed = basePath.trimEnd('/', '\\')
            return "$trimmed/playlists/$FILE_NAME"
        }
    }
}
