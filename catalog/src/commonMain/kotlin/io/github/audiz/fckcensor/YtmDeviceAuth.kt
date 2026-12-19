package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Вход в YouTube Music БЕЗ WebView — OAuth 2.0 device flow («вход по коду
 * с телевизора»): приложение показывает короткий код, пользователь вводит
 * его на google.com/device в ЛЮБОМ браузере, приложение получает
 * access/refresh-токены. Innertube принимает их как «Authorization: Bearer».
 *
 * Зачем: Google с 2021 года блокирует OAuth-вход во встроенных WebView
 * (ошибка disallowed_useragent, «этот браузер или приложение небезопасны»),
 * и на части устройств подмена User-Agent не помогает. Device flow не
 * использует WebView вообще — блокировать нечего.
 *
 * Используется публичный OAuth-клиент «YouTube на ТВ» — тем же способом
 * входят открытые клиенты (yt-dlp, SmartTube и др.).
 */
object YtmDeviceAuth {

    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUrl: String,
        val expiresInSec: Long,
        val intervalSec: Long,
    )

    data class Tokens(
        val accessToken: String,
        val refreshToken: String?,
        val expiresInSec: Long,
    )

    sealed interface PollResult {
        /** Пользователь ещё не ввёл код — продолжать опрос. */
        data object Pending : PollResult

        /** Google просит опрашивать реже (+5 сек к интервалу). */
        data object SlowDown : PollResult

        /** Код принят — токены получены. */
        data class Success(val tokens: Tokens) : PollResult

        /** Код протух, пользователь отказался или иная ошибка. */
        data class Failed(val reason: String) : PollResult
    }

    private const val CLIENT_ID =
        "861556708454-d6dlm3lh05idd8npek18k6be26ba3ocg.apps.googleusercontent.com"
    private const val CLIENT_SECRET = "SboVhoG9s0rNafixCSGGKXAT"
    private const val SCOPE = "https://www.googleapis.com/auth/youtube"
    private const val DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code"
    private const val TOKEN_URL = "https://oauth2.googleapis.com/token"

    private val client: HttpClient by lazy {
        HttpClient {
            followRedirects = true
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 12_000
                connectTimeoutMillis = 6_000
                socketTimeoutMillis = 12_000
            }
        }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** application/x-www-form-urlencoded (RFC 3986 unreserved + %XX). */
    internal fun formEncode(s: String): String = buildString {
        for (c in s) {
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c == '-' || c == '_' || c == '.' || c == '~'
            ) {
                append(c)
            } else {
                for (b in c.toString().encodeToByteArray()) {
                    append('%')
                    append((b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
                }
            }
        }
    }

    private fun formBody(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) -> "${formEncode(k)}=${formEncode(v)}" }

    /** POST формы: ответ любого HTTP-статуса (у device flow «подожди» — это 4xx с JSON). */
    private suspend fun postFormRaw(url: String, body: String): String? = try {
        val resp: HttpResponse = client.post(url) {
            header("User-Agent", "YamSync-FckCensor")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(body)
        }
        resp.bodyAsText()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        CoreLogger.d("YtmDeviceAuth", "POST ${url.substringAfterLast("/")} → ${e::class.simpleName}: ${e.message}")
        null
    }

    private suspend fun postForm(url: String, body: String): String? = postFormRaw(url, body)

    /** Результат запроса кода: отделён «сеть молчит» от «Google ответил ошибкой». */
    sealed interface CodeRequestResult {
        data class Ok(val code: DeviceCode) : CodeRequestResult
        /** Соединение не установилось/оборвалось (DPI-сброс, нет сети). */
        data object NetworkError : CodeRequestResult
        /** Google ответил, но отказал (описание в reason). */
        data class GoogleError(val reason: String) : CodeRequestResult
    }

    /** Шаг 1: запросить код для показа пользователю. */
    suspend fun requestDeviceCode(): CodeRequestResult {
        val text = postForm(DEVICE_CODE_URL, formBody("client_id" to CLIENT_ID, "scope" to SCOPE))
            ?: return CodeRequestResult.NetworkError
        val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return CodeRequestResult.GoogleError("неразборчивый ответ Google")
        o["error"]?.jsonPrimitive?.content?.let { err ->
            return CodeRequestResult.GoogleError(err)
        }
        val deviceCode = o["device_code"]?.jsonPrimitive?.content
            ?: return CodeRequestResult.GoogleError("в ответе нет device_code")
        val userCode = o["user_code"]?.jsonPrimitive?.content
            ?: return CodeRequestResult.GoogleError("в ответе нет user_code")
        return CodeRequestResult.Ok(
            DeviceCode(
                deviceCode = deviceCode,
                userCode = userCode,
                verificationUrl = o["verification_url"]?.jsonPrimitive?.content
                    ?: "https://www.google.com/device",
                expiresInSec = o["expires_in"]?.jsonPrimitive?.longOrNull ?: 1800L,
                intervalSec = o["interval"]?.jsonPrimitive?.longOrNull ?: 5L,
            )
        )
    }

    /** Шаг 2: разовый опрос — ввёл ли пользователь код. */
    suspend fun pollToken(deviceCode: String): PollResult {
        val text = postForm(
            TOKEN_URL,
            formBody(
                "client_id" to CLIENT_ID,
                "client_secret" to CLIENT_SECRET,
                "code" to deviceCode,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            ),
        ) ?: return PollResult.Failed("нет ответа от Google (сеть/VPN)")
        return parseTokenResponse(text)
    }

    /** Обновление access_token по refresh_token (фон, без пользователя). */
    suspend fun refresh(refreshToken: String): Tokens? {
        if (refreshToken.isBlank()) return null
        val text = postForm(
            TOKEN_URL,
            formBody(
                "client_id" to CLIENT_ID,
                "client_secret" to CLIENT_SECRET,
                "refresh_token" to refreshToken,
                "grant_type" to "refresh_token",
            ),
        ) ?: return null
        val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val access = o["access_token"]?.jsonPrimitive?.content ?: return null
        return Tokens(
            accessToken = access,
            refreshToken = null, // refresh_token не меняется
            expiresInSec = o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L,
        )
    }

    /** Разбор ответа /token: успех, «подожди» или ошибка. */
    internal fun parseTokenResponse(text: String): PollResult {
        val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return PollResult.Failed("неразборчивый ответ Google")
        val error = o["error"]?.jsonPrimitive?.content
        if (error != null) {
            return when (error) {
                "authorization_pending" -> PollResult.Pending
                "slow_down" -> PollResult.SlowDown
                "expired_token" -> PollResult.Failed("код истёк — запроси новый")
                "access_denied" -> PollResult.Failed("вход отклонён")
                else -> PollResult.Failed(error)
            }
        }
        val access = o["access_token"]?.jsonPrimitive?.content
            ?: return PollResult.Failed("в ответе нет access_token")
        return PollResult.Success(
            Tokens(
                accessToken = access,
                refreshToken = o["refresh_token"]?.jsonPrimitive?.content,
                expiresInSec = o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L,
            )
        )
    }
}
