package io.github.audiz.search

import io.github.audiz.soundcloud.SoundCloud
import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.fckcensor.DeezerClient
import io.github.audiz.fckcensor.TorrentSearch
import io.github.audiz.fckcensor.YoutubeEngines
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.fckcensor.YtmMatcher
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.torrent.Trackers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class VersionQuery(val artist: String, val title: String) {
    val song = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" ")
    private val normalized = YtmMatcher.normalize(title)
    fun matchesCatalogEntry(row: VersionRow): Boolean {
        val name = YtmMatcher.normalize(row.title)
        if (normalized.isEmpty()) return row.title.equals(title, ignoreCase = true)
        val sameSong = name == normalized || name.startsWith("$normalized ") || normalized.startsWith("$name ") && name.length >= 5
        return sameSong && (artist.isBlank() || YtmMatcher.artistMatches(listOf(artist), row.artist))
    }

    companion object {
        fun from(track: FullTrackInfo) = VersionQuery(
            track.artists.firstOrNull { it.name.isNotBlank() }?.name?.trim().orEmpty(), track.title.trim(),
        )
    }
}

internal data class VersionRow(
    val key: String, val title: String, val artist: String, val durationSec: Long, val source: String,
    val detail: String? = null,
    val track: FullTrackInfo? = null,
)

internal data class VersionBatch(
    val source: String,
    val tracks: List<VersionRow> = emptyList(),
    val releases: List<TorrentSearch.Result> = emptyList(),
    val error: String? = null,
)

internal data class VersionLookup(val source: String, val request: suspend () -> VersionBatch)

/** Both YouTube clients store the same video ID. Keep the first row and its focus. */
internal fun List<VersionBatch>.uniqueTracks() = flatMap { it.tracks }.distinctBy { it.key }

internal fun List<VersionBatch>.bySeeds() = flatMap { it.releases }
    .sortedByDescending { it.seeds }.distinctBy { it.releaseKey }

internal suspend fun runVersionSearch(
    lookups: List<VersionLookup>, timeoutMs: Long = 15_000, update: (VersionBatch) -> Unit,
) = coroutineScope {
    lookups.forEach { lookup ->
        launch {
            val result = try {
                withTimeoutOrNull(timeoutMs) { lookup.request() }
                    ?: VersionBatch(lookup.source, error = "время ожидания истекло")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                VersionBatch(lookup.source, error = "нет ответа")
            }
            update(result)
        }
    }
}

internal class VersionSearch(private val repository: MusicRepository, private val quality: () -> String) {
    suspend fun inspect(key: String) = withContext(DispatcherIO) {
        val id = SoundCloud.id(key)
        if (id == null) YtmFallback.inspectVersion(key, repository.mediaStreamClient, quality())
        else SoundCloud.backend.stream(id).format.let { YtmFallback.soundCloudVersion(id, it.codec, it.kbps) }
    }

    fun sources(track: FullTrackInfo, services: ServiceSelection = MusicServices.current): List<VersionLookup> = buildList {
        val query = VersionQuery.from(track)
        if (query.title.isBlank()) return@buildList
        fun catalog(label: String, fetch: suspend () -> List<VersionRow>) {
            add(VersionLookup(label) {
                val rows = withContext(DispatcherIO) { fetch() }
                val relevant = rows.filter { row ->
                    if (row.key.startsWith("ym:") || row.key.startsWith("dz:")) query.matchesCatalogEntry(row) else true
                }
                VersionBatch(label, tracks = relevant.distinctBy { it.key }.take(8))
            })
        }
        fun youtube(label: String, fetch: suspend () -> List<YtmCatalog.YtmTrack>) {
            catalog(label) {
                val current = YtmCatalog.videoIdOf(track.id)
                val entries = fetch()
                val candidates = YtmMatcher.catalogCandidates(entries).filterNot { it.videoId == current }
                YtmMatcher.pickRanked(query.title, track.artists.map { it.name }, 0, candidates, allowEdits = true)
                    .map { candidate ->
                        val song = entries.firstOrNull { it.videoId == candidate.videoId }?.toFullTrackInfo()
                        VersionRow(candidate.videoId, candidate.title, candidate.uploader, candidate.durationSec, label,
                            track = song)
                    }
            }
        }
        if (SearchSource.SOUNDCLOUD in services) SoundCloud.client?.let { client ->
            catalog("SoundCloud") {
                val songs = client.search(query.song, songsOnly = true).songs
                if (spotifyTrackId(track.id) != null) SoundCloud.remember(songs)
                songs.filter { it.track.id != track.id }.map { row ->
                    val t = row.track
                    VersionRow(t.id, t.title, t.artists.joinToString { it.name }, t.durationMs / 1000,
                        "SoundCloud", row.subtitle, t)
                }.filter { row ->
                    query.matchesCatalogEntry(row) || YtmMatcher.normalize(row.title).let { title ->
                        title.contains(YtmMatcher.normalize(query.title)) &&
                            (query.artist.isBlank() || title.contains(YtmMatcher.normalize(query.artist)))
                    }
                }
            }
        }
        if (SearchSource.DEEZER in services) catalog("Deezer") {
            DeezerClient.searchTracksChecked(query.song, 12).filter { it.id != DeezerClient.deezerIdOf(track.id) }
                .map { VersionRow("dz:${it.id}", it.title, it.artistName, it.durationSec, "Deezer", it.albumTitle, it.toFullTrackInfo()) }
        }
        if (SearchSource.YANDEX in services) catalog("Яндекс") {
            repository.searchFull(query.song, SearchFilter.TRACK.key, pageSize = 12).mapNotNull { item ->
                val t = item.track ?: return@mapNotNull null
                val id = t.id.substringBefore(':')
                if (id == track.id.substringBefore(':') || id == track.realId || id.toLongOrNull() == null) return@mapNotNull null
                VersionRow("ym:$id", t.title, t.artists.joinToString(", ") { it.name }, t.durationMs / 1000, "Яндекс", t.version, t.toFullTrackInfo())
            }
        }
        if (SearchSource.YOUTUBE_MUSIC in services) youtube("YouTube Music") { YtmCatalog.songVersions(query.song) }
        if (SearchSource.YOUTUBE_VIDEO in services) YoutubeEngines.installed?.let { engine ->
            youtube("YouTube") { engine.search(query.song) }
        }
    }

    fun torrentSources(artist: String): List<VersionLookup> = buildList {
        if (MusicServices.current.torrents && artist.isNotBlank()) {
            fun torrents(label: String, fetch: suspend () -> List<TorrentSearch.Result>) {
                add(VersionLookup(label) {
                    val releases = withContext(DispatcherIO) { fetch() }
                    VersionBatch(label, releases = releases.sortedByDescending { it.seeds }.distinctBy { it.releaseKey }.take(12))
                })
            }
            Trackers.direct?.takeIf { it.hasSession() }?.let { tracker ->
                torrents("RuTracker") { tracker.search(artist, "all") }
            }
            torrents("Открытые трекеры") {
                TorrentSearch.search(artist, limit = 12, includeRuTracker = false)
            }
        }
    }
}
