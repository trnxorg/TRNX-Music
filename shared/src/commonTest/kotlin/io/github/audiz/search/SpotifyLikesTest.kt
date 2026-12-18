package io.github.audiz.search

import io.github.audiz.TrackLikeSource
import io.github.audiz.combineFavorites
import io.github.audiz.favoriteId
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.PlayerUiState
import io.github.audiz.trackLikeSource
import io.github.audiz.yandexPlaylistId
import kotlin.test.*

class SpotifyLikesTest {
    private val id = "spotify:track:0123456789ABCDEFGHIJKL"
    private val player = PlayerUiState(trackId = id, trackTitle = "Around the World", artistName = "Daft Punk",
        durationMs = 429000, coverUri = "https://i.scdn.co/image/test")

    @Test fun bookmarkSurvivesRestartAndCanBeRemoved() {
        var saved: String? = null
        fun open() = SpotifyLikeStore({ saved }) { saved = it }
        val track = assertNotNull(player.spotifyFavorite())
        assertTrue(player.canToggleFavorite)
        assertEquals(TrackLikeSource.SPOTIFY, trackLikeSource(track.id))
        assertEquals(id, track.favoriteId())
        assertNull(track.yandexPlaylistId())
        open().toggle(track)
        val restored = open()
        assertTrue(restored.liked(id))
        assertEquals(track, restored.tracks.single())
        assertEquals("Daft Punk", track.artists.single().name)
        assertEquals(player.durationMs, track.durationMs)
        assertEquals(player.coverUri, track.coverUri)
        restored.toggle(track.copy(title = "Other title"))
        assertTrue(open().tracks.isEmpty())
    }

    @Test fun sameTitleAndCaseSensitiveIdsRemainDistinct() {
        val local = SpotifyLikeStore({ null }) {}
        val song = assertNotNull(player.spotifyFavorite())
        val other = song.copy(id = id.lowercase())
        local.toggle(song)
        local.toggle(other)
        val yandex = song.copy(id = "123")
        val visible = combineFavorites(local.tracks, listOf(yandex, other))
        assertEquals(listOf(other.id, song.id, yandex.id), visible.map { it.id })
        local.toggle(song)
        assertEquals(listOf(other), local.tracks)
    }

    @Test fun transientTitlesAdsAndNonTrackLinksCannotBeLiked() {
        val store = SpotifyLikeStore({ "malformed" }) { fail("unexpected write") }
        for (invalid in listOf("spotify:playing:Song", "spotify:track:123", id + "x",
            id.replace("track", "album"), id.replace("track", "ad"))) {
            val transient = player.copy(trackId = invalid)
            assertFalse(transient.canToggleFavorite)
            assertNull(transient.spotifyFavorite())
            store.toggle(FullTrackInfo(id = invalid, title = "Song"))
        }
        assertTrue(store.tracks.isEmpty())
    }
}
