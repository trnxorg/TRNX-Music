package io.github.audiz.soundcloud

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.loadAppConfig
import io.github.audiz.models.*
import io.github.audiz.saveAppConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object SoundCloud {
    var client: SoundCloudClient? = null
    val backend get() = checkNotNull(client) { "SoundCloud доступен на Android" }
    fun albumMarker(id: Long) = CloudIds.albumMarker(id)
    fun albumId(marker: Long) = CloudIds.albumId(marker)
    fun id(key: String?) = CloudIds.id(key)
    fun selected(trackId: String): Long? = id(YtmFallback.getOverride(trackId) ?: trackId)

    // Keep only public display metadata here. Resolve expiring media URLs on each play.
    private val rows = mutableStateMapOf<String, CloudTrack>()
    fun remember(songs: List<CloudTrack>) {
        if (rows.size + songs.size > 1000) rows.clear()
        songs.forEach { rows[it.track.id] = it }
    }
    fun row(key: String): CloudTrack? = rows[key]
    fun clear() = rows.clear()
}

@Serializable
internal data class SoundCloudFavorites(
    val tracks: List<FullTrackInfo> = emptyList(),
    val albums: List<ArtistAlbumBrief> = emptyList(),
)

internal object CloudLikes {
    private const val KEY = "soundcloud_likes_v1"
    private val json = Json { ignoreUnknownKeys = true }
    private var data by mutableStateOf(runCatching {
        loadAppConfig(KEY)?.let { json.decodeFromString<SoundCloudFavorites>(it) }
    }.getOrNull() ?: SoundCloudFavorites())
    val tracks get() = data.tracks
    val albums get() = data.albums
    fun liked(id: String) = tracks.any { it.id == id }
    fun toggle(track: FullTrackInfo) {
        data = data.copy(tracks = if (liked(track.id)) tracks.filterNot { it.id == track.id } else listOf(track) + tracks)
        saveAppConfig(KEY, json.encodeToString(data))
    }
    fun toggle(album: ArtistAlbumBrief) {
        data = data.copy(albums = if (albums.any { it.id == album.id }) albums.filterNot { it.id == album.id }
            else listOf(album) + albums)
        saveAppConfig(KEY, json.encodeToString(data))
    }
}
