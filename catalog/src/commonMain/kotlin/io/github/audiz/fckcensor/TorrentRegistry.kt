package io.github.audiz.fckcensor

import io.github.audiz.core.PortableConcurrentMap

/**
 * Реестр торрент-источников: trackId → магнит/файл внутри торрента.
 *
 * Когда пользователь выбирает «Воспроизвести с торрента», приложение НЕ
 * создаёт новый виртуальный трек — оно связывает СУЩЕСТВУЮЩИЙ трек
 * (Яндекс/Deezer/YTM) с торрент-файлом. Дальше обычный путь плеера
 * (LocalStreamProxy → MediaDataSource) видит запись в реестре и отдаёт
 * байты из торрента вместо HTTP-источника. Благодаря этому очередь,
 * лайки, обложка и длительность остаются «настоящими», а источник аудио
 * подменяется прозрачно. jlibtorrent здесь нет — только строки и числа,
 * чтобы модуль оставался чистым Kotlin без Android-зависимостей.
 */
object TorrentRegistry {

    /** Связь трека с торрентом. */
    data class Entry(
        /** magnet-ссылка целиком (или infohash — движок поймёт оба). */
        val magnet: String,
        /** Индекс файла внутри торрента (-1 = движок сам выберет лучший аудио). */
        val fileIndex: Int = -1,
        /** Размер выбранного файла, байт (0 — пока неизвестен). */
        val totalSize: Long = 0L,
        /** Имя файла в торренте (для логов и проверки расширения). */
        val fileName: String? = null,
        /** Откуда взята связь (лог/отладка). */
        val origin: String = "",
    )

    /** Статус подключения к торренту (для UI: «подключаюсь к пирам…»).
     *  Сеттер публичный: статус публикует androidMain-движок (shared-модуль). */
    @kotlin.concurrent.Volatile
    var lastStatus: String? = null

    /** Фактическое состояние выбранного файла, а не всей раздачи целиком. */
    data class Progress(
        val infoHash: String,
        val fileIndex: Int,
        val fileName: String,
        val percent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val peers: Int,
        val downloadRateBytesPerSecond: Long,
        val message: String,
        val updatedAtMs: Long,
    )

    @kotlin.concurrent.Volatile
    var lastProgress: Progress? = null
        private set

    fun publishProgress(progress: Progress) {
        lastProgress = progress
        lastStatus = progress.message
    }

    @kotlin.concurrent.Volatile
    var enabled: Boolean = true

    private val entries = PortableConcurrentMap<String, Entry>()

    /** Число живых связей (кап ниже). */
    private const val MAX_ENTRIES = 200

    fun register(trackId: String, entry: Entry) {
        if (entries.size >= MAX_ENTRIES) {
            // выкидываем произвольную старую запись — реестр самозащищающийся
            entries.keysSnapshot().firstOrNull()?.let { entries.remove(it) }
        }
        entries[trackId] = entry
    }

    fun get(trackId: String): Entry? = entries[trackId]

    fun has(trackId: String): Boolean = entries.containsKey(trackId)

    fun unregister(trackId: String) {
        entries.remove(trackId)
    }

    fun clear() {
        entries.clear()
    }

    fun unregisterMagnet(magnetOrHash: String) {
        val hash = Regex("btih:([0-9a-fA-F]{40})").find(magnetOrHash)?.groupValues?.get(1)
            ?: magnetOrHash.removePrefix("torrent:").substringBefore(':')
        entries.snapshot().forEach { (trackId, entry) ->
            val entryHash = Regex("btih:([0-9a-fA-F]{40})").find(entry.magnet)?.groupValues?.get(1)
                ?: entry.magnet
            if (entryHash.equals(hash, ignoreCase = true)) entries.remove(trackId)
        }
    }

    /** Торрент-виртуальный трек (id вида torrent:<infoHash>:<fileIndex>). */
    fun isTorrentTrackId(trackId: String?): Boolean =
        trackId != null && trackId.startsWith("torrent:")

