package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

private const val BLOCK_SIZE = 512 * 1024L

internal fun lateProbeOffset(size: Long?): Long? =
    (1024L * 1024 + 1024).takeIf { size != null && size >= it + 1024 }

internal fun validLateProbe(status: Int, range: String?, offset: Long, size: Long?, read: Int): Boolean =
    status == 206 && read > 0 && size != null && range == "bytes $offset-${offset + 1023}/$size"

private val youtubeId = Regex("[A-Za-z0-9_-]{11}")

// Only a directly selected video or a pinned YouTube version may use this path.
internal fun youtubeAudioId(trackId: String, override: String?): String? =
    (override ?: YtmCatalog.videoIdOf(trackId))?.takeIf(youtubeId::matches)

internal val youtubeQuality = compareByDescending<AudioStream> { it.bitrate }
    .thenByDescending { it.mimeType.contains("opus", ignoreCase = true) }

private suspend fun <T> optional(timeout: Long, request: suspend () -> T): T? = try {
    withTimeoutOrNull(timeout) { request() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal suspend fun fastYoutubeStream(
    direct: suspend () -> AudioStream?,
    fallback: suspend () -> List<AudioStream>,
): AudioStream? = optional(5_000, direct)
    ?: optional(22_000, fallback)?.minWithOrNull(youtubeQuality)

/** One exact video, multiple candidate encodings. Each retry starts with a fresh file. */
class YoutubeDownload internal constructor(
    val videoId: String,
    private val direct: suspend () -> List<AudioStream>,
    private val alternative: suspend () -> List<AudioStream>,
    private val sizeOf: suspend (String) -> Long?,
    private val fetchRange: suspend (AudioStream, Long, Long) -> ByteArray,
) {
    suspend fun <T> save(consume: suspend (YoutubeAudioSource) -> T): T {
        val candidates = coroutineScope {
            val inner = async { optional(18_000, direct).orEmpty() }
            val dlp = async { optional(22_000, alternative).orEmpty() }
            (inner.await() + dlp.await()).sortedWith(youtubeQuality).distinctBy { it.url }
        }
        var failure: Exception? = null
        val pending = ArrayDeque(candidates)
        val attempted = mutableSetOf<String>()
        var refreshed = false
        while (pending.isNotEmpty()) {
            val stream = pending.removeFirst()
            if (!attempted.add(stream.url)) continue
            val size = stream.contentLength?.takeIf { it > 0 } ?: optional(8_000) { sizeOf(stream.url) }
            if (size == null || size <= 0L) {
                failure = IllegalStateException("Неизвестен размер аудиодорожки")
                continue
            }
            val type = YtmFallback.audioContainerExtension(stream.mimeType)
            val source = YoutubeAudioSource(size, type, (stream.bitrate / 1000).takeIf { it > 0 }, stream.loudnessDb) { start, end ->
                fetchRange(stream, start, end)
            }
            try {
                return consume(source)
            } catch (e: YoutubeReadFailure) {
                // Storage errors, cancellation and a changed version must never start another download.
                failure = e
                if (!refreshed && io.github.audiz.api.isCdnHttp403(e)) {
                    refreshed = true
                    // A renewed URL may refer to a different encoding. Restart the temporary
                    // file from zero, never append bytes from two different responses.
                    val fresh = optional(18_000, direct).orEmpty().filterNot { it.url in attempted }
                    val remaining = (fresh + pending).sortedWith(youtubeQuality)
                    pending.clear()
                    pending.addAll(remaining)
                }
            }
        }
        throw failure ?: YoutubeFailure("audio", "YouTube не вернул доступные аудиодорожки. Проверьте обновление yt-dlp.")
    }
}

class YoutubeReadFailure(message: String, cause: Throwable? = null) : Exception(message, cause)

class YoutubeAudioSource(
    val length: Long,
    val extension: String,
    val bitrate: Int?,
    val loudnessDb: Double? = null,
    private val fetchRange: suspend (Long, Long) -> ByteArray,
) {
    suspend fun read(offset: Long): ByteArray {
        require(offset in 0 until length)
        val count = minOf(BLOCK_SIZE, length - offset)
        try {
            val chunk = fetchRange(offset, offset + count - 1)
            check(chunk.size.toLong() == count) { "Аудиодорожка загружена не полностью" }
            if (offset == 0L) audioProbeError(chunk, chunk.size, length)?.let { error(it) }
            return chunk
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw YoutubeReadFailure(e.message ?: "Не удалось загрузить аудиодорожку", e)
        }
    }
}
