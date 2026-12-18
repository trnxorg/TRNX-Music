package io.github.audiz.search

import io.github.audiz.api.MusicRepository
import io.github.audiz.models.FullTrackInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VersionServicesTest {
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
