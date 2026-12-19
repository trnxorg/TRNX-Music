package io.github.audiz.external.youtube

import io.github.audiz.core.CoreLogger
import io.github.audiz.external.extractYouTubeArtistId
import io.github.audiz.external.extractYouTubeBrowseId
import io.github.audiz.external.makeYouTubeArtistId
import io.github.audiz.external.makeYouTubeBrowseId
import io.github.audiz.external.makeYouTubeTrackId
import io.github.audiz.models.ArtistInfo
import io.github.audiz.models.DownloadedTrackAudio
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.SearchResults
import io.github.audiz.models.TrackArtistInfo
import io.github.audiz.models.TrackInfo
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.models.TypedResult
import io.github.audiz.models.YouTubeArtistReleasesResult
import io.github.audiz.network.ProxySettings
import io.github.youtubeextractor.api.AudioCodec
import io.github.youtubeextractor.api.AudioStream
import io.github.youtubeextractor.api.PoToken
import io.github.youtubeextractor.api.PoTokenProvider
import io.github.youtubeextractor.api.StreamProtocol
import io.github.youtubeextractor.api.YouTubeExtractor
import io.github.youtubeextractor.api.YouTubeExtractorConfig
import io.github.youtubeextractor.api.YouTubeLogger
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import kotlin.math.abs

