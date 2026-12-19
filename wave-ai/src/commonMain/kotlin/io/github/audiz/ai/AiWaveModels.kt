package io.github.audiz.ai

import kotlinx.serialization.Serializable

@Serializable
enum class AiReasoningMode {
    OMIT,
    NONE,
    LOW,
}

@Serializable
enum class AiProviderPreset(
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val defaultReasoningMode: AiReasoningMode,
    val requiresApiKey: Boolean,
    val keyHelpUrl: String?,
    val keyHelpHint: String,
) {
    GOOGLE_AI_STUDIO(
        displayName = "Google AI Studio",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        defaultModel = "gemini-3.5-flash-lite",
        suggestedModels = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
        ),
        // Google's OpenAI-compatible layer returns 400 on reasoning_effort for 3.5-flash-lite.
        defaultReasoningMode = AiReasoningMode.OMIT,
        requiresApiKey = true,
        keyHelpUrl = "https://aistudio.google.com/apikey",
        keyHelpHint = "Бесплатный ключ в Google AI Studio (без карты). При геоблоке работает через прокси приложения.",
    ),
    GROQ(
        displayName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai/v1/chat/completions",
        defaultModel = "qwen/qwen3.8-27b",
        suggestedModels = listOf(
            "qwen/qwen3.8-27b",
            "openai/gpt-oss-120b",
            "openai/gpt-oss-20b",
        ),
        defaultReasoningMode = AiReasoningMode.NONE,
        requiresApiKey = true,
        keyHelpUrl = "https://console.groq.com/keys",
        keyHelpHint = "Бесплатный ключ в Groq Console (без карты, 100 запросов/день на каждую модель).",
    ),
    OPENROUTER(
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api/v1/chat/completions",
        defaultModel = "openrouter/free",
        suggestedModels = listOf(
            "openrouter/free",
            "google/gemma-4-26b-a4b-it:free",
            "google/gemma-4-31b-it:free",
            "z-ai/glm-5.3:free",
            "nvidia/nemotron-3.5-lightning:free",
        ),
        defaultReasoningMode = AiReasoningMode.OMIT,
        requiresApiKey = true,
        keyHelpUrl = "https://openrouter.ai/settings/keys",
        keyHelpHint = "Бесплатный ключ OpenRouter (50 запросов/день на :free; включите Free model publication в Privacy).",
    ),
    CUSTOM_OPENAI(
        displayName = "Свой OpenAI API / Ollama",
        defaultBaseUrl = "http://localhost:11434/v1/chat/completions",
        defaultModel = "qwen2.5:7b",
        suggestedModels = listOf(
            "qwen2.5:7b",
            "gemma3:12b",
            "deepseek-chat",
        ),
        defaultReasoningMode = AiReasoningMode.OMIT,
        requiresApiKey = false,
        keyHelpUrl = null,
        keyHelpHint = "Любой OpenAI-совместимый URL (Ollama, LM Studio, DeepSeek, локальный прокси). Ключ опционален.",
    );

    fun reasoningModeForModel(model: String): AiReasoningMode {
        val norm = model.trim().lowercase()
        return when {
            this == GROQ && norm.contains("gpt-oss") -> AiReasoningMode.LOW
            this == GROQ && norm.contains("qwen") -> AiReasoningMode.NONE
            this == GOOGLE_AI_STUDIO -> AiReasoningMode.OMIT
            else -> defaultReasoningMode
        }
    }

    fun minRecommendedMaxTokens(model: String): Int {
        // gpt-oss spends part of max_tokens on internal reasoning even at effort=low.
        return if (model.trim().lowercase().contains("gpt-oss")) 1400 else 0
    }
}

