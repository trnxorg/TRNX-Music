package io.github.audiz.network

import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlin.time.TimeSource

sealed interface ProxyTestResult {
    data class Success(val latencyMs: Long, val viaProxy: Boolean) : ProxyTestResult
    data class Failure(val message: String) : ProxyTestResult
}

object ProxyConnectionTester {
    private const val TEST_URL = "https://music.youtube.com/generate_204"

    suspend fun test(settings: ProxySettings): ProxyTestResult {
        val normalized = settings.normalized()
        if (normalized.enabled && !normalized.isConfigured) {
            return ProxyTestResult.Failure("Проверьте адрес, порт и тип прокси")
        }
        val activeProxy = normalized.takeIf { it.isConfigured }
        val client = createPlatformHttpClient(activeProxy) {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 10_000
                connectTimeoutMillis = 8_000
                socketTimeoutMillis = 10_000
            }
        }
        return try {
            val mark = TimeSource.Monotonic.markNow()
            val response = client.get(TEST_URL)
            val elapsedMs = mark.elapsedNow().inWholeMilliseconds
            when (response.status.value) {
                HttpStatusCode.NoContent.value -> ProxyTestResult.Success(latencyMs = elapsedMs, viaProxy = activeProxy != null)
                HttpStatusCode.ProxyAuthenticationRequired.value ->
                    ProxyTestResult.Failure("Прокси требует авторизацию (407)")
                else -> ProxyTestResult.Failure("Ответ сервера: HTTP ${response.status.value}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProxyTestResult.Failure(formatProxyError(e))
        } finally {
            client.close()
        }
    }

    private fun formatProxyError(e: Exception): String {
        val msg = e.message?.trim().orEmpty()
        val lower = msg.lowercase()
        return when {
            "407" in lower || "proxy authentication" in lower -> "Неверный логин или пароль прокси (407)"
            "timeout" in lower || "timed out" in lower -> "Превышено время ожидания соединения"
            "refused" in lower -> "Прокси отклонил подключение (проверьте адрес и порт)"
            "unknownhost" in lower || "unable to resolve" in lower || "nodename" in lower ->
                "Не удалось разрешить адрес хоста"
            "socks" in lower -> "Ошибка SOCKS5-прокси: ${msg.take(120)}"
            msg.isNotEmpty() -> msg.take(140)
            else -> e::class.simpleName ?: "Не удалось подключиться"
        }
    }
}
