package io.github.youtubeextractor.stream

import io.github.youtubeextractor.api.AudioCodec
import io.github.youtubeextractor.api.AudioStream
import io.github.youtubeextractor.api.DownloadedAudio
import io.github.youtubeextractor.api.StreamProtocol
import io.github.youtubeextractor.api.YouTubeExtractionException
import io.github.youtubeextractor.api.YouTubeLogger
import io.github.youtubeextractor.innertube.UrlQueryUtils
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class YouTubeStreamDownloader(
    private val getHttpClient: () -> HttpClient,
    private val logger: YouTubeLogger? = null,
) {
    sealed interface ProbeResult {
        data class Ready(val contentLengthBytes: Long) : ProbeResult
        data object Forbidden : ProbeResult
        data object Failed : ProbeResult
    }

    suspend fun probeHttpsStream(
        stream: AudioStream,
        minProbeOffset: Long = 0L,
    ): ProbeResult {
        // YouTube CDN может отдавать 1-байтовую пробу 1048576-1048576 со статусом 200,
        // а реальный чанк за 1 MiB (1048576-1310719) отклонять HTTP 403 — поэтому проверяем окно строго за 1 MiB.
        val knownLength = stream.contentLengthBytes
        if (knownLength > ONE_MIB) {
            val start = minOf(maxOf(PROBE_PAST_1MB_OFFSET, minProbeOffset), knownLength - 1L)
            val end = minOf(start + PROBE_WINDOW_BYTES - 1L, knownLength - 1L)
            return probeRange(stream, start, end)
        }
        if (knownLength > 0L) {
            val start = minOf(minProbeOffset.coerceAtLeast(0L), knownLength - 1L)
            val end = minOf(start + PROBE_WINDOW_BYTES - 1L, knownLength - 1L)
            return probeRange(stream, start, end)
        }

        val initialResult = probeRange(stream, 0L, 0L)
        if (initialResult !is ProbeResult.Ready) return initialResult
        if (initialResult.contentLengthBytes > ONE_MIB) {
            val total = initialResult.contentLengthBytes
            val start = minOf(maxOf(PROBE_PAST_1MB_OFFSET, minProbeOffset), total - 1L)
            val end = minOf(start + PROBE_WINDOW_BYTES - 1L, total - 1L)
            return when (probeRange(stream, start, end)) {
                is ProbeResult.Ready -> initialResult
                ProbeResult.Forbidden -> ProbeResult.Forbidden
                ProbeResult.Failed -> ProbeResult.Failed
            }
        }
        return initialResult
    }

    private suspend fun probeRange(stream: AudioStream, start: Long, end: Long): ProbeResult {
        val probeUrl = UrlQueryUtils.upsertQueryParam(stream.url, "range", "$start-$end")
        val response = getHttpClient().get(probeUrl) {
            header(HttpHeaders.UserAgent, stream.userAgent)
        }
        if (response.status == HttpStatusCode.Forbidden) {
            logger?.log(
                YouTubeLogger.Level.WARN,
                TAG,
                "Проверка потока ${stream.clientName} (itag=${stream.itag}, range=$start-$end) вернула HTTP 403",
            )
            return ProbeResult.Forbidden
        }
        if (response.status.value in 400..499) {
            logger?.log(
                YouTubeLogger.Level.WARN,
                TAG,
                "Проверка потока ${stream.clientName} (itag=${stream.itag}, range=$start-$end) вернула HTTP ${response.status.value}",
            )
            return ProbeResult.Failed
        }
        if (!response.status.isSuccess()) {
            return ProbeResult.Failed
        }
        if (stream.contentLengthBytes > 0L) {
            return ProbeResult.Ready(stream.contentLengthBytes)
        }
        val contentRange = response.headers[HttpHeaders.ContentRange]
        if (contentRange != null && '/' in contentRange) {
            contentRange.substringAfterLast('/').trim().toLongOrNull()
                ?.takeIf { it > 0L }
                ?.let { return ProbeResult.Ready(it) }
        }
        val length = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.takeIf { it > 0L }
        return if (length != null) ProbeResult.Ready(length) else ProbeResult.Failed
    }

    suspend fun probeHttpsStreamSize(stream: AudioStream): Long? =
        (probeHttpsStream(stream) as? ProbeResult.Ready)?.contentLengthBytes

    suspend fun downloadRange(
        stream: AudioStream,
        startByte: Long,
        endByte: Long,
    ): ByteArray {
        val chunkUrl = UrlQueryUtils.upsertQueryParam(stream.url, "range", "$startByte-$endByte")
        val response = getHttpClient().get(chunkUrl) {
            header(HttpHeaders.UserAgent, stream.userAgent)
        }
        if (!response.status.isSuccess()) {
            throw HttpRangeException(response.status.value)
        }
        return response.bodyAsBytes()
    }

    suspend fun downloadHlsAudio(stream: AudioStream): DownloadedAudio {
        val masterResponse = getHttpClient().get(stream.url) {
            header(HttpHeaders.UserAgent, stream.userAgent)
        }
        if (!masterResponse.status.isSuccess()) {
            throw YouTubeExtractionException("HLS master HTTP ${masterResponse.status.value}")
        }
        val masterText = masterResponse.bodyAsText()
        val mediaUrl = selectAudioPlaylistFromMaster(masterText, stream.url)
            ?: (if ("#EXTINF:" in masterText) stream.url else null)
            ?: throw YouTubeExtractionException("В HLS манифесте не найдена аудиодорожка")

        val mediaText = if (mediaUrl == stream.url) {
            masterText
        } else {
            val mediaResponse = getHttpClient().get(mediaUrl) {
                header(HttpHeaders.UserAgent, stream.userAgent)
            }
            if (!mediaResponse.status.isSuccess()) {
                throw YouTubeExtractionException("HLS media HTTP ${mediaResponse.status.value}")
            }
            mediaResponse.bodyAsText()
        }

        val initUrl = EXT_X_MAP_URI_REGEX.find(mediaText)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?.let { resolveRelativeUrl(mediaUrl, it) }

        val segmentUrls = mediaText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolveRelativeUrl(mediaUrl, it) }
            .toList()

        if (segmentUrls.isEmpty()) {
            throw YouTubeExtractionException("Пустой HLS аудиоплейлист")
        }

        val allUrls = if (initUrl != null) listOf(initUrl) + segmentUrls else segmentUrls
        val semaphore = Semaphore(6)
        val chunks = coroutineScope {
            allUrls.map { segUrl ->
                async {
                    semaphore.withPermit {
                        val segResponse = getHttpClient().get(segUrl) {
                            header(HttpHeaders.UserAgent, stream.userAgent)
                        }
                        if (!segResponse.status.isSuccess()) {
                            throw YouTubeExtractionException("HLS сегмент HTTP ${segResponse.status.value}")
                        }
                        segResponse.bodyAsBytes()
                    }
                }
            }.awaitAll()
        }

        val totalBytes = chunks.sumOf { it.size }
        val result = ByteArray(totalBytes)
        var pos = 0
        for (chunk in chunks) {
            chunk.copyInto(result, destinationOffset = pos)
            pos += chunk.size
        }

        return DownloadedAudio(
            bytes = result,
            codec = AudioCodec.AAC,
            bitrateKbps = stream.bitrateKbps ?: 128,
            stream = stream.copy(contentLengthBytes = result.size.toLong()),
        )
    }

    suspend fun downloadHttpsAudio(
        initialStream: AudioStream,
        onRefreshOnForbidden: suspend (AudioStream, Long) -> AudioStream?,
    ): DownloadedAudio {
        var currentStream = initialStream
        var total = currentStream.contentLengthBytes.takeIf { it > 0L }
            ?: probeHttpsStreamSize(currentStream)
            ?: throw YouTubeExtractionException("Неизвестный размер аудиопотока (${currentStream.clientName})")

        var output = ByteArray(total.toInt())
        var offset = 0L
        var formatSwitches = 0

        while (offset < total) {
            val end = minOf(offset + CHUNK_BYTES - 1L, total - 1L)
            var chunk: ByteArray? = null
            var restarted = false

            for (attempt in 1..4) {
                try {
                    chunk = downloadRange(currentStream, offset, end)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HttpRangeException) {
                    if (e.statusCode == 403 && attempt < 4) {
                        val refreshed = onRefreshOnForbidden(currentStream, offset)
                        if (refreshed != null) {
                            if (refreshed.protocol == StreamProtocol.HLS) {
                                return downloadHlsAudio(refreshed)
                            }
                            if (refreshed.contentLengthBytes > 0L &&
                                refreshed.contentLengthBytes != total &&
                                formatSwitches < 2
                            ) {
                                currentStream = refreshed
                                total = refreshed.contentLengthBytes
                                output = ByteArray(total.toInt())
                                offset = 0L
                                formatSwitches++
                                restarted = true
                                break
                            }
                            currentStream = refreshed
                            continue
                        }
                    }
                    throw YouTubeExtractionException("Ошибка загрузки чанка YouTube: HTTP ${e.statusCode}", e)
                }
            }
            if (restarted) continue

            val bytes = chunk ?: break
            if (bytes.isEmpty()) break
            val copyLen = minOf(bytes.size, (total - offset).toInt())
            bytes.copyInto(output, destinationOffset = offset.toInt(), startIndex = 0, endIndex = copyLen)
            offset += copyLen
        }

        if (offset < total) {
            throw YouTubeExtractionException("Загружено $offset из $total байт аудиопотока")
        }

        return DownloadedAudio(
            bytes = output,
            codec = currentStream.codec,
            bitrateKbps = currentStream.bitrateKbps,
            stream = currentStream,
        )
    }

    internal fun selectAudioPlaylistFromMaster(masterText: String, masterUrl: String): String? {
        val audioLines = masterText.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in it }
            .toList()

        val preferred = audioLines
            .filterNot { "CHANNELS=\"6\"" in it }
            .ifEmpty { audioLines }
            .sortedByDescending { line ->
                when {
                    "GROUP-ID=\"234\"" in line || "GROUP-ID=\"141\"" in line -> 3
                    "GROUP-ID=\"140\"" in line || "DEFAULT=YES" in line -> 2
                    else -> 1
                }
            }
            .firstOrNull()

        val uri = preferred?.let { line ->
            HLS_URI_ATTR_REGEX.find(line)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        } ?: return null

        return resolveRelativeUrl(masterUrl, uri)
    }

    private fun resolveRelativeUrl(baseUrl: String, uri: String): String {
        if (uri.startsWith("http://") || uri.startsWith("https://")) return uri
        if (uri.startsWith("//")) return "https:$uri"
        val schemeEnd = baseUrl.indexOf("://")
        val authorityEnd = if (schemeEnd >= 0) baseUrl.indexOf('/', schemeEnd + 3) else -1
        val origin = if (authorityEnd >= 0) baseUrl.substring(0, authorityEnd) else baseUrl
        if (uri.startsWith("/")) return "$origin$uri"
        val lastSlash = baseUrl.lastIndexOf('/')
        val dir = if (lastSlash > schemeEnd + 2) baseUrl.substring(0, lastSlash + 1) else "$origin/"
        return "$dir$uri"
    }

    internal class HttpRangeException(val statusCode: Int) : Exception("HTTP $statusCode")

    companion object {
        private const val TAG = "StreamDownloader"
        private const val ONE_MIB = 1024L * 1024L
        private const val CHUNK_BYTES = 1024L * 1024L
        private const val PROBE_PAST_1MB_OFFSET = ONE_MIB + 64L * 1024L
        private const val PROBE_WINDOW_BYTES = 4096L
        private val HLS_URI_ATTR_REGEX = Regex("""URI="([^"]+)"""")
        private val EXT_X_MAP_URI_REGEX = Regex("""#EXT-X-MAP:[^\n]*URI="([^"]+)"""")
    }
}