@Serializable
data class AiProviderConfig(
    val id: String,
    val preset: AiProviderPreset = AiProviderPreset.GROQ,
    val label: String = preset.displayName,
    val baseUrl: String = preset.defaultBaseUrl,
    val apiKey: String = "",
    val model: String = preset.defaultModel,
    val enabled: Boolean = true,
    val reasoningMode: AiReasoningMode = preset.reasoningModeForModel(model),
) {
    val isUsable: Boolean
        get() = enabled &&
            baseUrl.trim().isNotEmpty() &&
            model.trim().isNotEmpty() &&
            (!preset.requiresApiKey || apiKey.trim().isNotEmpty())

    fun maskedApiKey(): String {
        val clean = apiKey.trim()
        if (clean.isEmpty()) return "Без ключа"
        if (clean.length <= 8) return "••••"
        return "${clean.take(4)}••••${clean.takeLast(4)}"
    }

    fun normalized(): AiProviderConfig {
        val trimmedUrl = baseUrl.trim()
        val finalUrl = when {
            trimmedUrl.isEmpty() -> preset.defaultBaseUrl
            trimmedUrl.endsWith("/chat/completions") -> trimmedUrl
            trimmedUrl.endsWith("/v1") || trimmedUrl.endsWith("/v1/") ->
                trimmedUrl.trimEnd('/') + "/chat/completions"
            trimmedUrl.endsWith("/openai") || trimmedUrl.endsWith("/openai/") ->
                trimmedUrl.trimEnd('/') + "/chat/completions"
            else -> trimmedUrl
        }
        val cleanModel = model.trim().ifEmpty { preset.defaultModel }
        val cleanLabel = label.trim().ifEmpty { preset.displayName }
        return copy(
            label = cleanLabel,
            baseUrl = finalUrl,
            apiKey = apiKey.trim(),
            model = cleanModel,
            reasoningMode = if (preset == AiProviderPreset.CUSTOM_OPENAI) reasoningMode else preset.reasoningModeForModel(cleanModel),
        )
    }

    companion object {
        fun fromPreset(
            id: String,
            preset: AiProviderPreset,
            apiKey: String = "",
            model: String = preset.defaultModel,
            baseUrl: String = preset.defaultBaseUrl,
            label: String = preset.displayName,
        ): AiProviderConfig = AiProviderConfig(
            id = id,
            preset = preset,
            label = label,
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            enabled = true,
            reasoningMode = preset.reasoningModeForModel(model),
        ).normalized()
    }
}

@Serializable
data class AiWaveSettings(
    val enabled: Boolean = false,
    val providers: List<AiProviderConfig> = emptyList(),
    val enableBatchSanitizer: Boolean = false,
    val enableSkipRecovery: Boolean = false,
    val enableDailyWaves: Boolean = false,
) {
    val activeProviders: List<AiProviderConfig>
        get() = providers.filter { it.isUsable }

    val isReady: Boolean
        get() = enabled && activeProviders.isNotEmpty()
}

data class LlmMessage(
    val role: String,
    val content: String,
)

enum class LlmTaskProfile {
    FAST_STRUCTURED,
    CREATIVE,
}

data class LlmCompletionRequest(
    val systemPrompt: String,
    val userPrompt: String,
    val maxTokens: Int = 550,
    val temperature: Double = 0.2,
    val timeoutMs: Long = 10_000L,
    val taskProfile: LlmTaskProfile = LlmTaskProfile.FAST_STRUCTURED,
)

data class LlmCompletionResponse(
    val content: String,
    val providerId: String,
    val providerLabel: String,
    val model: String,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val latencyMs: Long = 0L,
)

sealed interface LlmCallResult {
    data class Success(val response: LlmCompletionResponse) : LlmCallResult
    data class Failure(
        val httpStatus: Int?,
        val message: String,
        val retryAfterSeconds: Long? = null,
        val latencyMs: Long = 0L,
    ) : LlmCallResult
}

data class AiProviderTestResult(
    val success: Boolean,
    val message: String,
    val latencyMs: Long? = null,
)

data class AiTokenUsageStats(
    val totalRequests: Int = 0,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val lastProviderLabel: String? = null,
    val lastModel: String? = null,
    val lastLatencyMs: Long? = null,
) {
    val totalTokens: Long get() = promptTokens + completionTokens
}
