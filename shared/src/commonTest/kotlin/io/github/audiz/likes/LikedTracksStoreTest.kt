package io.github.audiz.likes

import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LikedTracksStoreTest {
    private val artists = listOf(FullArtistInfo(1L, "Artist"))

    private fun song(id: String) = FullTrackInfo(
        id = id, title = "Song", artists = artists, albums = listOf(FullAlbumInfo(22L, "Album")),
    )

    @Test
    fun onlyAConfirmedServiceIdCanChangeAYandexLike() {
        val changes = mutableListOf<Pair<String, Long?>>()
        val likes = LikedTracksStore({ it == "123" }, { id, album -> changes.add(id to album) })
        val original = song("123")
        val local = song("local:/music/Artist — Song.m4a")
        assertTrue(likes.isLiked(original))
        assertFalse(likes.isLiked(local))
        likes.toggleLikeTrack(local)
        likes.toggleLikeTrack(original)
        assertEquals(listOf<Pair<String, Long?>>("123" to 22L), changes)
        assertTrue(likes.isLiked(local.copy(realId = "123")))
    }

    @Test
    fun radioRecognizesTopicSuffixAndKeepsRemixesSeparate() {
        val original = buildCanonicalTrackTasteKey("Artist", "Song")
        val same = buildTrackTasteLookupKeys("Artist - Topic", "Song [123]")
        assertTrue(original in same)
        assertFalse(original in buildTrackTasteLookupKeys("Artist", "Song", version = "Remix"))
    }
}