class YouTubeMusicClient(
    private val getHttpClient: () -> HttpClient,
    private val getProxySettings: () -> ProxySettings = { ProxySettings() },
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val poTokenClient = PoTokenClient()

    private val extractor: YouTubeExtractor by lazy {
        YouTubeExtractor.create(
            YouTubeExtractorConfig(
                language = "ru",
                country = "US",
                httpClientProvider = getHttpClient,
                visitorDataProvider = { cachedVisitorData },
                cookieProvider = { getProxySettings().youtubeCookies.takeIf { it.isNotBlank() } },
                poTokenProvider = PoTokenProvider { request ->
                    val providerUrl = getProxySettings().poTokenProviderUrl
                    if (providerUrl.isBlank()) return@PoTokenProvider null
                    val res = poTokenClient.getPoToken(
                        providerBaseUrl = providerUrl,
                        contentBinding = request.visitorData ?: cachedVisitorData,
                    ) ?: return@PoTokenProvider null
                    PoToken(value = res.poToken, contentBinding = res.contentBinding)
                },
                logger = YouTubeLogger { level, tag, message ->
                    when (level) {
                        YouTubeLogger.Level.DEBUG -> Unit
                        YouTubeLogger.Level.INFO -> CoreLogger.i(tag, message)
                        YouTubeLogger.Level.WARN -> CoreLogger.w(tag, message)
                        YouTubeLogger.Level.ERROR -> CoreLogger.e(tag, message)
                    }
                },
            )
        )
    }

    private data class CachedHlsAudio(
        val bytes: ByteArray,
        val codec: String,
        val bitrate: Int,
        val loudnessDb: Double? = null,
        val durationMs: Long? = null,
    )

    private data class UrlLookupSnapshot(
        val userAgents: Map<String, String> = emptyMap(),
        val urlToVideoId: Map<String, String> = emptyMap(),
        val activeUrlByVideoId: Map<String, String> = emptyMap(),
    )

    internal enum class RadioClientKind(val label: String) {
        WEB("WEB"),
        WEB_REMIX("WEB_REMIX"),
        IOS("IOS"),
    }

    @kotlin.concurrent.Volatile
    private var cachedVisitorData: String? = null
    @kotlin.concurrent.Volatile
    private var preferredRadioClient: RadioClientKind = RadioClientKind.WEB
    private val stateMutex = Mutex()
    private val refreshMutex = Mutex()
    private val urlUserAgents = LinkedHashMap<String, String>()
    private val urlToVideoId = LinkedHashMap<String, String>()
    private val urlToClientName = LinkedHashMap<String, String>()
    private val activeUrlByVideoId = HashMap<String, String>()
    private val failedClientsByVideoId = HashMap<String, MutableSet<String>>()
    private val hlsAudioCache = LinkedHashMap<String, CachedHlsAudio>()
    @kotlin.concurrent.Volatile
    private var urlLookup = UrlLookupSnapshot()
    @kotlin.concurrent.Volatile
    private var pendingResetGeneration: Long = 0L
    private var appliedResetGeneration: Long = 0L

    fun onProxyChanged() {
        pendingResetGeneration++
        cachedVisitorData = null
        preferredRadioClient = RadioClientKind.WEB
        urlLookup = UrlLookupSnapshot()
    }

    private suspend fun applyPendingResetIfNeeded() {
        val target = pendingResetGeneration
        var shouldResetExtractor = false
        stateMutex.withLock {
            if (appliedResetGeneration != target) {
                urlUserAgents.clear()
                urlToVideoId.clear()
                urlToClientName.clear()
                activeUrlByVideoId.clear()
                failedClientsByVideoId.clear()
                hlsAudioCache.clear()
                cachedVisitorData = null
                urlLookup = UrlLookupSnapshot()
                appliedResetGeneration = target
                shouldResetExtractor = true
            }
        }
        if (shouldResetExtractor) {
            extractor.resetClientPenalties()
        }
    }

    private fun publishUrlLookupLocked() {
        urlLookup = UrlLookupSnapshot(
            userAgents = urlUserAgents.toMap(),
            urlToVideoId = urlToVideoId.toMap(),
            activeUrlByVideoId = activeUrlByVideoId.toMap(),
        )
    }

    fun userAgentForUrl(url: String): String = urlLookup.userAgents[url] ?: DEFAULT_STREAM_USER_AGENT

    fun readHlsRange(hlsUrl: String, startByte: Long, endByte: Long): ByteArray {
        val videoId = hlsUrl.removePrefix(HLS_URL_PREFIX)
        val data = hlsAudioCache[videoId]?.bytes ?: return ByteArray(0)
        val from = startByte.toInt().coerceIn(0, data.size)
        val to = (endByte + 1L).toInt().coerceIn(from, data.size)
        return if (from < to) data.copyOfRange(from, to) else ByteArray(0)
    }

    fun resolveCurrentUrl(originalUrl: String): String {
        val snap = urlLookup
        val videoId = snap.urlToVideoId[originalUrl] ?: return originalUrl
        return snap.activeUrlByVideoId[videoId] ?: originalUrl
    }

    suspend fun refreshStreamUrl(
        failedUrl: String,
        failedOffset: Long = 0L,
        allowFullReset: Boolean = false,
        onFullReset: () -> Unit = {},
    ): String? {
        applyPendingResetIfNeeded()
        val videoId = stateMutex.withLock { urlToVideoId[failedUrl] } ?: return null
        // Отдельный refreshMutex исключает deadlock с registerStream(), который берет stateMutex.
        return refreshMutex.withLock {
            val (latest, failedClient, excludedClients) = stateMutex.withLock {
                val currentLatest = activeUrlByVideoId[videoId]
                val client = urlToClientName[failedUrl]
                val failedSet = failedClientsByVideoId.getOrPut(videoId) { LinkedHashSet() }
                if (client != null) {
                    failedSet.add(client)
                }
                Triple(currentLatest, client, failedSet.toSet())
            }
            if (failedClient != null) {
                extractor.reportClientFailure(failedClient)
            }
            if (latest != null && latest != failedUrl) {
                return@withLock latest
            }
            var meta = try {
                getTrackStreamMeta(
                    videoId = videoId,
                    excludeProfiles = excludedClients,
                    minProbeOffset = failedOffset,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (meta == null) {
                // Все неисключённые профили исчерпаны: очищаем историю отказов видео, чтобы трек не залипал навсегда.
                stateMutex.withLock {
                    failedClientsByVideoId.remove(videoId)
                    activeUrlByVideoId.remove(videoId)
                    publishUrlLookupLocked()
                }
                if (allowFullReset && excludedClients.isNotEmpty()) {
                    onFullReset()
                    meta = try {
                        getTrackStreamMeta(
                            videoId = videoId,
                            excludeProfiles = emptySet(),
                            minProbeOffset = failedOffset,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }
            val resolved = meta ?: return@withLock null
            if (resolved.directUrl.startsWith(HLS_URL_PREFIX)) {
                stateMutex.withLock {
                    activeUrlByVideoId[videoId] = resolved.directUrl
                    publishUrlLookupLocked()
                }
            }
            resolved.directUrl
        }
    }

    private suspend fun executeYouTubeMusicPost(
        url: String,
        payload: JsonObject,
        origin: String = "https://music.youtube.com",
        clientNumber: String = WEB_REMIX_CLIENT_NUMBER,
        clientVersion: String = WEB_REMIX_CLIENT_VERSION,
        userAgent: String = WEB_USER_AGENT,
        includeReferer: Boolean = true,
        includeVisitorData: Boolean = true,
    ): String {
        val visitorData = if (includeVisitorData) cachedVisitorData?.takeIf { it.isNotBlank() } else null
        val response = getHttpClient().post(url) {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Origin, origin)
            if (includeReferer) {
                header(HttpHeaders.Referrer, "$origin/")
            }
            header(HttpHeaders.UserAgent, userAgent)
            header("X-YouTube-Client-Name", clientNumber)
            header("X-YouTube-Client-Version", clientVersion)
            if (visitorData != null) {
                header("X-Goog-Visitor-Id", visitorData)
            }
            setBody(payload.toString())
        }
        val bodyText = response.bodyAsText()
        if (!response.status.isSuccess()) {
            val detail = extractHttpErrorDetail(bodyText)
            val suffix = if (detail != null) " ($detail)" else ""
            throw Exception("YouTube Music вернул HTTP ${response.status.value}$suffix")
        }
        return bodyText
    }

    private fun extractHttpErrorDetail(bodyText: String): String? {
        val trimmed = bodyText.trim()
        if (trimmed.isEmpty()) return null
        val jsonDetail = try {
            val errObj = json.parseToJsonElement(trimmed).jsonObject["error"]?.jsonObject
            if (errObj != null) {
                val status = errObj["status"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val message = errObj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                listOf(status, message).filter { it.isNotEmpty() }.joinToString(": ").take(140).ifBlank { null }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
        if (jsonDetail != null) return jsonDetail
        val htmlTitle = HTML_TITLE_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        if (htmlTitle != null) return htmlTitle.take(120)
        return trimmed
            .replace(HTML_TAG_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .take(120)
            .ifBlank { null }
    }

    private fun buildSearchPayload(query: String, params: String? = null): JsonObject = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", WEB_REMIX_CLIENT_VERSION)
                put("hl", "ru")
                put("gl", "US")
                cachedVisitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
            }
        }
        put("query", query)
        if (!params.isNullOrBlank()) {
            put("params", params)
        }
    }

    private fun buildBrowsePayload(browseId: String): JsonObject = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", WEB_REMIX_CLIENT_VERSION)
                put("hl", "ru")
                put("gl", "US")
                cachedVisitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
            }
        }
        put("browseId", browseId)
    }

    private fun buildNextPayload(videoId: String, includeVisitorData: Boolean = false): JsonObject = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", WEB_REMIX_CLIENT_VERSION)
                // Keep radio hl=en so YouTube Music doesn't backfill obscure seeds with regional CIS charts.
                put("hl", "en")
                put("gl", "US")
                if (includeVisitorData) {
                    cachedVisitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
                }
            }
        }
        put("videoId", videoId)
        put("playlistId", "RDAMVM$videoId")
        put("isAudioOnly", true)
    }

    private fun buildIosNextPayload(videoId: String, includeVisitorData: Boolean = false): JsonObject = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "IOS")
                put("clientVersion", IOS_CLIENT_VERSION)
                put("deviceMake", "Apple")
                put("deviceModel", "iPhone16,2")
                put("osName", "iPhone")
                put("osVersion", "18.3.2.22D82")
                put("hl", "en")
                put("gl", "US")
                if (includeVisitorData) {
                    cachedVisitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
                }
            }
        }
        put("videoId", videoId)
        put("playlistId", "RDAMVM$videoId")
    }

    private fun buildWebNextPayload(videoId: String, includeVisitorData: Boolean = false): JsonObject = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB")
                put("clientVersion", WEB_CLIENT_VERSION)
                put("hl", "en")
                put("gl", "US")
                if (includeVisitorData) {
                    cachedVisitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
                }
            }
        }
        put("videoId", videoId)
        put("playlistId", "RDAMVM$videoId")
    }

    internal fun currentRadioClientOrder(): List<RadioClientKind> {
        val preferred = preferredRadioClient
        val rest = DEFAULT_RADIO_CLIENT_ORDER.filter { it != preferred }
        return listOf(preferred) + rest
    }

    suspend fun getRadioTracks(videoId: String, limit: Int = 25): List<FullTrackInfo> {
        val cleanVideoId = videoId.removePrefix("yt:").substringBefore(":").trim()
        if (cleanVideoId.isEmpty()) return emptyList()
        applyPendingResetIfNeeded()

        val attemptOrder = currentRadioClientOrder()
        val initialPreferred = attemptOrder.first()
        val errors = mutableListOf<Pair<String, String>>()

        for (kind in attemptOrder) {
            when (val result = tryRadioEndpoint(kind, cleanVideoId, limit)) {
                is RadioAttemptResult.Success -> {
                    preferredRadioClient = kind
                    if (errors.isEmpty()) {
                        CoreLogger.d(
                            "YouTubeMusicClient",
                            "YouTube Radio (${kind.label}) OK для $cleanVideoId: ${result.tracks.size} треков (${result.bodyLength} байт)",
                        )
                    } else {
                        CoreLogger.i(
                            "YouTubeMusicClient",
                            "YouTube Radio fallback через ${kind.label} успешен для $cleanVideoId (${result.tracks.size} треков, ${result.bodyLength} байт; предыдущие: ${errors.joinToString("; ") { "${it.first}=${it.second}" }})",
                        )
                    }
                    if (kind != initialPreferred) {
                        CoreLogger.i(
                            "YouTubeMusicClient",
                            "Предпочтительный клиент YouTube Radio переключён: ${initialPreferred.label} -> ${kind.label}",
                        )
                    }
                    return result.tracks
                }
                is RadioAttemptResult.Failure -> {
                    errors.add(kind.label to result.message)
                }
            }
        }

        if (errors.isNotEmpty()) {
            val summary = errors.joinToString("; ") { "${it.first}: ${it.second}" }
            throw Exception(summary)
        }
        return emptyList()
    }

    private sealed interface RadioAttemptResult {
        data class Success(val tracks: List<FullTrackInfo>, val bodyLength: Int) : RadioAttemptResult
        data class Failure(val message: String) : RadioAttemptResult
    }

    private suspend fun tryRadioEndpoint(
        kind: RadioClientKind,
        cleanVideoId: String,
        limit: Int,
    ): RadioAttemptResult {
        val (url, payload, origin, clientNumber, clientVersion, userAgent, includeReferer) = when (kind) {
            RadioClientKind.WEB -> RadioEndpointRequest(
                url = YOUTUBE_NEXT_URL,
                payload = buildWebNextPayload(cleanVideoId, includeVisitorData = false),
                origin = "https://www.youtube.com",
                clientNumber = WEB_CLIENT_NUMBER,
                clientVersion = WEB_CLIENT_VERSION,
                userAgent = WEB_USER_AGENT,
                includeReferer = true,
            )
            RadioClientKind.WEB_REMIX -> RadioEndpointRequest(
                url = NEXT_URL,
                payload = buildNextPayload(cleanVideoId, includeVisitorData = false),
                origin = "https://music.youtube.com",
                clientNumber = WEB_REMIX_CLIENT_NUMBER,
                clientVersion = WEB_REMIX_CLIENT_VERSION,
                userAgent = WEB_USER_AGENT,
                includeReferer = true,
            )
            RadioClientKind.IOS -> RadioEndpointRequest(
                url = YOUTUBE_NEXT_URL,
                payload = buildIosNextPayload(cleanVideoId, includeVisitorData = false),
                origin = "https://www.youtube.com",
                clientNumber = IOS_CLIENT_NUMBER,
                clientVersion = IOS_CLIENT_VERSION,
                userAgent = IOS_USER_AGENT,
                includeReferer = false,
            )
        }

        return try {
            val bodyText = executeYouTubeMusicPost(
                url = url,
                payload = payload,
                origin = origin,
                clientNumber = clientNumber,
                clientVersion = clientVersion,
                userAgent = userAgent,
                includeReferer = includeReferer,
                includeVisitorData = false,
            )
            val tracks = parseRadioResponse(bodyText, seedVideoId = cleanVideoId, limit = limit)
            if (tracks.isNotEmpty()) {
                RadioAttemptResult.Success(tracks = tracks, bodyLength = bodyText.length)
            } else {
                // Пустой HTTP 200 на /next часто означает смену/флаг сессии — сбрасываем visitorData.
                cachedVisitorData = null
                val keysPreview = runCatching {
                    json.parseToJsonElement(bodyText).jsonObject.keys.take(5).joinToString(",")
                }.getOrDefault("non-json")
                val msg = "HTTP 200 (0 треков, ${bodyText.length} байт, keys=[$keysPreview])"
                CoreLogger.w(
                    "YouTubeMusicClient",
                    "YouTube Radio (${kind.label}) вернул пустой ответ для $cleanVideoId: $msg",
                )
                RadioAttemptResult.Failure(msg)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message?.trim().orEmpty().ifBlank { e::class.simpleName ?: "ошибка запроса" }
            if ("403" in msg || "sorry" in msg.lowercase()) {
                cachedVisitorData = null
            }
            RadioAttemptResult.Failure(msg)
        }
    }

    private data class RadioEndpointRequest(
        val url: String,
        val payload: JsonObject,
        val origin: String,
        val clientNumber: String,
        val clientVersion: String,
        val userAgent: String,
        val includeReferer: Boolean,
    )

    private fun captureVisitorData(root: JsonObject) {
        root["responseContext"]?.jsonObject
            ?.get("visitorData")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?.let { cachedVisitorData = it }
    }

    fun parseRadioResponse(
        bodyText: String,
        seedVideoId: String = "",
        limit: Int = 25,
    ): List<FullTrackInfo> {
        val root = json.parseToJsonElement(bodyText).jsonObject
        captureVisitorData(root)
        val collected = mutableListOf<FullTrackInfo>()
        val seenIds = HashSet<String>()
        if (seedVideoId.isNotBlank()) seenIds.add(seedVideoId)

        fun collectFromElement(element: JsonElement) {
            if (collected.size >= limit) return
            when (element) {
                is JsonObject -> {
                    element["playlistPanelVideoRenderer"]?.jsonObject?.let { renderer ->
                        parseRadioPanelTrack(renderer)?.let { track ->
                            val rawVid = track.id.removePrefix("yt:")
                            if (seenIds.add(rawVid)) {
                                collected.add(track)
                            }
                        }
                    }
                    for ((key, value) in element) {
                        if (key != "playlistPanelVideoRenderer") {
                            collectFromElement(value)
                        }
                    }
                }
                is JsonArray -> {
                    for (item in element) {
                        collectFromElement(item)
                        if (collected.size >= limit) break
                    }
                }
                else -> Unit
            }
        }

        collectFromElement(root)
        return collected.take(limit)
    }

    private fun parseRadioPanelTrack(renderer: JsonObject): FullTrackInfo? {
        val videoId = renderer["videoId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val titleObj = renderer["title"]?.jsonObject
        val title = (titleObj?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?: titleObj?.get("simpleText")?.jsonPrimitive?.contentOrNull)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        val bylineRuns = renderer["longBylineText"]?.jsonObject?.get("runs")?.jsonArray
            ?: renderer["shortBylineText"]?.jsonObject?.get("runs")?.jsonArray
        val meta = extractSubtitleMeta(bylineRuns)
        val lengthObj = renderer["lengthText"]?.jsonObject
        val lengthText = lengthObj?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?: lengthObj?.get("simpleText")?.jsonPrimitive?.contentOrNull
        val lengthDuration = lengthText?.let(::parseDurationMs) ?: 0L
        val durationMs = if (meta.durationMs > 0L) meta.durationMs else lengthDuration

        val thumbnails = renderer["thumbnail"]?.jsonObject?.get("thumbnails")?.jsonArray
            ?: renderer["thumbnail"]?.jsonObject
                ?.get("musicThumbnailRenderer")?.jsonObject
                ?.get("thumbnail")?.jsonObject
                ?.get("thumbnails")?.jsonArray
        val coverUri = thumbnails
            ?.mapNotNull { it.jsonObject["url"]?.jsonPrimitive?.contentOrNull }
            ?.lastOrNull()
            ?.let(::upscaleThumbnailUrl)

        return FullTrackInfo(
            id = makeYouTubeTrackId(videoId),
            title = title,
            available = true,
            durationMs = durationMs,
            artists = meta.artists.mapNotNull { artist ->
                val cleaned = artist.name.replace(TOPIC_SUFFIX_REGEX, "").trim()
                if (cleaned.isNotEmpty()) FullArtistInfo(id = artist.id, name = cleaned) else null
            }.ifEmpty { listOf(FullArtistInfo(id = 0L, name = "YouTube Music")) },
            albums = meta.albumTitle?.let { listOf(FullAlbumInfo(id = 0L, title = it)) } ?: emptyList(),
            coverUri = coverUri,
        )
    }

    suspend fun searchTracks(query: String, limit: Int = 25): List<TrackInfo> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val bodyText = executeYouTubeMusicPost(SEARCH_URL, buildSearchPayload(trimmed))
        return parseSearchResponse(bodyText, limit)
    }

    suspend fun searchCatalog(query: String, limit: Int = 35): SearchResults {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return SearchResults(query = query, items = emptyList())

        val (generalJson, songsJson) = coroutineScope {
            val generalDeferred = async {
                executeYouTubeMusicPost(SEARCH_URL, buildSearchPayload(trimmed))
            }
            val songsDeferred = async {
                runCatching {
                    executeYouTubeMusicPost(SEARCH_URL, buildSearchPayload(trimmed, SONGS_FILTER_PARAMS))
                }.getOrNull()
            }
            generalDeferred.await() to songsDeferred.await()
        }

        return parseSearchCatalog(
            generalJson = generalJson,
            songsJson = songsJson,
            query = trimmed,
            limit = limit,
        )
    }

    fun parseSearchResponse(rawJson: String, limit: Int = 25): List<TrackInfo> {
        val parsed = parseSearchSectionItems(rawJson)
        return parsed.tracks.take(limit)
    }

    fun parseSearchCatalog(
        generalJson: String,
        songsJson: String?,
        query: String,
        limit: Int = 35,
    ): SearchResults {
        val general = parseSearchSectionItems(generalJson)
        val songs = songsJson?.let { runCatching { parseSearchSectionItems(it) }.getOrNull() }

        val resultItems = mutableListOf<TypedResult>()
        val seenArtistIds = HashSet<String>()
        val seenBrowseIds = HashSet<String>()
        val seenTrackIds = HashSet<String>()

        var artistCount = 0
        for (artist in general.artists) {
            if (artistCount >= 3) break
            if (seenArtistIds.add(artist.id)) {
                resultItems.add(TypedResult(type = "artist", artist = artist))
                artistCount++
            }
        }

        var collectionCount = 0
        for (collection in general.collections) {
            if (collectionCount >= 4) break
            val key = collection.playlistUuid ?: collection.title
            if (seenBrowseIds.add(key)) {
                resultItems.add(TypedResult(type = "playlist", playlist = collection))
                collectionCount++
            }
        }

        // Songs-filtered results provide clean track metadata (artist + album + duration) when searching by band name.
        val mergedTracks = buildList {
            if (songs != null) addAll(songs.tracks)
            addAll(general.tracks)
        }
        val trackLimit = (limit - resultItems.size).coerceAtLeast(15)
        var addedTracks = 0
        for (track in mergedTracks) {
            if (addedTracks >= trackLimit) break
            if (seenTrackIds.add(track.id)) {
                resultItems.add(TypedResult(type = "track", track = track))
                addedTracks++
            }
        }

        return SearchResults(query = query, items = resultItems)
    }

    suspend fun getArtistTracks(artistId: String): Pair<List<String>, List<FullTrackInfo>> {
        val browseId = extractYouTubeArtistId(artistId) ?: artistId.removePrefix("yt:")
        if (browseId.isBlank()) return emptyList<String>() to emptyList()

        val bodyText = executeYouTubeMusicPost(BROWSE_URL, buildBrowsePayload(browseId))
        val parsed = parseArtistBrowse(bodyText)
        if (!parsed.topSongsBrowseId.isNullOrBlank()) {
            val topTracks = runCatching { getBrowseTracks(parsed.topSongsBrowseId) }.getOrNull()
            if (topTracks != null && topTracks.second.isNotEmpty()) {
                return topTracks
            }
        }
        val fullTracks = parsed.tracks.map { it.toFullTrackInfoWithAlbums() }
        return fullTracks.map { it.id } to fullTracks
    }

    suspend fun getBrowseTracks(browseUuidOrId: String): Pair<List<String>, List<FullTrackInfo>> {
        val browseId = extractYouTubeBrowseId(browseUuidOrId) ?: browseUuidOrId.removePrefix("yt:")
        if (browseId.isBlank()) return emptyList<String>() to emptyList()

        val bodyText = executeYouTubeMusicPost(BROWSE_URL, buildBrowsePayload(browseId))
        val tracks = parseBrowseTracks(bodyText).map { it.toFullTrackInfoWithAlbums() }
        return tracks.map { it.id } to tracks
    }

    suspend fun probeReachable(timeoutMs: Long = 3_000L): Boolean {
        return try {
            val result = withTimeoutOrNull(timeoutMs) {
                val response = getHttpClient().get("https://music.youtube.com/generate_204") {
                    header(HttpHeaders.UserAgent, WEB_USER_AGENT)
                }
                val ok = response.status.value in 200..399
                if (!ok) {
                    CoreLogger.w("YouTubeMusicClient", "probeReachable: HTTP ${response.status.value}")
                }
                ok
            }
            if (result == null) {
                CoreLogger.w("YouTubeMusicClient", "probeReachable: таймаут ${timeoutMs}мс")
            }
            result == true
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            CoreLogger.w("YouTubeMusicClient", "probeReachable: ошибка ${t::class.simpleName}: ${t.message}")
            false
        }
    }

    suspend fun resolveArtistBrowseId(artistName: String): String? {
        val clean = artistName.trim()
        if (clean.isBlank()) return null
        val bodyText = executeYouTubeMusicPost(
            SEARCH_URL,
            buildSearchPayload(clean, params = SEARCH_ARTISTS_PARAMS),
        )
        val parsed = parseSearchSectionItems(bodyText)
        val first = parsed.artists.firstOrNull() ?: return null
        return extractYouTubeArtistId(first.id)
    }

    suspend fun getArtistReleases(
        artistBrowseId: String,
        artistName: String,
        minYear: Int,
    ): YouTubeArtistReleasesResult {
        val cleanId = extractYouTubeArtistId(artistBrowseId) ?: artistBrowseId.removePrefix("yt:").trim()
        if (cleanId.isBlank()) {
            return YouTubeArtistReleasesResult(artistBrowseId = cleanId, artistName = artistName)
        }
        val bodyText = executeYouTubeMusicPost(BROWSE_URL, buildBrowsePayload(cleanId))
        val root = json.parseToJsonElement(bodyText).jsonObject
        captureVisitorData(root)
        val releases = ArrayList<NewReleaseAlbum>()
        val seenReleaseIds = HashSet<String>()
        val similarArtists = ArrayList<Pair<String, String>>()
        val seenSimilarIds = HashSet<String>()

        fun walkShelves(element: JsonElement) {
            when (element) {
                is JsonObject -> {
                    val shelf = element["musicCarouselShelfRenderer"] as? JsonObject
                    if (shelf != null) {
                        val headerRuns = shelf["header"]?.jsonObject
                            ?.get("musicCarouselShelfBasicHeaderRenderer")?.jsonObject
                            ?.get("title")?.jsonObject
                            ?.get("runs") as? JsonArray
                        val headerTitle = headerRuns?.joinToString("") {
                            it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        }.orEmpty().lowercase()

                        val contents = shelf["contents"] as? JsonArray ?: JsonArray(emptyList())
                        val isReleaseShelf = ("альбом" in headerTitle || "album" in headerTitle ||
                            "сингл" in headerTitle || "single" in headerTitle ||
                            "выпуск" in headerTitle || "ep" in headerTitle) &&
                            "видео" !in headerTitle && "video" !in headerTitle &&
                            "плейлист" !in headerTitle && "playlist" !in headerTitle &&
                            "подкаст" !in headerTitle && "podcast" !in headerTitle &&
                            "встречается" !in headerTitle && "featured" !in headerTitle
                        val isSimilarShelf = "похож" in headerTitle ||
                            "fans might also like" in headerTitle ||
                            "related" in headerTitle

                        if (isReleaseShelf) {
                            val defaultType = if ("сингл" in headerTitle || "single" in headerTitle) "single" else "album"
                            for (item in contents) {
                                val twoRow = item.jsonObject["musicTwoRowItemRenderer"] as? JsonObject ?: continue
                                val title = (twoRow["title"]?.jsonObject?.get("runs") as? JsonArray)
                                    ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                                    ?.trim()
                                    .orEmpty()
                                val browseId = twoRow["navigationEndpoint"]?.jsonObject
                                    ?.get("browseEndpoint")?.jsonObject
                                    ?.get("browseId")?.jsonPrimitive?.contentOrNull
                                    .orEmpty()
                                if (title.isBlank() || !browseId.startsWith("MPREb_") || !seenReleaseIds.add(browseId)) {
                                    continue
                                }
                                val subtitle = (twoRow["subtitle"]?.jsonObject?.get("runs") as? JsonArray)
                                    ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                                    .orEmpty()
                                val year = RELEASE_YEAR_REGEX.find(subtitle)?.value?.toIntOrNull()
                                if (year == null || year < minYear) continue
                                val subLower = subtitle.lowercase()
                                val releaseType = when {
                                    "сингл" in subLower || "single" in subLower -> "single"
                                    "ep" in subLower -> "ep"
                                    else -> defaultType
                                }
                                val cover = extractBestThumbnail(
                                    twoRow["thumbnailRenderer"]?.jsonObject
                                )
                                val stableNegativeId = -(abs(browseId.hashCode().toLong()).coerceAtLeast(1L))
                                releases.add(
                                    NewReleaseAlbum(
                                        id = stableNegativeId,
                                        title = title,
                                        artists = listOf(artistName),
                                        coverUri = cover,
                                        year = year,
                                        type = releaseType,
                                        externalBrowseId = makeYouTubeBrowseId(browseId),
                                    )
                                )
                            }
                        } else if (isSimilarShelf) {
                            for (item in contents) {
                                val twoRow = item.jsonObject["musicTwoRowItemRenderer"] as? JsonObject ?: continue
                                val simName = (twoRow["title"]?.jsonObject?.get("runs") as? JsonArray)
                                    ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                                    ?.trim()
                                    .orEmpty()
                                val simBrowseId = twoRow["navigationEndpoint"]?.jsonObject
                                    ?.get("browseEndpoint")?.jsonObject
                                    ?.get("browseId")?.jsonPrimitive?.contentOrNull
                                    .orEmpty()
                                if (simName.isNotBlank() && simBrowseId.startsWith("UC") && seenSimilarIds.add(simBrowseId)) {
                                    similarArtists.add(simName to simBrowseId)
                                }
                            }
                        }
                    }
                    for ((_, value) in element) {
                        walkShelves(value)
                    }
                }
                is JsonArray -> {
                    for (item in element) {
                        walkShelves(item)
                    }
                }
                else -> Unit
            }
        }

        walkShelves(root)
        return YouTubeArtistReleasesResult(
            artistBrowseId = cleanId,
            artistName = artistName,
            releases = releases,
            similarArtists = similarArtists,
        )
    }

    private fun TrackInfo.toFullTrackInfoWithAlbums(): FullTrackInfo =
        toFullTrackInfo().copy(albums = albums)

    private data class ParsedSearchItems(
        val artists: List<ArtistInfo> = emptyList(),
        val collections: List<PlaylistInfo> = emptyList(),
        val tracks: List<TrackInfo> = emptyList(),
    )

    private data class ParsedArtistBrowse(
        val topSongsBrowseId: String?,
        val tracks: List<TrackInfo>,
    )

    private fun parseSearchSectionItems(rawJson: String): ParsedSearchItems {
        val root = json.parseToJsonElement(rawJson).jsonObject
        captureVisitorData(root)
        val tabs = root["contents"]?.jsonObject
            ?.get("tabbedSearchResultsRenderer")?.jsonObject
            ?.get("tabs")?.jsonArray
            ?: return ParsedSearchItems()

        val artists = mutableListOf<ArtistInfo>()
        val collections = mutableListOf<PlaylistInfo>()
        val tracks = mutableListOf<TrackInfo>()
        val seenArtistIds = HashSet<String>()
        val seenCollectionIds = HashSet<String>()
        val seenVideoIds = HashSet<String>()

        for (tab in tabs) {
            val sectionContents = tab.jsonObject["tabRenderer"]?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("sectionListRenderer")?.jsonObject
                ?.get("contents")?.jsonArray
                ?: continue

            for (section in sectionContents) {
                val obj = section.jsonObject
                obj["musicCardShelfRenderer"]?.jsonObject?.let { card ->
                    val cardArtist = parseCardShelfArtist(card)
                    if (cardArtist != null && seenArtistIds.add(cardArtist.id)) {
                        artists.add(cardArtist)
                    } else {
                        parseCardShelfCollection(card)?.let { collection ->
                            val key = collection.playlistUuid ?: collection.title
                            if (seenCollectionIds.add(key)) collections.add(collection)
                        }
                        parseCardShelfTrack(card)?.let { track ->
                            if (seenVideoIds.add(track.id)) tracks.add(track)
                        }
                    }
                    val fallbackArtistName = cardArtist?.name
                    card["contents"]?.jsonArray?.forEach { nested ->
                        nested.jsonObject["musicResponsiveListItemRenderer"]?.jsonObject?.let { item ->
                            parseResponsiveTrack(item, fallbackArtistName = fallbackArtistName)?.let { track ->
                                if (seenVideoIds.add(track.id)) tracks.add(track)
                            }
                        }
                    }
                }
                obj["musicShelfRenderer"]?.jsonObject
                    ?.get("contents")?.jsonArray
                    ?.forEach { itemWrapper ->
                        itemWrapper.jsonObject["musicResponsiveListItemRenderer"]?.jsonObject?.let { item ->
                            classifyResponsiveItem(
                                item = item,
                                artists = artists,
                                collections = collections,
                                tracks = tracks,
                                seenArtistIds = seenArtistIds,
                                seenCollectionIds = seenCollectionIds,
                                seenVideoIds = seenVideoIds,
                            )
                        }
                    }
                obj["itemSectionRenderer"]?.jsonObject
                    ?.get("contents")?.jsonArray
                    ?.forEach { itemWrapper ->
                        itemWrapper.jsonObject["musicResponsiveListItemRenderer"]?.jsonObject?.let { item ->
                            classifyResponsiveItem(
                                item = item,
                                artists = artists,
                                collections = collections,
                                tracks = tracks,
                                seenArtistIds = seenArtistIds,
                                seenCollectionIds = seenCollectionIds,
                                seenVideoIds = seenVideoIds,
                            )
                        }
                    }
            }
        }

        return ParsedSearchItems(
            artists = artists,
            collections = collections,
            tracks = tracks,
        )
    }

    private fun classifyResponsiveItem(
        item: JsonObject,
        artists: MutableList<ArtistInfo>,
        collections: MutableList<PlaylistInfo>,
        tracks: MutableList<TrackInfo>,
        seenArtistIds: MutableSet<String>,
        seenCollectionIds: MutableSet<String>,
        seenVideoIds: MutableSet<String>,
    ) {
        val browseEndpoint = item["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
        val browseId = browseEndpoint?.get("browseId")?.jsonPrimitive?.contentOrNull.orEmpty()
        val pageType = browseEndpoint
            ?.get("browseEndpointContextSupportedData")?.jsonObject
            ?.get("browseEndpointContextMusicConfig")?.jsonObject
            ?.get("pageType")?.jsonPrimitive?.contentOrNull

        if (browseId.isNotBlank()) {
            val title = extractFlexColumnText(item, 0) ?: return
            val subtitleText = extractFlexColumnText(item, 1).orEmpty()
            val subtitleLower = subtitleText.lowercase()
            if (isNonMusicItem(subtitleLower)) return

            when {
                pageType == "MUSIC_PAGE_TYPE_ARTIST" ||
                    (browseId.startsWith("UC") && !subtitleLower.startsWith("профиль") && !subtitleLower.startsWith("profile")) -> {
                    val artistId = makeYouTubeArtistId(browseId)
                    if (seenArtistIds.add(artistId)) {
                        artists.add(
                            ArtistInfo(
                                id = artistId,
                                name = title,
                                genres = listOfNotNull(subtitleText.takeIf { it.isNotBlank() }),
                            )
                        )
                    }
                }
                browseId.startsWith("MPREb_") ||
                    browseId.startsWith("VL") ||
                    browseId.startsWith("PL") ||
                    pageType == "MUSIC_PAGE_TYPE_ALBUM" ||
                    pageType == "MUSIC_PAGE_TYPE_PLAYLIST" -> {
                    if (browseId.startsWith("MPSP")) return
                    val uuid = makeYouTubeBrowseId(browseId)
                    if (seenCollectionIds.add(uuid)) {
                        collections.add(
                            PlaylistInfo(
                                uid = 0L,
                                title = title,
                                description = subtitleText.takeIf { it.isNotBlank() },
                                trackCount = 0,
                                playlistUuid = uuid,
                                coverUri = extractBestThumbnail(item["thumbnail"]?.jsonObject),
                            )
                        )
                    }
                }
            }
            return
        }

        val subtitleLower = extractFlexColumnText(item, 1).orEmpty().lowercase()
        if (isNonMusicItem(subtitleLower)) return
        parseResponsiveTrack(item)?.let { track ->
            if (seenVideoIds.add(track.id)) tracks.add(track)
        }
    }

    private fun isNonMusicItem(subtitleLower: String): Boolean =
        subtitleLower.startsWith("выпуск") ||
            subtitleLower.startsWith("episode") ||
            subtitleLower.startsWith("подкаст") ||
            subtitleLower.startsWith("podcast") ||
            subtitleLower.startsWith("профиль") ||
            subtitleLower.startsWith("profile")

    private fun extractFlexColumnText(item: JsonObject, index: Int): String? =
        item["flexColumns"]?.jsonArray?.getOrNull(index)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject
            ?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun parseCardShelfArtist(card: JsonObject): ArtistInfo? {
        val onTapBrowse = card["onTap"]?.jsonObject?.get("browseEndpoint")?.jsonObject
        val titleBrowse = card["title"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("navigationEndpoint")?.jsonObject?.get("browseEndpoint")?.jsonObject
        val browseEndpoint = onTapBrowse ?: titleBrowse ?: return null
        val browseId = browseEndpoint["browseId"]?.jsonPrimitive?.contentOrNull ?: return null
        val pageType = browseEndpoint["browseEndpointContextSupportedData"]?.jsonObject
            ?.get("browseEndpointContextMusicConfig")?.jsonObject
            ?.get("pageType")?.jsonPrimitive?.contentOrNull
        if (pageType != "MUSIC_PAGE_TYPE_ARTIST" && !browseId.startsWith("UC")) return null

        val name = card["title"]?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        val subtitle = card["subtitle"]?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        return ArtistInfo(
            id = makeYouTubeArtistId(browseId),
            name = name,
            genres = listOfNotNull(subtitle),
        )
    }

    private fun parseCardShelfCollection(card: JsonObject): PlaylistInfo? {
        val browseEndpoint = card["onTap"]?.jsonObject?.get("browseEndpoint")?.jsonObject
            ?: card["title"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("navigationEndpoint")?.jsonObject?.get("browseEndpoint")?.jsonObject
            ?: return null
        val browseId = browseEndpoint["browseId"]?.jsonPrimitive?.contentOrNull ?: return null
        if (!browseId.startsWith("MPREb_") && !browseId.startsWith("VL") && !browseId.startsWith("PL")) {
            return null
        }

        val title = card["title"]?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val subtitle = card["subtitle"]?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        return PlaylistInfo(
            uid = 0L,
            title = title,
            description = subtitle,
            trackCount = 0,
            playlistUuid = makeYouTubeBrowseId(browseId),
            coverUri = extractBestThumbnail(card["thumbnail"]?.jsonObject),
        )
    }

    private fun parseArtistBrowse(rawJson: String): ParsedArtistBrowse {
        val root = json.parseToJsonElement(rawJson).jsonObject
        captureVisitorData(root)
        val artistName = (root["header"]?.jsonObject?.get("musicImmersiveHeaderRenderer")?.jsonObject
            ?: root["header"]?.jsonObject?.get("musicVisualHeaderRenderer")?.jsonObject
            ?: root["header"]?.jsonObject?.get("musicHeaderRenderer")?.jsonObject)
            ?.get("title")?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val sections = root["contents"]?.jsonObject
            ?.get("singleColumnBrowseResultsRenderer")?.jsonObject
            ?.get("tabs")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("tabRenderer")?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("sectionListRenderer")?.jsonObject
            ?.get("contents")?.jsonArray
            ?: return ParsedArtistBrowse(topSongsBrowseId = null, tracks = emptyList())

        var topSongsBrowseId: String? = null
        val tracks = mutableListOf<TrackInfo>()
        val seenVideoIds = HashSet<String>()

        for (section in sections) {
            val shelf = section.jsonObject["musicShelfRenderer"]?.jsonObject ?: continue
            val bottomBrowseId = shelf["bottomEndpoint"]?.jsonObject
                ?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("VL") || it.startsWith("PL") }
            if (topSongsBrowseId == null && bottomBrowseId != null) {
                topSongsBrowseId = bottomBrowseId
            }
            shelf["contents"]?.jsonArray?.forEach { itemWrapper ->
                itemWrapper.jsonObject["musicResponsiveListItemRenderer"]?.jsonObject?.let { item ->
                    parseResponsiveTrack(item, fallbackArtistName = artistName)?.let { track ->
                        if (seenVideoIds.add(track.id)) tracks.add(track)
                    }
                }
            }
        }

        return ParsedArtistBrowse(topSongsBrowseId = topSongsBrowseId, tracks = tracks)
    }

    fun parseBrowseTracks(rawJson: String): List<TrackInfo> {
        val root = json.parseToJsonElement(rawJson).jsonObject
        captureVisitorData(root)
        val twoCol = root["contents"]?.jsonObject?.get("twoColumnBrowseResultsRenderer")?.jsonObject
        val primarySections = twoCol
            ?.get("tabs")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("tabRenderer")?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("sectionListRenderer")?.jsonObject
            ?.get("contents")?.jsonArray

        val headerObj = primarySections?.firstOrNull()?.jsonObject
            ?.get("musicResponsiveHeaderRenderer")?.jsonObject
            ?: root["header"]?.jsonObject?.get("musicDetailHeaderRenderer")?.jsonObject

        val headerTitle = headerObj?.get("title")?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val headerSubtitle = headerObj?.get("subtitle")?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            .orEmpty()
            .lowercase()
        val isAlbumHeader = headerSubtitle.startsWith("альбом") ||
            headerSubtitle.startsWith("album") ||
            headerSubtitle.startsWith("сингл") ||
            headerSubtitle.startsWith("single") ||
            headerSubtitle.startsWith("ep")
        val fallbackAlbumTitle = if (isAlbumHeader) headerTitle else null
        val fallbackArtistName = headerObj?.get("straplineTextOne")?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val fallbackCoverUri = extractBestThumbnail(headerObj?.get("thumbnail")?.jsonObject)

        val secondarySections = twoCol
            ?.get("secondaryContents")?.jsonObject
            ?.get("sectionListRenderer")?.jsonObject
            ?.get("contents")?.jsonArray
            ?: root["contents"]?.jsonObject
                ?.get("singleColumnBrowseResultsRenderer")?.jsonObject
                ?.get("tabs")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("tabRenderer")?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("sectionListRenderer")?.jsonObject
                ?.get("contents")?.jsonArray
            ?: return emptyList()

        val tracks = mutableListOf<TrackInfo>()
        val seenVideoIds = HashSet<String>()
        for (section in secondarySections) {
            val obj = section.jsonObject
            val shelf = obj["musicPlaylistShelfRenderer"]?.jsonObject
                ?: obj["musicShelfRenderer"]?.jsonObject
                ?: continue
            shelf["contents"]?.jsonArray?.forEach { itemWrapper ->
                itemWrapper.jsonObject["musicResponsiveListItemRenderer"]?.jsonObject?.let { item ->
                    parseResponsiveTrack(
                        item = item,
                        fallbackArtistName = fallbackArtistName,
                        fallbackAlbumTitle = fallbackAlbumTitle,
                        fallbackCoverUri = fallbackCoverUri,
                    )?.let { track ->
                        if (seenVideoIds.add(track.id)) tracks.add(track)
                    }
                }
            }
        }
        return tracks
    }

    private fun parseCardShelfTrack(card: JsonObject): TrackInfo? {
        val titleRun = card["title"]?.jsonObject?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject
        val videoId = titleRun
            ?.get("navigationEndpoint")?.jsonObject
            ?.get("watchEndpoint")?.jsonObject
            ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: card["onTap"]?.jsonObject
                ?.get("watchEndpoint")?.jsonObject
                ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: return null

        val title = card["title"]?.jsonObject?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        val subtitleRuns = card["subtitle"]?.jsonObject?.get("runs")?.jsonArray
        val meta = extractSubtitleMeta(subtitleRuns)
        val coverUri = extractBestThumbnail(card["thumbnail"]?.jsonObject)

        return TrackInfo(
            id = makeYouTubeTrackId(videoId),
            title = title,
            durationMs = meta.durationMs,
            artists = meta.artists.ifEmpty { listOf(TrackArtistInfo(id = 0L, name = "YouTube Music")) },
            coverUri = coverUri,
            albums = meta.albumTitle?.let { listOf(FullAlbumInfo(id = 0L, title = it)) } ?: emptyList(),
        )
    }

    private fun parseResponsiveTrack(
        item: JsonObject,
        fallbackArtistName: String? = null,
        fallbackAlbumTitle: String? = null,
        fallbackCoverUri: String? = null,
    ): TrackInfo? {
        val videoId = item["playlistItemData"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: item["overlay"]?.jsonObject
                ?.get("musicItemThumbnailOverlayRenderer")?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("musicPlayButtonRenderer")?.jsonObject
                ?.get("playNavigationEndpoint")?.jsonObject
                ?.get("watchEndpoint")?.jsonObject
                ?.get("videoId")?.jsonPrimitive?.contentOrNull
            ?: return null

        val flexColumns = item["flexColumns"]?.jsonArray ?: return null
        val title = flexColumns.getOrNull(0)?.jsonObject
            ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject
            ?.get("runs")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        val mergedSubtitleRuns = buildJsonArray {
            for (i in 1 until flexColumns.size) {
                val runs = flexColumns[i].jsonObject
                    .get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                    ?.get("text")?.jsonObject
                    ?.get("runs")?.jsonArray
                runs?.forEach { add(it) }
            }
        }

        val meta = extractSubtitleMeta(mergedSubtitleRuns.takeIf { it.isNotEmpty() })
        val fixedDuration = item["fixedColumns"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("musicResponsiveListItemFixedColumnRenderer")?.jsonObject
            ?.get("text")?.jsonObject
            ?.get("runs")?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("text")?.jsonPrimitive?.contentOrNull
            ?.let(::parseDurationMs)
            ?: 0L

        val durationMs = if (meta.durationMs > 0L) meta.durationMs else fixedDuration
        val coverUri = extractBestThumbnail(item["thumbnail"]?.jsonObject) ?: fallbackCoverUri
        val resolvedArtists = meta.artists.ifEmpty {
            listOf(TrackArtistInfo(id = 0L, name = fallbackArtistName ?: "YouTube Music"))
        }
        val resolvedAlbum = meta.albumTitle ?: fallbackAlbumTitle

        return TrackInfo(
            id = makeYouTubeTrackId(videoId),
            title = title,
            durationMs = durationMs,
            artists = resolvedArtists,
            coverUri = coverUri,
            albums = resolvedAlbum?.let { listOf(FullAlbumInfo(id = 0L, title = it)) } ?: emptyList(),
        )
    }

    private data class SubtitleMeta(
        val artists: List<TrackArtistInfo>,
        val albumTitle: String?,
        val durationMs: Long,
    )

    private fun extractSubtitleMeta(runs: JsonArray?): SubtitleMeta {
        if (runs == null) return SubtitleMeta(emptyList(), null, 0L)

        val artists = mutableListOf<TrackArtistInfo>()
        val fallbackCandidates = mutableListOf<String>()
        var albumTitle: String? = null
        var durationMs = 0L

        for (element in runs) {
            val runObj = element.jsonObject
            val text = runObj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (text.isEmpty() || text == "•" || text == "&" || text == ",") continue

            val parsedDuration = parseDurationMs(text)
            if (parsedDuration > 0L) {
                durationMs = parsedDuration
                continue
            }

            val browseEndpoint = runObj["navigationEndpoint"]?.jsonObject?.get("browseEndpoint")?.jsonObject
            val pageType = browseEndpoint
                ?.get("browseEndpointContextSupportedData")?.jsonObject
                ?.get("browseEndpointContextMusicConfig")?.jsonObject
                ?.get("pageType")?.jsonPrimitive?.contentOrNull
            val browseId = browseEndpoint?.get("browseId")?.jsonPrimitive?.contentOrNull.orEmpty()

            when {
                pageType == "MUSIC_PAGE_TYPE_ARTIST" ||
                    pageType == "MUSIC_PAGE_TYPE_USER_CHANNEL" ||
                    browseId.startsWith("UC") -> {
                    artists.add(TrackArtistInfo(id = 0L, name = text))
                }
                pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_") -> {
                    if (albumTitle == null) albumTitle = text
                }
                else -> {
                    if (!isMetadataNoise(text)) {
                        fallbackCandidates.add(text)
                    }
                }
            }
        }

        if (artists.isEmpty() && fallbackCandidates.isNotEmpty()) {
            artists.add(TrackArtistInfo(id = 0L, name = fallbackCandidates.first()))
            if (albumTitle == null && fallbackCandidates.size >= 2) {
                albumTitle = fallbackCandidates[1]
            }
        } else if (albumTitle == null && fallbackCandidates.isNotEmpty()) {
            albumTitle = fallbackCandidates.first()
        }

        return SubtitleMeta(artists = artists, albumTitle = albumTitle, durationMs = durationMs)
    }

    private fun isMetadataNoise(text: String): Boolean {
        val lower = text.lowercase()
        if (lower in TYPE_LABELS) return true
        if ("views" in lower || "просмотр" in lower || "plays" in lower || "прослуш" in lower) return true
        if ("отметок" in lower || ("likes" in lower && lower.any { it.isDigit() })) return true
        if (lower.matches(Regex("""\d{4}"""))) return true
        return false
    }

    private fun extractBestThumbnail(thumbnailObj: JsonObject?): String? {
        val thumbnails = thumbnailObj
            ?.get("musicThumbnailRenderer")?.jsonObject
            ?.get("thumbnail")?.jsonObject
            ?.get("thumbnails")?.jsonArray
            ?: return null

        val bestUrl = thumbnails
            .mapNotNull { it.jsonObject["url"]?.jsonPrimitive?.contentOrNull }
            .lastOrNull()
            ?: return null

        return upscaleThumbnailUrl(bestUrl)
    }

    suspend fun getTrackStreamMeta(
        videoId: String,
        excludeProfiles: Set<String> = emptySet(),
        minProbeOffset: Long = 0L,
    ): TrackStreamMeta {
        applyPendingResetIfNeeded()
        if (excludeProfiles.isEmpty()) {
            stateMutex.withLock {
                failedClientsByVideoId.remove(videoId)
            }
        }

        hlsAudioCache[videoId]?.let { cached ->
            return TrackStreamMeta(
                directUrl = "$HLS_URL_PREFIX$videoId",
                aesKey = ByteArray(0),
                codec = cached.codec,
                bitrate = cached.bitrate,
                totalSizeBytes = cached.bytes.size.toLong(),
                loudnessDb = cached.loudnessDb,
                durationMs = cached.durationMs,
            )
        }

        val stream = try {
            extractor.resolveBestAudioStream(
                videoId = videoId,
                excludeClients = excludeProfiles,
                minProbeOffset = minProbeOffset,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw Exception("Не удалось получить аудиопоток YouTube Music: ${e.message}", e)
        }

        if (stream.protocol == StreamProtocol.HLS) {
            val hlsAudio = extractor.downloadStream(stream)
            val cached = CachedHlsAudio(
                bytes = hlsAudio.bytes,
                codec = hlsAudio.codec.toCoreCodec(),
                bitrate = hlsAudio.bitrateKbps ?: 128,
                loudnessDb = stream.loudnessDb,
                durationMs = stream.durationMs.takeIf { it > 0L },
            )
            if (hlsAudioCache.size >= 4) {
                val oldestKey = hlsAudioCache.keys.firstOrNull()
                if (oldestKey != null) hlsAudioCache.remove(oldestKey)
            }
            hlsAudioCache[videoId] = cached
            return TrackStreamMeta(
                directUrl = "$HLS_URL_PREFIX$videoId",
                aesKey = ByteArray(0),
                codec = cached.codec,
                bitrate = cached.bitrate,
                totalSizeBytes = cached.bytes.size.toLong(),
                loudnessDb = cached.loudnessDb,
                durationMs = cached.durationMs,
            )
        }

        registerStream(videoId, stream)
        return TrackStreamMeta(
            directUrl = stream.url,
            aesKey = ByteArray(0),
            codec = stream.codec.toCoreCodec(),
            bitrate = stream.bitrateKbps,
            totalSizeBytes = stream.contentLengthBytes,
            loudnessDb = stream.loudnessDb,
            durationMs = stream.durationMs.takeIf { it > 0L },
        )
    }

    suspend fun downloadTrackAudio(videoId: String): DownloadedTrackAudio {
        hlsAudioCache[videoId]?.let { cached ->
            return DownloadedTrackAudio(
                result = cached.bytes,
                type = cached.codec,
                bitrate = cached.bitrate,
                loudnessDb = cached.loudnessDb,
            )
        }
        val downloaded = extractor.downloadAudio(videoId)
        return DownloadedTrackAudio(
            result = downloaded.bytes,
            type = downloaded.codec.toCoreCodec(),
            bitrate = downloaded.bitrateKbps,
            loudnessDb = downloaded.stream.loudnessDb,
        )
    }

    private suspend fun registerStream(videoId: String, stream: AudioStream) {
        stateMutex.withLock {
            while (urlUserAgents.size >= MAX_TRACKED_STREAM_URLS) {
                val oldestUrl = urlUserAgents.keys.firstOrNull() ?: break
                urlUserAgents.remove(oldestUrl)
                urlToVideoId.remove(oldestUrl)
                urlToClientName.remove(oldestUrl)
            }
            urlUserAgents[stream.url] = stream.userAgent
            urlToVideoId[stream.url] = videoId
            urlToClientName[stream.url] = stream.clientName
            activeUrlByVideoId[videoId] = stream.url
            publishUrlLookupLocked()
        }
    }

    private fun AudioCodec.toCoreCodec(): String = when (this) {
        AudioCodec.AAC -> "aac"
        AudioCodec.OPUS -> "opus"
        AudioCodec.MP3 -> "mp3"
        AudioCodec.UNKNOWN -> "aac"
    }

    companion object {
        private const val SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
        private const val BROWSE_URL = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
        private const val NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
        private const val YOUTUBE_NEXT_URL = "https://www.youtube.com/youtubei/v1/next?prettyPrint=false"
        private const val WEB_REMIX_CLIENT_NUMBER = "67"
        private const val WEB_REMIX_CLIENT_VERSION = "1.20260708.01.00"
        private const val IOS_CLIENT_NUMBER = "5"
        private const val IOS_CLIENT_VERSION = "21.26.4"
        private const val IOS_USER_AGENT =
            "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        private const val WEB_CLIENT_NUMBER = "1"
        private const val WEB_CLIENT_VERSION = "2.20260708.00.00"
        private val DEFAULT_RADIO_CLIENT_ORDER = listOf(
            RadioClientKind.WEB,
            RadioClientKind.WEB_REMIX,
            RadioClientKind.IOS,
        )
        private val TOPIC_SUFFIX_REGEX = Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE)
        private val HTML_TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private const val SONGS_FILTER_PARAMS = "EgWKAQIIAWoQEAUQCRADEAQQChAVEBAQEQ%3D%3D"
        private const val SEARCH_ARTISTS_PARAMS = "EgWKAQIgAWoKEAkQChADEAUQBA%3D%3D"
        private val RELEASE_YEAR_REGEX = Regex("""\b(19\d{2}|20\d{2})\b""")
        const val HLS_URL_PREFIX = "yt-hls:"
        private const val MAX_TRACKED_STREAM_URLS = 64
        private const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"
        private const val DEFAULT_STREAM_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"

        private val TYPE_LABELS = setOf(
            "song", "track", "video", "music video", "audio", "album", "single", "ep",
            "playlist", "artist", "podcast", "episode",
            "песня", "композиция", "трек", "видео", "клип", "музыкальное видео", "аудио",
            "альбом", "сингл", "плейлист", "исполнитель", "подкаст", "выпуск", "эпизод",
        )

        fun parseDurationMs(text: String): Long {
            val parts = text.trim().split(':')
            if (parts.size !in 2..3) return 0L
            val nums = parts.map { it.toLongOrNull() ?: return 0L }
            val seconds = if (nums.size == 2) {
                nums[0] * 60L + nums[1]
            } else {
                nums[0] * 3600L + nums[1] * 60L + nums[2]
            }
            return seconds * 1000L
        }

        internal fun upscaleThumbnailUrl(url: String): String {
            if ("googleusercontent.com" in url && "=w" in url) {
                return url.replace(Regex("""=w\d+-h\d+[^&]*"""), "=w600-h600-l90-rj")
            }
            return url
        }

        // googlevideo.com reliably honors &range=start-end in query params, whereas HTTP Range headers often get ignored or throttled.
        fun appendRangeQuery(url: String, startByte: Long, endByte: Long): String {
            val cleaned = url.replace(Regex("""([?&])range=[^&]*&?"""), "$1").trimEnd('&', '?')
            val sep = if ('?' in cleaned) '&' else '?'
            return "$cleaned${sep}range=$startByte-$endByte"
        }
    }
}
