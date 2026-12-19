package io.github.audiz.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.externalLikeMetadata
import io.github.audiz.loadAppConfig
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.PlayerUiState
import io.github.audiz.saveAppConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val spotifyTrack = Regex("spotify:track:([a-zA-Z0-9]{22})")
internal fun spotifyTrackId(uri: String?): String? =
    uri?.let { spotifyTrack.matchEntire(it)?.groupValues?.get(1) }

internal fun SpotifyRow.versionTrack(): FullTrackInfo? {
    if (kind != "track" || spotifyTrackId(uri) == null || title.isBlank()) return null
    val artist = subtitle.split('·', '•').map { it.trim() }.firstOrNull {
        it.isNotEmpty() && it.lowercase() !in setOf("track", "song", "трек", "песня") &&
            !(it.first().isDigit() && ':' in it)
    }.orEmpty()
    return externalLikeMetadata(uri, null, null, title, artist, 0L, image)
}

internal fun PlayerUiState.spotifyFavorite(): FullTrackInfo? {
    val uri = trackId ?: return null
    if (spotifyTrackId(uri) == null || trackTitle.isBlank()) return null
    return externalLikeMetadata(uri, null, null, trackTitle, artistName, durationMs, coverUri)
}

/** Local bookmarks only. No account data, WebView session or playback URL is persisted. */
internal class SpotifyLikeStore(read: () -> String?, private val write: (String) -> Unit) {
    private val json = Json { ignoreUnknownKeys = true }
    var tracks by mutableStateOf(runCatching {
        read()?.let { json.decodeFromString<List<FullTrackInfo>>(it) }
            ?.filter { spotifyTrackId(it.id) != null }?.distinctBy { it.id }
    }.getOrNull().orEmpty())
        private set

    fun liked(uri: String?) = tracks.any { it.id == uri }

    fun toggle(track: FullTrackInfo) {
        if (spotifyTrackId(track.id) == null || track.title.isBlank()) return
        val next = if (liked(track.id)) tracks.filterNot { it.id == track.id } else listOf(track) + tracks
        write(json.encodeToString(next))
        tracks = next
    }
}

private const val KEY = "spotify_likes_v1"
internal val spotifyLikes by lazy { SpotifyLikeStore({ loadAppConfig(KEY) }, { saveAppConfig(KEY, it) }) }
