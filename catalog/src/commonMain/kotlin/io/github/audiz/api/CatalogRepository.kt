package io.github.audiz.api

import io.github.audiz.fckcensor.YoutubeEngines
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.fckcensor.YoutubeDownload
import io.github.audiz.fckcensor.youtubeAudioId
import io.github.audiz.models.*
import kotlinx.coroutines.CancellationException

internal fun isCdnHttp403(error: Throwable): Boolean {
    var current: Throwable? = error
    val visited = mutableSetOf<Throwable>()
    while (current != null && visited.add(current)) {
        if (current is MediaRangeException) return current.status == 403
        if (Regex("CDN вернул HTTP 403(?:\\b|:)").containsMatchIn(current.message.orEmpty())) return true
        current = current.cause
    }
    return false
}

/** Один свежий resolve после 403; повторный вызов fetch внутри fresh не зацикливается. */
internal suspend fun <T> retryWithFreshExternalUrlOn403(
    eligible: Boolean,
    fetch: suspend () -> T,
    invalidate: suspend () -> Unit,
    fresh: suspend () -> T?,
): T {
    try {
        return fetch()
    } catch (error: Exception) {
        if (error is CancellationException || !eligible || !isCdnHttp403(error)) throw error
        invalidate()
        return fresh() ?: throw error
    }
}

/** Extends YamSync playback and downloads only for external sources and chosen versions. */
class CatalogRepository(context: ApiSessionContext = ApiSessionContext()) : MusicRepository(context) {
    override suspend fun getTracksDetails(trackIds: List<String>): YandexTracksDetailsResponse =
        io.github.audiz.fckcensor.FckCensorSpoofer.applyTracks(super.getTracksDetails(trackIds))

    override suspend fun downloadTrackAudio(
        trackId: String,
        quality: String,
        customTimestamp: String?,
    ): DownloadedTrackAudio {
        check(!(YtmFallback.getOverride(trackId) ?: trackId).startsWith("sc:")) {
            "Для SoundCloud используйте прямой поток или скачивание оригинала"
        }
        YtmFallback.pinnedYandexId(trackId)?.let {
            return mediaStreamClient.downloadTrackAudio(it, quality, customTimestamp)
        }
        // FckCensor: Deezer-треки (dz:), треки YouTube Music (ytm:) и треки с
        // выбранным источником качаем только из их источника — валидной
        // ссылки Яндекса у них нет. Дефолт: dz → Deezer, ytm → YouTube Music.
        val strictReplacement = io.github.audiz.fckcensor.DeezerClient.isDeezerTrackId(trackId) ||
            io.github.audiz.fckcensor.YtmCatalog.isYtmTrackId(trackId) ||
            io.github.audiz.fckcensor.YtmFallback.hasManualUncensorOverride(trackId)
        // Заведомо цензурные треки тоже качаем расцензуренными, если замена найдётся;
        // при неудаче (и только для них) откатываемся на оригинал Яндекса.
        val preferReplacement = strictReplacement ||
            runCatching { io.github.audiz.fckcensor.YtmFallback.isKnownCensoredTrack(trackId) }
                .getOrDefault(false)
        if (preferReplacement) {
            val pinnedOverride = io.github.audiz.fckcensor.YtmFallback.getOverride(trackId) != null
            val meta = (if (pinnedOverride) null else io.github.audiz.fckcensor.FckCensorSpoofer
                .replacementStreamMeta(trackId) { url -> mediaStreamClient.fetchContentSize(url) })
                ?: io.github.audiz.fckcensor.YtmFallback
                    .resolve(trackId, allowDeezerPreview = false) { url -> mediaStreamClient.fetchContentSize(url) }
            if (meta != null) {
                return fetchReplacementAudio(trackId, meta)
            }
            if (strictReplacement) {
                val reason = when {
                    io.github.audiz.fckcensor.DeezerClient.isDeezerTrackId(trackId) ->
                        if (io.github.audiz.fckcensor.DeezerGateway.isLoggedIn) {
                            io.github.audiz.fckcensor.DeezerGateway.lastError
                        } else {
                            "полный поток недоступен без входа; 30-секундное preview не сохраняется"
                        }
                    io.github.audiz.fckcensor.YtmCatalog.isYtmTrackId(trackId) ->
                        io.github.audiz.fckcensor.YtmCatalog.lastError
                    else -> null
                }
                throw io.github.audiz.fckcensor.UncensoredSourceUnavailableException(
                    "Источник без цензуры временно недоступен" +
                        if (reason.isNullOrBlank()) "" else ": $reason"
                )
            }
        }
        // Торрент-источник (TorrentRegistry): скачивание идёт через движок,
        // Яндексу незачем отдавать трек.
        if (io.github.audiz.fckcensor.TorrentRegistry.has(trackId)) {
            throw io.github.audiz.fckcensor.UncensoredSourceUnavailableException(
                "Трек скачивается с торрента"
            )
        }
        return super.downloadTrackAudio(trackId, quality, customTimestamp)
    }

