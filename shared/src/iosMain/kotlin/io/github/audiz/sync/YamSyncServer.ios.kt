@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.audiz.sync

import io.github.audiz.DispatcherIO
import io.github.audiz.core.constantTimeEquals
import io.github.audiz.models.YamSyncDevice
import io.github.audiz.models.YamSyncManifest
import io.github.audiz.models.YamSyncMergePayload
import io.github.audiz.models.YamSyncWaveProfilePayload
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import platform.posix.*
import platform.Foundation.*
import io.github.audiz.util.AppLogger

private val syncJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

private fun htons(port: UShort): UShort {
    val p = port.toInt()
    return (((p and 0xFF) shl 8) or ((p shr 8) and 0xFF)).toUShort()
}

private fun ntohs(port: UShort): UShort = htons(port)

/** Максимальный размер тела запроса (манифест, слияние плейлистов). */
private const val MAX_REQUEST_BODY = 32 * 1024 * 1024

/** Сколько живёт кеш списка разрешённых к отдаче файлов. */
private const val ALLOWED_FILES_TTL_MS = 30_000L

/** Включить SO_NOSIGPIPE: запись в закрытый собеседником сокет вернёт ошибку, а не завершит приложение. */
private fun disableSigPipe(fd: Int) {
    memScoped {
        val optVal = alloc<IntVar>()
        optVal.value = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, optVal.ptr, sizeOf<IntVar>().toUInt())
    }
}

/** Отправить буфер целиком. false — собеседник закрыл соединение или произошла ошибка сети. */
private fun sendAll(fd: Int, bytes: ByteArray, length: Int = bytes.size): Boolean {
    if (length <= 0) return true
    var offset = 0
    bytes.usePinned { pinned ->
        while (offset < length) {
            val sent = send(fd, pinned.addressOf(offset), (length - offset).toULong(), 0)
            if (sent <= 0) return false
            offset += sent.toInt()
        }
    }
    return true
}

/** Набор имён файлов и контрольных сумм, которые разрешено отдавать (для проверки за O(1)). */
private class AllowedFiles(val createdAtMs: Long, val fileNames: Set<String>, val checksums: Set<String>)

