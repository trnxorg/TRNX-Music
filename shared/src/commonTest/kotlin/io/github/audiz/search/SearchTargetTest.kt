package io.github.audiz.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchTargetTest {
    @Test
    fun yandexFiltersBelongToANonBlankQuery() {
        val target = SearchTarget()
        assertFalse(target.showFilters("   "))
        assertTrue(target.showFilters("Air"))
        assertTrue(target.supportsSuggestions)
        assertEquals("123456", target.trackLink("123456"))
        assertEquals("album", target.copy(filter = SearchFilter.ALBUM).tab)
        assertEquals(target, target.copy(filter = SearchFilter.ALBUM).clearQuery())
    }

    @Test
    fun clearingExternalSearchKeepsItsCatalogAndDoesNotUseYandexSuggestions() {
        for ((source, key) in listOf(SearchSource.DEEZER to "deezer", SearchSource.YOUTUBE_VIDEO to "youtube", SearchSource.YOUTUBE_MUSIC to "ytm")) {
            val target = SearchTarget(source).clearQuery()
            assertEquals(source, target.source)
            assertEquals(source == SearchSource.YOUTUBE_MUSIC, target.showFilters("Air"))
            assertFalse(target.supportsSuggestions)
            assertEquals(null, target.trackLink("123456"))
            assertEquals(key, target.tab)
        }
    }
    @Test
    fun onlyMusicHasAlbumAndArtistFilters() {
        val music = SearchTarget(SearchSource.YOUTUBE_MUSIC)
        val tracks = music.copy(filter = SearchFilter.TRACK)
        assertTrue(tracks.includes(SearchFilter.TRACK))
        assertFalse(tracks.includes(SearchFilter.ARTIST))
        assertFalse(tracks.includes(SearchFilter.ALBUM))
        assertFalse(music.includes(SearchFilter.PLAYLIST))
        assertTrue(music.includes(SearchFilter.ALBUM))
        assertEquals(music, tracks.clearQuery())
        assertFalse(SearchTarget(SearchSource.YOUTUBE_VIDEO).showFilters("Artist"))
    }

    @Test
    fun newSessionStartsInYandex() {
        assertEquals(SearchSource.YANDEX, SearchTarget().source)
        assertEquals(SearchSource.YANDEX, SearchSource.entries.first())
    }
}
