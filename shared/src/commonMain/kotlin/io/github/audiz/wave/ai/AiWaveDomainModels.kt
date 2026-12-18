package io.github.audiz.wave.ai

import io.github.audiz.models.FullTrackInfo
import kotlinx.serialization.Serializable

@Serializable
data class AiHistoryWindow(
    val startDate: String = "",
    val endDate: String = "",
    val hourStart: Int = 0,
    val hourEnd: Int = 23,
)

@Serializable
data class AiWavePlan(
    val title: String = "",
    val useHistoryWindow: AiHistoryWindow? = null,
    val seedTracks: List<String> = emptyList(),
    val preferGenres: List<String> = emptyList(),
    val avoidGenres: List<String> = emptyList(),
    val yearRange: List<Int>? = null,
    val discovery: Float = 0.5f,
    val vibeNote: String = "",
)

@Serializable
data class AiBatchRerankResponse(
    val pick: List<Int> = emptyList(),
    val drop: List<Int> = emptyList(),
    val vibe: String? = null,
)

@Serializable
enum class AiRecoveryStrategy {
    SWITCH_CLUSTER,
    CLEAN_CURRENT_CLUSTER,
}

@Serializable
data class AiSkipRecoveryResponse(
    val diagnosis: String = "",
    val strategy: String = "SWITCH_CLUSTER",
    val targetVibe: String = "",
    val pivotSeeds: List<String> = emptyList(),
    val avoidGenres: List<String> = emptyList(),
) {
    fun parsedStrategy(): AiRecoveryStrategy =
        if (strategy.trim().equals("CLEAN_CURRENT_CLUSTER", ignoreCase = true)) {
            AiRecoveryStrategy.CLEAN_CURRENT_CLUSTER
        } else {
            AiRecoveryStrategy.SWITCH_CLUSTER
        }
}

@Serializable
data class AiDailyWaveCard(
    val id: String = "",
    val title: String = "",
    val subtitle: String = "",
    val seeds: List<String> = emptyList(),
    val mood: String = "",
)

@Serializable
data class AiDailyWavesResponse(
    val waves: List<AiDailyWaveCard> = emptyList(),
)

@Serializable
data class AiDailyWavesCache(
    val version: Int = 1,
    val generatedAtMs: Long = 0L,
    val tasteSignature: String = "",
    val waves: List<AiDailyWaveCard> = emptyList(),
)

enum class AiTimelineVerdict {
    DONE,
    PARTIAL,
    SKIP,
}

data class AiTimelineEntry(
    val trackId: String,
    val artist: String,
    val title: String,
    val verdict: AiTimelineVerdict,
)

@Serializable
data class AiWaveSessionContext(
    val prompt: String,
    val title: String,
    val plan: AiWavePlan,
    val resolvedSeeds: List<FullTrackInfo>,
    val providerLabel: String? = null,
    val createdAtMs: Long = 0L,
)

@Serializable
internal data class PersistedAiWaveContext(
    val seed: String,
    val context: AiWaveSessionContext,
)

data class AiSanitizeOutcome(
    val tracks: List<FullTrackInfo>,
    val droppedCount: Int,
    val pickedCount: Int,
    val pickedTrackIds: Set<String> = emptySet(),
    val vibe: String? = null,
    val providerLabel: String? = null,
    val applied: Boolean = false,
)

data class AiRecoveryOutcome(
    val diagnosis: String,
    val strategy: AiRecoveryStrategy,
    val targetVibe: String,
    val resolvedSeeds: List<FullTrackInfo>,
    val avoidGenres: Set<String>,
    val providerLabel: String? = null,
)