    private suspend fun fetchReplacementAudio(
        trackId: String,
        meta: io.github.audiz.models.TrackStreamMeta,
    ): DownloadedTrackAudio {
        fun downloaded(freshMeta: io.github.audiz.models.TrackStreamMeta, bytes: ByteArray) =
            DownloadedTrackAudio(result = bytes, type = freshMeta.codec, bitrate = freshMeta.bitrate, loudnessDb = freshMeta.loudnessDb)

        // sourceId есть у YouTube/внешних кандидатов. Точные статические базы и
        // Deezer здесь не перерезолвим: их права и схема ссылок другие.
        val eligible = !meta.encrypted && !meta.dzBlowfish && meta.sourceId != null &&
            meta.sourceId != io.github.audiz.fckcensor.YtmFallback.DZ_FULL_SOURCE_ID &&
            meta.sourceId != io.github.audiz.fckcensor.YtmFallback.DZ_ORIGINAL_OVERRIDE
        return retryWithFreshExternalUrlOn403(
            eligible = eligible,
            fetch = { downloaded(meta, fetchDecodedAudio(meta)) },
            invalidate = { io.github.audiz.fckcensor.YtmFallback.invalidate(trackId) },
            fresh = {
                // Для ручного выбора resolveForcedSelection использует тот же
                // override/videoId; noteSourceFailure и автоподбор не вызываются.
                val freshMeta = io.github.audiz.fckcensor.YtmFallback.resolve(
                    trackId,
                    allowDeezerPreview = false,
                ) { url -> mediaStreamClient.fetchContentSize(url) }
                freshMeta?.let { downloaded(it, fetchDecodedAudio(it)) }
            },
        )
    }

    /** Скачивание внешнего источника с тем же декодированием, что и поток. */
    private suspend fun fetchDecodedAudio(meta: io.github.audiz.models.TrackStreamMeta): ByteArray {
        if (!meta.dzBlowfish && !meta.encrypted) {
            return mediaStreamClient.fetchBytes(meta.directUrl, meta.userAgent)
        }
        check(meta.totalSizeBytes > 0L && meta.totalSizeBytes <= Int.MAX_VALUE) {
            "Некорректный размер зашифрованного аудио: ${meta.totalSizeBytes}"
        }
        val result = ByteArray(meta.totalSizeBytes.toInt())
        val chunkSize = 512 * 1024L
        var position = 0L
        while (position < meta.totalSizeBytes) {
            val end = minOf(position + chunkSize - 1L, meta.totalSizeBytes - 1L)
            val decoded = readAudioRange(meta, position, end)
            decoded.copyInto(result, position.toInt())
            position = end + 1L
        }
        return result
    }

