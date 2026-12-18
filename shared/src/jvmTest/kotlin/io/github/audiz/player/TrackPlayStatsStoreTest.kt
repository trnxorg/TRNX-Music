package io.github.audiz.player

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.wave.OurWaveMode
import io.github.audiz.wave.OurWaveRanker
import io.github.audiz.wave.OurWaveTasteProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackPlayStatsStoreTest {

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
            val overKeys = OurWaveRanker.trackTasteKeys(overplayed)
            val oldKeys = OurWaveRanker.trackTasteKeys(forgotten)

            assertTrue(overKeys.any { it in fatiguedKeys }, "Overplayed track should be marked fatigued")
            assertFalse(oldKeys.any { it in fatiguedKeys }, "Forgotten track should not be fatigued")

            val overFresh = view.freshnessAdjustment(overKeys, now, isOffline = false)
            val oldFresh = view.freshnessAdjustment(oldKeys, now, isOffline = false)
            assertTrue(overFresh < -1.0f, "Expected strong fatigue penalty, got $overFresh")
            assertTrue(oldFresh >= 0.75f, "Expected rediscovery bonus, got $oldFresh")

            val rediscovery = view.rediscoveryTracks(now)
            assertEquals(listOf("yt:old1"), rediscovery.map { it.id })

            val implicitWithProtection = history.artistImplicitScores(currentNowMs = now, fatiguedTrackKeys = fatiguedKeys)
            assertEquals(0f, implicitWithProtection["rammstein"] ?: 0f, "Fatigued skip must not penalize artist")

            // В онлайн-ранкере забытый любимый трек обгоняет заезженный того же артиста
            val ranked = OurWaveRanker.rankAndDiversifyDetailed(
                candidates = listOf(overplayed, forgotten),
                profile = OurWaveTasteProfile(
                    artistWeights = mapOf("rammstein" to 5f),
                    genreWeights = emptyMap(),
                    likedKeys = (overKeys + oldKeys).toSet(),
                ),
                mode = OurWaveMode.PERSONAL,
                limit = 2,
                trackStats = view,
                nowMs = now,
                random = Random(3),
            )
            assertEquals("yt:old1", ranked.tracks.first().id)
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

            val profile = OurWaveRanker.buildTasteProfile(
                likes = emptyList(),
                implicitArtistScores = emptyMap(),
                nowMs = now,
                softLikedEntries = store.snapshot().softLikedEntries(),
            )
            assertTrue((profile.artistWeights["enigma"] ?: 0f) > 0f)
            assertTrue("enigma::sadeness" in profile.softLikedKeys)
        } finally {
            store.close()
            scope.cancel()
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
            val keys = OurWaveRanker.trackTasteKeys(skippedTrack)
            val adj = store.snapshot().freshnessAdjustment(keys, now, isOffline = false)
            assertTrue(adj <= -2.6f, "Often-skipped track should get strong penalty, got $adj")
        } finally {
            store.close()
            scope.cancel()
        }
    }
}
