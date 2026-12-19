package io.github.audiz.releases

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.NewReleaseAlbum
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeFreshTracksSelectorTest {

    private fun track(id: String, artist: String, title: String) = FullTrackInfo(
        id = id,
        title = title,
        available = true,
        durationMs = 200_000L,
        artists = listOf(FullArtistInfo(0L, artist)),
    )

    @Test
    fun picksOnlyNoveltiesOrPremiereEditorialPlaylists() {
        val playlists = listOf(
            PlaylistInfo(uid = 1, kind = 1, title = "Чарт России", trackCount = 30),
            PlaylistInfo(uid = 1, kind = 2, title = "Громкие новинки месяца", trackCount = 30),
            PlaylistInfo(uid = 1, kind = 3, title = "Вечерний чилл", trackCount = 30),
        )
        val picked = HomeFreshTracksSelector.pickNoveltiesEditorialPlaylist(playlists, Random(1))
        assertNotNull(picked)
        assertEquals("Громкие новинки месяца", picked.title)

        val noNovelties = listOf(PlaylistInfo(uid = 1, kind = 1, title = "Чарт России", trackCount = 30))
        assertNull(HomeFreshTracksSelector.pickNoveltiesEditorialPlaylist(noNovelties, Random(1)))
    }

    @Test
    fun mixesTwoYouTubeAndOneYandexWithDeduplicationAndFallback() {
        val yt = listOf(
            track("yt:a", "Roxette", "Neverending Love"),
            track("yt:b", "Timecop1983", "Into the Light"),
            track("yt:c", "NINA", "To See You"),
        )
        val ya = listOf(
            track("101", "Roxette", "Neverending Love"),
            track("102", "Moby", "Future Quiet"),
            track("103", "Enigma", "Hidden Track"),
        )

        val trio = HomeFreshTracksSelector.selectFreshTrio(
            yandexPool = ya,
            youtubePool = yt,
            isExcluded = { it.id == "103" },
            random = Random(7),
        )
        assertEquals(3, trio.size)
        assertEquals(2, trio.count { it.id.startsWith("yt:") })
        assertEquals(1, trio.count { !it.id.startsWith("yt:") })
        assertTrue(trio.none { it.id == "103" })

        val onlyYandex = HomeFreshTracksSelector.selectFreshTrio(
            yandexPool = ya,
            youtubePool = emptyList(),
            isExcluded = { it.id == "103" },
            random = Random(7),
        )
        assertEquals(2, onlyYandex.size)
    }

    @Test
    fun mergeNewReleasesDeduplicatesAndInterleavesYouTubeWithYandex() {
        val ya = listOf(
            NewReleaseAlbum(id = 1L, title = "Future Quiet", artists = listOf("Moby"), year = 2026),
            NewReleaseAlbum(id = 2L, title = "Yandex Album", artists = listOf("Artist B"), year = 2026),
        )
        val yt = listOf(
            NewReleaseAlbum(
                id = -10L,
                title = "Future Quiet",
                artists = listOf("Moby"),
                year = 2026,
                externalBrowseId = "yt:browse:MPREb_1",
            ),
            NewReleaseAlbum(
                id = -11L,
                title = "New Single",
                artists = listOf("Enigma"),
                year = 2026,
                externalBrowseId = "yt:browse:MPREb_2",
            ),
        )

        val merged = mergeNewReleases(ya, yt)
        assertEquals(3, merged.size)
        assertEquals("Future Quiet", merged[0].title)
        assertNull(merged[0].externalBrowseId)
        assertEquals("Yandex Album", merged[2].title)
        assertEquals("New Single", merged[1].title)
    }

    @Test
    fun shuffleAvoidsPreviousRecordingEvenAcrossSources() {
        val result = HomeFreshTracksSelector.selectFreshTrio(
            yandexPool = listOf(track("10", "Daft Punk", "Get Lucky")) + (1..3).map { track("$it", "Band", "Track $it") },
            youtubePool = listOf(track("ytm:1", "Daft Punk", "Get Lucky")),
            avoidTrackIds = setOf("10"),
        )
        assertEquals(setOf("1", "2", "3"), result.map { it.id }.toSet())
    }
}
