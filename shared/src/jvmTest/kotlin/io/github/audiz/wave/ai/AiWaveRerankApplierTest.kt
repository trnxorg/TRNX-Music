package io.github.audiz.wave.ai

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AiWaveRerankApplierTest {

    private fun track(id: String, artist: String, title: String) = FullTrackInfo(
        id = id,
        title = title,
        artists = listOf(FullArtistInfo(id = 0L, name = artist)),
    )

    @Test
    fun dropsSpamPromotesPicksAndIgnoresOutOfRangeIds() {
        val candidates = listOf(
            track("1", "Artist1", "Neutral1"),
            track("2", "Spam", "Bad Upload"),
            track("3", "Synth", "Great Track"),
            track("4", "Artist4", "Neutral2"),
        )
        val resp = AiBatchRerankResponse(
            pick = listOf(3, 99, -1),
            drop = listOf(2, 3, 50), // 3 is in pick -> must not be dropped
        )
        val applied = AiWaveRerankApplier.apply(candidates, resp, promotePickedToFront = true)
        assertEquals(listOf("3", "1", "4"), applied.tracks.map { it.id })
        assertEquals(1, applied.droppedCount)
        assertEquals(1, applied.pickedCount)
    }

    @Test
    fun filtersRecentlySkippedAndOftenSkippedSeeds() {
        val timeline = listOf(
            AiTimelineEntry("t1", "Timecop1983", "On the Run", AiTimelineVerdict.SKIP),
            AiTimelineEntry("t2", "Marvel83'", "Genesis", AiTimelineVerdict.DONE),
        )
        val oftenSkipped = setOf("Roxette Listen To Your Heart")
        val filtered = AiWaveRerankApplier.filterOutSkippedSeeds(
            rawSeeds = listOf(
                "Timecop1983 — On the Run",
                "Roxette - Listen To Your Heart",
                "Enigma — Return to Innocence",
                "Enigma - Return to Innocence",
            ),
            recentTimeline = timeline,
            oftenSkippedLabels = oftenSkipped,
        )
        assertEquals(listOf("Enigma — Return to Innocence"), filtered)
    }

    @Test
    fun filtersAvoidedAndRecentlySkippedArtistsFromRecoverySeeds() {
        val timeline = listOf(
            AiTimelineEntry("t1", "Timecop1983", "The Chase", AiTimelineVerdict.SKIP),
            AiTimelineEntry("t2", "Nightwish", "Sleeping Sun", AiTimelineVerdict.SKIP),
        )
        val filtered = AiWaveRerankApplier.filterOutSkippedSeeds(
            rawSeeds = listOf(
                "Timecop1983 — Cruise",
                "Nightwish — Nemo",
                "Enigma — Return to Innocence",
                "Schiller — Das Glockenspiel",
                "Roxette — The Look",
                "Garbage — Stupid Girl",
            ),
            recentTimeline = timeline,
            oftenSkippedLabels = emptySet(),
            avoidArtists = setOf("enigma", "schiller"),
        )
        assertEquals(listOf("Roxette — The Look", "Garbage — Stupid Girl"), filtered)
    }

    @Test
    fun selectBestSeedCandidateRejectsMismatchedArtistAndLowQualityUploads() {
        assertNull(
            AiWaveCoordinator.selectBestSeedCandidate(
                rawQuery = "Lueur Verte — Night Slasher II",
                candidates = listOf(track("1", "Twil", "Lueur Verte - Night Slasher II (Dynatron Remix)")),
            )
        )
        assertNull(
            AiWaveCoordinator.selectBestSeedCandidate(
                rawQuery = "Chronosynthesis — Silence Of The Waves",
                candidates = listOf(track("2", "Rashed Al Majid", "وجداني")),
            )
        )

        val pickedCardigans = AiWaveCoordinator.selectBestSeedCandidate(
            rawQuery = "The Cardigans — My Favourite Game",
            candidates = listOf(
                track("3", "The Cardigans", "My Favourite Game (Slowed)"),
                track("4", "The Cardigans", "My Favourite Game"),
            ),
        )
        assertEquals("4", pickedCardigans?.id)

        val pickedDiacritic = AiWaveCoordinator.selectBestSeedCandidate(
            rawQuery = "Mylène Farmer — Désenchantée",
            candidates = listOf(track("5", "Mylene Farmer", "Desenchantee")),
        )
        assertEquals("5", pickedDiacritic?.id)
    }
}
