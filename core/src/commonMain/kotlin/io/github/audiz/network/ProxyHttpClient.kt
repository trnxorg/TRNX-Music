package io.github.audiz.network

import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json

expect fun createPlatformHttpClient(
    proxy: ProxySettings?,
    configure: HttpClientConfig<*>.() -> Unit = {},
): HttpClient

fun createExternalHttpClient(proxy: ProxySettings?): HttpClient {
    val activeProxy = proxy?.takeIf { it.appliesToExternal() }
    return createPlatformHttpClient(activeProxy) {
        followRedirects = true
        expectSuccess = false
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true })
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 12_000
            socketTimeoutMillis = 30_000
        }
    }
}

class ExternalHttpClientHolder(initialProxy: ProxySettings = ProxySettings()) {
    @kotlin.concurrent.Volatile
    private var appliedProxy: ProxySettings = initialProxy.normalized()

    @kotlin.concurrent.Volatile
    private var currentClient: HttpClient? = null

    val client: HttpClient
        get() = currentClient ?: createExternalHttpClient(appliedProxy).also { currentClient = it }

    val currentProxy: ProxySettings
        get() = appliedProxy

    fun updateProxy(newSettings: ProxySettings) {
        val normalized = newSettings.normalized()
        if (normalized == appliedProxy) return
        appliedProxy = normalized
        resetClient()
    }

    fun resetClient() {
        val previous = currentClient
        currentClient = null
        previous?.close()
    }

    fun close() {
        currentClient?.close()
        currentClient = null
    }
}
