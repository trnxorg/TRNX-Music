package io.github.audiz.releases

import io.github.audiz.DispatcherIO
import io.github.audiz.currentTimeMillis
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmDiscovery
import io.github.audiz.fckcensor.ytmBackground
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.YouTubeArtistReleasesResult
import io.github.audiz.readTextFile
import io.github.audiz.search.MusicServices
import io.github.audiz.search.SearchSource
import io.github.audiz.search.toFullTrackInfo
import io.github.audiz.writeTextFileAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class ReleasesCache(
    val artists: List<String>,
    val time: Long,
    val ids: Map<String, String>,
    val albums: List<NewReleaseAlbum>,
    val partial: Boolean = false,
)

/** Populated only while the corresponding home section is visible. No player or yt-dlp initialisation. */
internal class YouTubeNewReleasesService(
    private val enabled: () -> Boolean = { SearchSource.YOUTUBE_MUSIC in MusicServices.current },
    private val available: () -> Boolean = { ytmBackground.available },
    private val resolve: suspend (String) -> String? = YtmDiscovery::artistId,
    private val browse: suspend (String, String, Int) -> YouTubeArtistReleasesResult? = YtmDiscovery::recentReleases,
    private val now: () -> Long = ::currentTimeMillis,
) {
    private val lock = Mutex()
    private var memory: ReleasesCache? = null
    private var previousPath: String? = null
    @kotlin.concurrent.Volatile private var retryAt = 0L
    fun resetRetry() { retryAt = 0L }
    private var previousMix = emptyList<String>()
    private var mix = emptyList<FullTrackInfo>()

    suspend fun load(
        path: String, ranked: List<Pair<String, Float>>, hidden: (String) -> Boolean,
    ): List<NewReleaseAlbum> = withContext(DispatcherIO) {
        lock.withLock {
            if (!enabled()) return@withLock emptyList()
            val artists = ranked.map { it.first }.filterNot(hidden).take(6)
            if (artists.isEmpty()) return@withLock emptyList()
            val file = path.takeIf { it.isNotBlank() }?.trimEnd('/', '\\')?.plus("/playlists_cache/trnx-yt-releases-v1.json")
            if (file != previousPath) {
                memory = file?.let { safely { Json.decodeFromString<ReleasesCache>(readTextFile(it) ?: return@safely null) } }
                previousPath = file
                retryAt = 0L
            }
            val time = now()
            val cached = memory?.takeIf { it.artists == artists }
            val previous = cached?.albums.orEmpty().filterNot { it.artists.any(hidden) }
            val ttl = if (previous.isEmpty() || cached?.partial == true) 30 * 60_000L else 12 * 60 * 60_000L
            if (cached != null && time - cached.time in 0L..ttl) return@withLock previous
            if (!available() || time < retryAt) return@withLock previous

            val ids = memory?.ids.orEmpty().filterKeys { it in artists }.toMutableMap()
            val year = utcYear(time)
            val pages = ArrayList<YouTubeArtistReleasesResult>()
            var partial = true
            suspend fun fetch(name: String, knownId: String?) = withTimeoutOrNull(7_000L) {
                safely {
                    if (!enabled() || !available()) return@safely null
                    val id = knownId ?: resolve(name) ?: return@safely null
                    if (!enabled() || !available()) return@safely null
                    browse(id, name, year)
                }
            }
            // Only two concurrent requests. Retain completed batches when a later request times out.
            withTimeoutOrNull(12_000L) {
                for (pair in artists.chunked(2)) {
                    if (!enabled() || !available()) break
                    val batch = coroutineScope { pair.map { async { fetch(it, ids[it]) } }.awaitAll() }
                    for (page in batch.filterNotNull()) {
                        ids[page.artistName] = page.artistBrowseId
                        pages.add(page)
                    }
                }
                partial = pages.size < artists.size
                val known = artists.mapTo(hashSetOf(), ::normalizeTrackTastePart)
                val similar = pages.flatMap { it.similarArtists.take(2) }.distinctBy { it.second }
                    .filter { normalizeTrackTastePart(it.first) !in known && !hidden(it.first) }.take(2)
                pages.addAll(coroutineScope { similar.map { (name, id) -> async { fetch(name, id) } }.awaitAll().filterNotNull() })
            }
            if (!enabled()) return@withLock emptyList()
            if (pages.isEmpty()) {
                retryAt = time + 60_000L
                return@withLock previous
            }

            val albums = pages.flatMap { page ->
                page.releases.sortedByDescending { it.year }
                    .distinctBy { normalizeTrackTastePart(it.title) }
                    .take(2)
            }
                .filterNot { it.artists.any(hidden) }
                .sortedByDescending { it.year }
                .distinctBy { it.externalBrowseId }
                .take(24)
            if (albums.isEmpty() && previous.isNotEmpty()) {
                retryAt = time + 30 * 60_000L
                return@withLock previous
            }
            val next = ReleasesCache(artists, time, ids, albums, partial)
            memory = next
            if (file != null) safely { writeTextFileAtomic(file, Json.encodeToString(ReleasesCache.serializer(), next)) }
            albums
        }
    }

    suspend fun songs(releases: List<NewReleaseAlbum>): List<FullTrackInfo> = withContext(DispatcherIO) {
        lock.withLock {
            val ids = freshAlbumIds(releases)
            if (!enabled() || ids.isEmpty()) return@withLock emptyList()
            if (previousMix == ids && mix.isNotEmpty()) return@withLock mix
            if (!available()) return@withLock emptyList()
            val songs = coroutineScope {
                ids.map { id ->
                    async {
                        withTimeoutOrNull(4_000L) {
                            safely { YtmCatalog.getAlbumTracks(id, limit = 6).map { it.toFullTrackInfo() } }
                        }.orEmpty()
                    }
                }.awaitAll().flatten().distinctBy { it.id }
            }
            if (!enabled()) return@withLock emptyList()
            previousMix = ids
            mix = songs
            songs
        }
    }

    private inline fun <T> safely(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun utcYear(time: Long): Int {
        var days = time / 86_400_000L
        var year = 1970
        while (true) {
            val length = if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 366 else 365
            if (days < length) return year
            days -= length
            year++
        }
    }
}

/** Prefer a different artist for each request before filling spare slots with more of the same artist. */
internal fun freshAlbumIds(releases: List<NewReleaseAlbum>): List<String> {
    val albums = releases.filter { it.externalBrowseId != null }
    val distinctArtists = albums.distinctBy { normalizeTrackTastePart(it.artists.firstOrNull().orEmpty()) }
    return (distinctArtists + albums).mapNotNull { it.externalBrowseId }.distinct().take(3)
}
