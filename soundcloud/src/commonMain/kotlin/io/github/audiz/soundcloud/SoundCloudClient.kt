package io.github.audiz.soundcloud

import io.github.audiz.models.*

enum class CloudSave { AUTO, ORIGINAL, STREAM }

data class CloudFormat(val codec: String, val kbps: Int?, val high: Boolean) {
    val label: String get() = listOfNotNull(
        if (high) "HQ" else null,
        codec + (kbps?.let { " $it кбит/с" } ?: ""),
    ).joinToString(" · ")
}

class CloudStream(val url: String, val hls: Boolean, val format: CloudFormat, val durationMs: Long)

data class CloudTrack(
    val track: FullTrackInfo, val format: CloudFormat, val original: Boolean, val permalink: String?,
    val exportFormat: CloudFormat? = null,
) {
    val subtitle get() = listOfNotNull(
        format.label, if (original) "Оригинал" else null,
    ).joinToString(" · ")
}

data class CloudResults(
    val songs: List<CloudTrack>,
    val artists: List<ArtistInfo> = emptyList(),
    val albums: List<AlbumInfo> = emptyList(),
    val title: String? = null,
)

interface SoundCloudClient {
    fun hasSession(): Boolean
    fun hasBrowserSession(): Boolean = hasSession()
    fun logout()
    suspend fun account(): String
    suspend fun search(query: String, songsOnly: Boolean = false): CloudResults
    suspend fun collection(id: Long, album: Boolean): CloudResults
    suspend fun related(id: Long): List<CloudTrack>
    suspend fun mixes(): List<CloudMix>
    suspend fun recommendations(urn: String): List<CloudTrack>
    suspend fun stream(id: Long, standard: Boolean = false): CloudStream
    suspend fun save(id: Long, mode: CloudSave, tags: io.github.audiz.util.AudioTags,
        path: (String) -> String, beforePublish: () -> Unit): String
}

enum class CloudMixKind(val heading: String) {
    PERSONAL("Персональные подборки"),
    RELATED("В вашем вкусе"), MIX("Миксы для вас"), STATION("Станции артистов")
}
data class CloudMix(val urn: String, val title: String, val kind: CloudMixKind)

object CloudIds {
    private const val ALBUM_BASE = 2_000_000_000_000_000L
    fun albumMarker(id: Long): Long {
        require(id in 1 until ALBUM_BASE)
        return -ALBUM_BASE - id
    }
    fun albumId(marker: Long): Long? =
        if (marker > -2 * ALBUM_BASE && marker < -ALBUM_BASE) -marker - ALBUM_BASE else null

    fun id(key: String?): Long? = key?.takeIf { it.startsWith("sc:") }?.substring(3)
        ?.toLongOrNull()?.takeIf { it > 0 }
}