actual class YamSyncServer actual constructor(
    private val initialPort: Int,
    private val token: String,
    private val localDevice: YamSyncDevice,
    private val getManifest: () -> YamSyncManifest,
    private val resolveFilePath: (fileName: String, checksum: String) -> String?,
    private val onMergeReceived: (YamSyncMergePayload) -> Unit,
    private val onClientConnected: (YamSyncDevice) -> Unit,
    private val onManifestReceived: ((YamSyncManifest) -> Unit)?,
    private val onClientDisconnected: (() -> Unit)?,
    private val onWaveProfileExchange: ((YamSyncWaveProfilePayload) -> YamSyncWaveProfilePayload?)?,
) {
    private var serverFd: Int = -1
    private var activePort: Int = 0
    private var running: Boolean = false
    private val serverScope = CoroutineScope(DispatcherIO + SupervisorJob())
    private val allowedFilesCache = kotlin.concurrent.AtomicReference<AllowedFiles?>(null)

    actual val port: Int get() = activePort
    actual val isRunning: Boolean get() = running && serverFd >= 0

    actual fun start(): Int {
        if (running && serverFd >= 0) return activePort

        // Страховка на уровне процесса: без этого обрыв соединения во время отдачи файла завершает приложение
        signal(SIGPIPE, SIG_IGN)

        val fd = socket(AF_INET, SOCK_STREAM, 0)
        if (fd < 0) {
            AppLogger.e("YamSyncServer", "⚡ [YamSyncServer iOS] Ошибка создания сокета")
            return 0
        }
        disableSigPipe(fd)

        // SO_REUSEADDR
        memScoped {
            val optVal = alloc<IntVar>()
            optVal.value = 1
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, optVal.ptr, sizeOf<IntVar>().toUInt())
        }

        memScoped {
            val serverAddr = alloc<sockaddr_in>()
            serverAddr.sin_family = AF_INET.toUByte()
            serverAddr.sin_addr.s_addr = INADDR_ANY
            serverAddr.sin_port = htons(initialPort.toUShort())

            var bindRes = bind(fd, serverAddr.ptr.reinterpret(), sizeOf<sockaddr_in>().toUInt())
            if (bindRes != 0) {
                serverAddr.sin_port = 0u
                bindRes = bind(fd, serverAddr.ptr.reinterpret(), sizeOf<sockaddr_in>().toUInt())
            }

            if (bindRes != 0) {
                AppLogger.e("YamSyncServer", "⚡ [YamSyncServer iOS] Ошибка bind: $bindRes")
                close(fd)
                return 0
            }

            val len = alloc<socklen_tVar>()
            len.value = sizeOf<sockaddr_in>().toUInt()
            getsockname(fd, serverAddr.ptr.reinterpret(), len.ptr)
            activePort = ntohs(serverAddr.sin_port).toInt()
        }

        if (listen(fd, 10) != 0) {
            AppLogger.e("YamSyncServer", "⚡ [YamSyncServer iOS] Ошибка listen")
            close(fd)
            return 0
        }

        serverFd = fd
        running = true
        AppLogger.i("YamSyncServer", "⚡ [YamSyncServer iOS] Запущен на порту $activePort (токен: $token)")

        serverScope.launch(DispatcherIO) {
            while (running && serverFd >= 0) {
                val clientFd = accept(serverFd, null, null)
                if (clientFd >= 0) {
                    disableSigPipe(clientFd)
                    launch(DispatcherIO) {
                        handleClient(clientFd)
                    }
                } else {
                    if (!running) break
                    delay(50)
                }
            }
        }

        return activePort
    }

    actual fun stop() {
        running = false
        if (serverFd >= 0) {
            close(serverFd)
            serverFd = -1
        }
        serverScope.cancel()
        AppLogger.d("YamSyncServer", "⚡ [YamSyncServer iOS] Остановлен")
    }

    private fun handleClient(clientFd: Int) {
        try {
            val requestStr = readRequest(clientFd) ?: return
            val firstLine = requestStr.substringBefore("\r\n").substringBefore("\n")
            val parts = firstLine.split(" ")
            if (parts.size < 2) return

            val method = parts[0].uppercase()
            val rawUri = parts[1]
            val path = rawUri.substringBefore("?")
            val queryString = rawUri.substringAfter("?", "")

            if (method == "OPTIONS") {
                sendResponse(clientFd, 204, "No Content", emptyMap(), ByteArray(0))
                return
            }

            val headers = parseHeaders(requestStr)
            val queryParams = parseQuery(queryString)
            val clientToken = headers["x-yamsync-token"] ?: queryParams["token"]

            if (path != "/yamsync/v1/ping" && !constantTimeEquals(clientToken, token)) {
                val err = """{"error":"Unauthorized"}""".encodeToByteArray()
                sendResponse(clientFd, 401, "Unauthorized", mapOf("Content-Type" to "application/json"), err)
                return
            }

            when (path) {
                "/yamsync/v1/ping" -> {
                    val body = syncJson.encodeToString(YamSyncDevice.serializer(), localDevice).encodeToByteArray()
                    sendResponse(clientFd, 200, "OK", mapOf("Content-Type" to "application/json"), body)
                }

                "/yamsync/v1/pair" -> {
                    val bodyStr = requestStr.substringAfter("\r\n\r\n", "")
                    if (bodyStr.isNotBlank()) {
                        try {
                            val clientDev = syncJson.decodeFromString(YamSyncDevice.serializer(), bodyStr)
                            onClientConnected(clientDev)
                        } catch (t: Throwable) {
                            AppLogger.e("YamSyncServer", "⚡ [YamSyncServer iOS] Ошибка декодирования client device: ${t.message}", t)
                        }
                    }
                    val body = syncJson.encodeToString(YamSyncDevice.serializer(), localDevice).encodeToByteArray()
                    sendResponse(clientFd, 200, "OK", mapOf("Content-Type" to "application/json"), body)
                }

                "/yamsync/v1/manifest" -> {
                    if (method == "POST") {
                        val bodyStr = requestStr.substringAfter("\r\n\r\n", "")

                        if (bodyStr.isNotBlank()) {
                            try {
                                val clientManifest = syncJson.decodeFromString(YamSyncManifest.serializer(), bodyStr)
                                onManifestReceived?.invoke(clientManifest)
                            } catch (t: Throwable) {
                                AppLogger.e("YamSyncServer", "⚡ [YamSyncServer iOS] Ошибка декодирования client manifest: ${t.message}", t)
                            }
                        }
                    }

                    val manifest = getManifest()
                    val body = syncJson.encodeToString(YamSyncManifest.serializer(), manifest).encodeToByteArray()
                    sendResponse(clientFd, 200, "OK", mapOf("Content-Type" to "application/json"), body)
                }

                "/yamsync/v1/file" -> {
                    val fileName = queryParams["name"] ?: ""
                    val checksum = queryParams["hash"] ?: ""

                    // Защита от Path Traversal (CWE-22 / РБПО):
                    // Отклоняем запросы с относительными переходами, слэшами или пустым именем
                    if (fileName.isBlank() || fileName.contains("..") || fileName.startsWith("/") || fileName.startsWith("\\") || (fileName.length >= 2 && fileName[1] == ':')) {
                        val err = """{"error":"Invalid file name"}""".encodeToByteArray()
                        sendResponse(clientFd, 400, "Bad Request", mapOf("Content-Type" to "application/json"), err)
                        return
                    }

                    val safeFileName = fileName.substringAfterLast('/').substringAfterLast('\\')
                    val filePath = resolveFilePath(safeFileName, checksum)

                    if (filePath.isNullOrBlank()) {
                        val err = """{"error":"File not found"}""".encodeToByteArray()
                        sendResponse(clientFd, 404, "Not Found", mapOf("Content-Type" to "application/json"), err)
                        return
                    }

                    val fileManager = NSFileManager.defaultManager
                    if (!fileManager.fileExistsAtPath(filePath)) {
                        val err = """{"error":"File not found on disk"}""".encodeToByteArray()
                        sendResponse(clientFd, 404, "Not Found", mapOf("Content-Type" to "application/json"), err)
                        return
                    }

                    // Защита от утечки произвольных файлов: отдавать разрешено только треки из манифеста раздачи.
                    // Список кешируется, чтобы не сканировать всю медиатеку на каждый запрошенный трек.
                    val allowed = allowedFiles()
                    val isAllowedFile = filePath.substringAfterLast('/').lowercase() in allowed.fileNames ||
                        safeFileName.lowercase() in allowed.fileNames ||
                        (checksum.isNotBlank() && checksum.lowercase() in allowed.checksums)

                    if (!isAllowedFile) {
                        val err = """{"error":"Access denied"}""".encodeToByteArray()
                        sendResponse(clientFd, 403, "Forbidden", mapOf("Content-Type" to "application/json"), err)
                        return
                    }

                    streamIosFile(clientFd, filePath, headers["range"])
                }

                "/yamsync/v1/merge" -> {
                    val bodyStr = requestStr.substringAfter("\r\n\r\n", "")
                    try {
                        val payload = syncJson.decodeFromString(YamSyncMergePayload.serializer(), bodyStr)
                        onMergeReceived(payload)
                        val ok = """{"status":"ok"}""".encodeToByteArray()
                        sendResponse(clientFd, 200, "OK", mapOf("Content-Type" to "application/json"), ok)
                    } catch (t: Throwable) {
                        val err = """{"error":"${t.message}"}""".encodeToByteArray()
                        sendResponse(clientFd, 400, "Bad Request", mapOf("Content-Type" to "application/json"), err)
                    }
                }

                "/yamsync/v1/wave-profile" -> {
                    val handler = onWaveProfileExchange
                    if (handler == null) {
                        val err = """{"error":"Not Found"}""".encodeToByteArray()
                        sendResponse(clientFd, 404, "Not Found", mapOf("Content-Type" to "application/json"), err)
                    } else {
                        val bodyStr = requestStr.substringAfter("\r\n\r\n", "")
                        try {
                            val incoming = syncJson.decodeFromString(YamSyncWaveProfilePayload.serializer(), bodyStr)
                            val reply = handler(incoming)
                            if (reply == null) {
                                sendResponse(clientFd, 403, "Forbidden", emptyMap(), ByteArray(0))
                            } else {
                                val body = syncJson.encodeToString(YamSyncWaveProfilePayload.serializer(), reply).encodeToByteArray()
                                sendResponse(clientFd, 200, "OK", mapOf("Content-Type" to "application/json"), body)
                            }
                        } catch (t: Throwable) {
                            val err = """{"error":"${t.message}"}""".encodeToByteArray()
                            sendResponse(clientFd, 400, "Bad Request", mapOf("Content-Type" to "application/json"), err)
                        }
                    }
                }

                "/yamsync/v1/disconnect" -> {
                    onClientDisconnected?.invoke()
                    val ok = """{"status":"disconnected"}""".encodeToByteArray()
                    sendResponse(clientFd, 200, "OK", mapOf("Content-Type" to "application/json"), ok)
                }

                else -> {
                    val err = """{"error":"Not Found"}""".encodeToByteArray()
                    sendResponse(clientFd, 404, "Not Found", mapOf("Content-Type" to "application/json"), err)
                }
            }
        } catch (_: Throwable) {
        } finally {
            close(clientFd)
        }
    }

    private fun streamIosFile(clientFd: Int, filePath: String, rangeHeader: String?) {
        val fileHandle = NSFileHandle.fileHandleForReadingAtPath(filePath) ?: return
        val totalLen = fileHandle.seekToEndOfFile().toLong()
        if (totalLen <= 0L) {
            sendResponse(clientFd, 200, "OK", mapOf("Content-Length" to "0"), ByteArray(0))
            return
        }

        var start = 0L
        var end = totalLen - 1L

        val isRange = if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
            val rangeVal = rangeHeader.removePrefix("bytes=").trim()
            val rParts = rangeVal.split("-")
            val rStart = rParts.getOrNull(0)?.toLongOrNull()
            val rEnd = rParts.getOrNull(1)?.toLongOrNull()
            if (rStart != null && (rStart < 0L || rStart >= totalLen)) {
                sendResponse(clientFd, 416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$totalLen"), ByteArray(0))
                return
            }
            if (rStart != null) start = rStart
            if (rEnd != null) {
                if (rEnd < start) {
                    sendResponse(clientFd, 416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$totalLen"), ByteArray(0))
                    return
                }
                end = minOf(rEnd, totalLen - 1L)
            }
            true
        } else false

        val contentLen = (end - start + 1L).coerceAtLeast(0L)
        val statusCode = if (isRange) 206 else 200
        val statusText = if (isRange) "Partial Content" else "OK"

        val headers = mutableMapOf(
            "Content-Type" to "audio/octet-stream",
            "Content-Length" to contentLen.toString(),
            "Accept-Ranges" to "bytes"
        )
        if (isRange) {
            headers["Content-Range"] = "bytes $start-$end/$totalLen"
        }

        val headerBuilder = StringBuilder()
        headerBuilder.append("HTTP/1.1 $statusCode $statusText\r\n")
        headerBuilder.append("Access-Control-Allow-Origin: *\r\n")
        headerBuilder.append("Connection: close\r\n")
        for ((k, v) in headers) {
            headerBuilder.append("$k: $v\r\n")
        }
        headerBuilder.append("\r\n")

        if (!sendAll(clientFd, headerBuilder.toString().encodeToByteArray())) {
            fileHandle.closeFile()
            return
        }

        fileHandle.seekToFileOffset(start.toULong())
        var remaining = contentLen
        val chunkSize = 64 * 1024L

        while (remaining > 0L) {
            val toRead = kotlin.math.min(chunkSize, remaining).toULong()
            val data = fileHandle.readDataOfLength(toRead)
            if (data.length.toLong() == 0L) break

            val dataLen = data.length.toInt()
            val bytes = data.bytes?.let { ptr ->
                ptr.readBytes(dataLen)
            } ?: break

            // Собеседник закрыл соединение (отмена, таймаут, смена сети) — прекращаем отдачу
            if (!sendAll(clientFd, bytes, dataLen)) break
            remaining -= dataLen
        }
        fileHandle.closeFile()
    }

    private fun sendResponse(
        clientFd: Int,
        statusCode: Int,
        statusText: String,
        headers: Map<String, String>,
        body: ByteArray
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $statusCode $statusText\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Headers: *\r\n")
        sb.append("Connection: close\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        for ((k, v) in headers) {
            sb.append("$k: $v\r\n")
        }
        sb.append("\r\n")

        if (sendAll(clientFd, sb.toString().encodeToByteArray())) {
            sendAll(clientFd, body)
        }
    }

    /**
     * Прочитать HTTP-запрос целиком: заголовки до пустой строки и тело по Content-Length.
     * Раньше читались только первые 8 КБ, и большие манифесты обрезались.
     */
    private fun readRequest(clientFd: Int): String? {
        var data = ByteArray(16 * 1024)
        var size = 0
        var headerEnd = -1
        var expectedTotal = -1
        val chunk = ByteArray(64 * 1024)

        while (true) {
            val read = chunk.usePinned { pinned ->
                recv(clientFd, pinned.addressOf(0), chunk.size.toULong(), 0).toInt()
            }
            if (read <= 0) break
            if (size + read > data.size) {
                data = data.copyOf(maxOf(data.size * 2, size + read))
            }
            chunk.copyInto(data, size, 0, read)
            size += read

            if (headerEnd < 0) {
                headerEnd = indexOfHeaderEnd(data, size)
                if (headerEnd < 0) {
                    if (size > 64 * 1024) return null
                    continue
                }
                val headerText = data.decodeToString(0, headerEnd)
                val contentLength = parseHeaders(headerText)["content-length"]?.toIntOrNull() ?: 0
                if (contentLength < 0 || contentLength > MAX_REQUEST_BODY) return null
                expectedTotal = headerEnd + 4 + contentLength
            }
            if (size >= expectedTotal) break
        }
        if (size == 0) return null
        return data.decodeToString(0, size)
    }

    private fun indexOfHeaderEnd(data: ByteArray, size: Int): Int {
        for (i in 0..size - 4) {
            if (data[i] == '\r'.code.toByte() && data[i + 1] == '\n'.code.toByte() &&
                data[i + 2] == '\r'.code.toByte() && data[i + 3] == '\n'.code.toByte()
            ) return i
        }
        return -1
    }

    private fun allowedFiles(): AllowedFiles {
        val now = (NSDate().timeIntervalSince1970 * 1000).toLong()
        allowedFilesCache.value?.takeIf { now - it.createdAtMs < ALLOWED_FILES_TTL_MS }?.let { return it }
        val files = getManifest().availableFiles
        val fresh = AllowedFiles(
            createdAtMs = now,
            fileNames = files.mapTo(HashSet()) { it.fileName.substringAfterLast('/').substringAfterLast('\\').lowercase() },
            checksums = files.mapNotNullTo(HashSet()) { it.checksum.takeIf { c -> c.isNotBlank() }?.lowercase() }
        )
        allowedFilesCache.value = fresh
        return fresh
    }

    private fun parseHeaders(requestStr: String): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        val lines = requestStr.split("\r\n")
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        return headers
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val rawK = part.substring(0, idx)
                val rawV = part.substring(idx + 1)
                val k = (rawK as NSString).stringByRemovingPercentEncoding ?: rawK.replace("+", " ")
                val v = (rawV as NSString).stringByRemovingPercentEncoding ?: rawV.replace("+", " ")
                k to v
            } else null
        }.toMap()
    }
}
