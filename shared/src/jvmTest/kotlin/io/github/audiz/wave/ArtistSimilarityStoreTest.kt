package io.github.audiz.wave

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.player.PlaybackHistoryOrigin
import io.github.audiz.player.RecentPlaybackHistory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArtistSimilarityStoreTest {

    private fun localTrack(path: String, artist: String, title: String): FullTrackInfo = FullTrackInfo(
        id = "local:$path",
        title = title,
        available = true,
        durationMs = 200_000L,
        artists = listOf(FullArtistInfo(id = 0L, name = artist)),
    )

    @Test
    fun buildsPlaylistCoOccurrenceAndIgnoresLikesPlaylist() {
        val tracks = listOf(
            localTrack("/music/enigma.m4a", "Enigma", "Mea Culpa"),
            localTrack("/music/gregorian.m4a", "Gregorian", "So Sad"),
            localTrack("/music/metallica.m4a", "Metallica", "One"),
        )
        val playlists = listOf(
            LocalPlaylist(
                id = "p1",
                title = "New Age",
                trackPaths = listOf("/music/enigma.m4a", "/music/gregorian.m4a"),
            ),
            LocalPlaylist(
                id = "p_likes",
                title = "Мне нравится",
                sourceKey = "likes",
                trackPaths = listOf("/music/enigma.m4a", "/music/metallica.m4a"),
            ),
        )

        val edges = OfflineWaveMetadataTools.buildPlaylistCoOccurrenceEdges(playlists, tracks)
        val graph = ArtistSimilarityGraph(edges)
        assertTrue(graph.similarity("Enigma", "Gregorian") > 0.3f)
        assertEquals(0f, graph.similarity("Enigma", "Metallica"))
    }

    @Test
    fun enrichesLocalTracksWithGenreAndYearFromLikes() {
        val local = listOf(
            localTrack("/music/enigma1.m4a", "Enigma", "Mea Culpa"),
            localTrack("/music/enigma2.m4a", "Enigma", "Sadeness"),
        )
        val likes = listOf(
            LikedTrackEntry(
                key = "enigma|mea culpa",
                artist = "Enigma",
                title = "Mea Culpa",
                genre = "newage",
                year = 1990,
            ),
        )

        val enriched = OfflineWaveMetadataTools.enrichLocalTracksMetadata(local, likes, emptyList())
        assertEquals("newage", enriched[0].albums.firstOrNull()?.genre)
        assertEquals(1990, enriched[0].albums.firstOrNull()?.year)
        // Второй трек того же артиста получает доминирующий жанр артиста даже без точного совпадения по названию.
        assertEquals("newage", enriched[1].albums.firstOrNull()?.genre)
    }

    @Test
    fun switchingMusicFoldersDoesNotMergeUnrelatedGraphs() = runBlocking {
        var root = "/first"
        val storage = HashMap<String, String>()
        val scope = CoroutineScope(coroutineContext + Job())
        val store = ArtistSimilarityStore(
            scope = scope,
            getMusicStoragePath = { root },
            readStorage = { storage[it] },
            writeStorage = { path, content ->
                storage[path] = content
                true
            },
        )
        try {
            store.loadFromDisk()
            store.recordRadioBatch("Enigma", listOf("Gregorian", "Era"))
            val snap = store.snapshotGraph()
            assertTrue(snap.similarity("Enigma", "Gregorian") > 0.2f)
            assertTrue(snap.similarity("Era", "Enigma") > 0.2f)
            root = "/second"
            store.loadFromDisk()
            assertTrue(store.snapshotGraph().isEmpty())
        } finally {
            store.close()
            scope.cancel()
        }
    }

    @Test
    fun ranksEarlierRadioCandidatesHigherWeakensOnSkipAndDeflatesV1OnMigration() = runBlocking {
        val storage = HashMap<String, String>()
        val path = ArtistSimilarityStore.storagePath("/tmp/music")
        // Старый v1 граф с раздутой кэшем связью 1.0
        storage[path] = """{"edges":{"enigma":{"madonna":1.0,"gregorian":1.0},"madonna":{"enigma":1.0},"gregorian":{"enigma":1.0}}}"""
        val scope = CoroutineScope(coroutineContext + Job())
        val store = ArtistSimilarityStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { storage[it] },
            writeStorage = { p, content ->
                storage[p] = content
                true
            },
        )
        try {
            store.loadFromDisk()
            val afterMigration = store.snapshotGraph()
            assertEquals(0.65f, afterMigration.similarity("Enigma", "Madonna"), 0.01f)

            // Ранний скип ослабляет ложную связь
            store.weakenEdge("Enigma", "Madonna")
            val afterWeaken = store.snapshotGraph()
            assertTrue(afterWeaken.similarity("Enigma", "Madonna") < 0.55f)

            // Позиции в начале ответа радио дают больший прирост, чем дальний хвост
            val batch = (1..15).map { "Artist $it" }
            store.recordRadioBatch("Timecop1983", batch)
            val snap = store.snapshotGraph()
            assertTrue(
                snap.similarity("Timecop1983", "Artist 1") > snap.similarity("Timecop1983", "Artist 14") * 3f,
                "Expected top radio candidate to outweigh tail candidate"
            )
        } finally {
            store.close()
            scope.cancel()
        }
    }

    @Test
    fun offlineWavePlaysAreExcludedFromCoListenedPairs() = runBlocking {
        var now = 1_000_000L
        val scope = CoroutineScope(coroutineContext + Job())
        val history = RecentPlaybackHistory(
            scope = scope,
            read = { null },
            write = {},
            nowMs = { now },
        )
        try {
            history.awaitLoaded()
            history.record("1", title = "A", artist = "Enigma", durationMs = 200_000L, origin = PlaybackHistoryOrigin.USER)
            history.recordOutcome("1", listenedMs = 190_000L, durationMs = 200_000L, completed = true)
            now += 60_000L
            history.record("2", title = "B", artist = "Gregorian", durationMs = 200_000L, origin = PlaybackHistoryOrigin.ONLINE_WAVE)
            history.recordOutcome("2", listenedMs = 190_000L, durationMs = 200_000L, completed = true)
            now += 60_000L
            history.record("3", title = "C", artist = "Metallica", durationMs = 200_000L, origin = PlaybackHistoryOrigin.OFFLINE_WAVE)
            history.recordOutcome("3", listenedMs = 190_000L, durationMs = 200_000L, completed = true)
            now += 60_000L
            history.record("4", title = "D", artist = "Rammstein", durationMs = 200_000L, origin = PlaybackHistoryOrigin.OFFLINE_WAVE)
            history.recordOutcome("4", listenedMs = 190_000L, durationMs = 200_000L, completed = true)
            now += 60_000L
            history.record("5", title = "E", artist = "Era", durationMs = 200_000L, origin = PlaybackHistoryOrigin.USER)
            history.recordOutcome("5", listenedMs = 190_000L, durationMs = 200_000L, completed = true)

            val pairs = history.coListenedArtistPairs()
            assertEquals(listOf("Enigma" to "Gregorian"), pairs)
        } finally {
            history.close()
            scope.cancel()
        }
    }

    @Test
    fun normalizesChannelSuffixesAndCollabsInGraph() {
        assertEquals("elysion", normalizeGraphArtist("Elysion Official"))
        assertEquals("moby", normalizeGraphArtist("Moby featuring Mylene Farmer"))
        assertEquals("blank & jones", normalizeGraphArtist("Blank & Jones with Elles"))
        assertEquals("enigma", normalizeGraphArtist("Enigma - Topic"))
    }
}
