package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

private const val BLOCK_SIZE = 512 * 1024L

private const val FIRST_MIB = 1024L * 1024

internal fun lateProbeOffset(size: Long?): Long? =
    size?.takeIf { it > FIRST_MIB }?.let { minOf(FIRST_MIB + 1024L, it - 1L) }

internal fun probeEnd(offset: Long, size: Long?): Long =
    minOf(offset + 1023, size?.takeIf { it > 0L }?.minus(1L) ?: Long.MAX_VALUE)

internal fun validLateProbe(status: Int, range: String?, offset: Long, size: Long?, read: Int): Boolean =
    status == 206 && read > 0 && size != null && offset in FIRST_MIB until size &&
        range?.trim()?.equals("bytes $offset-${probeEnd(offset, size)}/$size", ignoreCase = true) == true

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

/** Both maximum quality playback and downloads compare the same formats for one video. */
private suspend fun audioCandidates(
    direct: suspend () -> List<AudioStream>,
    alternative: suspend () -> List<AudioStream>,
): List<AudioStream> = coroutineScope {
    val inner = async { optional(18_000, direct).orEmpty() }
    val dlp = async { optional(22_000, alternative).orEmpty() }
    (inner.await() + dlp.await()).sortedWith(youtubeQuality).distinctBy { it.url }
}

internal suspend fun playbackStream(
    mode: YoutubePlayback,
    direct: suspend () -> AudioStream?,
    allDirect: suspend () -> List<AudioStream>,
    alternative: suspend () -> List<AudioStream>,
    verify: suspend (AudioStream) -> AudioStream?,
): AudioStream? {
    if (mode == YoutubePlayback.FAST) return optional(5_000, direct)
    if (mode == YoutubePlayback.AUTO) optional(5_000, direct)?.let { return it }

    // Only formats reported by yt-dlp still need a probe. The direct client already checked its URLs.
    val verified = mutableSetOf<String>()
    val streams = audioCandidates(
        direct = {
            if (mode == YoutubePlayback.QUALITY) allDirect().also { rows -> rows.forEach { verified.add(it.url) } }
            else emptyList()
        },
        alternative = alternative,
    )
    var probes = 0
    for (stream in streams) {
        if (youtubeStreamHealth.rejected(stream.url)) continue
        if (stream.url in verified) return stream
        if (++probes <= 3) optional(4_000) { verify(stream) }?.let { return it }
    }
    return null
}

/** One exact video, multiple candidate encodings. Each retry starts with a fresh file. */
class YoutubeDownload internal constructor(
    val videoId: String,
    private val direct: suspend () -> List<AudioStream>,
    private val alternative: suspend () -> List<AudioStream>,
    private val sizeOf: suspend (String) -> Long?,
    private val fetchRange: suspend (AudioStream, Long, Long) -> ByteArray,
) {
    suspend fun <T> save(consume: suspend (YoutubeAudioSource) -> T): T {
        val candidates = audioCandidates(direct, alternative)
        var failure: Exception? = null
        val pending = ArrayDeque(candidates)
        val attempted = mutableSetOf<String>()
        var refreshed = false
        while (pending.isNotEmpty()) {
            val stream = pending.removeFirst()
            if (!attempted.add(stream.url) || youtubeStreamHealth.rejected(stream.url)) continue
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
                if (!io.github.audiz.api.isCdnHttp403(e)) continue
                youtubeStreamHealth.reject(videoId, stream.url, stream.userAgent)
                if (!refreshed) {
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
