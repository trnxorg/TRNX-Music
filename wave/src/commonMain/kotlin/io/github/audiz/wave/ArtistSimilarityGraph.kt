package io.github.audiz.wave

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import kotlin.math.min

fun normalizeGraphArtist(raw: String): String {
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

fun waveGenreFamily(normGenre: String): String = when {
    "metal" in normGenre -> "metal"
    "rock" in normGenre || normGenre in setOf("alternative", "indie", "punk", "grunge", "postpunk") -> "rock"
    normGenre in setOf("newage", "ambient", "chillout", "relax", "classical", "soundtrack", "neoclassical") -> "ambient_newage"
    normGenre in setOf("electronics", "electronic", "trance", "synthwave", "retrowave", "house", "techno", "dnb", "edm", "dance") -> "electronic"
    normGenre in setOf("pop", "ruspop", "disco", "estrada", "rnb", "soul") -> "pop"
    normGenre in setOf("rap", "hiphop", "rusrap") -> "hiphop"
    else -> normGenre
}

fun buildDominantGenreFamilyByArtist(likes: Iterable<LikedTrackEntry>): Map<String, String> {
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
val EMPTY_INT_ARRAY = IntArray(0)
val EMPTY_FLOAT_ARRAY = FloatArray(0)

class ArtistSimilarityGraph constructor(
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

        fun fromNormalizedNodes(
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

        fun packSortedNeighbors(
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

object OfflineWaveMetadataTools {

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
