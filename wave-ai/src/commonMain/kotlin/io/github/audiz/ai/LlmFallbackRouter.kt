package io.github.audiz.ai

import io.github.audiz.core.CoreLogger
import io.ktor.util.date.getTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LlmFailedAttempt(
    val providerLabel: String,
    val model: String,
    val httpStatus: Int? = null,
    val reason: String,
)

data class LlmRoutedResult<T>(
    val value: T,
    val response: LlmCompletionResponse,
    val fallbackAttempts: Int = 0,
    val failedAttempts: List<LlmFailedAttempt> = emptyList(),
)

class LlmFallbackRouter(
    private val client: LlmClient,
    private val getSettings: () -> AiWaveSettings,
    private val nowMs: () -> Long = ::getTimeMillis,
) {
    private val cooldownUntilMs = LinkedHashMap<String, Long>()
    private val _usageStats = MutableStateFlow(AiTokenUsageStats())
    val usageStats: StateFlow<AiTokenUsageStats> = _usageStats.asStateFlow()

    fun clearCooldowns() {
        cooldownUntilMs.clear()
    }

    fun isInCooldown(providerId: String): Boolean =
        (cooldownUntilMs[providerId] ?: 0L) > nowMs()

    fun remainingCooldownSeconds(providerId: String): Long {
        val rem = (cooldownUntilMs[providerId] ?: 0L) - nowMs()
        return if (rem > 0L) (rem + 999L) / 1000L else 0L
    }

    suspend fun <T> executeStructured(
        request: LlmCompletionRequest,
        onFailure: ((LlmFailedAttempt) -> Unit)? = null,
        parse: (String) -> T?,
    ): LlmRoutedResult<T>? {
        val settings = getSettings()
        if (!settings.enabled) return null
        val candidates = orderProviders(settings.activeProviders, request.taskProfile)
        if (candidates.isEmpty()) return null

        val now = nowMs()
        val eligible = candidates.filter { (cooldownUntilMs[it.id] ?: 0L) <= now }
        // If every provider is cooled down, try the earliest-expiring one once before giving up.
        val orderedToTry = eligible.ifEmpty {
            listOf(candidates.minBy { cooldownUntilMs[it.id] ?: 0L })
        }

        val failures = ArrayList<LlmFailedAttempt>()
        for (provider in orderedToTry) {
            if (getSettings() != settings || !settings.isReady) return null
            val callResult = try {
                client.complete(provider, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LlmCallResult.Failure(httpStatus = null, message = e.message ?: "Ошибка клиента")
            }

            if (getSettings() != settings) return null
            when (callResult) {
                is LlmCallResult.Success -> {
                    val resp = callResult.response
                    recordUsage(resp)
                    val parsed = try {
                        parse(resp.content)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    if (parsed != null) {
                        cooldownUntilMs.remove(provider.id)
                        CoreLogger.i(
                            TAG,
                            "AI OK via ${resp.providerLabel} (${resp.model}) in ${resp.latencyMs}ms " +
                                "[${resp.promptTokens}+${resp.completionTokens} tok]",
                        )
                        return LlmRoutedResult(
                            value = parsed,
                            response = resp,
                            fallbackAttempts = failures.size,
                            failedAttempts = failures.toList(),
                        )
                    }
                    CoreLogger.w(TAG, "AI parse failed for ${resp.providerLabel} (${resp.model}), falling back")
                    cooldownUntilMs[provider.id] = nowMs() + PARSE_ERROR_COOLDOWN_MS
                    val parseFailure = LlmFailedAttempt(
                        providerLabel = resp.providerLabel,
                        model = resp.model,
                        httpStatus = null,
                        reason = "invalid_json",
                    )
                    failures.add(parseFailure)
                    onFailure?.invoke(parseFailure)
                }
                is LlmCallResult.Failure -> {
                    val cooldownMs = computeCooldownMs(callResult)
                    cooldownUntilMs[provider.id] = nowMs() + cooldownMs
                    CoreLogger.w(
                        TAG,
                        "AI provider ${provider.label} failed (status=${callResult.httpStatus}), " +
                            "cooldown=${cooldownMs / 1000}s: ${callResult.message}",
                    )
                    val failure = LlmFailedAttempt(
                        providerLabel = provider.label,
                        model = provider.model,
                        httpStatus = callResult.httpStatus,
                        reason = callResult.message.take(120),
                    )
                    failures.add(failure)
                    onFailure?.invoke(failure)
                }
            }
        }
        return null
    }

    private fun orderProviders(
        providers: List<AiProviderConfig>,
        profile: LlmTaskProfile,
    ): List<AiProviderConfig> {
        if (profile != LlmTaskProfile.CREATIVE || providers.size <= 1) return providers
        // Prefer stronger creative models (e.g. gpt-oss-120b or gemini-3.5-flash-lite) for daily waves/prompts
        // only when they exist in the user's enabled list, keeping user order as tiebreaker.
        return providers.sortedByDescending { p ->
            val m = p.model.lowercase()
            when {
                m.contains("gemini-3.5-flash") || m.contains("gpt-oss-120b") -> 2
                m.contains("qwen") || m.contains("gemini-3.1-flash") -> 1
                else -> 0
            }
        }
    }

    private fun computeCooldownMs(failure: LlmCallResult.Failure): Long {
        val status = failure.httpStatus
        val retryAfterMs = failure.retryAfterSeconds?.coerceIn(5L, 6 * 3600L)?.times(1000L)
        return when (status) {
            429 -> retryAfterMs ?: DEFAULT_RATE_LIMIT_COOLDOWN_MS
            503, 502, 504 -> retryAfterMs ?: TRANSIENT_SERVER_COOLDOWN_MS
            401, 402, 403 -> AUTH_OR_BILLING_COOLDOWN_MS
            400, 404 -> BAD_MODEL_COOLDOWN_MS
            else -> NETWORK_ERROR_COOLDOWN_MS
        }
    }

    private fun recordUsage(resp: LlmCompletionResponse) {
        val prev = _usageStats.value
        _usageStats.value = prev.copy(
            totalRequests = prev.totalRequests + 1,
            promptTokens = prev.promptTokens + resp.promptTokens.coerceAtLeast(0),
            completionTokens = prev.completionTokens + resp.completionTokens.coerceAtLeast(0),
            lastProviderLabel = resp.providerLabel,
            lastModel = resp.model,
            lastLatencyMs = resp.latencyMs,
        )
    }

    private companion object {
        const val TAG = "LlmFallbackRouter"
        const val PARSE_ERROR_COOLDOWN_MS = 20_000L
        const val NETWORK_ERROR_COOLDOWN_MS = 30_000L
        const val TRANSIENT_SERVER_COOLDOWN_MS = 45_000L
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MS = 60_000L
        const val BAD_MODEL_COOLDOWN_MS = 10 * 60_000L
        const val AUTH_OR_BILLING_COOLDOWN_MS = 60 * 60_000L
    }
}
