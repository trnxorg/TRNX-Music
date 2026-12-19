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

private val GRAPH_COLLAB_SEPARATORS = listOf(" featuring ", " feat. ", " feat ", " ft. ", " ft ", " with ")
private val GRAPH_CHANNEL_SUFFIXES = listOf(" - topic", " topic", " official", " vevo")

class ArtistSimilarityGraph(
    private val adjacency: Map<String, Map<String, Float>>,
) {
    fun similarity(artistA: String, artistB: String): Float {
        val a = normalizeGraphArtist(artistA)
        val b = normalizeGraphArtist(artistB)
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        return adjacency[a]?.get(b) ?: adjacency[b]?.get(a) ?: 0f
    }

    fun isEmpty(): Boolean = adjacency.isEmpty()

    fun mergedWith(extraEdges: Map<String, Map<String, Float>>): ArtistSimilarityGraph {
        if (extraEdges.isEmpty()) return this
        val merged = HashMap<String, MutableMap<String, Float>>(adjacency.size + extraEdges.size)
        for ((artist, neighbors) in adjacency) {
            merged[artist] = HashMap(neighbors)
        }
        for ((artist, neighbors) in extraEdges) {
            val target = merged.getOrPut(artist) { HashMap() }
            for ((neighbor, weight) in neighbors) {
                if (neighbor == artist || weight <= 0f) continue
                val combined = (target[neighbor] ?: 0f) + weight
                target[neighbor] = min(1f, combined)
            }
        }
        return ArtistSimilarityGraph(merged)
    }

    companion object {
        val EMPTY = ArtistSimilarityGraph(emptyMap())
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
