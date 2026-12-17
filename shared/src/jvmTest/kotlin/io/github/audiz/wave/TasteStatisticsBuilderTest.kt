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
            traceLines = traceLines,
            exportedAtMs = 1_765_000_000_000L,
        )
        assertFalse(exportJson.contains("/home/user/Music"), "Export must not leak local filesystem paths")
        assertTrue(exportJson.contains("\"source\": \"local\""))
        assertTrue(exportJson.contains("\"waveLockedHitRatePercent\": 80"))
    }

    @Test
    fun aggregatesAiWaveTelemetryAndCorrelatesOutcomes() {
        val traceLines = listOf(
            """{"event":"ai_error","ts":1000,"task":"plan","provider":"Google AI Studio","model":"gemini-3.5-flash-lite","httpStatus":429,"reason":"rate limit"}""",
            """{"event":"ai_plan","ts":1200,"source":"prompt","prompt":"ночной синтвейв","title":"Ночной синтвейв","provider":"Groq","model":"qwen/qwen3.8-27b","latencyMs":400,"promptTokens":500,"completionTokens":120,"fallbackAttempts":1}""",
            """{"event":"session_start","ts":1300,"mode":"AI_PROMPT","seeds":["our:ai:1"]}""",
            """{"event":"ai_sanitize","ts":1500,"mode":"AI_PROMPT","phase":"EXPLORING","provider":"Groq","model":"qwen/qwen3.8-27b","latencyMs":300,"promptTokens":400,"completionTokens":80,"fallbackAttempts":0,"inputCount":20,"pickedCount":5,"droppedCount":4}""",
            """{"event":"outcome","ts":2000,"phaseBefore":"EXPLORING","verdict":"POSITIVE_VIBE"}""",
            """{"event":"outcome","ts":3000,"phaseBefore":"LOCKED","verdict":"LIKED"}""",
            """{"event":"outcome","ts":4000,"phaseBefore":"LOCKED","verdict":"SKIP_NOT_IN_MOOD"}""",
            """{"event":"ai_recovery","ts":5000,"provider":"Google AI Studio","model":"gemini-3.5-flash-lite","latencyMs":800,"promptTokens":600,"completionTokens":100,"fallbackAttempts":0,"strategy":"SWITCH_CLUSTER"}""",
            """{"event":"outcome","ts":6000,"phaseBefore":"EXPLORING","verdict":"POSITIVE_VIBE"}""",
            """{"event":"outcome","ts":7000,"phaseBefore":"LOCKED","verdict":"POSITIVE_VIBE"}""",
            """{"event":"outcome","ts":8000,"phaseBefore":"LOCKED","verdict":"POSITIVE_VIBE"}""",
            """{"event":"ai_plan","ts":9000,"source":"daily_card","prompt":"Эфир","title":"Эфир","provider":"daily_cache"}""",
        )

        val snap = TasteStatisticsBuilder.build(emptyList(), emptyList(), emptyMap(), traceLines)
        val ai = snap.aiTelemetry
        assertTrue(ai.hasAnyActivity)
        assertEquals(3, ai.totalCalls)
        assertEquals(1, ai.planCalls)
        assertEquals(1, ai.sanitizeCalls)
        assertEquals(1, ai.recoveryCalls)
        assertEquals(1, ai.dailyCardLaunches)
        assertEquals(1, ai.fallbackSwitches)
        assertEquals(1, ai.errorCount)
        assertEquals(1800, ai.totalTokens)
        assertEquals(500L, ai.avgLatencyMs)
        assertEquals(5, ai.totalPickedTracks)
        assertEquals(4, ai.totalDroppedTracks)
        assertEquals(83, ai.aiWaveHitRatePercent) // 5 of 6 positive
        assertEquals(67, ai.postSanitizeHitRatePercent) // 2 of 3 positive
        assertEquals(100, ai.postRecoveryHitRatePercent) // 3 of 3 positive
        assertEquals(2, ai.providers.size)
        assertEquals("Groq", ai.providers[0].provider)
        assertEquals(2, ai.providers[0].calls)
        assertEquals("Google AI Studio", ai.providers[1].provider)
        assertEquals(1, ai.providers[1].errors)

        val exportJson = TasteStatisticsBuilder.buildExportJson(
            snapshot = snap,
            graphEdges = emptyMap(),
            trackStats = emptyList(),
            traceLines = traceLines,
            exportedAtMs = 10_000L,
        )
        assertTrue(exportJson.contains("\"aiSummary\""))
        assertTrue(exportJson.contains("\"postSanitizeHitRatePercent\": 67"))
        assertTrue(exportJson.contains("\"event\\\":\\\"ai_sanitize\\\""))
    }
}
