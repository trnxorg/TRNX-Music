package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import io.github.audiz.models.DownloadedTrackAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal const val YOUTUBE_MAX_BYTES = 48L * 1024 * 1024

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

/** Compare metadata first. Fetch just the selected file, trying another URL only on failure. */
internal suspend fun downloadYoutubeAudio(
    direct: suspend () -> List<AudioStream>,
    alternative: suspend () -> List<AudioStream>,
    sizeOf: suspend (String) -> Long?,
    fetchRange: suspend (AudioStream, Long, Long) -> ByteArray,
): DownloadedTrackAudio {
    val candidates = coroutineScope {
        val inner = async { optional(18_000, direct).orEmpty() }
        val dlp = async { optional(22_000, alternative).orEmpty() }
        (inner.await() + dlp.await()).sortedWith(youtubeQuality).distinctBy { it.url }
    }
    var failure: Exception? = null
    for (stream in candidates) {
        try {
            val size = stream.contentLength?.takeIf { it > 0 } ?: sizeOf(stream.url)
            check(size != null && size > 0) { "Неизвестен размер аудиодорожки" }
            check(size <= YOUTUBE_MAX_BYTES) { "Аудиодорожка больше 48 МБ" }
            // The CDN can throttle a full GET past the per-request deadline.
            // Keep each request bounded and validate the first block before continuing.
            val bytes = ByteArray(size.toInt())
            var start = 0L
            while (start < size) {
                val end = minOf(start + 512 * 1024, size) - 1
                val chunk = fetchRange(stream, start, end)
                check(chunk.size.toLong() == end - start + 1) { "Аудиодорожка загружена не полностью" }
                if (start == 0L) audioProbeError(chunk, chunk.size, size)?.let { error(it) }
                chunk.copyInto(bytes, start.toInt())
                start = end + 1
            }
            val type = YtmFallback.audioContainerExtension(stream.mimeType)
            return DownloadedTrackAudio(bytes, type, (stream.bitrate / 1000).takeIf { it > 0 })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
    }
    throw failure ?: YoutubeFailure("audio", "YouTube не вернул доступные аудиодорожки. Проверьте обновление yt-dlp.")
}
