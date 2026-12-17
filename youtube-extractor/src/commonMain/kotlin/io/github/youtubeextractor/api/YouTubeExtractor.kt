package io.github.youtubeextractor.api

import io.github.youtubeextractor.innertube.FormatExtractor
import io.github.youtubeextractor.innertube.InnerTubePlayerClient
import io.github.youtubeextractor.innertube.YouTubeClientProfile
import io.github.youtubeextractor.innertube.YouTubeClientProfiles
import io.github.youtubeextractor.innertube.YouTubePlayerJsResolver
import io.github.youtubeextractor.jsc.EjsQuickJsSolver
import io.github.youtubeextractor.jsc.JsChallengeSolver
import io.github.youtubeextractor.network.createStandaloneHttpClient
import io.github.youtubeextractor.stream.YouTubeStreamDownloader
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.util.date.getTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface YouTubeExtractor {
    suspend fun extract(
        videoId: String,
        excludeClients: Set<String> = emptySet(),
    ): ExtractedVideo

    suspend fun resolveBestAudioStream(
        videoId: String,
        excludeClients: Set<String> = emptySet(),
        minProbeOffset: Long = 0L,
    ): AudioStream

    suspend fun downloadRange(
        stream: AudioStream,
        startByte: Long,
        endByte: Long,
    ): ByteArray

    suspend fun downloadStream(stream: AudioStream): DownloadedAudio

    suspend fun downloadAudio(videoId: String): DownloadedAudio

    suspend fun reportClientFailure(clientName: String)

    suspend fun resetClientPenalties()

    fun close()

    companion object {
        fun create(config: YouTubeExtractorConfig = YouTubeExtractorConfig()): YouTubeExtractor =
            DefaultYouTubeExtractor(config)
    }
}

