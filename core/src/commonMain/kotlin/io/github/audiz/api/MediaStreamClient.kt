package io.github.audiz.api

import io.github.audiz.core.CoreLogger
import io.github.audiz.core.parseTrackDownloadInfo
import io.github.audiz.models.BatchDownloadResponse
import io.github.audiz.models.BatchTrackDownloadInfo
import io.github.audiz.models.DownloadedTrackAudio
import io.github.audiz.models.TrackStreamMeta
import io.ktor.client.call.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException

internal fun isExternalCover(url: String): Boolean {
    val host = runCatching { io.ktor.http.Url(url).host.lowercase() }.getOrNull() ?: return false
    return listOf("ytimg.com", "ggpht.com", "googleusercontent.com", "sndcdn.com", "dzcdn.net", "scdn.co")
        .any { host == it || host.endsWith(".$it") }
}

/** Проверка настоящего HTTP 206 до расшифровки: смещённый чанк недопустим. */
internal fun validateMediaRangeResponse(
    statusCode: Int,
    contentRange: String?,
    startByte: Long,
    endByte: Long,
    byteCount: Int,
) {
    if (statusCode == 206) {
        val rangeMatch = contentRange?.let {
            Regex("(?i)^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$").find(it.trim())
        }
        val actualStart = rangeMatch?.groupValues?.get(1)?.toLongOrNull()
        val actualEnd = rangeMatch?.groupValues?.get(2)?.toLongOrNull()
        if (actualStart != startByte || actualEnd != endByte) {
            throw Exception("CDN вернул некорректный Content-Range '$contentRange' для $startByte-$endByte")
        }
    } else if (startByte != 0L) {
        throw Exception("CDN проигнорировал Range: HTTP $statusCode для диапазона $startByte-$endByte")
    }
    val expected = endByte - startByte + 1L
    if (expected > 0L && byteCount.toLong() != expected) {
        throw Exception("CDN вернул $byteCount из $expected байт для диапазона $startByte-$endByte")
    }
}

/**
 * CDN иногда отвечает HTTP 200 и отдаёт файл с нулевого байта, игнорируя Range.
 * Предварительная проверка YouTube такой ответ принимает, поэтому и основной
 * загрузчик обязан читать его согласованно: пропускаем startByte и берём ровно
 * запрошенный диапазон. Тело не загружается целиком в память и не повторяется
 * для каждого последующего чанка.
 */
internal suspend fun readRangeFromFullBody(
    channel: ByteReadChannel,
    startByte: Long,
    endByte: Long,
): ByteArray {
    require(startByte >= 0L && endByte >= startByte) { "Некорректный диапазон $startByte-$endByte" }
    val expected = endByte - startByte + 1L
    require(expected <= Int.MAX_VALUE) { "Слишком большой диапазон: $expected" }

    var skipRemaining = startByte
    val scratch = ByteArray(8192)
    while (skipRemaining > 0L) {
        val read = channel.readAvailable(scratch, 0, minOf(scratch.size.toLong(), skipRemaining).toInt())
        if (read < 0) throw Exception("CDN оборвал полный ответ после пропуска ${startByte - skipRemaining} из $startByte байт")
        if (read > 0) skipRemaining -= read.toLong()
    }

    val output = ByteArray(expected.toInt())
    var offset = 0
    while (offset < output.size) {
        val read = channel.readAvailable(output, offset, output.size - offset)
        if (read < 0) break
        if (read > 0) offset += read
    }
    if (offset != output.size) {
        throw Exception("CDN вернул $offset из ${output.size} байт полного HTTP 200 ответа")
    }
    return output
}

