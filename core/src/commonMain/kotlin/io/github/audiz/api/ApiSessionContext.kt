package io.github.audiz.api

import io.github.audiz.YandexCookieService
import io.github.audiz.core.NativeTrackSigner
import io.github.audiz.core.constantTimeEquals
import io.github.audiz.network.ProxySettings
import io.github.audiz.network.createPlatformHttpClient
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException

class ApiSessionContext(
    initialClient: HttpClient = createDefaultHttpClient()
) {
    @kotlin.concurrent.Volatile
    var client: HttpClient = initialClient
        private set

    private var appliedProxy: ProxySettings? = null

    fun updateProxy(settings: ProxySettings) {
        val target = settings.normalized().takeIf { it.appliesToAll() }
        if (target == appliedProxy) return
        val previous = client
        client = if (target != null) {
            createPlatformHttpClient(target) { applyDefaultConfig() }
        } else {
            createDefaultHttpClient()
        }
        appliedProxy = target
        previous.close()
    }
    val trackSigner = NativeTrackSigner()

    val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    val clientHeader: String = "YandexMusicAndroid/24023621"
    private val deviceModels = listOf(
        "Pixel 7", "Pixel 8", "Pixel 8 Pro", "SM-S918B", "SM-S928B", "SM-A546B", "Xiaomi 2210132G"
    )

    var accessToken: String = ""
        private set

    var cachedUserId: String? = null

    val baseUserAgent: String
        get() {
            val key = cachedUserId ?: accessToken.ifBlank { "default" }
            val idx = (key.hashCode() and 0x7FFFFFFF) % deviceModels.size
            return "YandexMusic/24023621 (Linux; U; Android 14; ru_RU; ${deviceModels[idx]})"
        }

    fun getAuthHeader(): String? = if (accessToken.isNotBlank()) "OAuth $accessToken" else null

    fun updateAccessToken(newToken: String) {
        val extracted = YandexCookieService.extractAccessToken(newToken)
        if (!constantTimeEquals(extracted, this.accessToken)) {
            cachedUserId = null
        }
        this.accessToken = extracted
    }

    fun HttpRequestBuilder.applyAuthHeaders(
        acceptLanguage: String = ACCEPT_LANGUAGE_TRACK_METADATA
    ) {
        val auth = getAuthHeader()
        if (auth != null) {
            header(HttpHeaders.Authorization, auth)
        }
        header(HttpHeaders.UserAgent, baseUserAgent)
        header("X-Yandex-Music-Client", clientHeader)
        header(HttpHeaders.AcceptLanguage, acceptLanguage)
    }

    suspend fun getUserId(): String? {
        cachedUserId?.let { return it }
        val uid = getAccountUid()
        if (uid != null) {
            cachedUserId = uid
        }
        return uid
    }

    suspend fun getAccountUid(): String? {
        getAuthHeader() ?: return null
        return try {
            val response: HttpResponse = client.get("https://api.music.yandex.net/account/status") {
                applyAuthHeaders()
            }
            if (response.status == HttpStatusCode.OK) {
                val bodyStr = response.bodyAsText()
                val jsonObj = json.parseToJsonElement(bodyStr).jsonObject
                val resultObj = jsonObj["result"]?.jsonObject
                val accountObj = resultObj?.get("account")?.jsonObject
                val uid = accountObj?.get("uid")?.jsonPrimitive?.content
                uid
            } else {
                null
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    suspend fun getAccountPlusInfo(): PlusStatus {
        getAuthHeader() ?: return PlusStatus.SIGN_IN_REQUIRED
        return try {
            val response: HttpResponse = client.get("https://api.music.yandex.net/account/status") {
                applyAuthHeaders()
            }
            when (response.status) {
                HttpStatusCode.OK -> parsePlusStatus(json.parseToJsonElement(response.bodyAsText()).jsonObject)
                HttpStatusCode.Unauthorized -> PlusStatus.SIGN_IN_REQUIRED
                else -> PlusStatus.UNAVAILABLE
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            PlusStatus.UNAVAILABLE
        }
    }

    companion object {
        const val ACCEPT_LANGUAGE_TRACK_METADATA = "en-US,en;q=0.9,ru;q=0.8"
        const val ACCEPT_LANGUAGE_RU = "ru-RU,ru;q=0.9,en;q=0.8"

        fun createDefaultHttpClient(): HttpClient = HttpClient {
            applyDefaultConfig()
        }

        private fun HttpClientConfig<*>.applyDefaultConfig() {
            followRedirects = false
            expectSuccess = false
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; coerceInputValues = true })
            }
            install(WebSockets) {
                pingIntervalMillis = 20_000
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 20_000
            }
        }
    }
}
