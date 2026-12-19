package io.github.audiz.wave

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.TrackPlayStatEntry
import io.github.audiz.player.TrackPlayStatsView
import kotlin.random.Random
import kotlin.test.Test
import io.github.audiz.likes.LikedTrackEntry
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class ArtistSimilarityRankTest {
    private fun localTrack(path: String, artist: String, title: String): FullTrackInfo = FullTrackInfo(
        id = "local:$path",
        title = title,
        available = true,
        durationMs = 200_000L,
        artists = listOf(FullArtistInfo(id = 0L, name = artist)),
    )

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
    fun rankAndDiversifyDetailedProvidesScoreBreakdown() {
        val anchor = FullTrackInfo(
            id = "yt:a1",
            title = "On the Run",
            available = true,
            artists = listOf(FullArtistInfo(0L, "Timecop1983")),
        )
        val cand = FullTrackInfo(
            id = "yt:c1",
            title = "Pulse Power",
            available = true,
            artists = listOf(FullArtistInfo(0L, "Dynatron")),
        )
        val graph = ArtistSimilarityGraph(
            mapOf(
                "timecop1983" to mapOf("dynatron" to 0.9f),
                "dynatron" to mapOf("timecop1983" to 0.9f),
            )
        )
        val mood = OurWaveSessionSnapshot(
            phase = WaveMoodPhase.LOCKED,
            moodConfidence = 0.8f,
            positiveAnchors = listOf(anchor),
        )
        val res = OurWaveRanker.rankAndDiversifyDetailed(
            candidates = listOf(cand),
            profile = OurWaveTasteProfile(emptyMap(), emptyMap(), emptySet()),
            mode = OurWaveMode.PERSONAL,
            limit = 5,
            sessionMood = mood,
            similarityGraph = graph,
            random = Random(1),
        )
        assertEquals(1, res.tracks.size)
        assertEquals(1, res.traceItems.size)
        val item = res.traceItems.first()
        assertEquals("Dynatron", item.artist)
        assertTrue(item.graphPos > 1.0f, "Expected positive graph contribution, got ${item.graphPos}")
        assertTrue(item.score > item.graphPos)
    }

    @Test
    fun prefersOlderFavoritesToExhaustedTracks() {
        val now = 1_765_000_000_000L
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

        val overKeys = OurWaveRanker.trackTasteKeys(overplayed)
        val oldKeys = OurWaveRanker.trackTasteKeys(forgotten)
        val view = TrackPlayStatsView(mapOf(
            overKeys.first() to TrackPlayStatEntry(overKeys.first(), overplayed.id, lastPlayedAt = now,
                completedCount = 4, playCount = 5, decayedRecentPlays = 5f, lastSkippedAt = now, recentSkips = 1),
            oldKeys.first() to TrackPlayStatEntry(oldKeys.first(), forgotten.id, completedCount = 4, playCount = 4,
                lastPlayedAt = now - 35 * 86_400_000L, lastCompletedAt = now - 35 * 86_400_000L),
        ))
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
    }
}
