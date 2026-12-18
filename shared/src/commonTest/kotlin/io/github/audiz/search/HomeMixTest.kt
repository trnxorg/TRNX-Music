package io.github.audiz.search

import io.github.audiz.ui.HomeLayout
import io.github.audiz.ui.HomeSection
import kotlin.test.*

class HomeMixTest {
    @Test fun personalStreamAlternatesSeedsAndSkipsRepeats() {
        val groups = listOf(listOf("a", "b", "c"), emptyList(), listOf("d", "a"), listOf("e", "b", "f", "g"))
        assertEquals(listOf("a", "d", "e", "b", "c", "f", "g"), interleaveRecommendations(groups) { it })
        assertEquals(listOf("a", "b", "c"), interleaveRecommendations(groups.take(1)) { it })
        assertTrue(interleaveRecommendations<String>(emptyList()) { it }.isEmpty())
    }

    @Test fun onlyEnabledMusicServicesHaveCards() {
        assertEquals(listOf(HomeMix.WAVE, HomeMix.SUPER, HomeMix.CLOUD, HomeMix.FLOW),
            HomeMix.cards(SearchSource.entries))
        assertTrue(HomeMix.cards(listOf(SearchSource.SPOTIFY, SearchSource.YOUTUBE_VIDEO)).isEmpty())
        assertEquals(listOf(HomeMix.CLOUD), HomeMix.cards(listOf(SearchSource.SOUNDCLOUD)))
        assertNull(HomeMix.fromKey("yt:browse:VL1"))
        HomeMix.entries.forEach { assertEquals(it, HomeMix.fromKey(it.key)) }
    }

    @Test fun keepVisibilityButMoveOldDefaultShelves() {
        val saved = HomeLayout.parse("wave:1,releases:1,quick:1,fresh:0,library:1,continue:1,local:1")
        assertFalse(saved.isVisible(HomeSection.FRESH_TRACKS))
        assertEquals(listOf(HomeSection.WAVE, HomeSection.QUICK_ACCESS), saved.visibleSections.take(2))
        assertEquals(listOf(HomeSection.NEW_RELEASES, HomeSection.SOUNDCLOUD), saved.visibleSections.takeLast(2))
    }

    @Test fun customOrderAndHiddenSectionsSurviveChanges() {
        val saved = HomeLayout.parse("library:1,releases:1,wave:0,quick:1,fresh:1,continue:0,local:1")
        assertEquals(listOf(HomeSection.LIBRARY, HomeSection.NEW_RELEASES), saved.visibleSections.take(2))
        assertFalse(saved.isVisible(HomeSection.WAVE))
        val changed = saved.withVisible(HomeSection.SOUNDCLOUD, false)
        assertEquals(changed, HomeLayout.parse(changed.serialize()))
    }
}
