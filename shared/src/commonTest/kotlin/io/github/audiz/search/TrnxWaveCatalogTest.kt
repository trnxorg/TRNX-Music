package io.github.audiz.search

import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TrnxWaveCatalogTest {
    @Test
    fun onlyPlayingLocalTrackInOnlineWaveSignalsFallback() {
        val online = listOf(io.github.audiz.wave.OurWaveSeeds.PERSONAL)
        val offline = listOf(io.github.audiz.wave.OurWaveSeeds.OFFLINE)
        fun fallback(id: String) = io.github.audiz.wave.isOfflineWaveFallback(online, id)
        assertEquals(false, fallback("ytm:0123456789a"))
        assertEquals(true, fallback("local:/Music/Track.flac"))
        assertEquals(false, fallback("dz:102"))
        assertEquals(false, io.github.audiz.wave.isOfflineWaveFallback(offline, "local:/Music/Track.flac"))
    }

    private val seed = FullTrackInfo(id = "dz:123", title = "Get Lucky", durationMs = 369_000,
        artists = listOf(FullArtistInfo(0, "Daft Punk")))

    private fun row(id: String, title: String = "Get Lucky", artist: String = "Daft Punk", seconds: Long = 369) =
        YtmCatalog.YtmTrack(id, title, artist, null, seconds, null, null)

    @Test
    fun anotherArtistRemixOrRadioEditIsNotAValidSeed() {
        assertNull(matchRadioSeed(seed, listOf(row("cover", artist = "Another band"),
            row("remix", title = "Get Lucky (Remix)"), row("edit", seconds = 248))))
        assertNull(matchRadioSeed(seed.copy(artists = emptyList()), listOf(row("unknown"))))
    }

    @Test
    fun matchingRecordingDoesNotHaveToBeFirst() {
        val candidates = listOf(row("cover", artist = "Other"), row("match", seconds = 370))
        assertEquals("match", matchRadioSeed(seed, candidates))
    }
}
