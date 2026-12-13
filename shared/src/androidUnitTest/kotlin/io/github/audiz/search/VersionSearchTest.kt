package io.github.audiz.search

import io.github.audiz.fckcensor.TorrentSearch
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.fckcensor.YtmMatcher
import io.github.audiz.torrent.TorrentAudioFile
import io.github.audiz.torrent.matchingSongs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class VersionSearchTest {
    private fun release(seeds: Int) = TorrentSearch.Result("Album $seeds", "$seeds", 100, seeds, "Test")

    @Test
    fun filtersUnrelatedSongsReturnedByTheSameArtist() {
        val q = VersionQuery("УННВ", "Дохлый номер")
        val version = VersionRow("dz:3684081812", "Дохлый номер", "УННВ", 234, "Deezer")
        assertTrue(q.matchesCatalogEntry(version))
        assertTrue(q.matchesCatalogEntry(version.copy(title = "Дохлый номер (Live)")))
        assertFalse(q.matchesCatalogEntry(version.copy(title = "Бас и ганджубас")))
        assertFalse(q.matchesCatalogEntry(version.copy(artist = "Другой исполнитель")))
    }

    @Test
    fun earlyResultsSurviveSlowAndBrokenSources() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val received = mutableListOf<VersionBatch>()
        val dz = VersionRow("dz:3684081812", "Дохлый номер", "УННВ", 234, "Deezer")
        runVersionSearch(listOf(
            VersionLookup("YouTube") { gate.await(); error("offline") },
            VersionLookup("Deezer") { VersionBatch("Deezer", listOf(dz)) },
        ), timeoutMs = 1000) {
            received.add(it)
            gate.complete(Unit)
        }
        assertEquals("Deezer", received.first().source)
        assertNotNull(received.last().error)
        assertEquals(listOf(dz), received.uniqueTracks())
    }

    @Test
    fun sameVideoAppearsOnceAcrossSourcesAndSeparateRecordingsRemain() {
        val yt = VersionRow("sameVideoID", "Дохлый номер", "УННВ", 234, "YouTube")
        val batches = listOf(VersionBatch("YouTube", listOf(yt)), VersionBatch("YouTube Music",
            listOf(yt.copy(source = "YouTube Music"), yt.copy(key = "otherVideo"))))
        assertEquals(listOf("sameVideoID", "otherVideo"), batches.uniqueTracks().map { it.key })
        val candidate = YtmMatcher.Candidate(yt.key, yt.title, yt.artist, yt.durationSec)
        assertEquals(listOf(candidate), YtmMatcher.pickRanked(yt.title, listOf(yt.artist), 0,
            listOf(candidate), allowEdits = true))
    }

    @Test
    fun checksMostSeededFirstPublishesBeforeNextAndSkipsCheckedReleases() = runBlocking {
        val events = mutableListOf<String>()
        val results = listOf(release(4), release(7), release(9), release(2), release(7))
        scanReleases(results, "Дохлый номер", setOf("4"), read = { r, title ->
            assertEquals("Дохлый номер", title)
            events.add("read ${r.seeds}")
            if (r.seeds == 7) error("no metadata")
            ReleaseCheck("magnet", listOf(TorrentAudioFile(2, "Disc 2/Дохлый номер.flac", 1234)))
        }) { id, hit -> events.add("found $id ${hit.count}") }
        assertEquals(listOf("read 9", "found 9 1", "read 7", "found 7 0", "read 2", "found 2 1"), events)
    }

    @Test
    fun releasePreviewKeepsTheSizeOfTheFirstMatchingFileOnly() {
        val files = listOf(
            TorrentAudioFile(1, "CD1/01. Intro.flac", 1_000_000),
            TorrentAudioFile(7, "CD1/07. Around The World.flac", 48L shl 20),
            TorrentAudioFile(31, "CD2/01. Around The World (Edit).flac", 25L shl 20),
        )
        val hit = ReleaseCheck("magnet", matchingSongs(files, "Around The World"))
        assertEquals(2, hit.count)
        val first = assertNotNull(hit.firstMatch)
        assertEquals("07. Around The World.flac", first.name)
        assertEquals(48L shl 20, first.size)
        val miss = ReleaseCheck("magnet", matchingSongs(files, "Something Else"))
        assertNull(miss.firstMatch)
        assertEquals(0, miss.count)
    }

    @Test
    fun choicesAreScopedToOneRecording() {
        val track = "913468019"
        try {
            YtmFallback.setOverride(track, "dz:3684081812")
            assertEquals("dz:3684081812", YtmFallback.getOverride(track))
            assertNull(YtmFallback.pinnedYandexId(track))
            YtmFallback.setOverride(track, "ym:12345")
            assertEquals("12345", YtmFallback.pinnedYandexId(track))
        } finally { YtmFallback.setOverride(track, null) }
    }
}
