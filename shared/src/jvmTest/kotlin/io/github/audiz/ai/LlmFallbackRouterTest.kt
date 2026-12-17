package io.github.audiz.ai

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LlmFallbackRouterTest {

    private class FakeLlmClient(
        private val handler: (AiProviderConfig, LlmCompletionRequest) -> LlmCallResult,
    ) : LlmClient {
        val calledProviderIds = mutableListOf<String>()

        override suspend fun complete(
            provider: AiProviderConfig,
            request: LlmCompletionRequest,
        ): LlmCallResult {
            calledProviderIds.add(provider.id)
            return handler(provider, request)
        }

        override suspend fun testConnection(provider: AiProviderConfig): AiProviderTestResult =
            AiProviderTestResult(success = true, message = "OK", latencyMs = 10L)
    }

    @Test
    fun fallsBackOnRateLimitAndRespectsCooldown() = runBlocking {
        var now = 1_000_000L
        val p1 = AiProviderConfig.fromPreset("p1", AiProviderPreset.GOOGLE_AI_STUDIO, apiKey = "k1")
        val p2 = AiProviderConfig.fromPreset("p2", AiProviderPreset.GROQ, apiKey = "k2")
        val settings = AiWaveSettings(enabled = true, providers = listOf(p1, p2))

        val client = FakeLlmClient { provider, _ ->
            if (provider.id == "p1") {
                LlmCallResult.Failure(httpStatus = 429, message = "rate limit", retryAfterSeconds = 60L)
            } else {
                LlmCallResult.Success(
                    LlmCompletionResponse(
                        content = """{"value":"ok"}""",
                        providerId = provider.id,
                        providerLabel = provider.label,
                        model = provider.model,
                        promptTokens = 100,
                        completionTokens = 20,
                        latencyMs = 450L,
                    )
                )
            }
        }
        val router = LlmFallbackRouter(client, getSettings = { settings }, nowMs = { now })

        val first = router.executeStructured(LlmCompletionRequest("sys", "usr")) { it.takeIf { s -> s.contains("ok") } }
        assertNotNull(first)
        assertEquals("p2", first.response.providerId)
        assertEquals(listOf("p1", "p2"), client.calledProviderIds)
        assertTrue(router.isInCooldown("p1"))

        client.calledProviderIds.clear()
        now += 10_000L
        val second = router.executeStructured(LlmCompletionRequest("sys", "usr")) { it.takeIf { s -> s.contains("ok") } }
        assertNotNull(second)
        assertEquals(listOf("p2"), client.calledProviderIds)

        client.calledProviderIds.clear()
        now += 65_000L
        assertFalse(router.isInCooldown("p1"))
        router.executeStructured(LlmCompletionRequest("sys", "usr")) { it.takeIf { s -> s.contains("ok") } }
        assertEquals(listOf("p1", "p2"), client.calledProviderIds)
        assertEquals(3, router.usageStats.value.totalRequests)
        assertEquals(360L, router.usageStats.value.totalTokens)
    }

    @Test
    fun fallsBackOnParseFailureAndReturnsNullWhenDisabled() = runBlocking {
        val p1 = AiProviderConfig.fromPreset("p1", AiProviderPreset.GROQ, apiKey = "k1")
        val p2 = AiProviderConfig.fromPreset("p2", AiProviderPreset.GOOGLE_AI_STUDIO, apiKey = "k2")
        var settings = AiWaveSettings(enabled = true, providers = listOf(p1, p2))

        val client = FakeLlmClient { provider, _ ->
            val text = if (provider.id == "p1") "not json at all" else """{"ok":true}"""
            LlmCallResult.Success(
                LlmCompletionResponse(content = text, providerId = provider.id, providerLabel = provider.label, model = provider.model)
            )
        }
        val router = LlmFallbackRouter(client, getSettings = { settings }, nowMs = { 10_000L })
        val res = router.executeStructured(LlmCompletionRequest("sys", "usr")) { raw ->
            raw.takeIf { it.startsWith("{") }
        }
        assertNotNull(res)
        assertEquals("p2", res.response.providerId)

        settings = settings.copy(enabled = false)
        assertNull(router.executeStructured(LlmCompletionRequest("sys", "usr")) { it })
    }

    @Test
    fun normalizesProviderUrlsAndReasoningModes() {
        val ollama = AiProviderConfig.fromPreset(
            id = "local",
            preset = AiProviderPreset.CUSTOM_OPENAI,
            baseUrl = "http://localhost:11434/v1",
            model = "qwen2.5:7b",
        )
        assertEquals("http://localhost:11434/v1/chat/completions", ollama.baseUrl)
        assertTrue(ollama.isUsable)

        val google = AiProviderConfig.fromPreset(
            id = "g",
            preset = AiProviderPreset.GOOGLE_AI_STUDIO,
            apiKey = "test-key",
            model = "gemini-3.5-flash-lite",
        )
        assertEquals(AiReasoningMode.OMIT, google.reasoningMode)

        val groqOss = AiProviderConfig.fromPreset(
            id = "go",
            preset = AiProviderPreset.GROQ,
            apiKey = "gsk_123",
            model = "openai/gpt-oss-120b",
        )
        assertEquals(AiReasoningMode.LOW, groqOss.reasoningMode)
        assertEquals(1400, groqOss.preset.minRecommendedMaxTokens(groqOss.model))
    }
}
