package io.github.youtubeextractor.api

import io.github.youtubeextractor.innertube.FormatExtractor
import io.github.youtubeextractor.innertube.InnerTubePlayerClient
import io.github.youtubeextractor.innertube.YouTubeClientProfile
import io.github.youtubeextractor.innertube.YouTubeClientProfiles
import io.github.youtubeextractor.innertube.YouTubeCookieAuth
import io.github.youtubeextractor.innertube.YouTubeCookieSession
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
    private val playerJsResolver = YouTubePlayerJsResolver(
        getHttpClient = ::getHttpClient,
        logger = config.logger,
        visitorDataProvider = config.visitorDataProvider,
        nowMs = nowMs,
    )
    private val playerClient = InnerTubePlayerClient(::getHttpClient, config.language, config.country, nowMs)
    private val formatExtractor = FormatExtractor(solver, config.logger)
    private val streamDownloader = YouTubeStreamDownloader(::getHttpClient, config.logger)

    private val stateMutex = Mutex()
    private val deprioritizedUntilMs = HashMap<String, Long>()
    private var lastCookieHash: Int? = null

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
        playerJsResolver.resetSessionState()
    }

    override fun close() {
        solver.close()
        ownHttpClient?.close()
    }

    private data class ExtractionOutcome(
        val video: ExtractedVideo,
        val bestStream: AudioStream,
    )

    private sealed interface ProfileAttempt {
        data class Success(val outcome: ExtractionOutcome) : ProfileAttempt
        data class Failed(
            val error: String,
            val botCheck: Boolean,
            val usedVisitorData: String?,
            val verifiedVisitorData: String?,
        ) : ProfileAttempt
    }

    private suspend fun extractFirstPlayable(
        videoId: String,
        excludeClients: Set<String>,
        verifyStream: Boolean,
        minProbeOffset: Long,
    ): ExtractionOutcome {
        val cookieSession = YouTubeCookieAuth.parse(config.cookieProvider?.invoke())
        val cookieHash = cookieSession?.cookieHeader?.hashCode()
        val cookieChanged = stateMutex.withLock {
            if (cookieHash != lastCookieHash) {
                lastCookieHash = cookieHash
                deprioritizedUntilMs.clear()
                true
            } else {
                false
            }
        }
        if (cookieChanged) {
            playerJsResolver.resetSessionState()
        }

        val profiles = orderedProfiles(excludeClients, preferCookieProfiles = cookieSession != null)
        if (profiles.isEmpty()) {
            throw YouTubeExtractionException("Нет доступных профилей клиентов YouTube")
        }

        var lastError: String? = null
        var lastCookieNonBotError: String? = null
        var failedVisionOsProfile: YouTubeClientProfile? = null
        var failedVisionOsVisitorData: String? = null
        var freshVerifiedVisitorData: String? = null

        for (profile in profiles) {
            when (val attempt = tryExtractWithProfile(videoId, profile, verifyStream, minProbeOffset, cookieSession)) {
                is ProfileAttempt.Success -> return attempt.outcome
                is ProfileAttempt.Failed -> {
                    lastError = attempt.error
                    if (cookieSession != null && profile.supportsCookies && !attempt.botCheck) {
                        lastCookieNonBotError = attempt.error
                    }
                    if (cookieSession == null && profile.id == VISIONOS_PROFILE_ID && attempt.botCheck) {
                        failedVisionOsProfile = profile
                        failedVisionOsVisitorData = attempt.usedVisitorData
                    }
                    if (attempt.verifiedVisitorData != null && attempt.verifiedVisitorData != failedVisionOsVisitorData) {
                        freshVerifiedVisitorData = attempt.verifiedVisitorData
                    }
                }
            }
        }

        // Если visionos получил LOGIN_REQUIRED со старым/холодным visitorData, а ТВ-профиль обновил и подтвердил новый
        // (но сам упёрся в 403 при проверке потока), делаем один точечный повтор visionos с подтверждённым visitorData.
        val retryProfile = failedVisionOsProfile
        if (cookieSession == null && retryProfile != null && freshVerifiedVisitorData != null) {
            when (val retry = tryExtractWithProfile(videoId, retryProfile, verifyStream, minProbeOffset, cookieSession)) {
                is ProfileAttempt.Success -> return retry.outcome
                is ProfileAttempt.Failed -> lastError = retry.error
            }
        }

        val reportedError = lastCookieNonBotError ?: lastError
        throw YouTubeExtractionException(
            "Не удалось извлечь аудиопоток YouTube${reportedError?.let { ": $it" }.orEmpty()}"
        )
    }

    private suspend fun tryExtractWithProfile(
        videoId: String,
        profile: YouTubeClientProfile,
        verifyStream: Boolean,
        minProbeOffset: Long,
        cookieSession: YouTubeCookieSession?,
    ): ProfileAttempt {
        var usedVisitorData: String? = null
        var verifiedVisitorData: String? = null
        return try {
            val resolvedConfig = playerJsResolver.resolveForClient(
                profile = profile,
                cookieHeader = cookieSession?.cookieHeader,
            )
            usedVisitorData = resolvedConfig.visitorData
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
                cookieSession = cookieSession,
            )

            val confirmedVisitorData = apiResponse.visitorData ?: resolvedConfig.visitorData
            if (!confirmedVisitorData.isNullOrBlank()) {
                playerJsResolver.rememberVerifiedVisitorData(confirmedVisitorData)
                verifiedVisitorData = confirmedVisitorData
            }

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
                val msg = "${profile.id}: нет доступных аудиопотоков"
                config.logger?.log(YouTubeLogger.Level.WARN, TAG, msg)
                return ProfileAttempt.Failed(
                    error = msg,
                    botCheck = false,
                    usedVisitorData = usedVisitorData,
                    verifiedVisitorData = verifiedVisitorData,
                )
            }

            val selected = pickBestStream(streams, verifyStream, minProbeOffset)
            if (selected == null) {
                markDeprioritized(profile.id, FAILURE_COOLDOWN_MS)
                val msg = "${profile.id}: потоки недоступны при проверке"
                config.logger?.log(YouTubeLogger.Level.WARN, TAG, msg)
                return ProfileAttempt.Failed(
                    error = msg,
                    botCheck = false,
                    usedVisitorData = usedVisitorData,
                    verifiedVisitorData = verifiedVisitorData,
                )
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
            ProfileAttempt.Success(
                ExtractionOutcome(
                    video = ExtractedVideo(
                        videoId = videoId,
                        title = details.title,
                        durationMs = details.durationMs,
                        streams = updatedStreams,
                        loudnessDb = details.loudnessDb,
                    ),
                    bestStream = selected.verified,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "${profile.id}: ${e.message}"
            config.logger?.log(YouTubeLogger.Level.WARN, TAG, "Ошибка профиля ${profile.id} для $videoId: ${e.message}")
            ProfileAttempt.Failed(
                error = msg,
                botCheck = isBotCheckMessage(e.message),
                usedVisitorData = usedVisitorData,
                verifiedVisitorData = verifiedVisitorData,
            )
        }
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
                val ok = try {
                    val resp = getHttpClient().get(candidate.url) {
                        header(HttpHeaders.UserAgent, candidate.userAgent)
                    }
                    resp.status.isSuccess()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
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

    private suspend fun orderedProfiles(
        excludeClients: Set<String>,
        preferCookieProfiles: Boolean,
    ): List<YouTubeClientProfile> {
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
            .sortedWith(
                compareBy<YouTubeClientProfile>(
                    { if (preferCookieProfiles && !it.supportsCookies) 1 else 0 },
                    { if (it.id in deprioritized) 1 else 0 },
                )
            )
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
        const val VISIONOS_PROFILE_ID = "visionos"
        const val FAILURE_COOLDOWN_MS = 2 * 60_000L
        const val EMPTY_STREAMS_COOLDOWN_MS = 5 * 60_000L

        fun isBotCheckMessage(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return "login_required" in lower || "не бот" in lower || "not a bot" in lower
        }
    }
}
