package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Авторизованный доступ к Deezer через аккаунт пользователя (ARL-токен).
 *
 * Публичный API Deezer отдаёт только 30-секундные превью; полные треки
 * доступны сессии веб-плеера: внутренний шлюз gw-light.php резолвит
 * трек → media.deezer.com выдаёт ссылку на зашифрованный поток
 * (BF_CBC_STRIPE) → расшифровка локально ключом из ID трека
 * ([DzCrypto.trackKey]). Так же работают Refreezer/OpenDeezer/streamrip.
 *
 * Бесплатный аккаунт играет весь каталог в MP3 128 кбит/с (как веб-плеер
 * Deezer с рекламой), премиум — MP3 320/FLAC. Ничего сверх прав аккаунта
 * не запрашивается: какое качество разрешит сессия, такое и приедет.
 */
object DeezerGateway {

    /** Персистентность ARL между запусками (вяжется из shared-слоя). */
    interface SessionStore {
        fun load(): String?
        fun save(arl: String?)
    }

    @kotlin.concurrent.Volatile
    var sessionStore: SessionStore? = null

    data class DzSession(
        val arl: String,
        val userId: Long,
        val userName: String,
        val licenseToken: String,
        /** SESSION_ID из getUserData: без него gw-light отклоняет checkForm. */
        val sessionId: String,
    )

    private data class DzUserData(
        val userId: Long,
        val userName: String,
        val licenseToken: String,
        val sessionId: String,
    )

    /** Полный поток трека: зашифрованный URL + ключ Blowfish + метаданные. */
    data class DzFullStream(
        val url: String,
        val key: ByteArray,
        val format: String,
        val sizeBytes: Long,
        val bitrate: Int,
    )

    @kotlin.concurrent.Volatile
    private var session: DzSession? = null

    /** api_token (checkForm) для вызовов шлюза — обновляется при протухании. */
    @kotlin.concurrent.Volatile
    private var apiToken: String? = null

    /** Слушатель входа/выхода (UI и инвалидация кэшей превью). */
    @kotlin.concurrent.Volatile
    var onSessionChanged: ((loggedIn: Boolean) -> Unit)? = null

    /**
     * Последняя ошибка шлюза (почему не отдался поток и т.п.) — показывается
     * пользователю в сообщении об ошибке воспроизведения.
     */
    @kotlin.concurrent.Volatile
    var lastError: String? = null
        private set

