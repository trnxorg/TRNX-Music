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
        for ((source, key) in listOf(
            SearchSource.DEEZER to "deezer", SearchSource.YOUTUBE_VIDEO to "youtube",
            SearchSource.YOUTUBE_MUSIC to "ytm", SearchSource.SOUNDCLOUD to "soundcloud",
            SearchSource.SPOTIFY to "spotify", SearchSource.LOCAL to "local",
        )) {
            val target = SearchTarget(source).clearQuery()
            assertEquals(source, target.source)
            assertFalse(target.showFilters("Air"))
            assertFalse(target.supportsSuggestions)
            assertEquals(null, target.trackLink("123456"))
            assertEquals(key, target.tab)
        }
    }
    @Test
    fun musicCatalogsUseInlineGroupsInsteadOfStickyTabs() {
        assertEquals(
            listOf(SearchSource.DEEZER, SearchSource.YOUTUBE_MUSIC, SearchSource.SOUNDCLOUD),
            SearchSource.entries.filter { it.hasMusicGroups },
        )
        assertFalse(SearchTarget(SearchSource.YOUTUBE_VIDEO).showFilters("Artist"))
    }

    @Test
    fun newSessionStartsInYandex() {
        assertEquals(SearchSource.YANDEX, SearchTarget().source)
        assertEquals(
            listOf(SearchSource.YANDEX, SearchSource.DEEZER, SearchSource.YOUTUBE_MUSIC,
                SearchSource.YOUTUBE_VIDEO, SearchSource.SOUNDCLOUD, SearchSource.SPOTIFY, SearchSource.LOCAL),
            SearchSource.entries.toList(),
        )
    }
}
