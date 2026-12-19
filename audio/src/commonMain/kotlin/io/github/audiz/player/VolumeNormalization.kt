package io.github.audiz.player

import io.github.audiz.models.TrackR128Info
import kotlin.math.pow

object VolumeNormalization {
    const val TARGET_LUFS = -14.0
    const val MIN_GAIN = 0.2f
    const val NEUTRAL_GAIN = 1.0f
    const val MAX_GAIN = 2.82f

    fun enabledFromConfig(value: String?): Boolean = value?.toBooleanStrictOrNull() ?: true

    fun gainFromYouTubeLoudnessDb(loudnessDb: Double?): Float {
        if (loudnessDb == null || !loudnessDb.isFinite()) {
            return NEUTRAL_GAIN
        }
        return 10.0.pow(-loudnessDb / 20.0).toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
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
    ): Float {
        if (!enabled) return NEUTRAL_GAIN
        if (loudnessDb != null && loudnessDb.isFinite()) {
            return gainFromYouTubeLoudnessDb(loudnessDb)
        }
        return gainFromR128(r128)
    }
}
