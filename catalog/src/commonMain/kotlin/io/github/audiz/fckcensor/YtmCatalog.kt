package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.github.audiz.core.PortableConcurrentMap
import io.github.audiz.core.currentTimeMillis
import io.github.audiz.core.platformRequiresMp4Audio
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLQueryComponent
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Первый Range-ответ обязан быть похож на аудио, а не на короткий HTML/JSON. */
internal fun audioProbeError(header: ByteArray, read: Int, contentLength: Long?): String? {
    if (read <= 0) return "пустое тело ответа"
    fun ascii(offset: Int, value: String): Boolean {
        if (offset < 0 || offset + value.length > read) return false
        return value.indices.all { (header[offset + it].toInt() and 0xFF) == value[it].code }
    }
    fun bytes(offset: Int, vararg values: Int): Boolean {
        if (offset < 0 || offset + values.size > read) return false
        return values.indices.all { (header[offset + it].toInt() and 0xFF) == values[it] }
    }
    val audioHeader = ascii(0, "ID3") || ascii(0, "OggS") || ascii(0, "fLaC") ||
        ascii(4, "ftyp") || bytes(0, 0x1A, 0x45, 0xDF, 0xA3) ||
        (ascii(0, "RIFF") && ascii(8, "WAVE")) ||
        (read >= 2 && bytes(0, 0xFF) && (header[1].toInt() and 0xE0) == 0xE0)
    if (!audioHeader) return "CDN вернул не аудио (возможен HTML/JSON или служебный ответ)"
    // Музыкальный трек не может быть целиком 11 КБ. Такой ответ нельзя передавать
    // MediaPlayer: иначе получаем Prepare failed вместо перехода к другому client.
    if (contentLength != null && contentLength in 1..32_767L) {
        return "CDN вернул слишком маленький аудиофайл: $contentLength байт"
    }
    return null
}

/**
 * Каталог YouTube Music (Innertube): поиск треков/исполнителей, страница
 * исполнителя и ПРЯМОЙ аудио-поток. Треки ytm: никогда не уходят во внешний
 * подбор замен — играют напрямую с YouTube Music (выбор Якова).
 *
 * Авторизация (необязательна): cookie аккаунта Google (SAPISID и др.) —
 * запросы подписываются SAPISIDHASH, как делает официальный веб-клиент
 * YouTube Music. Без cookie работает анонимный режим (большинство треков).
 */
object YtmCatalog {

    const val TRACK_ID_PREFIX = "ytm:"

    fun isYtmTrackId(id: String?): Boolean = videoIdOf(id) != null

    // Upstream uses yt: for video, artist and browse routes. Only videos are playable.
    fun videoIdOf(id: String?): String? = when {
        id == null -> null
        id.startsWith(TRACK_ID_PREFIX) || id.startsWith("yt:") ->
            id.substringAfter(':').removeSuffix(":0").takeIf { it.isNotBlank() && ':' !in it && '/' !in it }
        else -> null
    }

    data class YtmTrack(
        val videoId: String,
        val title: String,
        val artistName: String,
        val artistBrowseId: String?,
        val durationSec: Long,
        val coverUrl: String?,
        val albumTitle: String?,
    )

    data class YtmArtist(
        val browseId: String,
        val name: String,
        val pictureUrl: String?,
        val releases: List<YtmAlbum> = emptyList(),
    )

    data class YtmAlbum(
        val browseId: String,
        val title: String,
        val artistName: String?,
        val coverUrl: String?,
    )

    data class YtmStream(
        val url: String,
        val mimeType: String,
        val bitrate: Int,
        val contentLength: Long?,
        val userAgent: String? = null,
        val loudnessDb: Double? = null,
        val durationMs: Long? = null,
    )

    // ---- авторизация ----

    /** Поставщик cookie аккаунта Google для music.youtube.com (shared-слой
     *  читает AppConfig). null/blank — анонимный режим. */
    @kotlin.concurrent.Volatile
    var cookieProvider: (() -> String?)? = null

    /** Поставщик OAuth access_token (device flow, см. YtmDeviceAuth).
     *  Shared-слой обновляет токен по refresh_token при истечении.
     *  Приоритет выше cookie: Google не блокирует этот способ. */
    @kotlin.concurrent.Volatile
    var tokenProvider: (suspend () -> String?)? = null

    /** Есть ли сохранённые OAuth-токены (shared читает AppConfig). */
    @kotlin.concurrent.Volatile
    var tokenAvailable: (() -> Boolean)? = null

    /** Последняя сетевая ошибка — для диагностики в настройках. */
    @kotlin.concurrent.Volatile
    var lastError: String? = null
        internal set

    /** Есть ли сохранённая авторизация YouTube Music. */
    val isAuthorized: Boolean
        get() = !cookieProvider?.invoke().isNullOrBlank() || tokenAvailable?.invoke() == true

    /** Значение cookie SAPISID из полной cookie-строки (нужно для SAPISIDHASH).
     *  В WebView Google иногда ставит только __Secure-3PAPISID — принимаем и его. */
    internal fun sapisidFrom(cookie: String?): String? {
        if (cookie.isNullOrBlank()) return null
        val parts = cookie.split(';').map { it.trim() }
        return parts.firstOrNull { it.startsWith("SAPISID=") }
            ?.substringAfter('=')?.takeIf { it.isNotBlank() }
            ?: parts.firstOrNull { it.startsWith("__Secure-3PAPISID=") }
                ?.substringAfter('=')?.takeIf { it.isNotBlank() }
    }

    /** Подпись официального веб-клиента: SHA1("time sapisid origin"). */
    internal fun sapisidHash(sapisid: String, timeSec: Long, origin: String): String =
        Sha1.hex("$timeSec $sapisid $origin".encodeToByteArray())

    private const val ORIGIN = "https://music.youtube.com"

    // ---- HTTP ----

    private const val INNERTUBE_KEY = "AIzaSyC9XL3ZjW8XGrtqJWKzGNLSQ9lQKGkSPf4"
    private const val INNERTUBE_HOST = "https://music.youtube.com/youtubei/v1"
    private const val PLAYER_HOST = "https://www.youtube.com/youtubei/v1"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val client: HttpClient get() = io.github.audiz.network.CatalogNetwork.youtube

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private data class ClientCtx(
        val name: String,
        val numericId: Int,
        val version: String,
        val ua: String,
        val sdk: Int? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val supportsAuth: Boolean = true,
        val apiName: String = name,
        val thirdPartyEmbedUrl: String? = null,
    )

