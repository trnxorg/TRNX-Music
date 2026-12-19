package io.github.audiz.ai

import io.github.audiz.core.CoreLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

class OpenAiCompatibleLlmClient(
    private val getHttpClient: () -> HttpClient,
) : LlmClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun complete(
        provider: AiProviderConfig,
        request: LlmCompletionRequest,
    ): LlmCallResult {
        val normalized = provider.normalized()
        if (!normalized.isUsable) {
            return LlmCallResult.Failure(
                httpStatus = null,
                message = "Провайдер ${normalized.label} не настроен",
            )
        }
        val started = TimeSource.Monotonic.markNow()
        val effectiveMaxTokens = maxOf(
            request.maxTokens,
            normalized.preset.minRecommendedMaxTokens(normalized.model),
        )
        val payload = buildJsonObject {
            put("model", normalized.model)
            put("temperature", request.temperature)
            put("max_tokens", effectiveMaxTokens)
            when (normalized.reasoningMode) {
                AiReasoningMode.NONE -> put("reasoning_effort", "none")
                AiReasoningMode.LOW -> put("reasoning_effort", "low")
                AiReasoningMode.OMIT -> Unit
            }
            put(
                "messages",
                buildJsonArray {
                    if (request.systemPrompt.isNotBlank()) {
                        add(
                            buildJsonObject {
                                put("role", "system")
                                put("content", request.systemPrompt)
                            }
                        )
                    }
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", request.userPrompt)
                        }
                    )
                },
            )
        }

        return try {
            val response = getHttpClient().post(normalized.baseUrl) {
                contentType(ContentType.Application.Json)
                if (normalized.apiKey.isNotEmpty()) {
                    header(HttpHeaders.Authorization, "Bearer ${normalized.apiKey}")
                }
                if (normalized.preset == AiProviderPreset.OPENROUTER) {
                    header("HTTP-Referer", "https://github.com/audiz/YandexMusicDownloader")
                    header("X-Title", "Audiz")
                }
                timeout {
                    requestTimeoutMillis = request.timeoutMs
                    connectTimeoutMillis = minOf(request.timeoutMs, 10_000L)
                    socketTimeoutMillis = request.timeoutMs
                }
                setBody(payload.toString())
            }
            val latencyMs = started.elapsedNow().inWholeMilliseconds
            val statusCode = response.status.value
            val rawBody = response.bodyAsText()
            if (statusCode !in 200..299) {
                val retryAfter = parseRetryAfterSeconds(response.headers[HttpHeaders.RetryAfter], rawBody)
                val shortErr = extractErrorMessage(rawBody) ?: "HTTP $statusCode"
                CoreLogger.w(
                    TAG,
                    "LLM ${normalized.label} (${normalized.model}) -> HTTP $statusCode (${latencyMs}ms): $shortErr",
                )
                return LlmCallResult.Failure(
                    httpStatus = statusCode,
                    message = shortErr,
                    retryAfterSeconds = retryAfter,
                    latencyMs = latencyMs,
                )
            }

            val root = json.parseToJsonElement(rawBody).jsonObject
            val choices = root["choices"]?.jsonArray.orEmpty()
            val firstChoice = choices.firstOrNull()?.jsonObject
            val messageObj = firstChoice?.get("message")?.jsonObject
            val content = messageObj?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (content.isEmpty()) {
                val finishReason = firstChoice?.get("finish_reason")?.jsonPrimitive?.contentOrNull
                return LlmCallResult.Failure(
                    httpStatus = statusCode,
                    message = if (finishReason == "length") "Пустой ответ (исчерпан max_tokens)" else "Пустой ответ модели",
                    latencyMs = latencyMs,
                )
            }
            val usage = root["usage"]?.jsonObject
            val promptTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: 0
            val completionTokens = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: 0
            val actualModel = root["model"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: normalized.model

            LlmCallResult.Success(
                LlmCompletionResponse(
                    content = content,
                    providerId = normalized.id,
                    providerLabel = normalized.label,
                    model = actualModel,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    latencyMs = latencyMs,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val latencyMs = started.elapsedNow().inWholeMilliseconds
            CoreLogger.w(TAG, "LLM ${normalized.label} error (${latencyMs}ms): ${e.message}")
            LlmCallResult.Failure(
                httpStatus = null,
                message = e.message?.take(140) ?: "Сетевая ошибка",
                latencyMs = latencyMs,
            )
        }
    }

    override suspend fun testConnection(provider: AiProviderConfig): AiProviderTestResult {
        val result = complete(
            provider = provider,
            request = LlmCompletionRequest(
                systemPrompt = "",
                userPrompt = """Reply with JSON only: {"ok":true}""",
                maxTokens = 64,
                temperature = 0.0,
                timeoutMs = 12_000L,
            ),
        )
        return when (result) {
            is LlmCallResult.Success -> AiProviderTestResult(
                success = true,
                message = "Подключено (${result.response.model})",
                latencyMs = result.response.latencyMs,
            )
            is LlmCallResult.Failure -> AiProviderTestResult(
                success = false,
                message = buildString {
                    result.httpStatus?.let { append("HTTP $it: ") }
                    append(result.message)
                },
                latencyMs = result.latencyMs,
            )
        }
    }

    private fun extractErrorMessage(rawBody: String): String? {
        return try {
            val el = json.parseToJsonElement(rawBody)
            val obj = when (el) {
                is JsonObject -> el
                else -> el.jsonArray.firstOrNull()?.jsonObject
            } ?: return null
            val errObj = obj["error"]?.jsonObject ?: obj
            errObj["message"]?.jsonPrimitive?.contentOrNull?.trim()?.take(160)
        } catch (_: Throwable) {
            rawBody.trim().take(140).takeIf { it.isNotEmpty() }
        }
    }

    private fun parseRetryAfterSeconds(headerValue: String?, rawBody: String): Long? {
        headerValue?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        return try {
            val obj = json.parseToJsonElement(rawBody).jsonObject
            val errObj = obj["error"]?.jsonObject ?: obj
            (errObj["retry_after"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        const val TAG = "OpenAiLlmClient"
    }
}
