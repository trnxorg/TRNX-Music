package io.github.audiz.player

import io.github.audiz.models.TrackR128Info
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VolumeNormalizationTest {

    @Test
    fun normalizationDefaultsOnAndRetainsExplicitOptOut() {
        assertTrue(VolumeNormalization.enabledFromConfig(null))
        assertTrue(VolumeNormalization.enabledFromConfig("true"))
        assertEquals(false, VolumeNormalization.enabledFromConfig(false.toString()))
        assertEquals(1f, VolumeNormalization.resolveTrackGain(true, true, null, null))
    }


    @Test
    fun youTubeNormalizesLoudAndQuietTracksWithinSafeBounds() {
        assertEquals(1.0f, VolumeNormalization.gainFromYouTubeLoudnessDb(null))
        assertEquals(1.0f, VolumeNormalization.gainFromYouTubeLoudnessDb(Double.NaN))
        assertEquals(1.0f, VolumeNormalization.gainFromYouTubeLoudnessDb(0.0))

        val gainPlus6 = VolumeNormalization.gainFromYouTubeLoudnessDb(6.0206)
        assertTrue(abs(gainPlus6 - 0.5f) < 0.01f, "Expected ~0.5 for +6 dB, got $gainPlus6")

        val gainMinus6 = VolumeNormalization.gainFromYouTubeLoudnessDb(-6.0206)
        assertTrue(abs(gainMinus6 - 2.0f) < 0.02f, "Expected ~2.0 for -6 dB, got $gainMinus6")

        assertEquals(VolumeNormalization.MIN_GAIN, VolumeNormalization.gainFromYouTubeLoudnessDb(30.0))
        assertEquals(VolumeNormalization.MAX_GAIN, VolumeNormalization.gainFromYouTubeLoudnessDb(-15.0))
    }

    @Test
    fun r128NormalizesAroundTargetLufs() {
        assertEquals(1.0f, VolumeNormalization.gainFromR128(null))
        assertEquals(1.0f, VolumeNormalization.gainFromR128(TrackR128Info(-14.0, -1.0)))

        val gainMinus8 = VolumeNormalization.gainFromR128(TrackR128Info(-8.0, 0.0))
        assertTrue(abs(gainMinus8 - 0.5f) < 0.01f, "Expected ~0.5 for -8 LUFS, got $gainMinus8")

        val gainMinus20 = VolumeNormalization.gainFromR128(TrackR128Info(-20.0, -2.0))
        assertTrue(abs(gainMinus20 - 2.0f) < 0.02f, "Expected ~2.0 for -20 LUFS, got $gainMinus20")
    }

    @Test
    fun resolveTrackGainRespectsSeparateSourceTogglesAndOffsets() {
        val loudR128 = TrackR128Info(-8.0, 0.0)
        assertEquals(
            1.0f,
            VolumeNormalization.resolveTrackGain(
                youtubeEnabled = false,
                yandexEnabled = true,
                loudnessDb = 6.0,
                r128 = loudR128,
                isYouTubeTrack = true,
            ),
        )
        assertEquals(
            1.0f,
            VolumeNormalization.resolveTrackGain(
                youtubeEnabled = true,
                yandexEnabled = false,
                loudnessDb = null,
                r128 = loudR128,
                isYouTubeTrack = false,
            ),
        )

        val fromYouTube = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = true,
            yandexEnabled = false,
            loudnessDb = 3.2,
            r128 = loudR128,
            isYouTubeTrack = true,
        )
        assertTrue(abs(fromYouTube - 0.69f) < 0.02f)

        val fromR128 = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = false,
            yandexEnabled = true,
            loudnessDb = null,
            r128 = loudR128,
            isYouTubeTrack = false,
        )
        assertTrue(abs(fromR128 - 0.5f) < 0.01f)

        val yandexWithOffset = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = false,
            yandexEnabled = true,
            loudnessDb = null,
            r128 = loudR128,
            yandexOffsetDb = 6.0,
            isYouTubeTrack = false,
        )
        assertTrue(abs(yandexWithOffset - 1.0f) < 0.01f, "Expected ~1.0 when -8 LUFS and +6 dB offset cancel out, got $yandexWithOffset")

        val yandexOffsetWithoutR128 = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = false,
            yandexEnabled = true,
            loudnessDb = null,
            r128 = null,
            yandexOffsetDb = -6.0206,
            isYouTubeTrack = false,
        )
        assertTrue(abs(yandexOffsetWithoutR128 - 0.5f) < 0.01f)
    }

    @Test
    fun youTubeOffsetAdjustsOnlyYouTubeTracksWithinSafeBounds() {
        val boosted = VolumeNormalization.gainFromYouTubeLoudnessDb(6.0, offsetDb = 6.0)
        assertTrue(abs(boosted - 1.0f) < 0.01f, "Expected ~1.0 when loudnessDb and offsetDb cancel out, got $boosted")

        val lowered = VolumeNormalization.gainFromYouTubeLoudnessDb(0.0, offsetDb = -6.0206)
        assertTrue(abs(lowered - 0.5f) < 0.01f, "Expected ~0.5 for -6 dB offset, got $lowered")

        val clamped = VolumeNormalization.gainFromYouTubeLoudnessDb(-6.0, offsetDb = 20.0)
        assertEquals(VolumeNormalization.MAX_GAIN, clamped)

        val ytResolved = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = true,
            yandexEnabled = false,
            loudnessDb = 6.0,
            r128 = null,
            youtubeOffsetDb = 6.0,
            yandexOffsetDb = -6.0,
            isYouTubeTrack = true,
        )
        assertTrue(abs(ytResolved - 1.0f) < 0.01f)

        val nonYtCached = VolumeNormalization.resolveTrackGain(
            youtubeEnabled = false,
            yandexEnabled = true,
            loudnessDb = 6.0206,
            r128 = null,
            youtubeOffsetDb = 6.0,
            yandexOffsetDb = 0.0,
            isYouTubeTrack = false,
        )
        assertTrue(abs(nonYtCached - 0.5f) < 0.01f)
    }

    @Test
    fun defaultYoutubeOffsetPreservesExistingPlaybackGain() {
        assertEquals(0.0, VolumeNormalization.DEFAULT_YOUTUBE_OFFSET_DB)
        assertEquals(VolumeNormalization.gainFromYouTubeLoudnessDb(4.0),
            VolumeNormalization.resolveTrackGain(true, true, 4.0, null,
                youtubeOffsetDb = VolumeNormalization.DEFAULT_YOUTUBE_OFFSET_DB, isYouTubeTrack = true))
    }
}
