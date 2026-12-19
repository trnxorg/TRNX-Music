package io.github.audiz.sync

import io.github.audiz.TrackFileWriter
import io.github.audiz.currentTimeMillis
import io.github.audiz.models.*
import io.github.audiz.util.runCatchingCancellable
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.utils.io.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

private fun createYamSyncHttpClient(): HttpClient {
    val jsonConfig = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    return HttpClient {
        followRedirects = true
        expectSuccess = false
        install(ContentNegotiation) {
            json(jsonConfig)
        }
        // Без таймаутов iOS ждал ответа до 60 секунд, прежде чем сообщить о проблеме
        install(HttpTimeout) {
            connectTimeoutMillis = 6_000
            socketTimeoutMillis = 30_000
        }
    }
}

class YamSyncClient(private val httpClient: HttpClient = createYamSyncHttpClient()) {
    suspend fun ping(ip: String, port: Int): Result<YamSyncDevice> = runCatchingCancellable {
        val response = httpClient.get("http://$ip:$port/yamsync/v1/ping")
        if (response.status.isSuccess()) {
            response.body<YamSyncDevice>()
        } else {
            error("HTTP ${response.status}")
        }
    }

    suspend fun pair(ip: String, port: Int, token: String, localDevice: YamSyncDevice): Result<YamSyncDevice> = runCatchingCancellable {
        val response = httpClient.post("http://$ip:$port/yamsync/v1/pair") {
            timeout { requestTimeoutMillis = 15_000 }
            header("X-YamSync-Token", token)
            contentType(ContentType.Application.Json)
            setBody(localDevice)
        }
        if (response.status.isSuccess()) {
            response.body<YamSyncDevice>()
        } else {
            error("Pairing rejected: HTTP ${response.status}")
        }
    }

    suspend fun fetchManifest(ip: String, port: Int, token: String): Result<YamSyncManifest> = runCatchingCancellable {
        val response = httpClient.get("http://$ip:$port/yamsync/v1/manifest") {
            header("X-YamSync-Token", token)
        }
        if (response.status.isSuccess()) {
            response.body<YamSyncManifest>()
        } else {
            error("Failed to fetch manifest: HTTP ${response.status}")
        }
    }

    suspend fun exchangeManifests(ip: String, port: Int, token: String, localManifest: YamSyncManifest): Result<YamSyncManifest> = runCatchingCancellable {
        val response = httpClient.post("http://$ip:$port/yamsync/v1/manifest") {
            header("X-YamSync-Token", token)
            contentType(ContentType.Application.Json)
            setBody(localManifest)
        }
        if (response.status.isSuccess()) {
            response.body<YamSyncManifest>()
        } else {
            error("Failed to exchange manifests: HTTP ${response.status}")
        }
    }

