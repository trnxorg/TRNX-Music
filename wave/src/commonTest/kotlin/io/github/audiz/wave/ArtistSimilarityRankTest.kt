package io.github.audiz.wave

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlin.random.Random
import kotlin.test.Test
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
}
