package io.github.audiz.ai

interface LlmClient {
    suspend fun complete(
        provider: AiProviderConfig,
        request: LlmCompletionRequest,
    ): LlmCallResult

    suspend fun testConnection(provider: AiProviderConfig): AiProviderTestResult
}
