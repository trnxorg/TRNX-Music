package io.github.audiz.search

import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.wave.resolveActiveWaveSource
import io.github.audiz.wave.WaveEngineSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TrnxWaveCatalogTest {
    @Test
    fun onlyPlayingLocalTrackInOnlineWaveSignalsFallback() {
        val online = listOf(io.github.audiz.wave.OurWaveSeeds.PERSONAL)
        val offline = listOf(io.github.audiz.wave.OurWaveSeeds.OFFLINE)
        assertEquals(WaveEngineSource.OUR, resolveActiveWaveSource(online, "ytm:0123456789a", null))
        assertEquals(WaveEngineSource.OUR_OFFLINE, resolveActiveWaveSource(online, "local:/Music/Track.flac", null))
        assertEquals(WaveEngineSource.OUR, resolveActiveWaveSource(online, "dz:102", null))
        assertEquals(WaveEngineSource.OUR_DEEZER, resolveActiveWaveSource(online, "dz:102", "dz:artist:27"))
        assertEquals(WaveEngineSource.OUR_OFFLINE, resolveActiveWaveSource(offline, "local:/Music/Track.flac", null))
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

    @Test
    fun cloudSeedRequiresSameArtistVersionAndDuration() {
        val same = seed.copy(id = "sc:999")
        assertNull(matchCloudSeed(seed, listOf(same.copy(artists = emptyList()),
            same.copy(version = "Remix"), same.copy(durationMs = seed.durationMs + 4_001L))))
        assertEquals("999", matchCloudSeed(seed, listOf(same.copy(id = "sc:1", durationMs = seed.durationMs - 200L), same)))
        assertEquals(WaveEngineSource.OUR_SOUNDCLOUD, resolveActiveWaveSource(
            listOf(io.github.audiz.wave.OurWaveSeeds.PERSONAL), same.id, "sc:similar:123"))
    }
}
