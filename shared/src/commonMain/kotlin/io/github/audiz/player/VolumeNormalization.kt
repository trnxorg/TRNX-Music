package io.github.audiz.player

import io.github.audiz.models.TrackR128Info
import kotlin.math.pow

object VolumeNormalization {
    // Единый целевой уровень (стандарт YouTube / Spotify):
    // громкие треки приглушаются к -14 LUFS, тихие мягко подтягиваются до +9 dB (с soft-limiter на пиках).
    const val TARGET_LUFS = -14.0
    const val MIN_GAIN = 0.2f
    const val NEUTRAL_GAIN = 1.0f
    const val MAX_GAIN = 2.82f

    // По умолчанию YouTube (-14 LUFS) звучит тише Яндекс Музыки; +6 dB выравнивает их без клиппинга.
    const val DEFAULT_YOUTUBE_OFFSET_DB = 6.0
    const val DEFAULT_YANDEX_OFFSET_DB = 0.0
    const val MIN_LOUDNESS_OFFSET_DB = -6.0
    const val MAX_LOUDNESS_OFFSET_DB = 12.0
    const val MIN_YOUTUBE_OFFSET_DB = MIN_LOUDNESS_OFFSET_DB
    const val MAX_YOUTUBE_OFFSET_DB = MAX_LOUDNESS_OFFSET_DB

    private fun clampOffsetDb(offsetDb: Double): Double =
        if (offsetDb.isFinite()) offsetDb.coerceIn(MIN_LOUDNESS_OFFSET_DB, MAX_LOUDNESS_OFFSET_DB) else 0.0

    fun gainFromYouTubeLoudnessDb(
        loudnessDb: Double?,
        offsetDb: Double = 0.0,
    ): Float {
        val safeOffset = clampOffsetDb(offsetDb)
        if (loudnessDb == null || !loudnessDb.isFinite()) {
            return if (safeOffset == 0.0) NEUTRAL_GAIN
            else 10.0.pow(safeOffset / 20.0).toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
        }
        return 10.0.pow((-loudnessDb + safeOffset) / 20.0).toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
    }

    fun gainFromR128(
        r128: TrackR128Info?,
        offsetDb: Double = 0.0,
    ): Float {
        val safeOffset = clampOffsetDb(offsetDb)
        if (r128 == null || !r128.integratedLoudness.isFinite()) {
            return if (safeOffset == 0.0) NEUTRAL_GAIN
            else 10.0.pow(safeOffset / 20.0).toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
        }
        val deltaDb = r128.integratedLoudness - TARGET_LUFS
        return 10.0.pow((-deltaDb + safeOffset) / 20.0).toFloat().coerceIn(MIN_GAIN, MAX_GAIN)
    }

    fun resolveTrackGain(
        youtubeEnabled: Boolean,
        yandexEnabled: Boolean,
        loudnessDb: Double?,
        r128: TrackR128Info?,
        youtubeOffsetDb: Double = 0.0,
        yandexOffsetDb: Double = 0.0,
        isYouTubeTrack: Boolean = false,
    ): Float {
        if (isYouTubeTrack) {
            if (!youtubeEnabled) return NEUTRAL_GAIN
            return gainFromYouTubeLoudnessDb(loudnessDb, youtubeOffsetDb)
        }
        if (!yandexEnabled) return NEUTRAL_GAIN
        if (loudnessDb != null && loudnessDb.isFinite()) {
            return gainFromYouTubeLoudnessDb(loudnessDb, yandexOffsetDb)
        }
        return gainFromR128(r128, yandexOffsetDb)
    }
}