    /** Разбор виртуального id: infoHash + индекс файла. null при битом id. */
    fun parseVirtualId(trackId: String): Pair<String, Int>? {
        if (!isTorrentTrackId(trackId)) return null
        val body = trackId.removePrefix("torrent:")
        val hash = body.substringBefore(':')
        val idx = body.substringAfter(':', "-1").toIntOrNull() ?: -1
        if (hash.length != 40) return null
        return hash.lowercase() to idx
    }

    private val DEFAULT_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.tracker.cl:1337/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.qu.ax:6969/announce",
        "udp://tracker-udp.gbitt.info:80/announce",
        "http://tracker.dler.org:6969/announce",
    )

    /** Добавить публичные трекеры: один DHT часто не находит metadata на
     *  мобильной сети. Пользовательские трекеры сохраняются и объединяются
     *  со стандартными; дубликаты сравниваются после percent-decoding. */
    fun withTrackers(magnet: String): String {
        if (!magnet.startsWith("magnet:", ignoreCase = true)) return magnet
        val existing = mutableSetOf<String>()
        magnet.substringAfter('?', "").split('&').forEach { parameter ->
            if (parameter.startsWith("tr=", ignoreCase = true)) {
                existing += percentDecode(parameter.substringAfter('='))
            }
        }
        val missing = DEFAULT_TRACKERS.filter { it !in existing }
        if (missing.isEmpty()) return magnet
        return buildString(magnet.length + missing.size * 70) {
            append(magnet)
            for (tracker in missing) {
                append("&tr=")
                append(encodeComponent(tracker))
            }
        }
    }

    private fun percentDecode(value: String): String {
        val bytes = ArrayList<Byte>(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val decoded = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (decoded != null) {
                    bytes += decoded.toByte()
                    i += 3
                    continue
                }
            }
            val literal = if (c == '+') " " else c.toString()
            literal.encodeToByteArray().forEach { bytes += it }
            i++
        }
        return bytes.toByteArray().decodeToString()
    }

    private fun encodeComponent(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val c = byte.toInt().and(0xFF).toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                c == '-' || c == '_' || c == '.' || c == '~'
            ) append(c)
            else {
                append('%')
                append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
            }
        }
    }

    /** Собрать magnet-ссылку из infohash + названия. */
    fun magnetOf(infoHash: String, displayName: String?): String {
        val dn = displayName?.takeIf { it.isNotBlank() }?.let { "&dn=${it.replace(" ", "+")}" }.orEmpty()
        return withTrackers("magnet:?xt=urn:btih:$infoHash$dn")
    }
}

/** Готовность именно выбранного файла: граничные куски могут быть общими
 *  с соседними файлами, поэтому учитываются только байты внутри fileOffset. */
object TorrentPieceMath {
    data class Value(val downloadedBytes: Long, val percent: Int, val complete: Boolean)

    fun calculate(
        totalSize: Long,
        fileOffset: Long,
        pieceLength: Int,
        hasPiece: (Int) -> Boolean,
    ): Value {
        if (totalSize <= 0L) return Value(0L, 100, true)
        require(pieceLength > 0) { "pieceLength must be positive" }
        require(fileOffset >= 0L) { "fileOffset must be non-negative" }
        val fileEnd = fileOffset + totalSize
        val firstPiece = (fileOffset / pieceLength).toInt()
        val lastPiece = ((fileEnd - 1L) / pieceLength).toInt()
        var downloaded = 0L
        for (piece in firstPiece..lastPiece) {
            if (!hasPiece(piece)) continue
            val pieceStart = piece.toLong() * pieceLength
            val selectedStart = maxOf(fileOffset, pieceStart)
            val selectedEnd = minOf(fileEnd, pieceStart + pieceLength)
            downloaded += (selectedEnd - selectedStart).coerceAtLeast(0L)
        }
        val complete = downloaded == totalSize
        val percent = if (complete) 100 else
            (downloaded.toDouble() * 100.0 / totalSize.toDouble()).toInt().coerceIn(0, 99)
        return Value(downloaded, percent, complete)
    }
}