    /**
     * Потоковая загрузка аудиофайла: данные пишутся в [writer] кусками по 128 КБ,
     * прогресс отправляется в UI. Возвращает размер файла в байтах.
     */
    suspend fun downloadTrackToFile(
        ip: String,
        port: Int,
        token: String,
        track: YamSyncTrack,
        writer: TrackFileWriter,
        onProgress: (YamSyncTransferProgress) -> Unit
    ): Result<Long> = runCatchingCancellable {
        var downloaded = 0L
        val startedAt = currentTimeMillis()
        YamSyncDiagnostics.record("http_file_request", "file" to track.fileName, "manifestBytes" to track.fileSize)
        try {
            httpClient.prepareGet("http://$ip:$port/yamsync/v1/file") {
                // Совместимость с iOS-сервером: пробелы передаём как %20, буквальный плюс — как %2B.
                url {
                    encodedParameters.append("name", track.fileName.encodeURLQueryComponent(encodeFull = true, spaceToPlus = false))
                    encodedParameters.append("hash", track.checksum.encodeURLQueryComponent(encodeFull = true, spaceToPlus = false))
                }
                header("X-YamSync-Token", token)
            }.execute { response ->
                YamSyncDiagnostics.record(
                    "http_file_response", "file" to track.fileName,
                    "status" to response.status.value, "contentLength" to response.contentLength(),
                    "manifestBytes" to track.fileSize, "contentType" to response.contentType()
                )
                if (!response.status.isSuccess()) {
                    error("Download error: HTTP ${response.status}")
                }

                val totalBytes = response.contentLength() ?: track.fileSize
                val channel: ByteReadChannel = response.bodyAsChannel()
                val buffer = ByteArray(128 * 1024)

                var lastTime = currentTimeMillis()
                var lastDownloaded = 0L

                while (!channel.isClosedForRead) {
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read <= 0) break
                    writer.write(buffer, read)
                    downloaded += read

                    val now = currentTimeMillis()
                    val timeDiff = now - lastTime
                    if (timeDiff >= 400) {
                        val speed = ((downloaded - lastDownloaded) * 1000L) / timeDiff
                        lastTime = now
                        lastDownloaded = downloaded
                        onProgress(
                            YamSyncTransferProgress(
                                fileName = track.fileName,
                                trackTitle = "${track.artist} — ${track.title}",
                                bytesTransferred = downloaded,
                                totalBytes = totalBytes,
                                speedBytesPerSec = speed,
                                isCompleted = false
                            )
                        )
                    }
                }
                YamSyncDiagnostics.record(
                    "http_file_body_finished", "file" to track.fileName,
                    "receivedBytes" to downloaded, "expectedBytes" to totalBytes,
                    "sizeMatches" to (totalBytes <= 0 || downloaded == totalBytes),
                    "manifestSizeMatches" to (track.fileSize <= 0 || downloaded == track.fileSize),
                    "channelClosed" to channel.isClosedForRead,
                    "channelFailure" to channel.closedCause?.let { it::class.simpleName }
                )
                writer.close()
                YamSyncDiagnostics.record(
                    "file_writer_closed", "file" to track.fileName,
                    "receivedBytes" to downloaded, "elapsedMs" to (currentTimeMillis() - startedAt)
                )
                downloaded
            }
        } catch (e: Throwable) {
            try {
                writer.abort()
            } catch (cleanupError: Throwable) {
                if (cleanupError is CancellationException) throw cleanupError
                YamSyncDiagnostics.record("file_abort_failed", "file" to track.fileName, "errorType" to cleanupError::class.simpleName)
            }
            YamSyncDiagnostics.record(
                "file_transfer_failed", "file" to track.fileName, "receivedBytes" to downloaded,
                "manifestBytes" to track.fileSize, "errorType" to e::class.simpleName,
                "cancelled" to (e is CancellationException), "elapsedMs" to (currentTimeMillis() - startedAt)
            )
            throw e
        }
    }.also { result ->
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw error
    }

    suspend fun sendMerge(ip: String, port: Int, token: String, payload: YamSyncMergePayload): Result<Unit> = runCatchingCancellable {
        val response = httpClient.post("http://$ip:$port/yamsync/v1/merge") {
            header("X-YamSync-Token", token)
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        if (!response.status.isSuccess()) {
            error("Merge push rejected: HTTP ${response.status}")
        }
    }

    suspend fun exchangeWaveProfile(
        ip: String,
        port: Int,
        token: String,
        payload: YamSyncWaveProfilePayload,
    ): Result<YamSyncWaveProfilePayload> = runCatchingCancellable {
        val response = httpClient.post("http://$ip:$port/yamsync/v1/wave-profile") {
            header("X-YamSync-Token", token)
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        if (response.status == HttpStatusCode.NotFound) {
            error("UNSUPPORTED_WAVE_PROFILE_SYNC")
        }
        if (response.status == HttpStatusCode.Forbidden) error("WAVE_PROFILE_DISABLED")
        if (!response.status.isSuccess()) {
            error("Wave profile exchange rejected: HTTP ${response.status}")
        }
        response.body()
    }

    suspend fun notifyDisconnect(ip: String, port: Int, token: String): Result<Unit> = runCatchingCancellable {
        if (port <= 0 || ip.isBlank()) return@runCatchingCancellable
        withTimeout(1500) {
            httpClient.post("http://$ip:$port/yamsync/v1/disconnect") {
                header("X-YamSync-Token", token)
            }
        }
        Unit
    }
}
