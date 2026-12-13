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
    fun deezerShowsTracksFirstAndOnlyOneExpandedGroup() {
        val sections = SearchResultSections(results, groupDeezer = true)
        assertNull(sections.initiallyExpanded)
        assertEquals(listOf(SearchFilter.ARTIST, SearchFilter.ALBUM), sections.groups.keys.toList())
        assertEquals(listOf(first, second), sections.visibleRows(null))
        assertEquals(listOf(artist, first, second), sections.visibleRows(SearchFilter.ARTIST))
        assertEquals(listOf(album, first, second), sections.visibleRows(SearchFilter.ALBUM))
        assertEquals(listOf(first, second), sections.visibleRows(null))
    }

    @Test
    fun onlyValidGroupsAreShownAndEmptyTrackListOpensFirstGroup() {
        val sections = SearchResultSections(listOf(TypedResult("artist"), album), groupDeezer = true)
        assertEquals(setOf(SearchFilter.ALBUM), sections.groups.keys)
        assertEquals(SearchFilter.ALBUM, sections.initiallyExpanded)
        assertEquals(listOf(album), sections.visibleRows(sections.initiallyExpanded))
        assertTrue(sections.visibleRows(null).isEmpty())
    }

    @Test
    fun trackOnlyOrEmptyResultsNeedNoButtons() {
        val tracks = SearchResultSections(listOf(first, second), groupDeezer = true)
        assertTrue(tracks.groups.isEmpty())
        assertEquals(listOf(first, second), tracks.visibleRows(null))
        assertTrue(SearchResultSections(listOf(TypedResult("album")), groupDeezer = true).isEmpty)
    }

    @Test
    fun otherCatalogsKeepTheirOrder() {
        val sections = SearchResultSections(results, groupDeezer = false)
        assertTrue(sections.groups.isEmpty())
        assertEquals(results, sections.visibleRows(null))
    }
}