class MediaStreamClient(
    private val context: ApiSessionContext
) {
    private val client get() = context.client
    private val catalogClient get() = io.github.audiz.network.CatalogNetwork.media(client)

    private fun HttpRequestBuilder.applyAuthHeaders() {
        with(context) { applyAuthHeaders() }
    }

    suspend fun downloadTrackAudio(
        trackId: String,
        quality: String = "1",
        customTimestamp: String? = null
    ): DownloadedTrackAudio {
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
            val streamBytes = readCompleteAudioResponse(client.get(parsedInfo.url))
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

    /**
     * Сохраняем Range при перенаправлениях CDN. Лимит в пять переходов защищает от циклов.
     */
    private suspend fun getWithRedirects(
        url: String,
        startByte: Long,
        endByte: Long,
        hop: Int = 0,
        userAgent: String? = null,
        external: Boolean = true,
    ): HttpResponse {
        val resp = (if (external) catalogClient else client).get(url) {
            header("Range", "bytes=$startByte-$endByte")
            header("User-Agent", userAgent ?: MEDIA_UA)
            header("Accept", "*/*")
            header("Accept-Encoding", "identity")
            if ("googlevideo.com" in url) header("Referer", "https://www.youtube.com/")
            else if ("dzcdn.net" in url) header("Referer", "https://www.deezer.com/")
            timeout {
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 8_000
                socketTimeoutMillis = 20_000
            }
        }
        val loc = resp.headers["Location"]
        if (resp.status.value in 301..303 || resp.status.value in 307..308) {
            if (loc.isNullOrBlank() || hop >= 5) {
                CoreLogger.d("MediaStreamClient", "Редирект без Location (hop=$hop, HTTP ${resp.status.value})")
                return resp
            }
            val target = resolveRedirectTarget(url, loc)
            CoreLogger.d("MediaStreamClient", "Редирект ${resp.status.value} (hop=${hop + 1})")
            return getWithRedirects(target, startByte, endByte, hop + 1, userAgent, external)
        }
        return resp
    }

    /**
     * Полный GET для скачивания внешнего файла. Общий клиент намеренно не
     * следует редиректам сам, поэтому проходим их здесь так же, как в Range-пути.
     * Авторизационные заголовки Яндекса на чужие хосты не добавляются.
     */
    private suspend fun getCompleteWithRedirects(
        url: String,
        hop: Int = 0,
        userAgent: String? = null,
    ): HttpResponse {
        val resp = catalogClient.get(url) {
            header("User-Agent", userAgent ?: MEDIA_UA)
            header("Accept", "*/*")
            header("Accept-Encoding", "identity")
            if ("googlevideo.com" in url) header("Referer", "https://www.youtube.com/")
            else if ("dzcdn.net" in url) header("Referer", "https://www.deezer.com/")
            timeout {
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 8_000
                socketTimeoutMillis = 20_000
            }
        }
        val loc = resp.headers["Location"]
        if (resp.status.value in 301..303 || resp.status.value in 307..308) {
            if (loc.isNullOrBlank() || hop >= 5) {
                CoreLogger.d("MediaStreamClient", "Полный GET: редирект без Location или лимит (hop=$hop, HTTP ${resp.status.value})")
                return resp
            }
            val target = resolveRedirectTarget(url, loc)
            CoreLogger.d("MediaStreamClient", "Полный GET: редирект ${resp.status.value} (hop=${hop + 1})")
            return getCompleteWithRedirects(target, hop + 1, userAgent)
        }
        return resp
    }

    private companion object {
        const val MEDIA_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }

    /** Location может быть полным URL, абсолютным путём (/…) или относительным. */
    private fun resolveRedirectTarget(base: String, location: String): String {
        if (location.startsWith("http://") || location.startsWith("https://")) return location
        val scheme = base.substringBefore("://") + "://"
        val authority = base.removePrefix(scheme).takeWhile { it != '/' }
        return if (location.startsWith("/")) scheme + authority + location
        else scheme + authority + "/" + location
    }

    suspend fun fetchEncryptedRange(
        directUrl: String,
        startByte: Long,
        endByte: Long,
        userAgent: String? = null,
        external: Boolean = false,
    ): ByteArray {
        val resp = getWithRedirects(directUrl, startByte, endByte, userAgent = userAgent, external = external)
        // 416 (Requested Range Not Satisfiable) — реальный конец файла ближе,
        // чем обещала мета: возвращаем пусто, плеер корректно увидит EOF.
        if (resp.status.value == 416) return ByteArray(0)
        if (resp.status.value !in 200..299) {
            resp.bodyAsChannel().cancel(null)
            throw MediaRangeException(resp.status.value, startByte, endByte)
        }
        val contentRange = resp.headers["Content-Range"]
        if (resp.status.value == 200) {
            val channel = resp.bodyAsChannel()
            val bytes = readRangeFromFullBody(channel, startByte, endByte)
            // Нужные байты уже получены: не докачиваем остаток полного файла.
            channel.cancel(null)
            CoreLogger.d(
                "MediaStreamClient",
                "Range $startByte-$endByte → HTTP 200 (Range проигнорирован), " +
                    "точно извлечено ${bytes.size} байт",
            )
            return bytes
        }
        val bytes = resp.bodyAsBytes()
        // Короткий или смещённый чанк нельзя подсовывать MediaPlayer: после
        // BF_CBC_STRIPE он сдвигает аудио и звучит как прерывистый голос/бит.
        validateMediaRangeResponse(resp.status.value, contentRange, startByte, endByte, bytes.size)
        CoreLogger.d(
            "MediaStreamClient",
            "Range $startByte-$endByte → HTTP ${resp.status.value}, ${bytes.size} байт, Content-Range=$contentRange",
        )
        return bytes
    }

    suspend fun fetchImageBytes(url: String): ByteArray? {
        val cleanUrl = if (!url.startsWith("http://") && !url.startsWith("https://")) "https://$url" else url
        // Чередуем стратегии, чтобы ни один вид сбоя не оставил обложку пустой:
        // 0/2 — основной хост, 1/3 — запасной узел CDN (e-cdns-images ↔ cdns-images);
        // 0/1 — полные браузерные заголовки (анти-403), 2/3 — минимальные
        // (на случай фильтра VPN, режущего Referer/Accept). Код ответа проверяем:
        // тело ошибки (403/5xx) больше не считается «картинкой» и не глушит ретрай.
        val external = isExternalCover(cleanUrl)
        val attempts = if (external && alternateCdnHost(cleanUrl) == cleanUrl) 2 else 4
        repeat(attempts) { attempt ->
            val attemptUrl = if (attempt % 2 == 1) alternateCdnHost(cleanUrl) else cleanUrl
            try {
                val images = if (external) io.github.audiz.network.CatalogNetwork.images else client
                val resp = images.get(attemptUrl) {
                    timeout {
                        requestTimeoutMillis = if (external) 15_000 else 6_000
                        connectTimeoutMillis = if (external) 10_000 else 4_000
                        socketTimeoutMillis = requestTimeoutMillis
                    }
                    header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
                    if (attempt < 2) {
                        header("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
                        if ("dzcdn.net" in attemptUrl) header("Referer", "https://www.deezer.com/")
                    }
                }
                if (resp.status.value in 200..299) {
                    val bytes = resp.bodyAsBytes()
                    if (bytes.isNotEmpty()) return bytes
                } else {
                    CoreLogger.d("MediaStreamClient", "Обложка: HTTP ${resp.status.value}")
                    if (resp.status.value == 404 && alternateCdnHost(cleanUrl) == cleanUrl) return null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == attempts - 1) {
                    CoreLogger.d("MediaStreamClient", "Ошибка загрузки обложки: ${e::class.simpleName}")
                }
            }
            if (attempt < attempts - 1) kotlinx.coroutines.delay(if (attempt == 0) 300L else 600L)
        }
        return null
    }

    /** Запасной узел CDN Deezer: у e-cdns-images бывают мёртвые edge-серверы. */
    private fun alternateCdnHost(url: String): String = when {
        "e-cdns-images.dzcdn.net" in url -> url.replace("e-cdns-images.dzcdn.net", "cdns-images.dzcdn.net")
        "cdns-images.dzcdn.net" in url -> url.replace("cdns-images.dzcdn.net", "e-cdns-images.dzcdn.net")
        else -> url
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

    private suspend fun readCompleteAudioResponse(response: HttpResponse): ByteArray {
        if (response.status.value !in 200..299) {
            val detail = runCatching { response.bodyAsText() }.getOrDefault("")
                .replace(Regex("\\s+"), " ").take(160)
            throw Exception("CDN вернул HTTP ${response.status.value}" + if (detail.isBlank()) "" else ": $detail")
        }
        val bytes = response.bodyAsBytes()
        val declared = response.headers["Content-Length"]?.toLongOrNull()
        if (declared != null && declared >= 0L && declared != bytes.size.toLong()) {
            throw Exception("Обрыв скачивания: получено ${bytes.size} из $declared байт")
        }
        if (bytes.isEmpty()) throw Exception("CDN вернул пустой аудиоответ")
        return bytes
    }

    suspend fun downloadTrackAudioFromInfo(info: BatchTrackDownloadInfo): DownloadedTrackAudio {
        val streamBytes = readCompleteAudioResponse(client.get(info.url))
        val processedAudio = decryptAesCtr(streamBytes, io.ktor.util.hex(info.key), ByteArray(16))
        return DownloadedTrackAudio(processedAudio, info.codec, info.bitrate)
    }

    /** Прямая загрузка байтов по URL (внешние источники, без яндекс-заголовков). */
    suspend fun fetchBytes(url: String, userAgent: String? = null): ByteArray {
        var lastError: Exception? = null
        repeat(2) { attempt ->
            val response = try {
                getCompleteWithRedirects(url, userAgent = userAgent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                null
            }

            if (response != null) {
                // HTTP 403/404 не маскируем повтором: 403 обрабатывает fresh-resolve
                // того же выбранного источника на уровне MusicRepository.
                if (response.status.value !in 200..299) {
                    return readCompleteAudioResponse(response)
                }
                try {
                    return readCompleteAudioResponse(response)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // SSL EOF и обрыв тела ответа могут быть единичным сбоем VPN/CDN.
                    lastError = e
                }
            }
            if (attempt == 0) kotlinx.coroutines.delay(250L)
        }
        throw lastError ?: Exception("Не удалось скачать аудио")
    }

    /** Размер файла по Range-запросу (для аудиозамен FckCensor без get-file-info). */
    suspend fun fetchContentSize(url: String): Long? {
        val resp = getWithRedirects(url, 0L, 0L)
        return when (resp.status) {
            HttpStatusCode.PartialContent ->
                resp.headers["Content-Range"]?.substringAfterLast('/')?.trim()?.toLongOrNull()
            HttpStatusCode.OK -> resp.headers["Content-Length"]?.toLongOrNull()
            else -> null
        }
    }
}

class MediaRangeException(val status: Int, start: Long, end: Long) :
    Exception("HTTP $status для диапазона $start-$end")
