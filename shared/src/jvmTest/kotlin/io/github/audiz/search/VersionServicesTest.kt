package io.github.audiz.search

import io.github.audiz.api.MusicRepository
import io.github.audiz.models.FullTrackInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertNotNull

class VersionServicesTest {
    @Test
    fun spotifyVersionsUseOnlyTheSongAndArtistAndKeepTheSourceId() {
        val row = SpotifyRow("track", "0123456789ABCDEFGHIJKL", "Get Lucky", "Track · Daft Punk · 4:08", null)
        val song = assertNotNull(row.versionTrack())
        assertEquals(row.uri, song.id)
        assertEquals("Daft Punk Get Lucky", VersionQuery.from(song).song)
        assertNull(row.copy(kind = "playlist").versionTrack())
        assertNull(row.copy(kind = "ad").versionTrack())
        assertNull(row.copy(id = "invalid").versionTrack())
        assertNull(row.copy(title = " ").versionTrack())
        val search = VersionSearch(MusicRepository()) { "lossless" }
        val allowed = setOf(SearchSource.SPOTIFY, SearchSource.YOUTUBE_MUSIC, SearchSource.DEEZER)
        val selection = ServiceSelection((SearchSource.entries - allowed).toSet())
        assertEquals(setOf("Deezer", "YouTube Music"), search.sources(song, selection).map { it.source }.toSet())
    }

    @Test
    fun onlyEnabledLookupsAreScheduled() {
        val search = VersionSearch(MusicRepository()) { "lossless" }
        val track = FullTrackInfo(id = "1", title = "Get Lucky", artists = emptyList(), durationMs = 1000)
        fun lookups(only: SearchSource) =
            search.sources(track, ServiceSelection((SearchSource.entries - only).toSet())).map { it.source }
        assertEquals(listOf("Яндекс"), lookups(SearchSource.YANDEX))
        assertEquals(listOf("Deezer"), lookups(SearchSource.DEEZER))
        assertEquals(listOf("YouTube Music"), lookups(SearchSource.YOUTUBE_MUSIC))
        assertTrue(lookups(SearchSource.SPOTIFY).isEmpty())
    }
}
