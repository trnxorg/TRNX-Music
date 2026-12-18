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

enum class CloudSave { AUTO, ORIGINAL, STREAM }

internal data class CloudFormat(val codec: String, val kbps: Int?, val high: Boolean) {
    val label: String get() = listOfNotNull(
        if (high) "HQ" else null,
        codec + (kbps?.let { " $it кбит/с" } ?: ""),
    ).joinToString(" · ")
}

internal class CloudStream(val url: String, val hls: Boolean, val format: CloudFormat, val durationMs: Long)

internal data class CloudTrack(
    val track: FullTrackInfo, val format: CloudFormat, val original: Boolean, val permalink: String?,
    val exportFormat: CloudFormat? = null,
) {
    val subtitle get() = listOfNotNull(
        format.label, if (original) "Оригинал" else null,
    ).joinToString(" · ")
}

internal data class CloudResults(
    val songs: List<CloudTrack>,
    val artists: List<ArtistInfo> = emptyList(),
    val albums: List<AlbumInfo> = emptyList(),
    val title: String? = null,
)

internal interface SoundCloudClient {
    fun hasSession(): Boolean
    fun hasBrowserSession(): Boolean = hasSession()
    fun logout()
    suspend fun account(): String
    suspend fun search(query: String, songsOnly: Boolean = false): CloudResults
    suspend fun collection(id: Long, album: Boolean): CloudResults
    suspend fun mixes(): List<CloudMix>
    suspend fun recommendations(daily: Boolean, urn: String? = null): List<CloudTrack>
    suspend fun stream(id: Long, standard: Boolean = false): CloudStream
    suspend fun save(id: Long, mode: CloudSave, tags: io.github.audiz.util.AudioTags,
        path: (String) -> String, beforePublish: () -> Unit): String
}

internal enum class CloudMixKind(val heading: String) {
    RELATED("В вашем вкусе"), MIX("Миксы для вас"), STATION("Станции артистов")
}
internal data class CloudMix(val urn: String, val title: String, val kind: CloudMixKind)

internal object SoundCloud {
    var client: SoundCloudClient? = null
    val backend get() = checkNotNull(client) { "SoundCloud доступен на Android" }
    private const val ALBUM_BASE = 2_000_000_000_000_000L
    fun albumMarker(id: Long): Long {
        require(id in 1 until ALBUM_BASE)
        return -ALBUM_BASE - id
    }
    fun albumId(marker: Long): Long? =
        if (marker > -2 * ALBUM_BASE && marker < -ALBUM_BASE) -marker - ALBUM_BASE else null

    fun id(key: String?): Long? = key?.takeIf { it.startsWith("sc:") }?.substring(3)
        ?.toLongOrNull()?.takeIf { it > 0 }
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
