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
import kotlin.random.Random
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
    fun persistsAndReloadsRadioSimilarityGraph() = runBlocking {
        val storage = HashMap<String, String>()
        val scope = CoroutineScope(coroutineContext + Job())
        val store = ArtistSimilarityStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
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
    fun offlineRankerPrioritizesGraphNeighborsOfLockedAnchorAndDemotesCooledArtists() {
        val anchor = localTrack("/m/a.m4a", "Enigma", "Mea Culpa")
        val neighbor = localTrack("/m/b.m4a", "Gregorian", "So Sad")
        val unrelated = localTrack("/m/c.m4a", "Metallica", "One")
        val cooled = localTrack("/m/d.m4a", "Rammstein", "Du Hast")

        val graph = ArtistSimilarityGraph(
            mapOf(
                "enigma" to mapOf("gregorian" to 0.85f),
                "gregorian" to mapOf("enigma" to 0.85f),
            )
        )
        val mood = OurWaveSessionSnapshot(
            phase = WaveMoodPhase.LOCKED,
            moodConfidence = 0.7f,
            positiveAnchors = listOf(anchor),
            cooledArtists = setOf("rammstein"),
        )
        val ranked = OurWaveRanker.rankAndDiversify(
            candidates = listOf(cooled, unrelated, neighbor),
            profile = OurWaveTasteProfile(emptyMap(), emptyMap(), emptySet()),
            mode = OurWaveMode.OFFLINE,
            limit = 3,
            sessionMood = mood,
            similarityGraph = graph,
            random = Random(42),
        )
        assertEquals("Gregorian", ranked.first().artists.first().name)
        assertEquals("Rammstein", ranked.last().artists.first().name)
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

    @Test
    fun onlineRankerUsesSimilarityGraphToShiftVibeAwayFromCooledLikedArtist() {
        val likes = (1..10).map { idx ->
            LikedTrackEntry(
                key = "roxette::hit $idx",
                artist = "Roxette",
                title = "Hit $idx",
                likedAt = 1_700_000_000_000L,
            )
        }
        val profile = OurWaveRanker.buildTasteProfile(
            likes = likes,
            implicitArtistScores = mapOf("roxette" to -2.5f),
            nowMs = 1_700_000_000_000L,
        )
        // Долгосрочный вес любимого артиста остаётся положительным, несмотря на скипы.
        assertTrue((profile.artistWeights["roxette"] ?: 0f) > 0f)

        val timecopAnchor = FullTrackInfo(
            id = "yt:tc1",
            title = "On the Run",
            available = true,
            artists = listOf(FullArtistInfo(0L, "Timecop1983")),
        )
        val dynatronCandidate = FullTrackInfo(
            id = "yt:dyn1",
            title = "Pulse Power",
            available = true,
            artists = listOf(FullArtistInfo(0L, "Dynatron")),
        )
        val roxetteCandidate = FullTrackInfo(
            id = "yt:rox1",
            title = "Listen to Your Heart",
            available = true,
            artists = listOf(FullArtistInfo(0L, "Roxette")),
        )
        val madonnaCandidate = FullTrackInfo(
            id = "yt:mad1",
            title = "Frozen",
            available = true,
            artists = listOf(FullArtistInfo(0L, "Madonna")),
        )
        val graph = ArtistSimilarityGraph(
            mapOf(
                "timecop1983" to mapOf("dynatron" to 0.95f),
                "dynatron" to mapOf("timecop1983" to 0.95f),
                "roxette" to mapOf("madonna" to 0.95f),
                "madonna" to mapOf("roxette" to 0.95f),
            )
        )
        val mood = OurWaveSessionSnapshot(
            phase = WaveMoodPhase.LOCKED,
            moodConfidence = 0.8f,
            positiveAnchors = listOf(timecopAnchor),
            cooledArtists = setOf("roxette"),
        )
        val ranked = OurWaveRanker.rankAndDiversify(
            candidates = listOf(roxetteCandidate, madonnaCandidate, dynatronCandidate),
            profile = profile,
            mode = OurWaveMode.PERSONAL,
            limit = 3,
            sessionMood = mood,
            similarityGraph = graph,
            random = Random(7),
        )
        assertEquals("Dynatron", ranked.first().artists.first().name)
    }

    @Test
    fun persistsCompactV3SnapshotAndReloadsExactWeights() = runBlocking {
        val storage = HashMap<String, String>()
        val path = ArtistSimilarityStore.storagePath("/tmp/music")
        val scope = CoroutineScope(coroutineContext + Job())
        val writer = ArtistSimilarityStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { storage[it] },
            writeStorage = { p, content ->
                storage[p] = content
                true
            },
            writeDebounceMs = 5_000L,
        )
        try {
            writer.loadFromDisk()
            writer.recordRadioBatch("Enigma", listOf("Gregorian", "Era"))
            writer.reinforcePositiveVibe(listOf("Enigma"), "Delerium", liked = true)
        } finally {
            // close() обязан синхронно сбросить ожидающий в debounce-окне снимок на диск.
            writer.close()
        }

        val savedJson = storage[path].orEmpty()
        assertTrue(savedJson.contains("\"version\":3"), "Expected v3 compact format, got: $savedJson")
        assertTrue(savedJson.contains("\"packedEdges\""), "Expected packedEdges in v3 snapshot")
        assertTrue(!savedJson.contains("\"edges\":"), "Legacy verbose edges map must not be written in v3")

        val reader = ArtistSimilarityStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { storage[it] },
            writeStorage = { _, _ -> true },
            writeDebounceMs = 0L,
        )
        try {
            reader.loadFromDisk()
            val reloaded = reader.snapshotGraph()
            assertEquals(0.24f, reloaded.similarity("Enigma", "Gregorian"), 0.002f)
            assertEquals(0.18f, reloaded.similarity("Enigma", "Delerium"), 0.002f)
        } finally {
            reader.close()
            scope.cancel()
        }
    }

    @Test
    fun protectsCoreAndFreshNewcomersWhenPruningAtCapacity() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val store = ArtistSimilarityStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { null },
            writeStorage = { _, _ -> true },
            coreArtistsProvider = { setOf("Protected Core Artist") },
            writeDebounceMs = 0L,
        )
        try {
            store.loadFromDisk()
            // Защищённый артист ядра со слабой одиночной связью (0.14) — без защиты ядра вылетел бы первым.
            store.recordStationBatch(listOf("Protected Core Artist", "Hub Anchor"))

            // Доводим размер графа ровно до PRUNE_TRIGGER_ARTISTS (3360 узлов), чтобы следующий новичок вызвал реальную чистку.
            val pairsToReachTrigger = (ArtistSimilarityStore.PRUNE_TRIGGER_ARTISTS - 2) / 2
            for (i in 1..pairsToReachTrigger) {
                store.recordStationBatch(listOf("Old Periphery A$i", "Old Periphery B$i"))
            }
            assertEquals(ArtistSimilarityStore.PRUNE_TRIGGER_ARTISTS, store.artistCount())

            // Добавление новичка перешагивает порог 3360 -> запускает prune до 3200, но новичок и ядро обязаны выжить.
            store.recordRadioBatch("Hub Anchor", listOf("Fresh Discovery Artist"))

            assertTrue(store.artistCount() <= ArtistSimilarityStore.MAX_ARTISTS)
            val graph = store.snapshotGraph()
            assertTrue(
                graph.similarity("Protected Core Artist", "Hub Anchor") >= 0.13f,
                "Core taste artist must survive pruning against radio periphery"
            )
            assertTrue(
                graph.similarity("Fresh Discovery Artist", "Hub Anchor") >= 0.23f,
                "Fresh newcomer must survive initial pruning window instead of instant eviction"
            )
        } finally {
            store.close()
            scope.cancel()
        }
    }

    @Test
    fun boundedTwoHopConnectsStrongSecondCircleAndIgnoresWeakNoise() {
        val graph = ArtistSimilarityGraph(
            mapOf(
                "enigma" to mapOf("gregorian" to 0.85f, "noisehub" to 0.24f),
                "gregorian" to mapOf("enigma" to 0.85f, "era" to 0.80f),
                "era" to mapOf("gregorian" to 0.80f),
                "noisehub" to mapOf("enigma" to 0.24f, "randompop" to 0.24f),
                "randompop" to mapOf("noisehub" to 0.24f),
            )
        )
        val twoHopStrong = graph.similarity("Enigma", "Era")
        assertTrue(twoHopStrong in 0.15f..0.24f, "Expected bounded 2-hop similarity, got $twoHopStrong")
        assertEquals(twoHopStrong, graph.similarity("Era", "Enigma"), 0.0001f)
        assertEquals(0f, graph.similarity("Enigma", "RandomPop"), "Weak radio edges (< 0.35) must not form 2-hop bridges")
    }
}
