package io.github.audiz.wave

import kotlinx.serialization.Serializable

@Serializable
data class AiPlanTrace(
    val event: String = "ai_plan",
    val ts: Long,
    val source: String,
    val prompt: String,
    val title: String,
    val provider: String,
    val model: String = "",
    val latencyMs: Long = 0L,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val fallbackAttempts: Int = 0,
    val historyWindow: String? = null,
    val historyResolvedCount: Int = 0,
    val vibeNote: String? = null,
    val seedQueries: List<String> = emptyList(),
    val resolvedSeeds: List<String> = emptyList(),
    val avoidGenres: List<String> = emptyList(),
)

@Serializable
data class AiSanitizeTrace(
    val event: String = "ai_sanitize",
    val ts: Long,
    val mode: String,
    val phase: String,
    val provider: String,
    val model: String = "",
    val latencyMs: Long = 0L,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val fallbackAttempts: Int = 0,
    val inputCount: Int = 0,
    val pickedCount: Int = 0,
    val droppedCount: Int = 0,
    val vibe: String? = null,
    val picked: List<String> = emptyList(),
    val dropped: List<String> = emptyList(),
)

@Serializable
data class AiRecoveryTrace(
    val event: String = "ai_recovery",
    val ts: Long,
    val provider: String,
    val model: String = "",
    val latencyMs: Long = 0L,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val fallbackAttempts: Int = 0,
    val strategy: String,
    val diagnosis: String = "",
    val targetVibe: String? = null,
    val pivotSeeds: List<String> = emptyList(),
    val resolvedSeeds: List<String> = emptyList(),
    val avoidGenres: List<String> = emptyList(),
)

@Serializable
data class AiDailyWavesTrace(
    val event: String = "ai_daily",
    val ts: Long,
    val provider: String,
    val model: String = "",
    val latencyMs: Long = 0L,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val fallbackAttempts: Int = 0,
    val cardTitles: List<String> = emptyList(),
)

@Serializable
data class AiErrorTrace(
    val event: String = "ai_error",
    val ts: Long,
    val task: String,
    val provider: String,
    val model: String = "",
    val httpStatus: Int? = null,
    val reason: String,
)

interface AiWaveTraceSink {
    fun recordAiPlan(trace: AiPlanTrace)
    fun recordAiSanitize(trace: AiSanitizeTrace)
    fun recordAiRecovery(trace: AiRecoveryTrace)
    fun recordAiDailyWaves(trace: AiDailyWavesTrace)
    fun recordAiError(trace: AiErrorTrace)
}
