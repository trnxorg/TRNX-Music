package io.github.audiz.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class WikiSubject(val label: String) {
    SONG("О песне"),
    ARTIST("Об исполнителе"),
}

data class TrackWikiSummary(
    val title: String,
    val extract: String,
    val sourceUrl: String? = null,
    val sourceName: String,
    val subject: WikiSubject,
)

@Serializable
data class TrackR128Info(
    @SerialName("i") val integratedLoudness: Double,
    @SerialName("tp") val truePeak: Double = 0.0,
)

data class SimilarArtistSummary(
    val id: Long,
    val name: String,
    val coverUri: String? = null,
)

data class TrackAlbumSummary(
    val id: Long,
    val title: String,
    val year: Int? = null,
    val type: String? = null,
    val likesCount: Int? = null,
)

data class ArtistExternalLink(
    val title: String,
    val url: String,
    val type: String? = null,
)

data class ArtistYandexProfile(
    val artistId: Long,
    val name: String,
    val likesCount: Int? = null,
    val monthListeners: Long? = null,
    val monthListenersDelta: Long? = null,
    val tracksCount: Int? = null,
    val albumsCount: Int? = null,
    val genres: List<String> = emptyList(),
    val links: List<ArtistExternalLink> = emptyList(),
) {
    val hasAnyInfo: Boolean
        get() = likesCount != null ||
            monthListeners != null ||
            tracksCount != null ||
            albumsCount != null ||
            genres.isNotEmpty() ||
            links.isNotEmpty()
}

data class TrackChartEntrySummary(
    val chartTitle: String,
    val position: Int,
    val shift: Int = 0,
    val listeners: Long? = null,
)

data class TrackVideoSummary(
    val title: String,
    val url: String,
    val provider: String? = null,
)

data class TrackExtendedInfo(
    val trackId: String? = null,
    val title: String,
    val version: String? = null,
    val artists: List<FullArtistInfo> = emptyList(),
    val artistName: String = "",
    val coverUri: String? = null,
    val albumId: Long? = null,
    val albumTitle: String? = null,
    val albumYear: Int? = null,
    val albumType: String? = null,
    val albumLikesCount: Int? = null,
    val releaseDate: String? = null,
    val genre: String? = null,
    val trackPosition: Int? = null,
    val discNumber: Int? = null,
    val albumTrackCount: Int? = null,
    val otherAlbums: List<TrackAlbumSummary> = emptyList(),
    val labels: List<String> = emptyList(),
    val isExplicit: Boolean = false,
    val lyricsAvailable: Boolean? = null,
    val hasSyncedLyrics: Boolean? = null,
    val trackSource: String? = null,
    val disclaimers: List<String> = emptyList(),
    val lyricist: String? = null,
    val composer: String? = null,
    val durationMs: Long = 0L,
    val bitrate: Int? = null,
    val fileSizeBytes: Long? = null,
    val r128: TrackR128Info? = null,
    val localFilePath: String? = null,
    val playlists: List<String> = emptyList(),
    val wikiSummary: TrackWikiSummary? = null,
    val trackDescription: String? = null,
    val videos: List<TrackVideoSummary> = emptyList(),
    val artistProfile: ArtistYandexProfile? = null,
    val chartPositions: List<TrackChartEntrySummary> = emptyList(),
    val similarTracks: List<FullTrackInfo> = emptyList(),
    val similarArtists: List<SimilarArtistSummary> = emptyList(),
)
