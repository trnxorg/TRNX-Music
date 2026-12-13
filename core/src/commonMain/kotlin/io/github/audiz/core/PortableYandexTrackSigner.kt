package io.github.audiz.core

/**
 * Переносимая реализация существующего нативного алгоритма подписи ссылок Яндекс Музыки.
 * Используется на iOS, где прежний Rust XCFramework отсутствует. Android/JVM сохраняют
 * свои прежние реализации и не зависят от этого файла.
 */
internal object PortableYandexTrackSigner {
    private const val CODECS_URL = "flac,aac,he-aac,mp3,flac-mp4,aac-mp4,he-aac-mp4"
    private const val CODECS_SIGN = "flacaache-aacmp3flac-mp4aac-mp4he-aac-mp4"
    private const val TRANSPORT = "encraw"
    private const val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    // Тот же HMAC-ключ, который зашит в существующую нативную библиотеку.
    private val maskedHmacKey = byteArrayOf(
        109, 46, 44, 9, 55, 28, 56, 35, 60, 111, 50, 16, 52, 19, 18, 50,
        25, 51, 55, 30, 30, 30,
    )
    private const val KEY_MASK = 0x5A

    fun signTrackUrl(
        trackId: String,
        quality: String,
        timestamp: String,
        nowSeconds: Long = currentTimeMillis() / 1000L,
    ): String? = sign(
        endpoint = "https://api.music.yandex.ru/get-file-info",
        idParameter = "trackId",
        ids = trackId,
        quality = quality,
        timestamp = timestamp,
        nowSeconds = nowSeconds,
    )

    fun signBatchUrl(
        trackIds: String,
        quality: String,
        timestamp: String,
        nowSeconds: Long = currentTimeMillis() / 1000L,
    ): String? = sign(
        endpoint = "https://api.music.yandex.ru/get-file-info/batch",
        idParameter = "trackIds",
        ids = trackIds,
        quality = quality,
        timestamp = timestamp,
        nowSeconds = nowSeconds,
    )

    private fun sign(
        endpoint: String,
        idParameter: String,
        ids: String,
        quality: String,
        timestamp: String,
        nowSeconds: Long,
    ): String? {
        val ts = timestamp.toLongOrNull() ?: return null
        if (ts < nowSeconds - 600L || ts > nowSeconds + 600L) return null

        val mappedQuality = if (quality == "1") "nq" else "lossless"
        val payload = "$timestamp$ids$mappedQuality$CODECS_SIGN$TRANSPORT".encodeToByteArray()
        val key = ByteArray(maskedHmacKey.size) { i ->
            (maskedHmacKey[i].toInt() xor KEY_MASK).toByte()
        }
        val signature = base64WithoutPadding(hmacSha256(key, payload))
        return "$endpoint?ts=$timestamp&$idParameter=$ids&quality=$mappedQuality" +
            "&codecs=$CODECS_URL&transports=$TRANSPORT&sign=$signature"
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val normalizedKey = if (key.size > 64) sha256Bytes(key) else key
        val block = ByteArray(64)
        normalizedKey.copyInto(block)
        val innerPad = ByteArray(64) { i -> (block[i].toInt() xor 0x36).toByte() }
        val outerPad = ByteArray(64) { i -> (block[i].toInt() xor 0x5C).toByte() }
        val innerHash = sha256Bytes(innerPad + data)
        return sha256Bytes(outerPad + innerHash)
    }

    private fun sha256Bytes(bytes: ByteArray): ByteArray {
        val hex = Sha256.digest(bytes)
        return ByteArray(hex.length / 2) { i ->
            ((hex[i * 2].digitToInt(16) shl 4) or hex[i * 2 + 1].digitToInt(16)).toByte()
        }
    }

    private fun base64WithoutPadding(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i + 2 < bytes.size) {
            val value = ((bytes[i].toInt() and 0xFF) shl 16) or
                ((bytes[i + 1].toInt() and 0xFF) shl 8) or
                (bytes[i + 2].toInt() and 0xFF)
            out.append(BASE64_ALPHABET[value ushr 18])
            out.append(BASE64_ALPHABET[(value ushr 12) and 63])
            out.append(BASE64_ALPHABET[(value ushr 6) and 63])
            out.append(BASE64_ALPHABET[value and 63])
            i += 3
        }
        val remaining = bytes.size - i
        if (remaining == 1) {
            val value = (bytes[i].toInt() and 0xFF) shl 4
            out.append(BASE64_ALPHABET[value ushr 6])
            out.append(BASE64_ALPHABET[value and 63])
        } else if (remaining == 2) {
            val value = (((bytes[i].toInt() and 0xFF) shl 8) or
                (bytes[i + 1].toInt() and 0xFF)) shl 2
            out.append(BASE64_ALPHABET[value ushr 12])
            out.append(BASE64_ALPHABET[(value ushr 6) and 63])
            out.append(BASE64_ALPHABET[value and 63])
        }
        return out.toString()
    }
}