internal class DefaultYouTubeExtractor(
    private val config: YouTubeExtractorConfig,
    private val nowMs: () -> Long = ::getTimeMillis,
) : YouTubeExtractor {

    private val ownHttpClient: HttpClient? = if (config.httpClientProvider == null) {
        createStandaloneHttpClient(config.proxy, config.requestTimeoutMs)
    } else {
        null
    }

    private fun getHttpClient(): HttpClient =
        config.httpClientProvider?.invoke() ?: ownHttpClient
            ?: error("HttpClient is not available")

    private val solver: JsChallengeSolver = EjsQuickJsSolver(
        scriptProvider = config.ejsScriptProvider,
        logger = config.logger,
    )
    private val playerJsResolver = YouTubePlayerJsResolver(::getHttpClient, config.logger)
    private val playerClient = InnerTubePlayerClient(::getHttpClient, config.language, config.country)
    private val formatExtractor = FormatExtractor(solver, config.logger)
    private val streamDownloader = YouTubeStreamDownloader(::getHttpClient, config.logger)

    private val stateMutex = Mutex()
    private val deprioritizedUntilMs = HashMap<String, Long>()

    override suspend fun extract(
        videoId: String,
        excludeClients: Set<String>,
    ): ExtractedVideo {
        val result = extractFirstPlayable(videoId, excludeClients, verifyStream = false, minProbeOffset = 0L)
        return result.video
    }

    override suspend fun resolveBestAudioStream(
        videoId: String,
        excludeClients: Set<String>,
        minProbeOffset: Long,
    ): AudioStream {
        val result = extractFirstPlayable(videoId, excludeClients, verifyStream = true, minProbeOffset = minProbeOffset)
        return result.bestStream
    }

    override suspend fun downloadRange(
        stream: AudioStream,
        startByte: Long,
        endByte: Long,
    ): ByteArray {
        return try {
            streamDownloader.downloadRange(stream, startByte, endByte)
        } catch (e: YouTubeStreamDownloader.HttpRangeException) {
            throw YouTubeExtractionException("HTTP ${e.statusCode} при загрузке диапазона", e)
        }
    }

    override suspend fun downloadStream(stream: AudioStream): DownloadedAudio {
        return if (stream.protocol == StreamProtocol.HLS) {
            streamDownloader.downloadHlsAudio(stream)
        } else {
            streamDownloader.downloadHttpsAudio(stream) { _, _ -> null }
        }
    }

    override suspend fun downloadAudio(videoId: String): DownloadedAudio {
        val best = resolveBestAudioStream(videoId)
        return if (best.protocol == StreamProtocol.HLS) {
            streamDownloader.downloadHlsAudio(best)
        } else {
            val failedClients = LinkedHashSet<String>()
            streamDownloader.downloadHttpsAudio(best) { failed, failedOffset ->
                markDeprioritized(failed.clientName, FAILURE_COOLDOWN_MS)
                failedClients.add(failed.clientName)
                runCatching {
                    resolveBestAudioStream(
                        videoId = videoId,
                        excludeClients = failedClients,
                        minProbeOffset = failedOffset,
                    )
                }.getOrNull()
            }
        }
    }

    override suspend fun reportClientFailure(clientName: String) {
        if (clientName.isNotBlank()) {
            markDeprioritized(clientName, FAILURE_COOLDOWN_MS)
        }
    }

    override suspend fun resetClientPenalties() {
        stateMutex.withLock {
            deprioritizedUntilMs.clear()
        }
    }

    override fun close() {
        solver.close()
        ownHttpClient?.close()
    }

    private data class ExtractionOutcome(
        val video: ExtractedVideo,
        val bestStream: AudioStream,
    )

    private suspend fun extractFirstPlayable(
        videoId: String,
        excludeClients: Set<String>,
        verifyStream: Boolean,
        minProbeOffset: Long,
    ): ExtractionOutcome {
        val profiles = orderedProfiles(excludeClients)
        if (profiles.isEmpty()) {
            throw YouTubeExtractionException("Нет доступных профилей клиентов YouTube")
        }

        var lastError: String? = null
        for (profile in profiles) {
            try {
                val resolvedConfig = playerJsResolver.resolveForClient(profile)
                val poToken = config.poTokenProvider?.getPoToken(
                    PoTokenRequest(
                        clientName = profile.id,
                        videoId = videoId,
                        visitorData = resolvedConfig.visitorData,
                    )
                )

                val apiResponse = playerClient.fetchPlayerResponse(
                    videoId = videoId,
                    profile = profile,
                    resolvedConfig = resolvedConfig,
                    poToken = poToken,
                )

                val details = formatExtractor.extractVideoDetails(apiResponse.root)
                val playerUrl = resolvedConfig.playerUrl
                val streams = formatExtractor.extractAudioStreams(
                    playerResponse = apiResponse.root,
                    profile = profile,
                    playerUrl = playerUrl,
                    loadPlayerCode = {
                        val url = playerUrl
                            ?: throw YouTubeExtractionException("Отсутствует playerUrl для ${profile.id}")
                        playerJsResolver.getPlayerCode(url, profile.userAgent)
                    },
                    poToken = poToken?.value,
                )

                if (streams.isEmpty()) {
                    markDeprioritized(profile.id, EMPTY_STREAMS_COOLDOWN_MS)
                    lastError = "${profile.id}: нет доступных аудиопотоков"
                    config.logger?.log(YouTubeLogger.Level.WARN, TAG, lastError)
                    continue
                }

                val selected = pickBestStream(streams, verifyStream, minProbeOffset)
                if (selected == null) {
                    markDeprioritized(profile.id, FAILURE_COOLDOWN_MS)
                    lastError = "${profile.id}: потоки недоступны при проверке"
                    config.logger?.log(YouTubeLogger.Level.WARN, TAG, lastError)
                    continue
                }

                clearDeprioritized(profile.id)
                val updatedStreams = streams.map { stream ->
                    if (stream == selected.original) selected.verified else stream
                }
                config.logger?.log(
                    YouTubeLogger.Level.INFO,
                    TAG,
                    "Извлечён поток для $videoId через ${profile.id}: codec=${selected.verified.codec}, bitrate=${selected.verified.bitrateKbps}, protocol=${selected.verified.protocol}",
                )
                return ExtractionOutcome(
                    video = ExtractedVideo(
                        videoId = videoId,
                        title = details.title,
                        durationMs = details.durationMs,
                        streams = updatedStreams,
                        loudnessDb = details.loudnessDb,
                    ),
                    bestStream = selected.verified,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = "${profile.id}: ${e.message}"
                config.logger?.log(YouTubeLogger.Level.WARN, TAG, "Ошибка профиля ${profile.id} для $videoId: ${e.message}")
            }
        }

        throw YouTubeExtractionException(
            "Не удалось извлечь аудиопоток YouTube${lastError?.let { ": $it" }.orEmpty()}"
        )
    }

    private data class SelectedPair(
        val original: AudioStream,
        val verified: AudioStream,
    )

    private suspend fun pickBestStream(
        streams: List<AudioStream>,
        verifyStream: Boolean,
        minProbeOffset: Long,
    ): SelectedPair? {
        val ranked = streams.sortedWith(
            compareBy<AudioStream>(
                { if (it.protocol == StreamProtocol.HTTPS) 0 else 1 },
                { codecRank(it.codec) },
                { -(it.bitrateKbps ?: 0) },
            )
        )
        if (!verifyStream) {
            val first = ranked.firstOrNull() ?: return null
            return SelectedPair(first, first)
        }

        var httpsForbiddenForProfile = false
        for (candidate in ranked) {
            if (candidate.protocol == StreamProtocol.HTTPS) {
                if (httpsForbiddenForProfile) continue
                when (val probe = streamDownloader.probeHttpsStream(candidate, minProbeOffset = minProbeOffset)) {
                    is YouTubeStreamDownloader.ProbeResult.Ready -> {
                        if (probe.contentLengthBytes > 0L) {
                            return SelectedPair(
                                original = candidate,
                                verified = candidate.copy(contentLengthBytes = probe.contentLengthBytes),
                            )
                        }
                    }
                    YouTubeStreamDownloader.ProbeResult.Forbidden -> {
                        // Если первый HTTPS-формат профиля вернул 403, остальные adaptive-форматы того же ответа тоже заблокированы.
                        httpsForbiddenForProfile = true
                    }
                    YouTubeStreamDownloader.ProbeResult.Failed -> Unit
                }
            } else {
                val ok = runCatching {
                    val resp = getHttpClient().get(candidate.url) {
                        header(HttpHeaders.UserAgent, candidate.userAgent)
                    }
                    resp.status.isSuccess()
                }.getOrDefault(false)
                if (ok) {
                    return SelectedPair(candidate, candidate)
                }
            }
        }
        return null
    }

    private fun codecRank(codec: AudioCodec): Int {
        val idx = config.preferredCodecs.indexOf(codec)
        return if (idx >= 0) idx else config.preferredCodecs.size
    }

    private suspend fun orderedProfiles(excludeClients: Set<String>): List<YouTubeClientProfile> {
        val now = nowMs()
        val deprioritized = stateMutex.withLock {
            val it = deprioritizedUntilMs.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value <= now) it.remove()
            }
            deprioritizedUntilMs.keys.toSet()
        }
        return YouTubeClientProfiles.resolve(config.clientOrder)
            .filterNot { it.id in excludeClients }
            .sortedBy { if (it.id in deprioritized) 1 else 0 }
    }

    private suspend fun markDeprioritized(clientName: String, cooldownMs: Long) {
        val until = nowMs() + cooldownMs
        stateMutex.withLock {
            val existing = deprioritizedUntilMs[clientName] ?: 0L
            deprioritizedUntilMs[clientName] = maxOf(existing, until)
        }
    }

    private suspend fun clearDeprioritized(clientName: String) {
        stateMutex.withLock {
            deprioritizedUntilMs.remove(clientName)
        }
    }

    private companion object {
        const val TAG = "YouTubeExtractor"
        const val FAILURE_COOLDOWN_MS = 2 * 60_000L
        const val EMPTY_STREAMS_COOLDOWN_MS = 5 * 60_000L
    }
}
