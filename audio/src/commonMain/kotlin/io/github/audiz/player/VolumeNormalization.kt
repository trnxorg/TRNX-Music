package io.github.audiz.player

import io.github.audiz.models.TrackR128Info
import kotlin.math.pow

object VolumeNormalization {
    const val TARGET_LUFS = -14.0
    const val MIN_GAIN = 0.2f
    const val NEUTRAL_GAIN = 1.0f
    const val MAX_GAIN = 2.82f

    fun enabledFromConfig(value: String?): Boolean = value?.toBooleanStrictOrNull() ?: true

    const val DEFAULT_YOUTUBE_OFFSET_DB = 0.0
    const val MIN_YOUTUBE_OFFSET_DB = -6.0
    const val MAX_YOUTUBE_OFFSET_DB = 12.0

    fun gainFromYouTubeLoudnessDb(
        loudnessDb: Double?,
        offsetDb: Double = 0.0,
    ): Float {
        if (loudnessDb == null || !loudnessDb.isFinite()) {
            return NEUTRAL_GAIN
        }
        val safeOffset = if (offsetDb.isFinite()) {
            offsetDb.coerceIn(MIN_YOUTUBE_OFFSET_DB, MAX_YOUTUBE_OFFSET_DB)
        } else {
            0.0
        }
        return 10.0.pow((-loudnessDb + safeOffset) / 20.0).toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
    }

    fun gainFromR128(r128: TrackR128Info?): Float {
        if (r128 == null || !r128.integratedLoudness.isFinite()) {
            return NEUTRAL_GAIN
        }
        val deltaDb = r128.integratedLoudness - TARGET_LUFS
        return 10.0.pow(-deltaDb / 20.0).toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
    }

    fun resolveTrackGain(
        enabled: Boolean,
        loudnessDb: Double?,
        r128: TrackR128Info?,
        youtubeOffsetDb: Double = 0.0,
        isYouTubeTrack: Boolean = false,
    ): Float {
        if (!enabled) return NEUTRAL_GAIN
        if (loudnessDb != null && loudnessDb.isFinite()) {
            val effectiveOffset = if (isYouTubeTrack) youtubeOffsetDb else 0.0
            return gainFromYouTubeLoudnessDb(loudnessDb, effectiveOffset)
        }
        return gainFromR128(r128)
    }
}
