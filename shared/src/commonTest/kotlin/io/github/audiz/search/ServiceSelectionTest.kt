package io.github.audiz.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServiceSelectionTest {
    private val sources = SearchSource.entries.toList()

    @Test
    fun localSearchFollowsTorrentsAndSurvivesHidingThem() {
        fun rows(enabled: List<SearchSource>, torrents: Boolean) = buildList {
            enabled.forEachSearchRow(torrents, torrentRow = { add("Торренты") }) { add(it.label) }
        }
        val both = listOf(SearchSource.YANDEX, SearchSource.LOCAL)
        assertEquals(listOf("Яндекс Музыка", "Торренты", "На устройстве"), rows(both, true))
        assertEquals(listOf("Яндекс Музыка", "На устройстве"), rows(both, false))
        assertEquals(listOf("Яндекс Музыка", "Торренты"), rows(both.take(1), true))
    }

    @Test
    fun spotifyRequiresExplicitOptInOnFreshAndExistingInstalls() {
        assertEquals(ServiceSelection(), ServiceSelection.decode(null, sources))
        assertEquals(ServiceSelection(), ServiceSelection.decode("unused", sources))
        for (raw in listOf(null, "", "SPOTIFY", "DEEZER,TORRENTS", "SPOTIFY,+SPOTIFY")) {
            assertFalse(SearchSource.SPOTIFY in ServiceSelection.decode(raw, sources))
        }
        assertEquals(sources - SearchSource.SPOTIFY, sources.filter { it in ServiceSelection.decode(null, sources) })
    }

    @Test
    fun spotifyToggleSurvivesRestartWithoutChangingOtherPreferences() {
        for (raw in listOf(null, "DEEZER,TORRENTS")) {
            val initial = ServiceSelection.decode(raw, sources)
            val on = initial.withSource(SearchSource.SPOTIFY, true, sources)
            val restored = ServiceSelection.decode(on.encode(), sources)
            assertTrue(SearchSource.SPOTIFY in restored)
            assertEquals(on, restored)
            val off = restored.withSource(SearchSource.SPOTIFY, false, sources)
            assertEquals(initial, ServiceSelection.decode(off.encode(), sources))
        }
    }

    @Test
    fun youtubeChoicesAndTorrentsAreIndependent() {
        val selected = ServiceSelection(torrents = false)
            .withSource(SearchSource.YOUTUBE_VIDEO, false, sources)
            .withSource(SearchSource.SPOTIFY, false, sources)
        val saved = ServiceSelection.decode(selected.encode(), sources)
        assertEquals(selected, saved)
        assertFalse(saved.torrents)
        assertTrue(SearchSource.YOUTUBE_MUSIC in saved)
        assertFalse(SearchSource.YOUTUBE_VIDEO in saved)
        assertTrue(SearchSource.SPOTIFY in saved.withSource(SearchSource.SPOTIFY, true, sources))
    }

    @Test
    fun cannotRemoveTheLastSearchableCatalog() {
        val available = listOf(SearchSource.YANDEX, SearchSource.DEEZER)
        val onlyDeezer = ServiceSelection().withSource(SearchSource.YANDEX, false, available)
        assertEquals(onlyDeezer, onlyDeezer.withSource(SearchSource.DEEZER, false, available))
        assertEquals(listOf(SearchSource.DEEZER), available.filter { it in onlyDeezer })
    }

    @Test
    fun switchingToBuildWithoutSpotifyLeavesSearchUsable() {
        val onlySpotify = ServiceSelection((sources - SearchSource.SPOTIFY).toSet(), torrents = false)
        val ordinary = sources - SearchSource.SPOTIFY
        val restored = ServiceSelection.decode(onlySpotify.encode(), ordinary)
        assertEquals(listOf(SearchSource.YANDEX), ordinary.filter { it in restored })
        assertFalse(restored.torrents)
    }
}
