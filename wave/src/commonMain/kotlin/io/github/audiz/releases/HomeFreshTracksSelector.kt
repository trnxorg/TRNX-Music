package io.github.audiz.releases

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.wave.OurWaveRanker
import kotlin.random.Random

object HomeFreshTracksSelector {

    fun pickNoveltiesEditorialPlaylist(
        editorialPlaylists: List<PlaylistInfo>,
        random: Random = Random.Default,
    ): PlaylistInfo? {
        if (editorialPlaylists.isEmpty()) return null
        val novelties = editorialPlaylists.filter { pl ->
            pl.title.contains("новинк", ignoreCase = true)
        }
        if (novelties.isNotEmpty()) {
            return novelties[random.nextInt(novelties.size)]
        }
        val premieres = editorialPlaylists.filter { pl ->
            pl.title.contains("премьер", ignoreCase = true)
        }
        if (premieres.isNotEmpty()) {
            return premieres[random.nextInt(premieres.size)]
        }
        return null
    }

    fun selectFreshTrio(
        yandexPool: List<FullTrackInfo>,
        youtubePool: List<FullTrackInfo>,
        isExcluded: (FullTrackInfo) -> Boolean = { false },
        avoidTrackIds: Set<String> = emptySet(),
        limit: Int = 3,
        random: Random = Random.Default,
    ): List<FullTrackInfo> {
        val seenKeys = HashSet<String>()

        fun tasteKey(track: FullTrackInfo): String {
            val artist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
            val title = normalizeTrackTastePart(track.title)
            return if (artist.isNotEmpty() && title.isNotEmpty()) "$artist|$title" else track.id
        }

        fun cleanPool(raw: List<FullTrackInfo>): List<FullTrackInfo> {
            return raw.filter { it.title.isNotBlank() && !isExcluded(it) }
                .distinctBy(::tasteKey).shuffled(random)
        }

        val ytClean = cleanPool(youtubePool)
        val yaClean = cleanPool(yandexPool)
        val previous = (yaClean + ytClean).filter { it.id in avoidTrackIds }.mapTo(hashSetOf(), ::tasteKey)
        val picked = ArrayList<FullTrackInfo>(limit)
        fun takeFrom(pool: List<FullTrackInfo>, count: Int, repeat: Boolean = false) {
            var added = 0
            for (track in pool) {
                if (added >= count || picked.size >= limit) break
                val key = tasteKey(track)
                if ((!repeat && key in previous) || !seenKeys.add(key)) continue
                picked.add(track)
                added++
            }
        }
        takeFrom(ytClean, 2)
        takeFrom(yaClean, 1)
        takeFrom(ytClean, limit)
        takeFrom(yaClean, limit)
        if (picked.size < limit) takeFrom((ytClean + yaClean).shuffled(random), limit, repeat = true)
        return picked.shuffled(random)
    }

    /** Only known online artists can be sent to a catalogue for discovery. */
    fun artists(
        likes: List<LikedTrackEntry>, history: List<FullTrackInfo>, scores: Map<String, Float>, now: Long,
    ): List<Pair<String, Float>> {
        val names = mutableMapOf<String, String>()
        fun remember(raw: String) {
            val name = raw.substringBefore(",").trim()
            val key = normalizeTrackTastePart(name)
            if (key.isNotEmpty()) names.getOrPut(key) { name }
        }
        likes.forEach { remember(it.artist) }
        history.forEach { it.artists.firstOrNull()?.name?.let(::remember) }
        return OurWaveRanker.buildTasteProfile(likes, scores, now).artistWeights
            .mapNotNull { (key, score) -> names[key]?.takeIf { score > 0f }?.let { it to score } }
            .sortedByDescending { it.second }
    }
}

fun mergeNewReleases(
    yandexReleases: List<NewReleaseAlbum>,
    youtubeReleases: List<NewReleaseAlbum>,
): List<NewReleaseAlbum> {
    fun key(album: NewReleaseAlbum) =
        normalizeTrackTastePart(album.artists.firstOrNull().orEmpty()) to normalizeTrackTastePart(album.title)

    val seen = hashSetOf<Pair<String, String>>()
    val ya = yandexReleases.filter { seen.add(key(it)) }
    val yt = youtubeReleases.filter { seen.add(key(it)) }
    return buildList {
        for (i in 0 until maxOf(ya.size, yt.size)) {
            ya.getOrNull(i)?.let(::add)
            yt.getOrNull(i)?.let(::add)
        }
    }
}
