package io.github.audiz.releases

import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.YouTubeArtistReleasesResult
import io.github.audiz.ui.HomeLayout
import io.github.audiz.ui.HomeSection
import io.github.audiz.ui.homeFeedPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class YouTubeNewReleasesServiceTest {
    @Test
    fun pinnedSourceAndHiddenSectionsAvoidBackgroundWork() {
        val noAlbums = HomeLayout().withVisible(HomeSection.NEW_RELEASES, false)
        val pinned = homeFeedPlan(noAlbums, false, "playlist", true, true)
        assertFalse(pinned.youtubeTracks || pinned.yandexTracks || pinned.youtubeReleases)
        val hidden = homeFeedPlan(noAlbums.withVisible(HomeSection.FRESH_TRACKS, false), false, null, true, true)
        assertFalse(hidden.youtubeTracks || hidden.yandexTracks || hidden.youtubeReleases || hidden.yandexReleases)
        val onlyYoutube = homeFeedPlan(noAlbums, false, null, false, true)
        assertTrue(onlyYoutube.youtubeTracks && onlyYoutube.youtubeReleases)
        assertFalse(onlyYoutube.yandexTracks || onlyYoutube.yandexReleases)
        val collections = homeFeedPlan(noAlbums, true, null, true, false)
        assertTrue(collections.yandexReleases)
        assertFalse(collections.youtubeTracks || collections.yandexTracks || collections.youtubeReleases)
    }

    @Test
    fun chooseDifferentArtistsWhenOneHasSeveralNewSingles() {
        fun album(id: String, name: String) = release(id, name, 2026).releases.single()
        val singles = listOf(album("1", "Moby"), album("2", "MOBY"), album("3", "Moby"))
        assertEquals(listOf("MPRE1", "MPRE2", "MPRE3"), freshAlbumIds(singles))
        assertEquals(listOf("MPRE1", "MPRE4", "MPRE2"), freshAlbumIds(singles + album("4", "The Weeknd")))
    }

    private val artists = listOf("Daft Punk" to 3f)
    private fun release(id: String, name: String, year: Int) = YouTubeArtistReleasesResult(id, name, listOf(
        NewReleaseAlbum(-1, "New", listOf(name), "cover", year, externalBrowseId = "MPRE$id"),
    ))

    @Test
    fun disabledOfflineHiddenAndEmptyProfilesDoNotResolveArtists() = runBlocking {
        var enabled = false
        var online = true
        var count = 0
        val service = YouTubeNewReleasesService({ enabled }, { online }, { count++; "UC" }, ::release)
        assertTrue(service.load("", artists) { false }.isEmpty())
        enabled = true
        online = false
        assertTrue(service.load("", artists) { false }.isEmpty())
        online = true
        assertTrue(service.load("", artists) { true }.isEmpty())
        assertTrue(service.load("", emptyList()) { false }.isEmpty())
        assertEquals(0, count)
    }

    @Test
    fun cacheSurvivesRestartAndNeverReturnsHiddenArtist() = runBlocking {
        val directory = Files.createTempDirectory("trnx-yt-new-").toFile()
        try {
            var now = 1_798_761_600_000L
            val calls = AtomicInteger()
            fun service() = YouTubeNewReleasesService({ true }, { true }, { "UC" },
                { id, name, year -> calls.incrementAndGet(); release(id, name, year) }, { now })
            val first = service().load(directory.path, artists) { false }
            assertEquals("MPREUC", first.single().externalBrowseId)
            assertEquals(first, service().load(directory.path, artists) { false })
            assertTrue(service().load(directory.path, artists) { true }.isEmpty())
            assertEquals(1, calls.get())
            now += 13 * 3_600_000L
            assertEquals(first, service().load(directory.path, artists) { false })
            assertEquals(2, calls.get())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun oneBrokenArtistDoesNotHideTheOthersAndRequestsAreBounded() = runBlocking {
        val count = AtomicInteger()
        val service = YouTubeNewReleasesService({ true }, { true }, { name ->
            count.incrementAndGet()
            if (name == "Artist1") error("timeout")
            "UC$name"
        }, ::release)
        val found = service.load("", (1..100).map { "Artist$it" to 1f }) { false }
        assertEquals(6, count.get())
        assertEquals(5, found.size)
    }

    @Test
    fun prolificArtistDoesNotCrowdOutOtherReleases() = runBlocking {
        val service = YouTubeNewReleasesService({ true }, { true }, { "UC$it" }, { id, name, year ->
            val page = release(id, name, year)
            val album = page.releases.single()
            page.copy(releases = listOf(
                album.copy(title = "Last year", year = year - 1, externalBrowseId = "MPRE0"), album,
                album.copy(title = "NEW", externalBrowseId = "MPRE1"),
                album.copy(title = "Another", externalBrowseId = "MPRE2"),
            ))
        })
        assertEquals(listOf("New", "Another"), service.load("", artists) { false }.map { it.title })
    }

    @Test
    fun partialResultsRetrySoonerThanCompleteResults() = runBlocking {
        var time = 1_798_761_600_000L
        var online = false
        val service = YouTubeNewReleasesService({ true }, { true }, { "UC$it" }, { id, name, year ->
            if (name == "Second" && !online) null else release(id, name, year)
        }, { time })
        val names = listOf("First" to 1f, "Second" to 1f)
        assertEquals(1, service.load("", names) { false }.size)
        online = true
        time += 60_000L
        assertEquals(1, service.load("", names) { false }.size)
        time += 30 * 60_000L
        assertEquals(2, service.load("", names) { false }.size)
    }

    @Test
    fun cancellationIsNotConvertedToAnEmptyCache() = runBlocking {
        val service = YouTubeNewReleasesService({ true }, { true }, { throw CancellationException() }, ::release)
        assertFailsWith<CancellationException> { service.load("", artists) { false } }
        Unit
    }
}
