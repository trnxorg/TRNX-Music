package io.github.audiz.wave

import kotlinx.serialization.Serializable

@Serializable
data class WaveScoreTraceItem(
    val id: String,
    val artist: String,
    val title: String,
    val genre: String? = null,
    val year: Int? = null,
    val originSeed: String? = null,
    val isLiked: Boolean = false,
    val score: Float,
    val artistW: Float = 0f,
    val genreW: Float = 0f,
    val moodW: Float = 0f,
    val graphPos: Float = 0f,
    val graphCool: Float = 0f,
    val modeW: Float = 0f,
    val freshW: Float = 0f,
    val cooldownW: Float = 0f,
    val jitter: Float = 0f,
)

@Serializable
data class WaveSessionStartTrace(
    val event: String = "session_start",
    val ts: Long,
    val mode: String,
    val seeds: List<String>,
    val anchor: String? = null,
)

@Serializable
data class WaveBatchTrace(
    val event: String = "batch",
    val ts: Long,
    val mode: String,
    val source: String,
    val isFallback: Boolean = false,
    val fallbackReason: String? = null,
    val phase: String,
    val moodConfidence: Float,
    val seedTracks: List<String> = emptyList(),
    val positiveAnchors: List<String> = emptyList(),
    val cooledArtists: List<String> = emptyList(),
    val lockedGenres: List<String> = emptyList(),
    val cooledGenres: List<String> = emptyList(),
    val poolSize: Int = 0,
    val picked: List<WaveScoreTraceItem> = emptyList(),
)

@Serializable
data class WaveOutcomeTrace(
    val event: String = "outcome",
    val ts: Long,
    val trackId: String,
    val artist: String,
    val title: String,
    val originSeed: String? = null,
    val listenedMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val liked: Boolean = false,
    val verdict: String,
    val phaseBefore: String,
    val phaseAfter: String,
    val confidenceBefore: Float,
    val confidenceAfter: Float,
    val action: String = "none",
    val reason: String? = null,
    val cooledArtists: List<String> = emptyList(),
)
