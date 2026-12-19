package io.github.audiz.player

import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.download.DownloadManager
import io.github.audiz.localFileExists
import io.github.audiz.models.ChartCollection
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.LrcParser
import io.github.audiz.models.LyricsSource
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.TrackChartEntrySummary
import io.github.audiz.models.TrackExtendedInfo
import io.github.audiz.models.TrackLyrics
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.readTextFile
import kotlinx.coroutines.withContext

class TrackDetailsCoordinator(
    private val repository: MusicRepository,
    private val downloadManager: DownloadManager,
    private val getActiveTrack: () -> FullTrackInfo?,
    private val isTranslationEnabled: () -> Boolean,
    private val getEditorialCharts: () -> List<ChartCollection>,
    private val getLocalPlaylists: () -> List<LocalPlaylist>,
    private val isTrackInLocalPlaylist: (LocalPlaylist, FullTrackInfo) -> Boolean,
    private val getUserPlaylists: () -> List<PlaylistInfo>,
    private val getUserPlaylistsTrackIds: () -> Map<Long, Set<String>>,
) {
    private val lyricsCache = mutableMapOf<String, List<TrackLyrics>>()
    private val lyricsOffsetByTrack = mutableMapOf<String, Long>()
    private val lyricsVariantIndexByTrack = mutableMapOf<String, Int>()
    private val trackInfoCache = mutableMapOf<String, TrackExtendedInfo>()

    suspend fun loadTrackLyricsVariants(
        trackId: String?,
        title: String,
        artist: String,
        durationMs: Long,
        forceRefresh: Boolean = false,
    ): List<TrackLyrics> {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank() || cleanTitle == "Выберите трек") return emptyList()
        val cacheKey = "${trackId.orEmpty()}|$cleanTitle|$artist"
        if (!forceRefresh && cacheKey in lyricsCache) {
            return lyricsCache[cacheKey].orEmpty()
        }

        val trackInfo = getActiveTrack()
        val albumTitle = trackInfo?.albums?.firstOrNull()?.title?.takeIf { it.isNotBlank() }
        val localAudioPath = resolveLocalAudioPathForLyrics(trackId, trackInfo, artist, cleanTitle)

        val result = withContext(DispatcherIO) {
            if (localAudioPath != null) {
                loadSiblingLrcFile(localAudioPath)?.let { return@withContext listOf(it) }
            }
            val yandexId = detailsYandexId(trackId, trackInfo?.realId)
            repository.fetchTrackLyricsVariants(
                yandexTrackId = yandexId,
                title = cleanTitle,
                artist = artist,
                album = albumTitle,
                durationMs = durationMs,
            )
        }

        if (lyricsCache.size >= 64) {
            lyricsCache.clear()
        }
        lyricsCache[cacheKey] = result
        return result
    }

    fun getLyricsOffsetMs(trackKey: String): Long = lyricsOffsetByTrack[trackKey] ?: 0L

    fun setLyricsOffsetMs(trackKey: String, offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-180_000L, 180_000L)
        if (clamped == 0L) {
            lyricsOffsetByTrack.remove(trackKey)
        } else {
            lyricsOffsetByTrack[trackKey] = clamped
        }
    }

    fun getLyricsVariantIndex(trackKey: String): Int = lyricsVariantIndexByTrack[trackKey] ?: 0

    fun setLyricsVariantIndex(trackKey: String, index: Int) {
        if (index <= 0) {
            lyricsVariantIndexByTrack.remove(trackKey)
        } else {
            lyricsVariantIndexByTrack[trackKey] = index
        }
    }

    suspend fun translateTrackLyrics(
        lyrics: TrackLyrics,
        trackKey: String,
        variantIndex: Int,
        artist: String,
        title: String,
    ): TrackLyrics? {
        if (lyrics.hasTranslation) return lyrics
        val translated = withContext(DispatcherIO) {
            repository.translateLyrics(lyrics, artist = artist, title = title, targetLang = "ru")
        }
        if (translated != null) {
            val cached = lyricsCache[trackKey]
            if (cached != null && variantIndex in cached.indices) {
                val updated = cached.toMutableList()
                updated[variantIndex] = translated
                lyricsCache[trackKey] = updated
            }
        }
        return translated
    }

    suspend fun loadTrackExtendedInfo(
        state: PlayerUiState,
        forceRefresh: Boolean = false,
    ): TrackExtendedInfo {
        val cleanTitle = state.trackTitle.trim()
        val allowTranslation = isTranslationEnabled()
        val cacheKey = "${state.trackId.orEmpty()}|$cleanTitle|${state.artistName}|tr=$allowTranslation"
        val trackInfo = getActiveTrack()
        val localAudioPath = resolveLocalAudioPathForLyrics(state.trackId, trackInfo, state.artistName, cleanTitle)
        val yandexId = detailsYandexId(state.trackId, trackInfo?.realId)
        val chartPositionsSnapshot = collectTrackChartPositions(yandexId)

        if (!forceRefresh) {
            trackInfoCache[cacheKey]?.let { cached ->
                return cached.copy(
                    bitrate = state.bitrate ?: cached.bitrate,
                    durationMs = state.durationMs.takeIf { it > 0L } ?: cached.durationMs,
                    chartPositions = cached.chartPositions.ifEmpty { chartPositionsSnapshot },
                )
            }
        }

        val playlistsSnapshot = collectTrackPlaylistNames(trackInfo, state.trackId, localAudioPath)
        val artistsList = state.trackArtists.ifEmpty { trackInfo?.artists.orEmpty() }

        val info = withContext(DispatcherIO) {
            repository.fetchTrackExtendedInfo(
                yandexTrackId = yandexId,
                title = cleanTitle,
                artistName = state.artistName,
                artists = artistsList,
                coverUri = state.coverUri ?: trackInfo?.coverUri,
                durationMs = state.durationMs.takeIf { it > 0L } ?: (trackInfo?.durationMs ?: 0L),
                bitrate = state.bitrate,
                localFilePath = localAudioPath,
                playlists = playlistsSnapshot,
                allowTranslation = allowTranslation,
            )
        }

        val albumFallback = trackInfo?.albums?.firstOrNull()
        val enriched = info.copy(
            albumId = info.albumId ?: albumFallback?.id?.takeIf { it > 0L },
            albumTitle = info.albumTitle ?: albumFallback?.title?.takeIf { it.isNotBlank() },
            albumYear = info.albumYear ?: albumFallback?.year,
            genre = info.genre ?: albumFallback?.genre?.takeIf { it.isNotBlank() },
            albumTrackCount = info.albumTrackCount ?: albumFallback?.trackCount?.takeIf { it > 0 },
            chartPositions = chartPositionsSnapshot,
        )

        if (trackInfoCache.size >= 64) {
            trackInfoCache.clear()
        }
        trackInfoCache[cacheKey] = enriched
        return enriched
    }

    private fun resolveLocalAudioPathForLyrics(
        trackId: String?,
        trackInfo: FullTrackInfo?,
        artist: String,
        title: String,
    ): String? {
        val candidates = listOfNotNull(
            trackInfo?.realId?.takeIf { it.contains('/') || it.contains('\\') },
            trackId?.takeIf { isLocalTrackId(it) }?.removePrefix("local:"),
            downloadManager.getDownloadedTrackPath(artist, title),
        )
        return candidates.firstOrNull { it.isNotBlank() }
    }

    private fun loadSiblingLrcFile(audioPath: String): TrackLyrics? {
        val normalized = audioPath.replace('\\', '/')
        val lastDot = normalized.lastIndexOf('.')
        val lastSlash = normalized.lastIndexOf('/')
        val lrcPath = if (lastDot > lastSlash) {
            normalized.substring(0, lastDot) + ".lrc"
        } else {
            "$normalized.lrc"
        }
        if (!localFileExists(lrcPath)) return null
        val content = readTextFile(lrcPath)?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val parsed = LrcParser.parse(content)
        return if (parsed.isNotEmpty()) {
            TrackLyrics(
                lines = parsed,
                plainText = LrcParser.toPlainText(parsed),
                isSynced = true,
                source = LyricsSource.LOCAL_LRC,
            )
        } else {
            TrackLyrics(
                lines = emptyList(),
                plainText = content,
                isSynced = false,
                source = LyricsSource.LOCAL_LRC,
            )
        }
    }

    private fun collectTrackChartPositions(yandexTrackId: String?): List<TrackChartEntrySummary> {
        val cleanId = yandexTrackId?.substringBefore(":")?.takeIf { it.isNotBlank() } ?: return emptyList()
        return getEditorialCharts().mapNotNull { collection ->
            val entry = collection.tracks.firstOrNull {
                val entryId = it.track.realId?.takeIf(String::isNotBlank) ?: it.track.id
                entryId.substringBefore(":") == cleanId
            } ?: return@mapNotNull null
            val chart = entry.chart ?: return@mapNotNull null
            if (chart.position <= 0) return@mapNotNull null
            TrackChartEntrySummary(
                chartTitle = collection.title.ifBlank { "Чарт" },
                position = chart.position,
                shift = chart.shift,
                listeners = chart.listeners?.takeIf { it > 0L },
            )
        }
    }

    private fun collectTrackPlaylistNames(
        trackInfo: FullTrackInfo?,
        trackId: String?,
        localAudioPath: String?,
    ): List<String> {
        val names = mutableListOf<String>()
        val cleanPath = localAudioPath?.replace('\\', '/')
        val localPlaylists = getLocalPlaylists()
        if (trackInfo != null) {
            for (lp in localPlaylists) {
                if (isTrackInLocalPlaylist(lp, trackInfo)) {
                    names.add(lp.title)
                }
            }
        } else if (cleanPath != null) {
            for (lp in localPlaylists) {
                if (lp.trackPaths.any { it.replace('\\', '/') == cleanPath }) {
                    names.add(lp.title)
                }
            }
        }

        val cleanId = (trackInfo?.realId?.ifBlank { null } ?: trackId.orEmpty())
            .removePrefix("local:")
            .substringBefore(":")
        if (cleanId.isNotBlank()) {
            val byKind = getUserPlaylists().mapNotNull { p -> p.kind?.let { it to p.title } }.toMap()
            for ((kind, ids) in getUserPlaylistsTrackIds()) {
                if (cleanId in ids || (trackId != null && trackId in ids)) {
                    byKind[kind]?.let { names.add(it) }
                }
            }
        }
        return names.distinct()
    }
}

internal fun detailsYandexId(id: String?, realId: String?): String? {
    if (io.github.audiz.external.isExternalTrackId(id)) return null
    return listOfNotNull(realId, id).firstOrNull {
        !isLocalTrackId(it) && !io.github.audiz.external.isExternalTrackId(it)
    }
}