    override suspend fun getTrackStreamMeta(
        trackId: String,
        quality: String,
        customTimestamp: String?
    ): TrackStreamMeta {
        check(!(YtmFallback.getOverride(trackId) ?: trackId).startsWith("sc:")) {
            "Для SoundCloud используйте прямой поток или скачивание оригинала"
        }
        io.github.audiz.fckcensor.YtmFallback.pinnedYandexId(trackId)?.let {
            return mediaStreamClient.getTrackStreamMeta(it, quality, customTimestamp)
        }
        // Ручной выбор пользователя важнее автоматической библиотеки подмен.
        // В обычном авто-режиме приоритет точных библиотек сохраняется.
        if (io.github.audiz.fckcensor.YtmFallback.getOverride(trackId) == null) {
            io.github.audiz.fckcensor.FckCensorSpoofer
                .replacementStreamMeta(trackId) { url -> mediaStreamClient.fetchContentSize(url) }
                ?.let { return it }
        }
        // FckCensor: фолбэк на YouTube Music для цензурных треков вне списка
        io.github.audiz.fckcensor.YtmFallback
            .resolve(trackId) { url -> mediaStreamClient.fetchContentSize(url) }
            ?.let { return it }
        // FckCensor: при ручном выборе источника НЕ откатываемся на зацензуренный
        // оригинал — бросаем ошибку, плеер перезапросит свежую ссылку источника.
        if (io.github.audiz.fckcensor.YtmFallback.hasManualUncensorOverride(trackId)) {
            throw io.github.audiz.fckcensor.UncensoredSourceUnavailableException(
                "Выбранный источник без цензуры временно недоступен"
            )
        }
        // FckCensor: треки из каталогов Deezer (dz:) и YouTube Music (ytm:)
        // в Яндексе отсутствуют — оригинала нет, поэтому при неудаче резолва
        // сразу честная ошибка, а не битый запрос в Яндекс API.
        if (io.github.audiz.fckcensor.DeezerClient.isDeezerTrackId(trackId)) {
            val reason = io.github.audiz.fckcensor.DeezerGateway.lastError
            throw io.github.audiz.fckcensor.UncensoredSourceUnavailableException(
                buildString {
                    append("Трек из каталога Deezer временно недоступен")
                    if (!reason.isNullOrBlank()) append(": ").append(reason)
                    if (!io.github.audiz.fckcensor.DeezerGateway.isLoggedIn) {
                        append(". Войди в Deezer в настройках — без аккаунта играет только 30-секундный фрагмент")
                    }
                }
            )
        }
        if (io.github.audiz.fckcensor.YtmCatalog.isYtmTrackId(trackId)) {
            val reason = io.github.audiz.fckcensor.YtmCatalog.lastError
            throw io.github.audiz.fckcensor.UncensoredSourceUnavailableException(
                "Трек из каталога YouTube Music временно недоступен" +
                    if (!reason.isNullOrBlank()) ": $reason" else ": не удалось получить поток"
            )
        }
        // FckCensor: торрент-источник (TorrentRegistry) — байты идут из
        // торрента через TorrentMediaDataSource, мета из Яндекса не нужна.
        if (io.github.audiz.fckcensor.TorrentRegistry.has(trackId)) {
            throw io.github.audiz.fckcensor.UncensoredSourceUnavailableException(
                "Трек воспроизводится с торрента"
            )
        }
        return super.getTrackStreamMeta(trackId, quality, customTimestamp)
    }
}

fun MusicRepository.youtubeDownload(trackId: String): YoutubeDownload? {
    val engine = YoutubeEngines.installed ?: return null
    val videoId = youtubeAudioId(trackId, YtmFallback.getOverride(trackId)) ?: return null
    return YoutubeDownload(
        videoId,
        direct = { YtmCatalog.downloadStreams(videoId) },
        alternative = { engine.audioStreams(videoId) },
        sizeOf = mediaStreamClient::fetchContentSize,
        fetchRange = { stream, start, end ->
            mediaStreamClient.fetchEncryptedRange(stream.url, start, end, stream.userAgent, external = true)
        },
    )
}

/**
 * Принудительно ПЕРЕзапросить мету потока, сбросив кэши замен.
 * Нужно потоковому плееру, когда URL замены протух посреди трека
 * (ссылки googlevideo живут ~6 ч): свежий резолв = свежая ссылка.
 */
suspend fun MusicRepository.refreshTrackStreamMeta(
    trackId: String,
    quality: String = "1",
    failed: TrackStreamMeta? = null,
): TrackStreamMeta {
    if (failed != null && YtmFallback.isYoutubeAudio(trackId)) {
        // Only this URL failed. Keep any fresh URL obtained by a concurrent request.
        YtmFallback.reportRejectedYoutubeUrl(trackId, failed)
    } else {
        YtmFallback.invalidate(trackId)
    }
    return getTrackStreamMeta(trackId, quality)
}

/** One decoding path for playback, read-ahead and saving. The end offset is inclusive. */
suspend fun MusicRepository.readAudioRange(meta: TrackStreamMeta, start: Long, end: Long): ByteArray {
    require(start >= 0 && end in start until meta.totalSizeBytes)
    val bytes = mediaStreamClient.fetchEncryptedRange(
        meta.directUrl, start, end, meta.userAgent, external = !meta.encrypted || meta.dzBlowfish,
    )
    return decodeAudioRange(meta, bytes, start, end)
}

internal fun decodeAudioRange(meta: TrackStreamMeta, bytes: ByteArray, start: Long, end: Long): ByteArray {
    check(bytes.size.toLong() == end - start + 1L) { "Обрыв потока на диапазоне $start-$end" }
    return when {
        meta.dzBlowfish -> io.github.audiz.fckcensor.DzCrypto.decryptChunk(bytes, meta.aesKey, start)
        meta.encrypted -> decryptAesCtrChunk(bytes, meta.aesKey, start)
        else -> bytes
    }
}
