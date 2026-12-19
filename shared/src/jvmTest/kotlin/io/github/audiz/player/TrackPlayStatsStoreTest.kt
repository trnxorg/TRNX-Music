package io.github.audiz.player

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.likes.buildTrackTasteLookupKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackPlayStatsStoreTest {

    @Test
    fun changingLibraryDoesNotCarryOverPlayCounts() = runBlocking {
        var path = "one"
        val store = TrackPlayStatsStore(this, { path }, { null }, { _, _ -> true })
        try {
            store.loadFromDisk()
            store.recordPlay("dz:10", title = "Song", artist = "Band")
            assertFalse(store.snapshot().isEmpty())
            path = "two"
            store.loadFromDisk()
            assertTrue(store.snapshot().isEmpty())
        } finally {
            store.close()
        }
    }

    private val dayMs = 86_400_000L

    @Test
    fun detectsFatigueAndRediscoveryAndProtectsArtistOnFatiguedSkip() = runBlocking {
        var now = 1_765_000_000_000L
        val storage = HashMap<String, String>()
        val scope = CoroutineScope(coroutineContext + Job())
        val store = TrackPlayStatsStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { storage[it] },
            writeStorage = { p, c ->
                storage[p] = c
                true
            },
            nowMs = { now },
        )
        val history = RecentPlaybackHistory(
            scope = scope,
            read = { null },
            write = {},
            nowMs = { now },
        )
        try {
            store.loadFromDisk()
            history.awaitLoaded()

            val overplayed = FullTrackInfo(
                id = "yt:over1",
                title = "Mein Herz Brennt",
                durationMs = 240_000L,
                artists = listOf(FullArtistInfo(0L, "Rammstein")),
            )
            val forgotten = FullTrackInfo(
                id = "yt:old1",
                title = "Sonne",
                durationMs = 240_000L,
                artists = listOf(FullArtistInfo(0L, "Rammstein")),
            )

            // «Sonne» слушали 4 раза давно (35 дней назад)
            repeat(4) {
                store.recordPlay(forgotten.id, forgotten)
                store.recordOutcome(forgotten.id, listenedMs = 230_000L, durationMs = 240_000L, completed = true)
                now += 60_000L
            }

            // Прошло 35 дней: «Mein Herz Brennt» заездили 4 раза за 2 дня, затем скипнули
            now += 35 * dayMs
            repeat(4) {
                store.recordPlay(overplayed.id, overplayed)
                store.recordOutcome(overplayed.id, listenedMs = 230_000L, durationMs = 240_000L, completed = true)
                now += 6 * 3_600_000L
            }
            store.recordPlay(overplayed.id, overplayed)
            store.recordOutcome(overplayed.id, listenedMs = 8_000L, durationMs = 240_000L, completed = false)

            // Запишем скип заезженного трека в историю и проверим, что артиста не штрафует
            history.record(overplayed.id, overplayed)
            history.recordOutcome(overplayed.id, listenedMs = 8_000L, durationMs = 240_000L, completed = false)

            val view = store.snapshot()
            val fatiguedKeys = view.fatiguedKeys(now)
            val overKeys = buildTrackTasteLookupKeys("Rammstein", overplayed.title, listOf("Rammstein"), null)
            val oldKeys = buildTrackTasteLookupKeys("Rammstein", forgotten.title, listOf("Rammstein"), null)

            assertTrue(overKeys.any { it in fatiguedKeys }, "Overplayed track should be marked fatigued")
            assertFalse(oldKeys.any { it in fatiguedKeys }, "Forgotten track should not be fatigued")

            val overFresh = view.freshnessAdjustment(overKeys, now, isOffline = false)
            val oldFresh = view.freshnessAdjustment(oldKeys, now, isOffline = false)
            assertTrue(overFresh < -1.0f, "Expected strong fatigue penalty, got $overFresh")
            assertTrue(oldFresh >= 0.75f, "Expected rediscovery bonus, got $oldFresh")

            val rediscovery = view.rediscoveryTracks(now)
            assertEquals(listOf("ytm:old1"), rediscovery.map { it.id })

            val implicitWithProtection = history.artistImplicitScores(currentNowMs = now, fatiguedTrackKeys = fatiguedKeys)
            assertEquals(0f, implicitWithProtection["rammstein"] ?: 0f, "Fatigued skip must not penalize artist")

        } finally {
            store.close()
            history.close()
            scope.cancel()
        }
    }

    @Test
    fun bootstrapsFromRecentPlaybackHistoryWhenEmpty() = runBlocking {
        val now = 1_765_000_000_000L
        val scope = CoroutineScope(coroutineContext + Job())
        val store = TrackPlayStatsStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { null },
            writeStorage = { _, _ -> true },
            nowMs = { now },
        )
        try {
            store.loadFromDisk()
            store.bootstrapFromHistoryIfEmpty(
                listOf(
                    PlaybackHistoryEntry(
                        key = "enigma::sadeness",
                        trackId = "yt:en1",
                        artist = "Enigma",
                        title = "Sadeness",
                        durationMs = 250_000L,
                        listenedMs = 240_000L,
                        completed = true,
                        playedAt = now - 30 * dayMs,
                    ),
                    PlaybackHistoryEntry(
                        key = "enigma::sadeness",
                        trackId = "yt:en1",
                        artist = "Enigma",
                        title = "Sadeness",
                        durationMs = 250_000L,
                        listenedMs = 240_000L,
                        completed = true,
                        playedAt = now - 25 * dayMs,
                    ),
                    PlaybackHistoryEntry(
                        key = "enigma::sadeness",
                        trackId = "yt:en1",
                        artist = "Enigma",
                        title = "Sadeness",
                        durationMs = 250_000L,
                        listenedMs = 240_000L,
                        completed = true,
                        playedAt = now - 22 * dayMs,
                    ),
                )
            )
            val entry = store.snapshot().find(listOf("enigma::sadeness"))
            assertEquals(3, entry?.playCount)
            assertEquals(3, entry?.completedCount)
            assertTrue(entry?.isRediscoveryCandidate(now) == true)
            assertTrue(entry?.isSoftLiked() == true)
            assertEquals(3f / 20f, entry?.softLikeLevel() ?: 0f, 0.001f)

            assertEquals(listOf("enigma::sadeness"), store.snapshot().softLikedEntries().map { it.key })
        } finally {
            store.close()
            scope.cancel()
        }
    }

    @Test
    fun repeatedListeningNeedsTwoCompletionsAndAnEarlySkipSuspendsIt() = runBlocking {
        var clock = 1_765_000_000_000L
        val store = TrackPlayStatsStore(this, { "test" }, { null }, { _, _ -> true }, nowMs = { clock })
        try {
            store.loadFromDisk()
            fun listen(ms: Long, completed: Boolean = false): Boolean {
                clock += 150_000L
                store.recordPlay("dz:10", title = "Song", artist = "Band")
                store.recordOutcome("dz:10", ms, 100_000L, completed)
                return store.exportEntries().single().isSoftLiked()
            }
            assertFalse(listen(69_999L))
            assertFalse(listen(70_000L))
            assertTrue(listen(70_000L))
            assertFalse(listen(10_000L))
            assertTrue(listen(0L, completed = true))
            val entries = store.exportEntries()
            assertEquals(0, store.mergeEntries(entries))
            assertEquals(entries, store.exportEntries())
        } finally {
            store.close()
        }
    }
    @Test
    fun oftenSkippedNeverCompletedTrackReceivesStrongPenalty() = runBlocking {
        var now = 1_765_000_000_000L
        val scope = CoroutineScope(coroutineContext + Job())
        val store = TrackPlayStatsStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { null },
            writeStorage = { _, _ -> true },
            nowMs = { now },
        )
        try {
            store.loadFromDisk()
            val skippedTrack = FullTrackInfo(
                id = "yt:sting1",
                title = "Desert Rose",
                durationMs = 280_000L,
                artists = listOf(FullArtistInfo(0L, "Sting")),
            )
            repeat(3) {
                store.recordPlay(skippedTrack.id, skippedTrack)
                store.recordOutcome(skippedTrack.id, listenedMs = 10_000L, durationMs = 280_000L, completed = false)
                now += 3 * dayMs
            }
            now += 5 * dayMs
            val keys = io.github.audiz.wave.OurWaveRanker.trackTasteKeys(skippedTrack)
            val adj = store.snapshot().freshnessAdjustment(keys, now, isOffline = false)
            assertTrue(adj <= -2.6f, "Often-skipped track should get strong penalty, got $adj")
        } finally {
            store.close()
            scope.cancel()
        }
    }
}
