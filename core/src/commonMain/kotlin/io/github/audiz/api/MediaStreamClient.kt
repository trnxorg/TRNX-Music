package io.github.audiz.api

import io.github.audiz.core.CoreLogger
import io.github.audiz.core.parseTrackDownloadInfo
import io.github.audiz.external.extractSoundCloudTrackId
import io.github.audiz.external.extractYouTubeVideoId
import io.github.audiz.external.isExternalMediaUrl
import io.github.audiz.external.soundcloud.SoundCloudClient
import io.github.audiz.external.youtube.YouTubeMusicClient
import io.github.audiz.models.BatchDownloadResponse
import io.github.audiz.models.BatchTrackDownloadInfo
import io.github.audiz.models.DownloadedTrackAudio
import io.github.audiz.models.TrackStreamMeta
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException

class MediaStreamClient(
    private val context: ApiSessionContext,
    private val getExternalClient: () -> HttpClient = { context.client },
    private val youTubeClient: YouTubeMusicClient = YouTubeMusicClient(getExternalClient),
    private val soundCloudClient: SoundCloudClient = SoundCloudClient(getExternalClient),
) {
    private val client get() = context.client

    private fun HttpRequestBuilder.applyAuthHeaders() {
        with(context) { applyAuthHeaders() }
    }

    suspend fun downloadTrackAudio(
        trackId: String,
        quality: String = "1",
        customTimestamp: String? = null
    ): DownloadedTrackAudio {
        extractYouTubeVideoId(trackId)?.let { videoId ->
            return youTubeClient.downloadTrackAudio(videoId)
        }
        extractSoundCloudTrackId(trackId)?.let { scId ->
            return soundCloudClient.downloadTrackAudio(scId)
        }
        val timestamp = customTimestamp ?: (io.ktor.util.date.getTimeMillis() / 1000).toString()

        var fileInfoUrl = context.trackSigner.signTrackUrl(trackId, quality, timestamp)
            ?: throw Exception("Не удалось получить ссылку на трек")

        if (fileInfoUrl.contains("sign=")) {
            val urlParts = fileInfoUrl.split("sign=")
            val baseUrl = urlParts[0]
            val sign = urlParts[1]
            val encodedSign = sign.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D")
            fileInfoUrl = "${baseUrl}sign=$encodedSign"
        }

        try {
            val response: HttpResponse = client.get(fileInfoUrl) {
                applyAuthHeaders()
                headers["x-yandex-music-client"] = "YandexMusicWebNext/1.0.0"
                header("x-yandex-music-without-invocation-info", "1")
            }

            CoreLogger.i("MediaStreamClient", "Сервер ответил get-file-info. Статус: ${response.status}")

            val rawJsonText = response.bodyAsText()
            if (response.status.value !in 200..299) {
                CoreLogger.e("MediaStreamClient", "Ошибка получения get-file-info: ${response.status} ($rawJsonText)")
                throw Exception("Сервер вернул ошибку ${response.status}: $rawJsonText")
            }

            val parsedInfo = parseTrackDownloadInfo(rawJsonText)
                ?: throw Exception("Не удалось распарсить JSON метаданных: $rawJsonText")

            CoreLogger.d("MediaStreamClient", "Старт загрузки аудиопотока...")
            val streamBytes: ByteArray = client.get(parsedInfo.url).bodyAsBytes()
            CoreLogger.i("MediaStreamClient", "Аудиопоток успешно загружен. Размер: ${streamBytes.size} байт")

            val processedAudio = decryptAesCtr(streamBytes, io.ktor.util.hex(parsedInfo.hex), ByteArray(16))

            var bitrate: Int? = null
            try {
                val json = Json { ignoreUnknownKeys = true }
                val root = json.parseToJsonElement(rawJsonText).jsonObject
                val resultArray = root["result"] as? JsonArray
                if (resultArray != null && resultArray.isNotEmpty()) {
                    val item = resultArray[0].jsonObject
                    bitrate = item["bitrateInKbps"]?.jsonPrimitive?.content?.toIntOrNull()
                        ?: item["bitrate"]?.jsonPrimitive?.content?.toIntOrNull()
                } else {
                    val resultObj = (root["result"] as? JsonObject)
                        ?: (root["downloadInfo"] as? JsonObject)
                        ?: root
                    bitrate = resultObj["bitrateInKbps"]?.jsonPrimitive?.content?.toIntOrNull()
                        ?: resultObj["bitrate"]?.jsonPrimitive?.content?.toIntOrNull()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                CoreLogger.e("MediaStreamClient", "Не удалось распарсить битрейт: ${e.message}", e)
            }

            if (bitrate == null && parsedInfo.type.contains("-")) {
                val candidate = parsedInfo.type.substringAfter("-").substringBefore("-").toIntOrNull()
                if (candidate != null && candidate in 32..1000) {
                    bitrate = candidate
                }
            }

            return DownloadedTrackAudio(processedAudio, parsedInfo.type, bitrate)

        } catch (networkException: Throwable) {
            if (networkException is CancellationException) throw networkException
            CoreLogger.e("MediaStreamClient", "Сетевая ошибка при загрузке аудиопотока: ${networkException.message}")
            throw networkException
        }
    }

    suspend fun getTrackStreamMeta(
        trackId: String,
        quality: String = "1",
        customTimestamp: String? = null
    ): TrackStreamMeta {
        extractYouTubeVideoId(trackId)?.let { videoId ->
            return youTubeClient.getTrackStreamMeta(videoId)
        }
        extractSoundCloudTrackId(trackId)?.let { scId ->
            return soundCloudClient.getTrackStreamMeta(scId)
        }
        val timestamp = customTimestamp ?: (io.ktor.util.date.getTimeMillis() / 1000).toString()
        var fileInfoUrl = context.trackSigner.signTrackUrl(trackId, quality, timestamp)
            ?: throw Exception("Не удалось получить ссылку на поток")

        if (fileInfoUrl.contains("sign=")) {
            val urlParts = fileInfoUrl.split("sign=")
            val baseUrl = urlParts[0]
            val sign = urlParts[1]
            val encodedSign = sign.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D")
            fileInfoUrl = "${baseUrl}sign=$encodedSign"
        }

        val response: HttpResponse = client.get(fileInfoUrl) {
            applyAuthHeaders()
            headers["x-yandex-music-client"] = "YandexMusicWebNext/1.0.0"
            header("x-yandex-music-without-invocation-info", "1")
        }

        val rawJsonText = response.bodyAsText()
        val parsedInfo = parseTrackDownloadInfo(rawJsonText)
            ?: throw Exception("Не удалось распарсить JSON метаданных скачивания трека")

        var bitrate: Int? = null
        try {
            val json = Json { ignoreUnknownKeys = true }
            val root = json.parseToJsonElement(rawJsonText).jsonObject
            val resultArray = root["result"] as? JsonArray
            if (resultArray != null && resultArray.isNotEmpty()) {
                val item = resultArray[0].jsonObject
                bitrate = item["bitrateInKbps"]?.jsonPrimitive?.content?.toIntOrNull()
                    ?: item["bitrate"]?.jsonPrimitive?.content?.toIntOrNull()
            } else {
                val resultObj = (root["result"] as? JsonObject)
                    ?: (root["downloadInfo"] as? JsonObject)
                    ?: root
                bitrate = resultObj["bitrateInKbps"]?.jsonPrimitive?.content?.toIntOrNull()
                    ?: resultObj["bitrate"]?.jsonPrimitive?.content?.toIntOrNull()
            }
        } catch (e: Exception) { if (e is CancellationException) throw e }

        if (bitrate == null && parsedInfo.type.contains("-")) {
            val candidate = parsedInfo.type.substringAfter("-").substringBefore("-").toIntOrNull()
            if (candidate != null && candidate in 32..1000) {
                bitrate = candidate
            }
        }

        val sizeResponse = client.get(parsedInfo.url) {
            header("Range", "bytes=0-0")
        }
        val totalSizeBytes = when (sizeResponse.status) {
            HttpStatusCode.PartialContent -> sizeResponse.headers["Content-Range"]
                ?.substringAfterLast('/', missingDelimiterValue = "")?.trim()?.toLongOrNull()
            HttpStatusCode.OK -> sizeResponse.headers["Content-Length"]?.toLongOrNull()
            else -> null
        }
        check(totalSizeBytes != null && totalSizeBytes > 0L) { "Не удалось определить размер аудиопотока" }

        return TrackStreamMeta(
            directUrl = parsedInfo.url,
            aesKey = io.ktor.util.hex(parsedInfo.hex),
            codec = parsedInfo.type,
            bitrate = bitrate,
            totalSizeBytes = totalSizeBytes
        )
    }

    suspend fun fetchEncryptedRange(directUrl: String, startByte: Long, endByte: Long): ByteArray {
        if (directUrl.startsWith(SoundCloudClient.HLS_URL_PREFIX)) {
            return soundCloudClient.readHlsRange(directUrl, startByte, endByte)
        }
        if (directUrl.startsWith(YouTubeMusicClient.HLS_URL_PREFIX)) {
            return youTubeClient.readHlsRange(directUrl, startByte, endByte)
        }
        val external = isExternalMediaUrl(directUrl)
        val isGoogleVideo = "googlevideo.com" in directUrl.lowercase()
        var currentBaseUrl = if (isGoogleVideo) youTubeClient.resolveCurrentUrl(directUrl) else directUrl
        if (currentBaseUrl.startsWith(YouTubeMusicClient.HLS_URL_PREFIX)) {
            return youTubeClient.readHlsRange(currentBaseUrl, startByte, endByte)
        }
        val httpClient = if (external) getExternalClient() else client
        val maxAttempts = when {
            isGoogleVideo -> 5
            external -> 3
            else -> 1
        }

        var didFullReset = false
        for (attempt in 1..maxAttempts) {
            if (currentBaseUrl.startsWith(YouTubeMusicClient.HLS_URL_PREFIX)) {
                return youTubeClient.readHlsRange(currentBaseUrl, startByte, endByte)
            }
            val requestUrl = if (isGoogleVideo) {
                YouTubeMusicClient.appendRangeQuery(currentBaseUrl, startByte, endByte)
            } else {
                currentBaseUrl
            }
            try {
                val response = httpClient.get(requestUrl) {
                    if (!isGoogleVideo) {
                        header("Range", "bytes=$startByte-$endByte")
                    }
                    if (isGoogleVideo) {
                        header(HttpHeaders.UserAgent, youTubeClient.userAgentForUrl(currentBaseUrl))
                    } else if (external) {
                        header(HttpHeaders.UserAgent, SoundCloudClient.WEB_USER_AGENT)
                    }
                }
                if (response.status.isSuccess()) {
                    val bytes = response.bodyAsBytes()
                    if (!isGoogleVideo && response.status == HttpStatusCode.OK && startByte > 0L) {
                        val from = startByte.toInt().coerceAtMost(bytes.size)
                        val to = (endByte + 1L).toInt().coerceIn(from, bytes.size)
                        return if (from < to) bytes.copyOfRange(from, to) else ByteArray(0)
                    }
                    if (bytes.isNotEmpty() || attempt == maxAttempts) {
                        return bytes
                    }
                } else {
                    CoreLogger.w(
                        "MediaStreamClient",
                        "Range request failed (attempt $attempt/$maxAttempts) with HTTP ${response.status.value} for bytes=$startByte-$endByte"
                    )
                    if (isGoogleVideo && response.status == HttpStatusCode.Forbidden && attempt < maxAttempts) {
                        val refreshed = youTubeClient.refreshStreamUrl(
                            failedUrl = currentBaseUrl,
                            failedOffset = startByte,
                            allowFullReset = !didFullReset,
                            onFullReset = { didFullReset = true },
                        )
                        if (refreshed != null) {
                            currentBaseUrl = refreshed
                            continue
                        }
                    }
                    if (response.status.value in 400..499 && response.status.value != 408 && response.status.value != 429) {
                        return ByteArray(0)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CoreLogger.w(
                    "MediaStreamClient",
                    "Range request error (attempt $attempt/$maxAttempts) for bytes=$startByte-$endByte: ${e.message}"
                )
                if (attempt == maxAttempts) return ByteArray(0)
            }
            if (attempt < maxAttempts) {
                kotlinx.coroutines.delay(200L * attempt)
            }
        }
        return ByteArray(0)
    }

    suspend fun fetchImageBytes(url: String): ByteArray? {
        return try {
            val cleanUrl = if (!url.startsWith("http://") && !url.startsWith("https://")) "https://$url" else url
            val external = isExternalMediaUrl(cleanUrl)
            val httpClient = if (external) getExternalClient() else client
            httpClient.get(cleanUrl) {
                timeout {
                    requestTimeoutMillis = if (external) 15_000 else 6_000
                    connectTimeoutMillis = if (external) 10_000 else 4_000
                    socketTimeoutMillis = if (external) 15_000 else 6_000
                }
            }.bodyAsBytes()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CoreLogger.e("MediaStreamClient", "Ошибка загрузки изображения $url: ${e.message}", e)
            null
        }
    }

    /**
     * ⚡ Пакетное получение метаданных и ссылок прямого аудиопотока для списка треков (до 10 треков за раз)
     */
    suspend fun getBatchTrackDownloadInfo(
        trackIds: List<String>,
        quality: String = "1",
        customTimestamp: String? = null
    ): Map<String, BatchTrackDownloadInfo> {
        val limitedIds = trackIds.filter { it.isNotBlank() }.take(10)
        if (limitedIds.isEmpty()) return emptyMap()

        val timestamp = customTimestamp ?: (io.ktor.util.date.getTimeMillis() / 1000).toString()
        val param = limitedIds.joinToString(",")
        var batchUrl = context.trackSigner.signBatchUrl(param, quality, timestamp) ?: return emptyMap()

        if (batchUrl.contains("sign=")) {
            val urlParts = batchUrl.split("sign=")
            val baseUrl = urlParts[0]
            val sign = urlParts[1]
            val encodedSign = sign.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D")
            batchUrl = "${baseUrl}sign=$encodedSign"
        }

        return try {
            val response: HttpResponse = client.get(batchUrl) {
                applyAuthHeaders()
                headers["x-yandex-music-client"] = "YandexMusicWebNext/1.0.0"
                header("x-yandex-music-without-invocation-info", "1")
            }

            if (response.status.value !in 200..299) {
                CoreLogger.e("MediaStreamClient", "Ошибка get-file-info/batch: ${response.status}")
                return emptyMap()
            }

            val rawJson = response.bodyAsText()
            val batchResponse = context.json.decodeFromString<BatchDownloadResponse>(rawJson)
            val resultMap = mutableMapOf<String, BatchTrackDownloadInfo>()
            for (item in batchResponse.downloadInfos) {
                resultMap[item.trackId] = item
                if (!item.realId.isNullOrBlank()) {
                    resultMap[item.realId] = item
                }
            }
            resultMap
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            CoreLogger.e("MediaStreamClient", "Исключение при пакетном запросе ссылок: ${e.message}")
            emptyMap()
        }
    }

    suspend fun downloadTrackAudioFromInfo(info: BatchTrackDownloadInfo): DownloadedTrackAudio {
        val streamBytes: ByteArray = client.get(info.url).bodyAsBytes()
        val processedAudio = decryptAesCtr(streamBytes, io.ktor.util.hex(info.key), ByteArray(16))
        return DownloadedTrackAudio(processedAudio, info.codec, info.bitrate)
    }
}
