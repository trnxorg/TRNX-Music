package io.github.audiz.search

import io.github.audiz.models.AlbumInfo
import io.github.audiz.models.ArtistInfo
import io.github.audiz.models.TrackInfo
import io.github.audiz.models.TypedResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchResultSectionsTest {
    private val artist = TypedResult("artist", artist = ArtistInfo("dz:1", "Daft Punk"))
    private val album = TypedResult("album", album = AlbumInfo(-2, "Homework", trackCount = 16))
    private val first = TypedResult("track", track = TrackInfo("dz:3", "Around the World", 429000))
    private val second = TypedResult("track", track = TrackInfo("dz:4", "Da Funk", 328000))
    private val results = listOf(artist, first, album, second)

    @Test
    fun musicCatalogsShowTracksFirstAndOnlyOneExpandedGroup() {
        val sections = SearchResultSections(results, SearchSource.DEEZER)
        val music = SearchResultSections(results, SearchSource.YOUTUBE_MUSIC)
        val cloud = SearchResultSections(results, SearchSource.SOUNDCLOUD)
        assertEquals(sections.groups, cloud.groups)
        assertEquals(sections.groups, music.groups)
        assertNull(music.initiallyExpanded)
        for (group in listOf(null, SearchFilter.ARTIST, SearchFilter.ALBUM)) {
            assertEquals(sections.visibleRows(group), music.visibleRows(group))
            assertEquals(sections.visibleRows(group), cloud.visibleRows(group))
        }
        assertNull(sections.initiallyExpanded)
        assertEquals(listOf(SearchFilter.ARTIST, SearchFilter.ALBUM), sections.groups.keys.toList())
        assertEquals(listOf(first, second), sections.visibleRows(null))
        assertEquals(listOf(artist, first, second), sections.visibleRows(SearchFilter.ARTIST))
        assertEquals(listOf(album, first, second), sections.visibleRows(SearchFilter.ALBUM))
        assertEquals(listOf(first, second), sections.visibleRows(null))
    }

    @Test
    fun onlyValidGroupsAreShownAndEmptyTrackListOpensFirstGroup() {
        val sections = SearchResultSections(listOf(TypedResult("artist"), album), SearchSource.DEEZER)
        assertEquals(setOf(SearchFilter.ALBUM), sections.groups.keys)
        assertEquals(SearchFilter.ALBUM, sections.initiallyExpanded)
        assertEquals(listOf(album), sections.visibleRows(sections.initiallyExpanded))
        assertTrue(sections.visibleRows(null).isEmpty())
    }

    @Test
    fun trackOnlyOrEmptyResultsNeedNoButtons() {
        val tracks = SearchResultSections(listOf(first, second), SearchSource.DEEZER)
        assertTrue(tracks.groups.isEmpty())
        assertEquals(listOf(first, second), tracks.visibleRows(null))
        assertTrue(SearchResultSections(listOf(TypedResult("album")), SearchSource.DEEZER).isEmpty)
    }

    @Test
    fun albumSubtitleShowsArtistAndYearOnce() {
        assertEquals(AlbumDetails("Daft Punk", 2001), musicAlbumDetails("Album • Daft Punk • 2001"))
        assertEquals(AlbumDetails("Daft Punk", null), musicAlbumDetails("Daft Punk"))
        assertEquals(AlbumDetails("1975", null), musicAlbumDetails("1975"))
        assertEquals(AlbumDetails(null, null), musicAlbumDetails(null))
    }

    @Test
    fun otherCatalogsKeepTheirOrder() {
        val sections = SearchResultSections(results, SearchSource.YANDEX)
        assertTrue(sections.groups.isEmpty())
        assertEquals(results, sections.visibleRows(null))
    }
}