    private val ANDROID_MUSIC = ClientCtx(
        "ANDROID_MUSIC", 21, "7.27.52",
        "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 13) gzip", sdk = 34,
    )
    private val WEB_REMIX = ClientCtx("WEB_REMIX", 67, "1.20260707.12.00", BROWSER_UA)
    private val TVHTML5 = ClientCtx(
        "TVHTML5", 7, "7.20260707.07.00",
        "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold " +
            "(unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)",
    )
    private val TV_SAMSUNG = ClientCtx(
        "TV_SAMSUNG", 7, "5.20260707",
        "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 " +
            "(KHTML, like Gecko) Version/2.4.0 TV Safari/538.1",
        deviceMake = "Samsung", deviceModel = "UKS9800",
        osName = "Tizen", osVersion = "2.4.0", apiName = "TVHTML5",
    )
    private val WEB_EMBEDDED = ClientCtx(
        "WEB_EMBEDDED", 56, "2.20260708.00.00",
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)",
        apiName = "WEB_EMBEDDED_PLAYER", thirdPartyEmbedUrl = "https://www.reddit.com/",
    )
    private val ANDROID = ClientCtx(
        "ANDROID", 3, "21.26.364",
        "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
        sdk = 30, osName = "Android", osVersion = "11",
    )
    private val VISIONOS = ClientCtx(
        "VISIONOS", 101, "1.02",
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        deviceMake = "Apple", deviceModel = "RealityDevice17,1",
        osName = "visionOS", osVersion = "26.5.23O471", supportsAuth = false,
    )
    private val IOS_PRODUCER = ClientCtx(
        "IOS_PRODUCER", 92, "0.147.945",
        "com.google.ios.youtubeproducer/0.147.945 " +
            "(iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        deviceMake = "Apple", deviceModel = "iPhone16,2",
        osName = "iPhone", osVersion = "18.3.2.22D82", supportsAuth = false,
    )

    // Каталог и player — разные цепочки: VISIONOS/IOS_PRODUCER нужны только для потока.
    private val CATALOG_CLIENTS = listOf(ANDROID_MUSIC, WEB_REMIX, TVHTML5, ANDROID)
    // В гостевом поиске песен и исполнителей ANDROID_MUSIC иногда возвращает HTTP 200 без карточек.
    private val GUEST_SEARCH_CLIENTS = listOf(WEB_REMIX, ANDROID_MUSIC, TVHTML5, ANDROID)
    // ANDROID_VR 1.65.10 исключён: по актуальному yt-dlp с 17.08.2026 все его
    // форматы возвращают CDN 403. Он не должен маскировать рабочие клиенты.
    private val PLAYER_CLIENTS = listOf(
        IOS_PRODUCER, TV_SAMSUNG, VISIONOS,
        WEB_EMBEDDED, ANDROID, ANDROID_MUSIC,
        TVHTML5, WEB_REMIX,
    )
    internal val playerClientNames: List<String> get() = PLAYER_CLIENTS.map { it.name }

    private fun clientBody(ctx: ClientCtx): JsonObject = buildJsonObject {
        put("clientName", ctx.apiName)
        put("clientVersion", ctx.version)
        put("hl", "ru")
        put("gl", "RU")
        ctx.sdk?.let { put("androidSdkVersion", it) }
        ctx.deviceMake?.let { put("deviceMake", it) }
        ctx.deviceModel?.let { put("deviceModel", it) }
        ctx.osName?.let { put("osName", it) }
        ctx.osVersion?.let { put("osVersion", it) }
    }

    private fun endpointOf(url: String): String =
        url.substringAfter("youtubei/v1/", url).substringBefore('?').take(48)

    private suspend fun post(url: String, body: String, ctx: ClientCtx): String? {
        val generation = ytmBackground.generation
        return try {
            val token = if (ctx.supportsAuth) tokenProvider?.invoke()?.takeIf { it.isNotBlank() } else null
            val cookie = if (ctx.supportsAuth) cookieProvider?.invoke()?.takeIf { it.isNotBlank() } else null
            val resp: HttpResponse = client.post(url) {
                header("User-Agent", ctx.ua)
                header("X-YouTube-Client-Name", ctx.numericId.toString())
                header("X-YouTube-Client-Version", ctx.version)
                header("Accept", "application/json")
                ctx.thirdPartyEmbedUrl?.let { header("Referer", it) }
                if (token != null) {
                    // OAuth-токен (device flow): Innertube принимает Bearer.
                    header("Authorization", "Bearer $token")
                    if (cookie != null) header("Cookie", cookie)
                    header("X-Origin", ORIGIN)
                } else if (cookie != null) {
                    header("Cookie", cookie)
                    sapisidFrom(cookie)?.let { sap ->
                        val t = currentTimeMillis() / 1000L
                        header("Authorization", "SAPISIDHASH ${t}_${sapisidHash(sap, t, ORIGIN)}")
                    }
                    header("X-Origin", ORIGIN)
                }
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            if (ctx == WEB_REMIX) ytmBackground.report(generation, resp.status.value)
            if (resp.status.value in 200..299) {
                resp.bodyAsText()
            } else {
                lastError = "${endpointOf(url)}: HTTP ${resp.status.value}"
                CoreLogger.d("YtmCatalog", "POST ${endpointOf(url)} → HTTP ${resp.status.value}")
                null
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (ctx == WEB_REMIX) ytmBackground.report(generation, 0)
            lastError = "${endpointOf(url)}: ${e::class.simpleName}: ${e.message}"
            CoreLogger.d("YtmCatalog", "POST ${endpointOf(url)} → ${e::class.simpleName}: ${e.message}")
            null
        }
    }

    // ---- парсинг карточек ----

    internal fun textRuns(node: JsonElement?): String {
        val obj = node as? JsonObject ?: return ""
        val runs = (obj["runs"] as? JsonArray)
            ?.joinToString(" ") { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content ?: "" }
        return runs ?: obj["simpleText"]?.jsonPrimitive?.content.orEmpty()
    }

    internal fun flexCol(node: JsonObject, i: Int): JsonElement? =
        node["flexColumns"]?.jsonArray?.getOrNull(i)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject?.get("text")

    private fun fixedCol(node: JsonObject, i: Int): JsonElement? {
        val column = node["fixedColumns"]?.jsonArray?.getOrNull(i) as? JsonObject ?: return null
        val renderer = column["musicResponsiveListItemFixedColumnRenderer"]
            ?: column["musicResponsiveListItemFlexColumnRenderer"]
        return (renderer as? JsonObject)?.get("text")
    }

    internal fun thumbOf(node: JsonObject): String? {
        val arr = node["thumbnail"]?.jsonObject
            ?.get("musicThumbnailRenderer")?.jsonObject
            ?.get("thumbnail")?.jsonObject
            ?.get("thumbnails")?.jsonArray ?: return null
        // Берём самую большую миниатюру (последнюю в списке)
        return arr.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.content
            ?.takeIf { it.isNotBlank() }
    }

    internal fun browseIdOf(node: JsonObject, colIndex: Int): String? =
        flexCol(node, colIndex)?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("navigationEndpoint")?.jsonObject?.get("browseEndpoint")?.jsonObject
            ?.get("browseId")?.jsonPrimitive?.content

    private val durationLabel = Regex("""(?:[0-9]+:)?[0-9]{1,3}:[0-5][0-9]""")

    internal fun trackOf(node: JsonObject): YtmTrack? {
        val videoId = node["playlistItemData"]?.jsonObject?.get("videoId")?.jsonPrimitive?.content
            ?: return null
        val title = textRuns(flexCol(node, 0)).trim()
        if (title.isBlank()) return null
        // WEB_REMIX groups artists, album and duration in one column. The next one is play count.
        // On artist and album pages the same renderer can use separate columns instead.
        val subtitle = flexCol(node, 1)
        val fields = textRuns(subtitle).split('•').map(String::trim).filter(String::isNotEmpty)
        val inlineDuration = fields.lastOrNull()?.takeIf(durationLabel::matches)
        val fixedDuration = textRuns(fixedCol(node, 0)).trim()
        val runs = (subtitle as? JsonObject)?.get("runs") as? JsonArray
        val links = runs.orEmpty().mapNotNull { item ->
            val run = item as? JsonObject ?: return@mapNotNull null
            val id = run["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.content ?: return@mapNotNull null
            val text = run["text"]?.jsonPrimitive?.content?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            id to text
        }
        val artists = links.filter { it.first.startsWith("UC") }
        val artistName = artists.joinToString(", ") { it.second }.ifBlank { fields.firstOrNull() ?: "Unknown" }
        val albumTitle = links.firstOrNull { it.first.startsWith("MPRE") }?.second ?: when {
            inlineDuration != null -> if (fields.size == 3 && artists.isEmpty()) fields[1] else null
            fields.size <= 1 -> textRuns(flexCol(node, 2)).trim().takeIf(String::isNotBlank)
            else -> null
        }
        val durText = fixedDuration.takeIf(durationLabel::matches) ?: inlineDuration.orEmpty()
        return YtmTrack(
            videoId = videoId,
            title = title,
            artistName = artistName,
            artistBrowseId = artists.firstOrNull()?.first ?: browseIdOf(node, 1),
            durationSec = parseDuration(durText),
            coverUrl = thumbOf(node),
            albumTitle = albumTitle,
        )
    }

    internal fun parseDuration(text: String): Long {
        val parts = text.split(':').mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0L
        }
    }

    private fun collectRenderers(root: JsonElement?): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        fun walk(el: JsonElement?) {
            when (el) {
                null -> Unit
                is JsonObject -> {
                    (el["musicResponsiveListItemRenderer"] as? JsonObject)?.let { out.add(it) }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return out
    }

    // ---- поиск ----

    // Фильтры Innertube: треки / исполнители / альбомы (как в официальном клиенте).
    private const val PARAMS_SONGS = "EgWKAQIIAWoKEAkQChAEEAMQBA=="
    private const val PARAMS_ARTISTS = "EgWKAQIgAWoKEAkQChAEEAMQBA=="
    private const val PARAMS_ALBUMS = "EgWKAQIYAWoKEAkQChAEEAMQBA=="

    private data class InnertubeResponse(val root: JsonObject, val ctx: ClientCtx)

    /** A public video query must never include the user's YouTube Music session. */
    internal suspend fun guestVideoSearch(query: String): JsonObject? {
        val ctx = ClientCtx("WEB", 1, "2.20250312.04.00", BROWSER_UA, supportsAuth = false)
        val body = buildJsonObject {
            put("context", buildJsonObject { put("client", clientBody(ctx)) })
            put("query", query)
        }
        val text = post("$PLAYER_HOST/search?key=$INNERTUBE_KEY&prettyPrint=false", body.toString(), ctx)
        return text?.let { json.parseToJsonElement(it).jsonObject }
    }

    private suspend fun searchResponse(query: String, params: String?): InnertubeResponse? {
        val q = JsonPrimitive(query).toString()
        val paramsPart = params?.let { ""","params":"$it"""" } ?: ""
        val webFirst = !isAuthorized && (params == PARAMS_SONGS || params == PARAMS_ARTISTS)
        val clients = if (webFirst) GUEST_SEARCH_CLIENTS else CATALOG_CLIENTS
        for (ctx in clients) {
            val body = """{"context":{"client":${clientBody(ctx)}},"query":$q$paramsPart}"""
            val resp = withTimeoutOrNull(4_500) {
                post("$INNERTUBE_HOST/search?key=$INNERTUBE_KEY&prettyPrint=false", body, ctx)
            } ?: continue
            val root = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull() ?: continue
            if (collectRenderers(root).isNotEmpty()) return InnertubeResponse(root, ctx)
            CoreLogger.d("YtmCatalog", "search(${ctx.name}): пустой ответ на «$query»")
        }
        return null
    }

    internal suspend fun discoveryRequest(endpoint: String, payload: JsonObject): JsonObject? {
        val body = buildJsonObject {
            put("context", buildJsonObject { put("client", clientBody(WEB_REMIX)) })
            payload.forEach { (key, value) -> put(key, value) }
        }
        val text = post("$INNERTUBE_HOST/$endpoint?key=$INNERTUBE_KEY&prettyPrint=false", body.toString(), WEB_REMIX)
            ?: return null
        return runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
    }

    /** One song query. Video results are supplied independently by yt-dlp. */
    suspend fun songVersions(query: String): List<YtmTrack> {
        val response = searchResponse(query, PARAMS_SONGS) ?: error("YouTube Music не вернул каталог")
        return collectRenderers(response.root).mapNotNull(::trackOf).distinctBy { it.videoId }.take(20)
    }

    suspend fun searchTracks(query: String, limit: Int = 20, officialOnly: Boolean = true): List<YtmTrack> {
        if (query.isBlank()) return emptyList()
        // В меню альтернатив нужны и пользовательские загрузки YouTube, поэтому
        // там officialOnly=false. Основной каталог YTM сохраняет фильтр «треки».
        val initial = if (officialOnly) {
            searchResponse(query, PARAMS_SONGS) ?: searchResponse(query, null)
        } else {
            searchResponse(query, null) ?: searchResponse(query, PARAMS_SONGS)
        }
            ?: return emptyList()
        val out = LinkedHashMap<String, YtmTrack>()
        var root = initial.root
        var continuation: String? = null
        var pages = 0
        while (pages < 5 && out.size < limit) {
            collectRenderers(root).mapNotNull(::trackOf).forEach { out.putIfAbsent(it.videoId, it) }
            if (out.size >= limit) break
            val next = findContinuationToken(root)
            if (next.isNullOrBlank() || next == continuation) break
            continuation = next
            val body = """{"context":{"client":${clientBody(initial.ctx)}},"continuation":${JsonPrimitive(next)}}"""
            val resp = post("$INNERTUBE_HOST/search?key=$INNERTUBE_KEY&prettyPrint=false", body, initial.ctx)
                ?: break
            root = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull() ?: break
            pages++
        }
        return out.values.take(limit)
    }

    suspend fun searchArtists(query: String, limit: Int = 10): List<YtmArtist> {
        if (query.isBlank()) return emptyList()
        val response = searchResponse(query, PARAMS_ARTISTS) ?: return emptyList()
        return collectRenderers(response.root).mapNotNull { node ->
            val browseId = node["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.content
                ?: browseIdOf(node, 0)
                ?: return@mapNotNull null
            val name = textRuns(flexCol(node, 0)).trim()
            if (name.isBlank()) return@mapNotNull null
            YtmArtist(browseId = browseId, name = name, pictureUrl = thumbOf(node))
        }.distinctBy { it.browseId }.take(limit)
    }

    suspend fun searchAlbums(query: String, limit: Int = 10): List<YtmAlbum> {
        if (query.isBlank()) return emptyList()
        val response = searchResponse(query, PARAMS_ALBUMS) ?: return emptyList()
        return collectRenderers(response.root).mapNotNull { node ->
            val browseId = node["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.content
                ?: browseIdOf(node, 0)
                ?: return@mapNotNull null
            val title = textRuns(flexCol(node, 0)).trim()
            if (title.isBlank()) return@mapNotNull null
            YtmAlbum(
                browseId = browseId,
                title = title,
                artistName = textRuns(flexCol(node, 1)).trim().takeIf { it.isNotBlank() },
                coverUrl = thumbOf(node),
            )
        }.distinctBy { it.browseId }.take(limit)
    }

    // ---- страница исполнителя ----

    /** Треки альбома (browseId MPREb_…): та же browse-структура, что у артиста. */
    suspend fun getAlbumTracks(browseId: String, limit: Int = 60): List<YtmTrack> =
        browseTracks(browseId, limit)

    /** Карточка альбома (заголовок + обложка + исполнитель). Лучшее усилие. */
    suspend fun getAlbum(browseId: String): YtmAlbum? {
        if (browseId.isBlank()) return null
        val body = """{"context":{"client":${clientBody(WEB_REMIX)}},"browseId":"$browseId"}"""
        val resp = post("$INNERTUBE_HOST/browse?key=$INNERTUBE_KEY&prettyPrint=false", body, WEB_REMIX)
            ?: return null
        val root = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull() ?: return null
        var title: String? = null
        var artist: String? = null
        var thumb: String? = null
        fun walk(el: JsonElement?) {
            when (el) {
                null -> Unit
                is JsonObject -> {
                    (el["musicDetailHeaderRenderer"] as? JsonObject)?.let { h ->
                        if (title == null) {
                            title = h["title"]?.jsonObject?.get("runs")?.jsonArray
                                ?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
                        }
                        if (artist == null) {
                            artist = h["subtitle"]?.jsonObject?.get("runs")?.jsonArray
                                ?.getOrNull(2)?.jsonObject?.get("text")?.jsonPrimitive?.content
                                ?: h["secondSubtitle"]?.jsonObject?.get("runs")?.jsonArray
                                    ?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
                        }
                        if (thumb == null) {
                            thumb = h["thumbnail"]?.jsonObject
                                ?.get("croppedSquareThumbnailRenderer")?.jsonObject
                                ?.get("thumbnail")?.jsonObject
                                ?.get("thumbnails")?.jsonArray?.lastOrNull()?.jsonObject
                                ?.get("url")?.jsonPrimitive?.content
                        }
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        val t = title?.takeIf { it.isNotBlank() } ?: return null
        return YtmAlbum(browseId = browseId, title = t, artistName = artist, coverUrl = thumb)
    }

    /**
     * Треки со страницы исполнителя. Полка «Песни»/«Songs» на самой странице
     * содержит только топ-5; полный список — по ссылке «Смотреть все»
     * (VL-плейлист) из заголовка полки, догружается постранично.
     */
    suspend fun getArtistTracks(browseId: String, limit: Int = 100): List<YtmTrack> =
        browseTracks(browseId, limit)

    private suspend fun browseTracks(browseId: String, limit: Int): List<YtmTrack> {
        if (browseId.isBlank()) return emptyList()
        val body = """{"context":{"client":${clientBody(WEB_REMIX)}},"browseId":"$browseId"}"""
        val resp = post("$INNERTUBE_HOST/browse?key=$INNERTUBE_KEY&prettyPrint=false", body, WEB_REMIX)
            ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull() ?: return emptyList()
        val top = collectRenderers(root).mapNotNull(::trackOf).distinctBy { it.videoId }
        // Полный список песен исполнителя — за кнопкой «Смотреть все» полки.
        val songsListId = findSongsShelfBrowseId(root) ?: return top.take(limit)
        val full = browsePlaylistTracks(songsListId, limit)
        if (full.isEmpty()) return top.take(limit)
        val merged = LinkedHashMap<String, YtmTrack>()
        for (t in top) merged[t.videoId] = t
        for (t in full) merged.putIfAbsent(t.videoId, t)
        return merged.values.take(limit)
    }

    /**
     * browseId полного списка песен исполнителя (VL…): из заголовка полки
     * «Песни»/«Songs» — runs[0].navigationEndpoint.browseEndpoint.
     * null — полки нет (альбом, плейлист) или ссылки нет.
     */
    internal fun findSongsShelfBrowseId(root: JsonElement?): String? {
        var named: String? = null
        var trackShelf: String? = null

        fun playlistIdIn(el: JsonElement?): String? {
            when (el) {
                is JsonObject -> {
                    (el["browseEndpoint"] as? JsonObject)?.get("browseId")
                        ?.jsonPrimitive?.content?.takeIf { it.startsWith("VL") }?.let { return it }
                    (el["watchEndpoint"] as? JsonObject)?.get("playlistId")
                        ?.jsonPrimitive?.content?.takeIf { it.startsWith("VL") }?.let { return it }
                    (el["watchPlaylistEndpoint"] as? JsonObject)?.get("playlistId")
                        ?.jsonPrimitive?.content?.takeIf { it.startsWith("VL") }?.let { return it }
                    el.values.forEach { child -> playlistIdIn(child)?.let { return it } }
                }
                is JsonArray -> el.forEach { child -> playlistIdIn(child)?.let { return it } }
                else -> Unit
            }
            return null
        }

        fun walk(el: JsonElement?) {
            if (named != null) return
            when (el) {
                is JsonObject -> {
                    val shelf = (el["musicShelfRenderer"] as? JsonObject)
                        ?: (el["musicCarouselShelfRenderer"] as? JsonObject)
                        ?: (el["musicPlaylistShelfRenderer"] as? JsonObject)
                    if (shelf != null) {
                        val listId = playlistIdIn(shelf)
                        if (listId != null) {
                            val title = textRuns(shelf["title"]).trim()
                            if (title.equals("Songs", true) || title.equals("Песни", true) ||
                                title.equals("Треки", true) || title.equals("Tracks", true)
                            ) {
                                named = listId
                                return
                            }
                            // Не полагаемся на язык и конкретную кнопку: полка
                            // с musicResponsiveListItemRenderer и VL — список песен.
                            if (trackShelf == null && collectRenderers(shelf).any { trackOf(it) != null }) {
                                trackShelf = listId
                            }
                        }
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return named ?: trackShelf
    }

    /** Токен продолжения списка (continuations[].nextContinuationData.continuation). */
    internal fun findContinuationToken(root: JsonElement?): String? {
        var found: String? = null
        fun walk(el: JsonElement?) {
            if (found != null) return
            when (el) {
                is JsonObject -> {
                    (el["nextContinuationData"] as? JsonObject)?.let { ncd ->
                        val token = ncd["continuation"]?.jsonPrimitive?.content
                        if (!token.isNullOrBlank()) found = token
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return found
    }

    /**
     * Полный список треков VL-плейлиста с постраничной догрузкой
     * (continuation-запросы), максимум 5 страниц.
     */
    internal suspend fun browsePlaylistTracks(listId: String, limit: Int): List<YtmTrack> {
        val out = LinkedHashMap<String, YtmTrack>()
        var continuation: String? = null
        var first = true
        var pages = 0
        while (out.size < limit && pages < 5) {
            pages++
            val body = if (first) {
                """{"context":{"client":${clientBody(WEB_REMIX)}},"browseId":${JsonPrimitive(listId)}}"""
            } else {
                val token = continuation ?: break
                """{"context":{"client":${clientBody(WEB_REMIX)}},"continuation":${JsonPrimitive(token)}}"""
            }
            val resp = post("$INNERTUBE_HOST/browse?key=$INNERTUBE_KEY&prettyPrint=false", body, WEB_REMIX)
                ?: break
            val root = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull() ?: break
            val tracks = collectRenderers(root).mapNotNull(::trackOf)
            for (t in tracks) out.putIfAbsent(t.videoId, t)
            val next = findContinuationToken(root)
            if (next == null || next == continuation) break
            continuation = next
            first = false
        }
        return out.values.take(limit)
    }

    /** Карточка исполнителя (имя + обложка) со страницы browse. Лучшее усилие. */
    suspend fun getArtist(browseId: String): YtmArtist? {
        if (browseId.isBlank()) return null
        val body = """{"context":{"client":${clientBody(WEB_REMIX)}},"browseId":"$browseId"}"""
        val resp = post("$INNERTUBE_HOST/browse?key=$INNERTUBE_KEY&prettyPrint=false", body, WEB_REMIX)
            ?: return null
        val root = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull() ?: return null
        var name: String? = null
        var thumb: String? = null
        fun walk(el: JsonElement?) {
            when (el) {
                null -> Unit
                is JsonObject -> {
                    if (name == null) {
                        (el["musicImmersiveHeaderRenderer"] as? JsonObject
                            ?: el["musicVisualHeaderRenderer"] as? JsonObject)?.let { h ->
                            name = h["title"]?.jsonObject?.get("runs")?.jsonArray
                                ?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
                            if (thumb == null) {
                                                thumb = h["thumbnail"]?.jsonObject
                                    ?.get("musicThumbnailRenderer")?.jsonObject
                                    ?.get("thumbnail")?.jsonObject
                                    ?.get("thumbnails")?.jsonArray?.lastOrNull()?.jsonObject
                                    ?.get("url")?.jsonPrimitive?.content
                            }
                        }
                    }
                    el.values.forEach(::walk)
                }
                is JsonArray -> el.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        val n = name?.takeIf { it.isNotBlank() } ?: return null
        return YtmArtist(browseId, n, thumb, YtmDiscovery.collections(root, playlists = false))
    }

    // ---- прямой поток ----

    /**
     * Прямой аудио-URL трека YouTube Music: перебор клиентских контекстов
     * (ANDROID_MUSIC → WEB_REMIX → TVHTML5 → ANDROID), лучший по битрейту
     * аудио-формат. Ссылки googlevideo живут ~6 часов — кэшировать надолго
     * нельзя. При полном отказе причины по каждому клиенту пишутся в
     * [lastError] — их видно пользователю в ошибке воспроизведения.
     */
    @kotlin.concurrent.Volatile private var antiBotVideoId: String? = null
    @kotlin.concurrent.Volatile private var antiBotUntilMs: Long = 0L
    @kotlin.concurrent.Volatile private var antiBotError: String? = null
    private const val ANTI_BOT_NEGATIVE_TTL_MS = 90_000L

    internal fun isAntiBotFailure(reasons: List<String>): Boolean = reasons.isNotEmpty() && reasons.all {
        val reason = it.lowercase()
        "login_required" in reason || "не бот" in reason || "выполните вход" in reason ||
            "not a bot" in reason || "sign in" in reason
    }

    internal fun formParameters(encoded: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        encoded.split('&').forEach { part ->
            if (part.isEmpty()) return@forEach
            val rawKey = part.substringBefore('=')
            val rawValue = part.substringAfter('=', "")
            val key = runCatching { rawKey.decodeURLQueryComponent(plusIsSpace = true) }.getOrNull()
                ?: return@forEach
            val value = runCatching { rawValue.decodeURLQueryComponent(plusIsSpace = true) }.getOrNull()
                ?: return@forEach
            result.putIfAbsent(key, value)
        }
        return result
    }

    internal fun queryParameter(url: String, name: String): String? {
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return null
        val fragmentStart = url.indexOf('#', startIndex = queryStart).let { if (it < 0) url.length else it }
        return formParameters(url.substring(queryStart + 1, fragmentStart))[name]
    }

    /** Меняет только значение named-параметра, не пересобирая подписанный URL целиком. */
    internal fun replaceQueryParameter(url: String, name: String, value: String): String {
        val queryStart = url.indexOf('?')
        if (queryStart < 0) return url
        val fragmentStart = url.indexOf('#', startIndex = queryStart).let { if (it < 0) url.length else it }
        val query = url.substring(queryStart + 1, fragmentStart)
        var replaced = false
        val parts = query.split('&').map { part ->
            val rawKey = part.substringBefore('=')
            val key = runCatching { rawKey.decodeURLQueryComponent(plusIsSpace = true) }.getOrDefault("")
            if (key == name) {
                replaced = true
                "$rawKey=${value.encodeURLParameter()}"
            } else {
                part
            }
        }
        if (!replaced) return url
        return url.substring(0, queryStart + 1) + parts.joinToString("&") + url.substring(fragmentStart)
    }

    private fun setQueryParameter(url: String, name: String, value: String): String {
        if (queryParameter(url, name) != null) return replaceQueryParameter(url, name, value)
        val separator = when {
            '?' !in url -> "?"
            url.endsWith('?') || url.endsWith('&') -> ""
            else -> "&"
        }
        return url + separator + name.encodeURLParameter() +
            "=" + value.encodeURLParameter()
    }

    internal fun signatureCipherUrl(cipher: String, decodedSignature: String): String? {
        val parameters = formParameters(cipher)
        val url = parameters["url"]?.takeIf { it.startsWith("https://") } ?: return null
        if (parameters["sig"].isNullOrBlank() && parameters["s"].isNullOrBlank()) return null
        val signatureParameter = parameters["sp"]?.takeIf { it.isNotBlank() } ?: "signature"
        return setQueryParameter(url, signatureParameter, decodedSignature)
    }

    private data class PlayerMetadata(
        val playerId: String,
        val signatureTimestamp: Int,
        val expiresAt: Long,
    )

    @kotlin.concurrent.Volatile private var cachedPlayerMetadata: PlayerMetadata? = null
    @kotlin.concurrent.Volatile private var playerMetadataRetryAfter = 0L
    private val playerMetadataMutex = Mutex()
    private val decodeCache = PortableConcurrentMap<String, String>()
    private const val PLAYER_METADATA_TTL_MS = 6L * 60 * 60 * 1000
    private const val PLAYER_METADATA_RETRY_MS = 60_000L
    private const val LATEST_PLAYER_URL = "https://api.pipepipe.dev/decoder/latest-player"
    private const val DECODE_URL = "https://api.pipepipe.dev/decoder/decode"

    @kotlin.concurrent.Volatile
    private var lastDecoderError: String? = null

    /** Публичный decoder — только необязательное дополнение, не условие поиска или player-запроса. */
    private suspend fun playerMetadata(): PlayerMetadata? {
        val now = currentTimeMillis()
        cachedPlayerMetadata?.takeIf { it.expiresAt > now }?.let { return it }
        if (playerMetadataRetryAfter > now) return null
        return playerMetadataMutex.withLock {
            val lockedNow = currentTimeMillis()
            cachedPlayerMetadata?.takeIf { it.expiresAt > lockedNow }?.let { return@withLock it }
            if (playerMetadataRetryAfter > lockedNow) return@withLock null
            try {
                val response = client.get(LATEST_PLAYER_URL) {
                    header("User-Agent", BROWSER_UA)
                    header("Accept", "application/json")
                    timeout {
                        requestTimeoutMillis = 2_000
                        connectTimeoutMillis = 1_500
                        socketTimeoutMillis = 2_000
                    }
                }
                if (response.status.value !in 200..299) throw IllegalStateException("HTTP ${response.status.value}")
                val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
                val playerId = root["player"]?.jsonPrimitive?.content
                    ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{4,64}")) }
                    ?: throw IllegalStateException("нет актуального player ID")
                val signatureTimestamp = root["signatureTimestamp"]?.jsonPrimitive?.intOrNull
                    ?: throw IllegalStateException("нет signatureTimestamp")
                PlayerMetadata(playerId, signatureTimestamp, lockedNow + PLAYER_METADATA_TTL_MS).also {
                    cachedPlayerMetadata = it
                    playerMetadataRetryAfter = 0L
                    lastDecoderError = null
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                playerMetadataRetryAfter = lockedNow + PLAYER_METADATA_RETRY_MS
                lastDecoderError = "metadata: ${e::class.simpleName}: ${e.message}".take(180)
                CoreLogger.d("YtmCatalog", "player metadata недоступна, используем прежнюю цепочку: ${e.message}")
                null
            }
        }
    }

    private data class DecodedParameters(
        val signatures: Map<String, String> = emptyMap(),
        val throttling: Map<String, String> = emptyMap(),
        val error: String? = null,
    )

    private suspend fun decodeParameters(
        metadata: PlayerMetadata,
        signatures: List<String>,
        throttling: List<String>,
    ): DecodedParameters {
        val sigResults = signatures.distinct().mapNotNull { value ->
            decodeCache["${metadata.playerId}:sig:$value"]?.let { value to it }
        }.toMap().toMutableMap()
        val nResults = throttling.distinct().mapNotNull { value ->
            decodeCache["${metadata.playerId}:n:$value"]?.let { value to it }
        }.toMap().toMutableMap()
        val missingSigs = signatures.distinct().filter { it !in sigResults }
        val missingNs = throttling.distinct().filter { it !in nResults }
        if (missingSigs.isEmpty() && missingNs.isEmpty()) return DecodedParameters(sigResults, nResults)
        var decodeError: String? = null
        try {
            val url = buildString {
                append(DECODE_URL).append("?player=").append(metadata.playerId.encodeURLQueryComponent())
                if (missingNs.isNotEmpty()) {
                    append("&n=").append(missingNs.joinToString(",") { it.encodeURLQueryComponent() })
                }
                if (missingSigs.isNotEmpty()) {
                    append("&sig=").append(missingSigs.joinToString(",") { it.encodeURLQueryComponent() })
                }
            }
            val response = client.get(url) {
                header("User-Agent", BROWSER_UA)
                header("Accept", "application/json")
                timeout {
                    requestTimeoutMillis = 4_000
                    connectTimeoutMillis = 2_500
                    socketTimeoutMillis = 4_000
                }
            }
            if (response.status.value !in 200..299) throw IllegalStateException("HTTP ${response.status.value}")
            val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
            if (root["type"]?.jsonPrimitive?.content != "result") throw IllegalStateException("decoder отклонил запрос")
            val responses = root["responses"]?.jsonArray ?: throw IllegalStateException("пустой decoder response")
            var responseIndex = 0
            fun readValues(target: MutableMap<String, String>, values: List<String>, type: String) {
                if (values.isEmpty()) return
                val item = responses.getOrNull(responseIndex++)?.jsonObject
                    ?: throw IllegalStateException("нет decoder response для $type")
                if (item["type"]?.jsonPrimitive?.content != "result") {
                    throw IllegalStateException("decoder не обработал $type")
                }
                val data = item["data"]?.jsonObject ?: throw IllegalStateException("нет данных $type")
                values.forEach { value ->
                    val decoded = data[value]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                        ?: throw IllegalStateException("пустое значение $type")
                    target[value] = decoded
                    decodeCache["${metadata.playerId}:$type:$value"] = decoded
                }
            }
            readValues(nResults, missingNs, "n")
            readValues(sigResults, missingSigs, "sig")
            lastDecoderError = null
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            decodeError = (e.message ?: e::class.simpleName ?: "неизвестная ошибка")
                .replace(Regex("\\s+"), " ").take(160)
            lastDecoderError = "decode: $decodeError"
            CoreLogger.d("YtmCatalog", "decoder n/sig недоступен: ${e.message}")
        }
        return DecodedParameters(sigResults, nResults, decodeError)
    }

    private data class PlayerAttempt(
        val clientName: String,
        val stream: YtmStream?,
        val reason: String,
    )

    private const val PLAYER_ATTEMPT_TIMEOUT_MS = 8_000L

    internal fun playerFormats(root: JsonObject): List<JsonElement> {
        val streaming = root["streamingData"]?.jsonObject ?: return emptyList()
        return streaming["formats"]?.jsonArray.orEmpty() +
            streaming["adaptiveFormats"]?.jsonArray.orEmpty()
    }

    // A muxed video's bitrate includes the picture and cannot be compared to audio.
    internal fun preferredAudio(streams: List<YtmStream>, mp4Only: Boolean): List<YtmStream> =
        streams.filter { it.mimeType.startsWith("audio/", ignoreCase = true) }
            .filter { !mp4Only || it.mimeType.contains("mp4", true) || it.mimeType.contains("aac", true) }
            .sortedWith(compareByDescending<YtmStream> { it.bitrate }
                .thenByDescending { it.mimeType.contains("opus", ignoreCase = true) })

    internal fun formatHasAudio(mimeType: String): Boolean {
        val mime = mimeType.lowercase()
        // Progressive itag 18 — video/mp4, но содержит дорожку AAC. Отбрасываем
        // video-only adaptive MP4, где в codecs нет mp4a.
        return mime.startsWith("audio/") || (mime.startsWith("video/mp4") && "mp4a" in mime)
    }

    internal fun playerNoStreamsReason(status: String?, reason: String?, sabrOnly: Boolean): String = when {
        sabrOnly -> "есть только SABR без прямых CDN URL"
        reason != null -> reason
        status != null -> status
        else -> "нет streamingData"
    }

    suspend fun getStream(videoId: String): YtmStream? =
        playerStreams(videoId, compareAll = false).firstOrNull()

    internal suspend fun downloadStreams(videoId: String): List<YtmMatcher.AudioStream> =
        playerStreams(videoId, compareAll = true).map {
            YtmMatcher.AudioStream(it.url, it.mimeType, it.bitrate, it.contentLength, it.userAgent, it.loudnessDb, it.durationMs)
        }

    private suspend fun playerStreams(videoId: String, compareAll: Boolean): List<YtmStream> {
        if (videoId.isBlank()) return emptyList()
        if (antiBotVideoId == videoId && antiBotUntilMs > currentTimeMillis()) {
            lastError = antiBotError
            return emptyList()
        }
        lastError = null
        lastDecoderError = null
        val reasons = mutableListOf<String>()
        val streams = mutableListOf<YtmStream>()
        // Playback takes the first verified response. Downloads also check later music clients.
        val (deferred, preferred) = PLAYER_CLIENTS.partition { youtubeStreamHealth.delayed(videoId, it.ua) }
        val clients = preferred + deferred
        // Common direct streams need no metadata service. Keep it off the initial playback path.
        var metadata: PlayerMetadata? = null
        for ((index, batch) in clients.chunked(3).withIndex()) {
            if (index == (if (compareAll) 0 else 1)) {
                metadata = withTimeoutOrNull(if (compareAll) 2_200L else 1_000L) { playerMetadata() }
            }
            coroutineScope {
                val pending = batch.map { ctx ->
                    async {
                        try {
                            withTimeoutOrNull(if (compareAll) 4_500L else PLAYER_ATTEMPT_TIMEOUT_MS) {
                                requestPlayerStream(videoId, ctx, metadata)
                            } ?: PlayerAttempt(ctx.name, null, "${ctx.name}: таймаут попытки")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            PlayerAttempt(ctx.name, null, "${ctx.name}: нет ответа")
                        }
                    }
                }.toMutableList()
                while (pending.isNotEmpty()) {
                    val (job, attempt) = select<Pair<Deferred<PlayerAttempt>, PlayerAttempt>> {
                        for (job in pending) job.onAwait { result -> job to result }
                    }
                    pending.remove(job)
                    val stream = attempt.stream
                    if (stream == null) {
                        reasons.add(attempt.reason)
                        continue
                    }
                    streams.add(stream)
                    CoreLogger.i("YtmCatalog", "player: ${stream.mimeType} ${stream.bitrate}bps (${attempt.clientName})")
                    if (!compareAll) {
                        pending.forEach { it.cancel() }
                        break
                    }
                }
            }
            if (!compareAll && streams.isNotEmpty()) break
        }
        if (streams.isNotEmpty()) {
            lastError = null
            antiBotVideoId = null
            antiBotUntilMs = 0L
            antiBotError = null
        } else {
            lastError = "YouTube Music не дал рабочий поток: ${reasons.joinToString("; ")}"
            if (isAntiBotFailure(reasons)) {
                antiBotVideoId = videoId
                antiBotUntilMs = currentTimeMillis() + ANTI_BOT_NEGATIVE_TTL_MS
                antiBotError = lastError
            }
        }
        return streams
    }

    private suspend fun requestPlayerStream(
        videoId: String,
        ctx: ClientCtx,
        metadata: PlayerMetadata?,
    ): PlayerAttempt {
        val body = buildJsonObject {
            put("context", buildJsonObject {
                put("client", clientBody(ctx))
                ctx.thirdPartyEmbedUrl?.let { embed ->
                    put("thirdParty", buildJsonObject { put("embedUrl", embed) })
                }
            })
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            metadata?.let { player ->
                put("playbackContext", buildJsonObject {
                    put("contentPlaybackContext", buildJsonObject {
                        put("signatureTimestamp", player.signatureTimestamp)
                    })
                })
            }
        }.toString()
        val host = if (ctx == ANDROID_MUSIC || ctx == WEB_REMIX) INNERTUBE_HOST else PLAYER_HOST
        val resp = post("$host/player?key=$INNERTUBE_KEY&prettyPrint=false", body, ctx)
            ?: return PlayerAttempt(ctx.name, null, "${ctx.name}: ${lastError ?: "нет ответа"}")
        val obj = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull()
            ?: return PlayerAttempt(ctx.name, null, "${ctx.name}: не-JSON ответ")
        val status = obj["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.content
        val reason = obj["playabilityStatus"]?.jsonObject?.get("reason")?.jsonPrimitive?.content
        val streaming = obj["streamingData"]?.jsonObject
        // Часть клиентов отдаёт аудио в обычном formats, а не adaptiveFormats.
        val formats = playerFormats(obj).takeIf { it.isNotEmpty() }
        if (formats.isNullOrEmpty()) {
            val sabrOnly = !streaming?.get("serverAbrStreamingUrl")?.jsonPrimitive?.content.isNullOrBlank()
            val noStreamsReason = playerNoStreamsReason(status, reason, sabrOnly)
            CoreLogger.d("YtmCatalog", "player($videoId, ${ctx.name}): нет потоков (status=$status, reason=$noStreamsReason)")
            return PlayerAttempt(ctx.name, null, "${ctx.name}: $noStreamsReason")
        }

        data class PendingStream(val stream: YtmStream, val cipher: String?)
        val pending = formats.mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            val mime = o["mimeType"]?.jsonPrimitive?.content ?: return@mapNotNull null
            if (!formatHasAudio(mime)) return@mapNotNull null
            val directUrl = o["url"]?.jsonPrimitive?.content
            val cipher = o["signatureCipher"]?.jsonPrimitive?.content
                ?: o["cipher"]?.jsonPrimitive?.content
            if (directUrl == null && cipher == null) return@mapNotNull null
            PendingStream(
                YtmStream(
                    url = directUrl.orEmpty(),
                    mimeType = mime,
                    bitrate = o["averageBitrate"]?.jsonPrimitive?.intOrNull
                        ?: o["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                    contentLength = o["contentLength"]?.jsonPrimitive?.longOrNull,
                    userAgent = ctx.ua,
                    loudnessDb = youtubeLoudnessDb(obj, o),
                    durationMs = o["approxDurationMs"]?.jsonPrimitive?.content?.toLongOrNull()?.takeIf { it > 0 },
                ),
                cipher,
            )
        }
        val signatures = pending.mapNotNull { item ->
            val parameters = item.cipher?.let(::formParameters).orEmpty()
            parameters["sig"] ?: parameters["s"]
        }
        val throttling = pending.mapNotNull { item ->
            val url = item.stream.url.ifBlank {
                item.cipher?.let(::formParameters)?.get("url").orEmpty()
            }
            queryParameter(url, "n")
        }
        val decoded = if (metadata != null && (signatures.isNotEmpty() || throttling.isNotEmpty())) {
            decodeParameters(metadata, signatures, throttling)
        } else {
            DecodedParameters()
        }

        var encrypted = 0
        val audioStreams = pending.mapNotNull { item ->
            val url = if (item.stream.url.isNotBlank()) {
                item.stream.url
            } else {
                val parameters = item.cipher?.let(::formParameters).orEmpty()
                val obfuscated = parameters["sig"] ?: parameters["s"]
                val signature = obfuscated?.let(decoded.signatures::get)
                if (signature == null) {
                    encrypted++
                    null
                } else {
                    signatureCipherUrl(item.cipher.orEmpty(), signature)
                }
            } ?: return@mapNotNull null
            val n = queryParameter(url, "n")
            val decodedN = n?.let(decoded.throttling::get)
            val finalUrl = if (n != null && decodedN != null && decodedN != n) {
                replaceQueryParameter(url, "n", decodedN)
            } else {
                // Если необязательный decoder недоступен, не ломаем прежнее
                // поведение: исходный URL всё равно проверяется Range-запросом.
                url
            }
            item.stream.copy(url = finalUrl)
        }
        if (audioStreams.isEmpty()) {
            return PlayerAttempt(
                ctx.name,
                null,
                if (encrypted > 0) {
                    val decoderReason = decoded.error ?: lastDecoderError
                    "${ctx.name}: ссылки зашифрованы" +
                        if (decoderReason.isNullOrBlank()) "" else "; decoder: $decoderReason"
                } else "${ctx.name}: нет аудио-форматов",
            )
        }
        val candidates = preferredAudio(audioStreams, platformRequiresMp4Audio)
        if (candidates.isEmpty()) {
            return PlayerAttempt(ctx.name, null, "${ctx.name}: нет совместимой отдельной аудиодорожки")
        }
        val probeErrors = ArrayList<String>()
        for (candidate in candidates.take(4)) {
            val (verified, probeError) = verifyStream(candidate)
            if (verified != null) {
                return PlayerAttempt(ctx.name, verified, "")
            }
            probeErrors.add(probeError ?: "поток не читается")
        }
        return PlayerAttempt(
            ctx.name,
            null,
            "${ctx.name}: ${probeErrors.distinct().take(2).joinToString("; ")}",
        )
    }

    internal suspend fun verifyExternalAudio(candidate: YtmMatcher.AudioStream): YtmMatcher.AudioStream? {
        val stream = YtmStream(candidate.url, candidate.mimeType, candidate.bitrate,
            candidate.contentLength, candidate.userAgent, candidate.loudnessDb, candidate.durationMs)
        val ready = verifyStream(stream).first ?: return null
        return candidate.copy(contentLength = ready.contentLength)
    }

    // A few CDN profiles return a valid beginning, then deny reads beyond 1 MiB.
    // Probe concurrently when the player already supplied the size. Never buffer the whole body.
    private suspend fun verifyStream(stream: YtmStream): Pair<YtmStream?, String?> = coroutineScope {
        if (youtubeStreamHealth.rejected(stream.url)) return@coroutineScope null to "Недоступная ссылка"
        val offset = lateProbeOffset(stream.contentLength)
        val later = offset?.let { async { probeStream(stream, it) } }
        val first = probeStream(stream)
        val verified = first.first
        if (verified == null) {
            later?.cancel()
            return@coroutineScope first
        }
        val start = lateProbeOffset(verified.contentLength) ?: return@coroutineScope first
        val check = if (later != null && verified.contentLength == stream.contentLength) {
            later.await()
        } else {
            later?.cancel()
            probeStream(verified, start)
        }
        if (check.first == null) null to check.second else first
    }

    /** Range 0–1023 + чтение первых байтов; ответ 200 тоже допустим, но
     *  соединение закрывается после маленького чтения, без загрузки файла. */
    private suspend fun probeStream(stream: YtmStream, offset: Long = 0): Pair<YtmStream?, String?> = try {
        client.prepareGet(stream.url) {
            stream.userAgent?.let { header("User-Agent", it) }
            header("Accept", "*/*")
            header("Accept-Encoding", "identity")
            header("Range", "bytes=$offset-${probeEnd(offset, stream.contentLength)}")
            if ("googlevideo.com" in stream.url) header("Referer", "https://www.youtube.com/")
            timeout {
                requestTimeoutMillis = 8_000
                connectTimeoutMillis = 5_000
                socketTimeoutMillis = 8_000
            }
        }.execute { resp ->
            if (resp.status.value !in 200..299) {
                return@execute null to "HTTP ${resp.status.value}"
            }
            val rangeTotal = resp.headers["Content-Range"]
                ?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
            val fullLength = if (resp.status.value == 200) resp.headers["Content-Length"]?.toLongOrNull() else null
            val buffer = ByteArray(64)
            val read = resp.bodyAsChannel().readAvailable(buffer, 0, buffer.size)
            val totalLength = rangeTotal ?: fullLength ?: stream.contentLength
            if (totalLength == null || totalLength <= 0L) {
                return@execute null to "Неизвестен размер аудиодорожки"
            }
            if (offset > 0) {
                val range = resp.headers["Content-Range"]
                if (!validLateProbe(resp.status.value, range, offset, stream.contentLength, read)) {
                    return@execute null to "Недоступна перемотка после 1 МиБ"
                }
                return@execute stream to null
            }
            audioProbeError(buffer, read, totalLength)?.let { error ->
                return@execute null to error
            }
            val verified = stream.copy(contentLength = totalLength)
            verified to null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null to "${e::class.simpleName}: ${e.message}"
    }
}

/** Чистый Kotlin SHA-1 (commonMain: java.security там недоступен). */
internal object Sha1 {
    fun hex(data: ByteArray): String {
        var h0 = 0x67452301
        var h1 = 0xEFCDAB89.toInt()
        var h2 = 0x98BADCFE.toInt()
        var h3 = 0x10325476
        var h4 = 0xC3D2E1F0.toInt()

        val bitLen = data.size.toLong() * 8L
        val padded = ArrayList<Byte>(data.size + 72)
        data.forEach { padded.add(it) }
        padded.add(0x80.toByte())
        while (padded.size % 64 != 56) padded.add(0)
        for (i in 7 downTo 0) padded.add(((bitLen ushr (i * 8)) and 0xFF).toByte())

        val w = IntArray(80)
        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until 16) {
                w[i] = ((padded[offset + i * 4].toInt() and 0xFF) shl 24) or
                    ((padded[offset + i * 4 + 1].toInt() and 0xFF) shl 16) or
                    ((padded[offset + i * 4 + 2].toInt() and 0xFF) shl 8) or
                    (padded[offset + i * 4 + 3].toInt() and 0xFF)
            }
            for (i in 16 until 80) {
                w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
            }
            var a = h0; var b = h1; var c = h2; var d = h3; var e = h4
            for (i in 0 until 80) {
                val f: Int
                val k: Int
                when (i) {
                    in 0..19 -> { f = (b and c) or (b.inv() and d); k = 0x5A827999 }
                    in 20..39 -> { f = b xor c xor d; k = 0x6ED9EBA1 }
                    in 40..59 -> { f = (b and c) or (b and d) or (c and d); k = 0x8F1BBCDC.toInt() }
                    else -> { f = b xor c xor d; k = 0xCA62C1D6.toInt() }
                }
                val tmp = a.rotateLeft(5) + f + e + k + w[i]
                e = d; d = c; c = b.rotateLeft(30); b = a; a = tmp
            }
            h0 += a; h1 += b; h2 += c; h3 += d; h4 += e
            offset += 64
        }
        return listOf(h0, h1, h2, h3, h4).joinToString("") {
            it.toUInt().toString(16).padStart(8, '0')
        }
    }
}