    val isLoggedIn: Boolean get() = session != null
    val currentUserName: String? get() = session?.userName

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client: HttpClient by lazy {
        HttpClient {
            followRedirects = true
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 15_000
                connectTimeoutMillis = 8_000
                socketTimeoutMillis = 15_000
            }
        }
    }

    private const val GW_URL = "https://www.deezer.com/ajax/gw-light.php"
    private const val GET_URL = "https://media.deezer.com/v1/get_url"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

    private val userDataLock = Mutex()

    /**
     * Вход по ARL (cookie `arl` с deezer.com). true — сессия поднялась,
     * аккаунт валиден. При неудаче сессия не сохраняется.
     */
    suspend fun loginWithArl(arl: String): Boolean {
        val clean = arl.trim()
        lastError = null
        if (clean.length < 32) {
            lastError = "ARL слишком короткий: скопируйте значение cookie arl целиком"
            return false
        }
        val fresh = fetchUserData(clean) ?: return false
        val (userId, userName, license, sessionId) = fresh
        if (userId <= 0L) {
            // Only a confirmed rejection should invalidate saved credentials.
            if (sessionStore?.load() == clean) sessionStore?.save(null)
            lastError = "Deezer не принял ARL: сессия анонимная или срок входа истёк"
            CoreLogger.d("DeezerGateway", "ARL не принят: анонимная сессия (userId=$userId)")
            return false
        }
        if (license.isBlank()) {
            lastError = "Deezer не выдал license_token для этого аккаунта"
            CoreLogger.d("DeezerGateway", "ARL принят, но license_token пуст (userId=$userId)")
            return false
        }
        if (sessionId.isBlank()) {
            lastError = "Deezer не выдал SESSION_ID: аккаунтный шлюз невозможно авторизовать"
            CoreLogger.d("DeezerGateway", "ARL принят, но SESSION_ID пуст (userId=$userId)")
            return false
        }
        session = DzSession(clean, userId, userName, license, sessionId)
        lastError = null
        runCatching { sessionStore?.save(clean) }
        CoreLogger.i("DeezerGateway", "Вход в Deezer: $userName (id=$userId)")
        onSessionChanged?.invoke(true)
        return true
    }

    /** Поднять сохранённую сессию при старте приложения. */
    suspend fun restoreSession() {
        if (session != null) return
        val arl = runCatching { sessionStore?.load() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        loginWithArl(arl)
    }

    fun logout() {
        session = null
        apiToken = null
        runCatching { sessionStore?.save(null) }
        CoreLogger.i("DeezerGateway", "Выход из Deezer-аккаунта")
        onSessionChanged?.invoke(false)
    }

    /**
     * Полный поток трека Deezer (зашифрованный BF_CBC_STRIPE).
     * null — нет сессии, трек недоступен аккаунту или сбой сети.
     */
    suspend fun getFullStream(
        trackId: Long,
        probeSize: (suspend (String) -> Long?)? = null,
    ): DzFullStream? {
        var s = session
        if (s == null) {
            lastError = "нет входа в Deezer"
            return null
        }
        lastError = null
        var data = pageTrack(trackId, s)
        if (data == null) {
            // Токен шлюза мог протухнуть — один раз обновляем и повторяем.
            if (refreshApiToken(s)) {
                s = session ?: return null
                data = pageTrack(trackId, s)
            }
        }
        var currentData = data ?: run {
            if (lastError == null) lastError = "шлюз Deezer не вернул данные трека"
            CoreLogger.d("DeezerGateway", "pageTrack($trackId) не ответил даже после refreshApiToken: $lastError")
            return null
        }
        // pageTrack мог обновить CSRF/SID внутри: дальше используем только
        // актуальный снимок сессии, а не исходный локальный s.
        s = session ?: return null
        var trackToken = currentData["TRACK_TOKEN"]?.jsonPrimitive?.contentOrNull
        if (trackToken.isNullOrBlank()) {
            val fallback = currentData["FALLBACK"] as? JsonObject
            lastError = if (fallback != null) {
                "трек недоступен аккаунту в этом регионе"
            } else {
                "Deezer не выдал TRACK_TOKEN: трек удалён или недоступен"
            }
            CoreLogger.d("DeezerGateway", "pageTrack($trackId): $lastError")
            return null
        }

        var activeSession: DzSession = session ?: return null
        var activeTrackToken: String = trackToken ?: return null
        var trackTokenRetried = false
        var sessionRetried = false
        var lastFailure: LicenseUrlResult? = null
        for (requestedFormat in LICENSE_FORMAT_PRIORITY) {
            var result = getUrlViaLicense(activeSession, activeTrackToken, requestedFormat)
            if (result.retryTrackToken && !trackTokenRetried) {
                // ReFreezer обрабатывает ошибку 2001 через song.getListData:
                // pageTrack может вернуть тот же просроченный TRACK_TOKEN.
                trackTokenRetried = true
                val refreshed = songListData(trackId, activeSession)
                val freshToken = refreshed?.get("TRACK_TOKEN")?.jsonPrimitive?.contentOrNull
                if (!freshToken.isNullOrBlank() && refreshed != null) {
                    currentData = refreshed
                    activeTrackToken = freshToken
                    activeSession = session ?: return null
                    result = getUrlViaLicense(activeSession, activeTrackToken, requestedFormat)
                }
            }
            if (result.stream == null && result.retrySession && !sessionRetried) {
                // [No Host] и похожие пустые CDN-адреса иногда приходят при
                // протухшей license-сессии. Обновляем только текущий аккаунт и
                // повторяем get_url ровно один раз с тем же TRACK_TOKEN.
                sessionRetried = true
                if (refreshApiToken(activeSession)) {
                    activeSession = session ?: return null
                    result = getUrlViaLicense(activeSession, activeTrackToken, requestedFormat)
                }
            }
            val stream = result.stream
            if (stream != null) {
                val (url, format) = stream
                val probedSize = probeSize?.invoke(url)
                if (probeSize != null && probedSize?.let { it > 0L } != true) {
                    // Как и в ReFreezer, мёртвая ссылка на выбранный формат не
                    // считается успехом: пробуем более низкое разрешённое качество.
                    lastFailure = LicenseUrlResult(
                        tryLowerQuality = true,
                        error = "Deezer CDN не отдал $format: ссылка недоступна или пустой ответ",
                    )
                    lastError = lastFailure.error
                    continue
                }
                val size = probedSize?.takeIf { it > 0L } ?: filesizeFor(currentData, format)
                lastError = null
                return DzFullStream(url, DzCrypto.trackKey(trackId), format, size, bitrateFor(format))
            }

            lastFailure = result
            lastError = result.error ?: "Deezer не выдал URL полного трека для прав этого аккаунта"
            if (!result.tryLowerQuality) break
        }

        // Сконструированный MD5-URL и anonymous preview больше не используются
        // как «полный» поток. Последняя содержательная ошибка остаётся видимой.
        if (lastError == null) {
            lastError = lastFailure?.error
                ?: "Deezer не выдал URL полного трека для прав этого аккаунта"
        }
        CoreLogger.d("DeezerGateway", "getFullStream($trackId): $lastError")
        return null
    }

    // ---- внутренности ----

    /** getUserData: ARL + SESSION_ID + checkForm + license_token. */
    private suspend fun fetchUserData(arl: String, currentSessionId: String = ""): DzUserData? {
        return try {
            val resp = client.post("$GW_URL?method=deezer.getUserData&input=3&api_version=1.0&api_token=null") {
                header("User-Agent", BROWSER_UA)
                header("Accept", "application/json")
                header("Cookie", gatewayCookie(arl, currentSessionId))
                contentType(ContentType.Application.Json)
                setBody("{}")
            }
            val body = resp.bodyAsText()
            if (resp.status.value !in 200..299) {
                lastError = "Deezer getUserData: HTTP ${resp.status.value} (${shortBody(body)})"
                return null
            }
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: run {
                lastError = "Deezer getUserData вернул не-JSON (${shortBody(body)})"
                return null
            }
            gatewayError(root)?.let {
                lastError = "Deezer getUserData: $it"
                return null
            }
            val results = root["results"] as? JsonObject ?: run {
                lastError = "Deezer getUserData: пустой results"
                return null
            }
            apiToken = results["checkForm"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val setCookies = resp.headers.getAll("Set-Cookie").orEmpty().joinToString(",")
            val sessionId = results["SESSION_ID"]?.jsonPrimitive?.contentOrNull?.trim()
                .orEmpty().ifBlank { sidFromSetCookie(setCookies).orEmpty() }
            val user = results["USER"] as? JsonObject ?: run {
                lastError = "Deezer getUserData: нет данных USER"
                return null
            }
            val userId = user["USER_ID"]?.jsonPrimitive?.let { it.longOrNull ?: it.content.toLongOrNull() } ?: 0L
            val name = user["BLOG_NAME"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val license = user["OPTIONS"]?.jsonObject?.get("license_token")?.jsonPrimitive?.contentOrNull.orEmpty()
            DzUserData(userId, name.ifBlank { "Пользователь Deezer" }, license, sessionId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = "Deezer getUserData: ${e.message ?: e::class.simpleName.orEmpty()}"
            CoreLogger.d("DeezerGateway", "getUserData не удался: ${e.message}")
            null
        }
    }

    internal fun gatewayCookie(arl: String, sessionId: String): String =
        "arl=$arl" + sessionId.trim().takeIf { it.isNotEmpty() }?.let { "; sid=$it" }.orEmpty()

    internal fun sidFromSetCookie(raw: String): String? =
        Regex("(?:^|[,;]\\s*)sid=([^;,\\s]+)", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

    /** Обновить api_token и SID шлюза по текущей сессии. */
    private suspend fun refreshApiToken(s: DzSession): Boolean {
        return userDataLock.withLock {
            val fresh = fetchUserData(s.arl, s.sessionId) ?: return@withLock false
            if (fresh.userId <= 0L) {
                // Сессия умерла (ARL отозван/протух) — выходим честно.
                CoreLogger.d("DeezerGateway", "Сессия Deezer протухла, требуется повторный вход")
                logout()
                return@withLock false
            }
            session = s.copy(
                userId = fresh.userId,
                userName = fresh.userName,
                licenseToken = fresh.licenseToken.ifBlank { s.licenseToken },
                sessionId = fresh.sessionId.ifBlank { s.sessionId },
            )
            !apiToken.isNullOrBlank()
        }
    }

    suspend fun flow(): List<DeezerClient.DeezerTrack> {
        val account = session ?: return emptyList()
        repeat(2) { attempt ->
            if (apiToken.isNullOrBlank() || attempt > 0) {
                if (!refreshApiToken(account)) return emptyList()
            }
            val active = session?.takeIf { it.userId == account.userId } ?: return emptyList()
            val token = apiToken ?: return emptyList()
            val response = client.post("$GW_URL?method=radio.getUserRadio&input=3&api_version=1.0&api_token=$token") {
                header("User-Agent", BROWSER_UA)
                header("Cookie", gatewayCookie(active.arl, active.sessionId))
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject { put("user_id", active.userId.toString()) }.toString())
            }
            check(response.status.value in 200..299)
            val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
            if (gatewayError(root) == null) return parseFlow(root)
        }
        error("Deezer не вернул Flow")
    }

    internal fun parseFlow(root: JsonObject): List<DeezerClient.DeezerTrack> {
        val results = root["results"]
        val data = results as? JsonArray ?: (results as? JsonObject)?.get("data") as? JsonArray
        return data.orEmpty().filterIsInstance<JsonObject>().mapNotNull { song ->
            fun value(key: String) = (song[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val cover = value("ALB_PICTURE")?.takeIf { it.matches(Regex("[a-fA-F0-9]{32}")) }
            DeezerClient.DeezerTrack(
                id = value("SNG_ID")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null,
                title = listOfNotNull(value("SNG_TITLE") ?: return@mapNotNull null, value("VERSION")).joinToString(" "),
                durationSec = value("DURATION")?.toLongOrNull() ?: 0,
                artistName = value("ART_NAME").orEmpty(),
                albumTitle = value("ALB_TITLE"),
                coverUrl = cover?.let { "https://e-cdns-images.dzcdn.net/images/cover/$it/500x500-000000-80-0-0.jpg" },
            )
        }.distinctBy { it.id }
    }

    /** deezer.pageTrack → DATA (токены трека). null при ошибке/протухшем токене. */
    private suspend fun pageTrack(trackId: Long, s: DzSession): JsonObject? {
        var active = s
        val token = apiToken ?: run {
            if (!refreshApiToken(active)) return null
            active = session ?: return null
            apiToken ?: return null
        }
        return try {
            val resp = client.post("$GW_URL?method=deezer.pageTrack&input=3&api_version=1.0&api_token=$token") {
                header("User-Agent", BROWSER_UA)
                header("Accept", "application/json")
                header("Cookie", gatewayCookie(active.arl, active.sessionId))
                contentType(ContentType.Application.Json)
                setBody("""{"sng_id":$trackId}""")
            }
            val body = resp.bodyAsText()
            if (resp.status.value !in 200..299) {
                lastError = "Deezer pageTrack: HTTP ${resp.status.value} (${shortBody(body)})"
                return null
            }
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: run {
                lastError = "Deezer pageTrack вернул не-JSON (${shortBody(body)})"
                return null
            }
            gatewayError(root)?.let {
                lastError = "Deezer pageTrack: $it"
                CoreLogger.d("DeezerGateway", "pageTrack error для $trackId: $it")
                return null
            }
            val data = (root["results"] as? JsonObject)?.get("DATA") as? JsonObject
            if (data == null) lastError = "Deezer pageTrack: пустой DATA"
            data
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = "Deezer pageTrack: ${e.message ?: "сбой сети"}"
            CoreLogger.d("DeezerGateway", "pageTrack не удался ($trackId): ${e.message}")
            null
        }
    }

    /** song.getListData → свежие данные трека и TRACK_TOKEN (путь ReFreezer для ошибки 2001). */
    private suspend fun songListData(trackId: Long, s: DzSession): JsonObject? {
        var active = s
        val token = apiToken ?: run {
            if (!refreshApiToken(active)) return null
            active = session ?: return null
            apiToken ?: return null
        }
        return try {
            val resp = client.post("$GW_URL?method=song.getListData&input=3&api_version=1.0&api_token=$token") {
                header("User-Agent", BROWSER_UA)
                header("Accept", "application/json")
                header("Cookie", gatewayCookie(active.arl, active.sessionId))
                contentType(ContentType.Application.Json)
                setBody("""{"sng_ids":[$trackId]}""")
            }
            val body = resp.bodyAsText()
            if (resp.status.value !in 200..299) {
                lastError = "Deezer song.getListData: HTTP ${resp.status.value} (${shortBody(body)})"
                return null
            }
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: run {
                lastError = "Deezer song.getListData вернул не-JSON (${shortBody(body)})"
                return null
            }
            gatewayError(root)?.let {
                lastError = "Deezer song.getListData: $it"
                return null
            }
            val data = ((root["results"] as? JsonObject)?.get("data") as? JsonArray)
                ?.firstOrNull() as? JsonObject
            if (data == null) lastError = "Deezer song.getListData: пустой data"
            data
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = "Deezer song.getListData: ${e.message ?: "сбой сети"}"
            CoreLogger.d("DeezerGateway", "song.getListData не удался ($trackId): ${e.message}")
            null
        }
    }

    internal val LICENSE_FORMAT_PRIORITY = listOf("FLAC", "MP3_320", "MP3_128")

    internal data class LicenseUrlResult(
        val stream: Pair<String, String>? = null,
        val retryTrackToken: Boolean = false,
        val retrySession: Boolean = false,
        val tryLowerQuality: Boolean = false,
        val error: String? = null,
    )

    /** Отбраковывает пустой/подставной host, который Deezer иногда возвращает при старой license-сессии. */
    internal fun isValidDeezerMediaUrl(raw: String): Boolean {
        if (raw.isBlank() || raw != raw.trim()) return false
        if (raw.any { it.isWhitespace() || it.code < 32 || it.code == 127 }) return false
        val decodedMarkers = raw.lowercase()
            .replace("%5b", "[")
            .replace("%5d", "]")
            .replace("%20", " ")
        if ("[no host]" in decodedMarkers) return false
        val authority = raw.substringAfter("://", "").substringBefore('/')
            .substringBefore('?').substringBefore('#')
        if (authority.isBlank()) return false
        val parsed = runCatching { Url(raw) }.getOrNull() ?: return false
        return (parsed.protocol.name == "http" || parsed.protocol.name == "https") &&
            parsed.host.isNotBlank() &&
            '%' !in parsed.host && '[' !in parsed.host && ']' !in parsed.host
    }

    internal fun licenseRequestBody(licenseToken: String, trackToken: String, format: String): String =
        buildJsonObject {
            put("license_token", licenseToken)
            putJsonArray("media") {
                add(buildJsonObject {
                    put("type", "FULL")
                    putJsonArray("formats") {
                        // Совместимый с ReFreezer протокол: один формат на запрос.
                        add(buildJsonObject { put("cipher", "BF_CBC_STRIPE"); put("format", format) })
                    }
                })
            }
            putJsonArray("track_tokens") { add(JsonPrimitive(trackToken)) }
        }.toString()

    internal fun licenseHttpError(status: Int, responseBody: String, format: String): LicenseUrlResult {
        // Deezer возвращает отказ в правах на конкретный формат не внутри data,
        // а верхнеуровневым errors + HTTP 403. Это не отказ всего аккаунта:
        // для бесплатной сессии FLAC/MP3_320 надо заменить на MP3_128.
        // Любой другой HTTP 403 (в том числе Cloudflare) остаётся конечной ошибкой.
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
        val errors = root?.get("errors") as? JsonArray
        var qualityUnavailable = false
        var retryTrackToken = false
        errors?.forEach { errorElement ->
            val error = errorElement as? JsonObject
            val code = error?.get("code")?.jsonPrimitive?.contentOrNull
            val message = error?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (code == "2001") retryTrackToken = true
            if (isQualityAvailabilityError(message)) qualityUnavailable = true
        }
        return LicenseUrlResult(
            retryTrackToken = retryTrackToken,
            tryLowerQuality = qualityUnavailable && !retryTrackToken,
            error = "Deezer get_url ($format): HTTP $status (${shortBody(responseBody)})",
        )
    }

    /** Разбор get_url отделён от сети, чтобы ошибки прав и токена не маскировались fallback. */
    internal fun parseLicenseUrlResponse(responseBody: String): LicenseUrlResult {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return LicenseUrlResult(error = "Deezer get_url вернул не-JSON (${shortBody(responseBody)})")
        val data = root["data"] as? JsonArray
            ?: return LicenseUrlResult(error = "Deezer get_url: пустой data (${shortBody(responseBody)})")
        var retry = false
        var invalidMediaUrl = false
        var qualityUnavailable = false
        val errors = mutableListOf<String>()
        for (entry in data) {
            val item = entry as? JsonObject ?: continue
            val itemErrors = item["errors"] as? JsonArray
            itemErrors?.forEach { errorElement ->
                val error = errorElement as? JsonObject
                val code = error?.get("code")?.jsonPrimitive?.contentOrNull
                val message = error?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: errorElement.toString()
                if (code == "2001") retry = true
                if (isQualityAvailabilityError(message)) qualityUnavailable = true
                errors += if (code != null) "$code: $message" else message
            }
            val media = item["media"] as? JsonArray ?: continue
            for (m in media) {
                val mo = m as? JsonObject ?: continue
                val sources = mo["sources"] as? JsonArray ?: continue
                for (source in sources) {
                    val url = (source as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull ?: continue
                    if (!isValidDeezerMediaUrl(url)) {
                        invalidMediaUrl = true
                        CoreLogger.d("DeezerGateway", "get_url вернул недействительный CDN URL")
                        continue
                    }
                    val format = mo["format"]?.jsonPrimitive?.contentOrNull ?: "MP3_128"
                    return LicenseUrlResult(stream = url to format)
                }
            }
        }
        val error = when {
            invalidMediaUrl -> "Deezer get_url: сервер вернул недействительный адрес CDN ([No Host])"
            errors.isNotEmpty() -> "Deezer get_url: ${errors.joinToString("; ")}"
            retry -> "Deezer: TRACK_TOKEN истёк"
            else -> "Deezer get_url: нет media/sources для этого аккаунта"
        }
        return LicenseUrlResult(
            retryTrackToken = retry,
            retrySession = invalidMediaUrl,
            // Отсутствие media/sources либо явный отказ в конкретном качестве
            // разрешает только понижение качества. Ошибка 2001, [No Host],
            // malformed JSON и прочие ответы этим путём не скрываются.
            tryLowerQuality = !retry && !invalidMediaUrl && (errors.isEmpty() || qualityUnavailable),
            error = error,
        )
    }

    private fun isQualityAvailabilityError(message: String): Boolean {
        val lower = message.lowercase()
        return "sufficient rights" in lower ||
            ("format" in lower && listOf("unavailable", "not available", "unsupported", "недоступ").any { it in lower }) ||
            ("quality" in lower && listOf("unavailable", "not available", "unsupported", "недоступ").any { it in lower })
    }

    /** media.deezer.com/v1/get_url → URL одного запрошенного формата. */
    private suspend fun getUrlViaLicense(s: DzSession, trackToken: String, format: String): LicenseUrlResult {
        return try {
            val body = licenseRequestBody(s.licenseToken, trackToken, format)
            val resp = client.post(GET_URL) {
                header("User-Agent", BROWSER_UA)
                header("Accept", "application/json")
                // Обязательная часть запроса в ReFreezer: license_token сам по
                // себе недостаточен, media.deezer.com проверяет и ARL-сессию.
                header("Cookie", "arl=${s.arl}")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            val responseBody = resp.bodyAsText()
            if (resp.status.value !in 200..299) {
                return licenseHttpError(resp.status.value, responseBody, format)
            }
            parseLicenseUrlResponse(responseBody)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoreLogger.d("DeezerGateway", "get_url не удался: ${e.message}")
            LicenseUrlResult(error = "Deezer get_url ($format): ${e.message ?: "сбой сети"}")
        }
    }

    internal fun gatewayError(root: JsonObject): String? {
        return when (val error = root["error"]) {
            null, JsonNull -> null
            is JsonArray -> error.takeIf { it.isNotEmpty() }?.toString()
            is JsonObject -> error.takeIf { it.isNotEmpty() }?.entries
                ?.joinToString("; ") { (key, value) -> "$key=$value" }
            is JsonPrimitive -> error.contentOrNull?.takeIf { it.isNotBlank() && it != "0" && it != "{}" }
            else -> error.toString()
        }?.take(300)
    }

    private fun shortBody(body: String): String = body
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(180)
        .ifBlank { "пустой ответ" }

    private fun filesizeFor(data: JsonObject, format: String): Long {
        val key = when (format) {
            "FLAC" -> "FILESIZE_FLAC"
            "MP3_320" -> "FILESIZE_MP3_320"
            else -> "FILESIZE_MP3_128"
        }
        return data[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: data["FILESIZE_MP3_128"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: 0L
    }

    private fun bitrateFor(format: String): Int = when (format) {
        "FLAC" -> 1411
        "MP3_320" -> 320
        else -> 128
    }
}
