package io.github.audiz.player

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecentPlaybackHistoryTest {
    @Test
    fun restoresAndPersistsOnlyTheLastThousandPlaybackStarts() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val written = CompletableDeferred<String>()
        val saved = (1..999).map(Int::toString) + "1"
        val history = RecentPlaybackHistory(
            scope,
            read = { Json.encodeToString(saved) },
            write = { written.complete(it) },
        )

        try {
            // Both starts arrive before the asynchronous restore finishes.
            history.record("local:1000:42")
            history.record("/music/my track.flac")
            withTimeout(5_000) { history.awaitLoaded() }
            assertTrue(history.wasPlayedRecently("1", 100))
            assertTrue(history.wasPlayedRecently("903", 100))
            assertFalse(history.wasPlayedRecently("902", 100))
            assertTrue(history.wasPlayedRecently("902", 101))
            assertTrue(history.wasPlayedRecently("3", 1_000))
            assertFalse(history.wasPlayedRecently("3", 999))
            assertFalse(history.wasPlayedRecently("2", 1_000))
            assertTrue(history.wasPlayedRecently("1000:55", 100))
            assertTrue(history.wasPlayedRecently("/music/my track.flac", 100))

            val snapshot = Json { ignoreUnknownKeys = true }
                .decodeFromString(PlaybackHistorySnapshot.serializer(), withTimeout(5_000) { written.await() })
            assertEquals(1_000, snapshot.entries.size)
            assertEquals("3", snapshot.entries.first().trackId)
            assertEquals(listOf("1", "1000", "/music/my track.flac"), snapshot.entries.takeLast(3).map { it.trackId })
        } finally {
            history.close()
            scope.cancel()
        }
    }

    @Test
    fun tracksRichMetadataOutcomesAndCrossSourceDeduplication() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val history = RecentPlaybackHistory(
            scope,
            read = { null },
            write = {},
            nowMs = { 1_765_000_000_000L },
        )
        try {
            withTimeout(5_000) { history.awaitLoaded() }
            val ytTrack = FullTrackInfo(
                id = "yt:abc123",
                title = "Nightfall",
                artists = listOf(FullArtistInfo(0L, "Artist One")),
                durationMs = 200_000L,
                coverUri = "https://img/one.jpg",
            )
            val localSkipped = FullTrackInfo(
                id = "local:/music/Skip Artist — Boring Song.m4a",
                title = "Boring Song",
                artists = listOf(FullArtistInfo(0L, "Skip Artist")),
                durationMs = 180_000L,
            )

            history.record(ytTrack.id, ytTrack)
            history.recordOutcome(ytTrack.id, listenedMs = 195_000L, durationMs = 200_000L, completed = true)

            history.record(localSkipped.id, localSkipped)
            history.recordOutcome(localSkipped.id, listenedMs = 8_000L, durationMs = 180_000L, completed = false)

            history.record(ytTrack.id, ytTrack)

            val yandexSameAsYt = FullTrackInfo(
                id = "555666",
                title = "Nightfall",
                artists = listOf(FullArtistInfo(1L, "Artist One")),
            )
            assertTrue(history.wasTrackPlayedRecently(yandexSameAsYt, 5))

            val uniqueList = history.toUniqueTracksNewestFirst()
            assertEquals(listOf("ytm:abc123", "local:/music/Skip Artist — Boring Song.m4a"), uniqueList.map { it.id })
            assertEquals("https://img/one.jpg", history.latestCoverUri())

            val scores = history.artistImplicitScores(currentNowMs = 1_765_000_000_000L)
            assertTrue((scores["artist one"] ?: 0f) > 0f)
            assertTrue((scores["skip artist"] ?: 0f) < 0f)
        } finally {
            history.close()
            scope.cancel()
        }
    }

    @Test
    fun localFileStaysLocalEvenWithNumericSuffixAndYoutubeAliasesCollapse() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val history = RecentPlaybackHistory(scope, read = { null }, write = {})
        try {
            withTimeout(5_000) { history.awaitLoaded() }
            val file = "local:/Music/HQ/Artist/Track [123].mp3"
            history.record(file, title = "Song", artist = "A")
            history.record("yt:abcdefghijk", title = "Video", artist = "B")
            history.record("ytm:abcdefghijk", title = "Video (HD)", artist = "B")
            history.record("123:222", title = "Original", artist = "C")
            assertEquals(
                listOf("123", "ytm:abcdefghijk", file),
                history.toUniqueTracksNewestFirst().map { it.id },
            )
        } finally {
            history.close()
            scope.cancel()
        }
    }

    @Test
    fun historyKeepsRecordsWhoseFallbackKeyEqualsTheirId() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val saved = PlaybackHistorySnapshot(entries = listOf(
            PlaybackHistoryEntry(key = "123", trackId = "123", title = "Song"),
        ))
        val history = RecentPlaybackHistory(scope, read = { Json.encodeToString(saved) }, write = {})
        try {
            withTimeout(5_000) { history.awaitLoaded() }
            assertEquals("123", history.toUniqueTracksNewestFirst().single().id)
        } finally {
            history.close()
            scope.cancel()
        }
    }
    @Test
    fun deduplicatesRapidReRecordsAndPrefersTrackMetadataDuration() = runBlocking {
        var stored: String? = null
        var now = 1_765_000_000_000L
        val scope = CoroutineScope(coroutineContext + Job())
        val history = RecentPlaybackHistory(
            scope = scope,
            read = { stored },
            write = { stored = it },
            nowMs = { now },
        )
        try {
            history.awaitLoaded()
            val ytTrack = FullTrackInfo(
                id = "yt:seek123",
                title = "Seek Test",
                durationMs = 210_000L,
                artists = listOf(FullArtistInfo(0L, "Seek Artist")),
            )

            // Первая запись со старым durationMs от предыдущего трека — должен выбраться durationMs из метаданных трека
            history.record(ytTrack.id, ytTrack, durationMs = 412_000L)
            now += 5_000L
            // Повторный onPlaybackStarted при seek через 5 секунд не должен плодить дубль
            history.record(ytTrack.id, ytTrack, durationMs = 210_000L)

            val unique = history.toUniqueTracksNewestFirst()
            assertEquals(1, unique.size)
            assertEquals(210_000L, unique.first().durationMs)

            // Если трек так и не доигран и прошло > 30 сек без прогресса — засчитывается как ранний скип
            val scores = history.artistImplicitScores(currentNowMs = now + 60_000L)
            assertTrue((scores["seek artist"] ?: 0f) < 0f)
        } finally {
            history.close()
            scope.cancel()
        }
    }

    @Test
    fun capsLongTermNegativeImplicitPenaltyForRepeatedSkips() = runBlocking {
        var now = 1_765_000_000_000L
        val scope = CoroutineScope(coroutineContext + Job())
        val history = RecentPlaybackHistory(
            scope = scope,
            read = { null },
            write = {},
            nowMs = { now },
        )
        try {
            history.awaitLoaded()
            repeat(40) { i ->
                val track = FullTrackInfo(
                    id = "yt:skip_$i",
                    title = "Track $i",
                    durationMs = 200_000L,
                    artists = listOf(FullArtistInfo(0L, "Frequent Artist")),
                )
                history.record(track.id, track)
                history.recordOutcome(track.id, listenedMs = 1_500L, durationMs = 200_000L, completed = false)
                now += 60_000L
            }
            val score = history.artistImplicitScores(currentNowMs = now)["frequent artist"] ?: 0f
            assertTrue(score < 0f)
            assertTrue(score >= -2.5f, "Expected capped implicit score >= -2.5, got $score")
        } finally {
            history.close()
            scope.cancel()
        }
    }

    @Test
    fun filtersOutShortSkipsWhenOnlyMeaningfulListensRequested() = runBlocking {
        var now = 1_765_000_000_000L
        val scope = CoroutineScope(coroutineContext + Job())
        val history = RecentPlaybackHistory(
            scope = scope,
            read = { null },
            write = {},
            nowMs = { now },
        )
        try {
            history.awaitLoaded()
            val listened = FullTrackInfo(
                id = "yt:good1",
                title = "Good Song",
                durationMs = 200_000L,
                artists = listOf(FullArtistInfo(0L, "Artist A")),
                coverUri = "https://img/good.jpg",
            )
            val skipped = FullTrackInfo(
                id = "yt:skip1",
                title = "Skipped Song",
                durationMs = 200_000L,
                artists = listOf(FullArtistInfo(0L, "Artist B")),
                coverUri = "https://img/skip.jpg",
            )

            history.record(skipped.id, skipped)
            history.recordOutcome(skipped.id, listenedMs = 5_000L, durationMs = 200_000L, completed = false)
            assertEquals(null, history.latestCoverUri(onlyMeaningfulListens = true))
            now += 60_000L
            history.record(listened.id, listened)
            history.recordOutcome(listened.id, listenedMs = 70_000L, durationMs = 200_000L, completed = false)
            now += 10_000L
            history.record(skipped.id, skipped)
            history.recordOutcome(skipped.id, listenedMs = 5_000L, durationMs = 200_000L, completed = false)

            // Защита от повторов всё равно помнит скипнутый трек
            assertTrue(history.wasTrackPlayedRecently(skipped, 10))
            // Но в экранной истории остаётся только реально прослушанный трек и его обложка
            assertEquals(listOf("ytm:good1"), history.toUniqueTracksNewestFirst(onlyMeaningfulListens = true).map { it.id })
            assertEquals("https://img/good.jpg", history.latestCoverUri(onlyMeaningfulListens = true))
        } finally {
            history.close()
            scope.cancel()
        }
    }
}
