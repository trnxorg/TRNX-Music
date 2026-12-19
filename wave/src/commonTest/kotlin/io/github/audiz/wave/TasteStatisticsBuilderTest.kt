package io.github.audiz.wave

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.player.TrackPlayStatEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TasteStatisticsBuilderTest {

    @Test
    fun buildsAggregatedStatisticsAndSanitizedExportJson() {
        val likes = listOf(
            LikedTrackEntry(
                key = "timecop1983::on the run",
                artist = "Timecop1983",
                title = "On the Run",
                genre = "electronics",
                year = 2018,
            ),
            LikedTrackEntry(
                key = "enigma::sadeness",
                artist = "Enigma",
                title = "Sadeness",
                genre = "newage",
                year = 1990,
            ),
        )
        val stats = listOf(
            TrackPlayStatEntry(
                key = "timecop1983::on the run",
                trackId = "local:/home/user/Music/Timecop1983/On the Run.m4a",
                artist = "Timecop1983",
                title = "On the Run",
                genre = "electronics",
                durationMs = 240_000L,
                playCount = 6,
                completedCount = 5,
            ),
            TrackPlayStatEntry(
                key = "dynatron::pulse power",
                trackId = "yt:dyn123",
                artist = "Dynatron",
                title = "Pulse Power",
                genre = "electronics",
                year = 2016,
                durationMs = 240_000L,
                playCount = 4,
                completedCount = 4,
            ),
            // YouTube-дубль уже лайкнутого трека с префиксом «Artist - » не должен попадать в мягкие лайки
            TrackPlayStatEntry(
                key = "timecop1983::timecop1983 - on the run",
                trackId = "yt:tc_dup",
                artist = "Timecop1983",
                title = "Timecop1983 - On the Run",
                durationMs = 240_000L,
                playCount = 3,
                completedCount = 3,
            ),
        )
        val edges = mapOf(
            "timecop1983" to mapOf("dynatron" to 0.95f, "marvel83'" to 0.9f),
            "dynatron" to mapOf("timecop1983" to 0.95f),
        )
        val traceLines = listOf(
            """{"event":"session_start","ts":1000}""",
            """{"event":"outcome","ts":2000,"phaseBefore":"EXPLORING","verdict":"SKIP_NOT_IN_MOOD"}""",
            """{"event":"outcome","ts":3000,"phaseBefore":"LOCKED","verdict":"POSITIVE_VIBE"}""",
            """{"event":"outcome","ts":4000,"phaseBefore":"LOCKED","verdict":"POSITIVE_VIBE"}""",
            """{"event":"outcome","ts":5000,"phaseBefore":"LOCKED","verdict":"POSITIVE_VIBE"}""",
            """{"event":"outcome","ts":6000,"phaseBefore":"LOCKED","verdict":"SKIP_NOT_IN_MOOD"}""",
            """{"event":"outcome","ts":7000,"phaseBefore":"LOCKED","verdict":"POSITIVE_VIBE"}""",
        )

        val snap = TasteStatisticsBuilder.build(likes, stats, edges, traceLines, nowMs = 1_765_000_000_000L)
        assertEquals(3, snap.totalTrackedTracks)
        assertEquals(12, snap.totalCompletedPlays)
        assertEquals(48L, snap.estimatedListeningMinutes)
        assertEquals(2, snap.likesCount)
        assertEquals(1, snap.softLikesCount)
        assertEquals(2, snap.graphArtistCount)
        assertEquals(1, snap.likedArtistsCovered)
        assertEquals(2, snap.likedArtistsTotal)
        assertEquals(80, snap.waveLockedHitRatePercent)
        assertEquals(1.0f, snap.waveAvgTimeToVibe)
        assertEquals("Timecop1983", snap.topArtists.first().name)
        assertTrue(snap.topArtists.first().topNeighbors.contains("Dynatron"))
        assertEquals(95, snap.topArtists.first().neighbors.first().weightPercent)
        assertEquals(listOf("Pulse Power"), snap.topSoftLikedTracks.map { it.title })
        assertTrue(snap.decades.any { it.decade == 2010 })
        assertTrue(snap.sources.any { it.key == "yt" })
        assertTrue(snap.sources.any { it.key == "local" })

        val exportJson = TasteStatisticsBuilder.buildExportJson(
            snapshot = snap,
            graphEdges = edges,
            trackStats = stats,
            exportedAtMs = 1_765_000_000_000L,
        )
        assertFalse(exportJson.contains("traceEvents"))
        assertFalse(exportJson.contains("/home/user/Music"), "Export must not leak local filesystem paths")
        assertTrue(exportJson.contains("\"source\": \"local\""))
        assertTrue(exportJson.contains("\"waveLockedHitRatePercent\": 80"))
    }
}
