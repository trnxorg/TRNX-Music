package io.github.audiz.wave.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.ai.AiTokenUsageStats
import io.github.audiz.ai.AiWaveSettings
import io.github.audiz.ai.LlmCompletionRequest
import io.github.audiz.ai.LlmFailedAttempt
import io.github.audiz.ai.LlmFallbackRouter
import io.github.audiz.ai.LlmTaskProfile
import io.github.audiz.external.normalizeCanonicalTrackId
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.core.CoreLogger as AppLogger
import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.player.PlaybackHistoryEntry
import io.github.audiz.player.TrackPlayStatEntry
import io.github.audiz.wave.WaveGuidance
import io.github.audiz.wave.WaveSelection
import kotlinx.coroutines.CoroutineDispatcher
import io.github.audiz.wave.AiDailyWavesTrace
import io.github.audiz.wave.AiErrorTrace
import io.github.audiz.wave.AiPlanTrace
import io.github.audiz.wave.AiRecoveryTrace
import io.github.audiz.wave.AiSanitizeTrace
import io.github.audiz.wave.OurWaveMode
import io.github.audiz.wave.OurWaveRanker
import io.github.audiz.wave.OurWaveSessionSnapshot
import io.github.audiz.wave.AiWaveTraceSink
import io.github.audiz.wave.WaveMoodPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class AiWaveCoordinator(
    private val router: LlmFallbackRouter,
    private val searchYoutube: suspend (String, Int) -> List<FullTrackInfo>,
    private val searchYandex: suspend (String) -> List<FullTrackInfo>,
    private val getLikes: suspend () -> List<LikedTrackEntry>,
    private val getHistory: suspend () -> List<PlaybackHistoryEntry>,
    private val getStats: suspend () -> List<TrackPlayStatEntry>,
    private val readTextFile: (String) -> String?,
    private val writeTextFileAtomic: (String, String) -> Boolean,
    private val io: CoroutineDispatcher,
    private val getSettings: () -> AiWaveSettings,
    private val isYouTubeEnabled: () -> Boolean,
    private val hasYandexAccessToken: () -> Boolean,
    private val getMusicStoragePath: () -> String,
    private val traceLogger: AiWaveTraceSink? = null,
    private val nowMs: () -> Long,
    private val tzOffsetMs: () -> Long,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    val usageStats: StateFlow<AiTokenUsageStats> get() = router.usageStats

    var dailyWaves by mutableStateOf<List<AiDailyWaveCard>>(emptyList())
        private set
    var isDailyWavesLoading by mutableStateOf(false)
        private set
    var dailyWavesError by mutableStateOf<String?>(null)
        private set
    var isPlanningWave by mutableStateOf(false)
        private set
    var lastAiNotice by mutableStateOf<String?>(null)
        private set
    private var lastRegularSanitizeAtMs: Long = 0L
    private val recentRecoveryPivotArtists = ArrayDeque<String>()

    fun guidance(
        context: AiWaveSessionContext?,
        recent: List<AiTimelineEntry>,
        recoverySeeds: List<FullTrackInfo> = emptyList(),
    ): WaveGuidance? {
        val settings = getSettings()
        if (!settings.isReady || (context == null && !settings.enableBatchSanitizer)) return null
        return WaveGuidance(
            prompt = context?.prompt,
            resolvedSeeds = context?.resolvedSeeds.orEmpty(),
            recoverySeeds = recoverySeeds,
            preferGenres = context?.plan?.preferGenres.orEmpty(),
            avoidGenres = context?.plan?.avoidGenres.orEmpty(),
            yearRange = context?.plan?.yearRange.orEmpty(),
            singleArtist = AiWavePromptBuilder.isStrictSingleArtistPrompt(context?.prompt),
            searchArtist = { artist ->
                if (isReady() && isYouTubeEnabled()) searchYoutube(artist, 30) else emptyList()
            },
            select = { tracks, mood, liked, latin, other ->
                val selected = sanitizeBatch(
                    tracks, recent, mood, context,
                    if (context == null) OurWaveMode.PERSONAL else OurWaveMode.AI_PROMPT,
                    latin, other, liked,
                )
                WaveSelection(selected.tracks, selected.pickedTrackIds)
            },
        )
    }

    fun clearCooldowns() {
        dailyWaves = emptyList()
        dailyWavesError = null
        router.clearCooldowns()
        lastRegularSanitizeAtMs = 0L
        recentRecoveryPivotArtists.clear()
    }

    fun isReady(): Boolean = getSettings().isReady

    fun isSkipRecoveryReady(): Boolean = getSettings().let { it.isReady && it.enableSkipRecovery }

    suspend fun planWaveFromPrompt(userPrompt: String): Result<AiWaveSessionContext> {
        val cleanPrompt = userPrompt.trim()
        if (cleanPrompt.isEmpty()) {
            return Result.failure(IllegalArgumentException("Введите описание волны"))
        }
        val settings = getSettings()
        if (!settings.isReady) {
            return Result.failure(IllegalStateException("ИИ-волна не настроена: добавьте провайдера в Настройках волны"))
        }

        isPlanningWave = true
        return try {
            val (likes, stats, history) = loadTasteInputs()
            val digest = AiWavePromptBuilder.buildTasteDigest(likes, stats)
            val (sysPrompt, usrPrompt) = AiWavePromptBuilder.buildWavePlanPrompts(
                tasteDigest = digest,
                userRequest = cleanPrompt,
                nowMs = nowMs(),
                tzOffsetMs = tzOffsetMs(),
            )
            val routed = router.executeStructured(
                request = LlmCompletionRequest(
                    systemPrompt = sysPrompt,
                    userPrompt = usrPrompt,
                    maxTokens = 480,
                    temperature = 0.25,
                    timeoutMs = PLAN_TIMEOUT_MS,
                    taskProfile = LlmTaskProfile.CREATIVE,
                ),
                parse = { raw -> decodeJson(raw, AiWavePlan.serializer()) },
                onFailure = { recordFailure("plan", it) },
            ) ?: return Result.failure(IllegalStateException("Не удалось получить ответ от ИИ-провайдеров"))

            val rawPlan = routed.value
            val explicitNegation = EXPLICIT_NEGATION_REGEX.containsMatchIn(cleanPrompt)
            val effectivePlan = if (rawPlan.useHistoryWindow != null && !explicitNegation) {
                rawPlan.copy(avoidGenres = emptyList())
            } else {
                rawPlan
            }

            val historySeeds = effectivePlan.useHistoryWindow?.let { hw ->
                AiWaveHistoryResolver.resolveWindow(
                    entries = history,
                    window = hw,
                    tzOffsetMs = tzOffsetMs(),
                    limit = 5,
                )
            }.orEmpty()

            val oftenSkipped = buildOftenSkippedLabels(stats)
            val cleanSeedQueries = AiWaveRerankApplier.filterOutSkippedSeeds(
                rawSeeds = effectivePlan.seedTracks,
                recentTimeline = emptyList(),
                oftenSkippedLabels = oftenSkipped,
            ).take(5)

            val searchedSeeds = if (historySeeds.size < 4 && cleanSeedQueries.isNotEmpty()) {
                resolveSeedQueries(cleanSeedQueries.take(5 - historySeeds.size.coerceAtMost(3)))
            } else {
                emptyList()
            }

            val combinedSeeds = deduplicateTracks(historySeeds + searchedSeeds).take(5)
            if (combinedSeeds.isEmpty()) return Result.failure(
                IllegalStateException("Не нашлось треков для ИИ-волны. Проверьте доступ к YouTube Music или Яндекс Музыке и уточните запрос.")
            )
            val resolvedTitle = effectivePlan.title.trim().ifEmpty { cleanPrompt.take(32) }
            lastAiNotice = "ИИ (${routed.response.providerLabel}): «$resolvedTitle»"

            traceLogger?.recordAiPlan(
                AiPlanTrace(
                    ts = nowMs(),
                    source = "prompt",
                    prompt = cleanPrompt.take(200),
                    title = resolvedTitle,
                    provider = routed.response.providerLabel,
                    model = routed.response.model,
                    latencyMs = routed.response.latencyMs,
                    promptTokens = routed.response.promptTokens,
                    completionTokens = routed.response.completionTokens,
                    fallbackAttempts = routed.fallbackAttempts,
                    historyWindow = effectivePlan.useHistoryWindow?.let {
                        "${it.startDate}..${it.endDate} ${it.hourStart}-${it.hourEnd}h"
                    },
                    historyResolvedCount = historySeeds.size,
                    vibeNote = effectivePlan.vibeNote.takeIf { it.isNotBlank() },
                    seedQueries = cleanSeedQueries,
                    resolvedSeeds = combinedSeeds.map(::formatTrackLabel),
                    avoidGenres = effectivePlan.avoidGenres,
                )
            )

            Result.success(
                AiWaveSessionContext(
                    prompt = cleanPrompt,
                    title = resolvedTitle,
                    plan = effectivePlan,
                    resolvedSeeds = combinedSeeds,
                    providerLabel = routed.response.providerLabel,
                    createdAtMs = nowMs(),
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.w(TAG, "Ошибка планирования ИИ-волны: ${e.message}")
            Result.failure(e)
        } finally {
            isPlanningWave = false
        }
    }

    suspend fun buildDailyCardSession(card: AiDailyWaveCard): Result<AiWaveSessionContext> {
        if (!isReady() || !getSettings().enableDailyWaves) return Result.failure(IllegalStateException("Подборки дня выключены"))
        isPlanningWave = true
        return try {
            val resolvedSeeds = resolveSeedQueries(card.seeds.take(4))
            if (resolvedSeeds.isEmpty()) return Result.failure(IllegalStateException("Не нашлось треков для этой подборки"))
            val plan = AiWavePlan(
                title = card.title,
                seedTracks = card.seeds,
                vibeNote = card.mood,
                discovery = 0.55f,
            )
            traceLogger?.recordAiPlan(
                AiPlanTrace(
                    ts = nowMs(),
                    source = "daily_card",
                    prompt = card.subtitle.ifBlank { card.title }.take(200),
                    title = card.title,
                    provider = "daily_cache",
                    vibeNote = card.mood.takeIf { it.isNotBlank() },
                    seedQueries = card.seeds.take(4),
                    resolvedSeeds = resolvedSeeds.map(::formatTrackLabel),
                )
            )
            Result.success(
                AiWaveSessionContext(
                    prompt = card.subtitle.ifBlank { card.title },
                    title = card.title,
                    plan = plan,
                    resolvedSeeds = resolvedSeeds,
                    providerLabel = "ИИ-волна дня",
                    createdAtMs = nowMs(),
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        } finally {
            isPlanningWave = false
        }
    }

    suspend fun sanitizeBatch(
        candidates: List<FullTrackInfo>,
        timeline: List<AiTimelineEntry>,
        sessionMood: OurWaveSessionSnapshot,
        aiContext: AiWaveSessionContext?,
        mode: OurWaveMode = OurWaveMode.PERSONAL,
        preferLatinScript: Boolean = false,
        allowOtherScripts: Boolean = true,
        likedKeys: Set<String> = emptySet(),
    ): AiSanitizeOutcome {
        val settings = getSettings()
        if (!settings.isReady || !settings.enableBatchSanitizer || candidates.size < 6) {
            return AiSanitizeOutcome(candidates, droppedCount = 0, pickedCount = 0, applied = false)
        }
        // Save tokens when a regular OurWave session is already LOCKED and playing smoothly.
        val shouldRun = aiContext != null || sessionMood.phase == WaveMoodPhase.EXPLORING
        if (!shouldRun) {
            return AiSanitizeOutcome(candidates, droppedCount = 0, pickedCount = 0, applied = false)
        }

        val cappedCandidates = candidates.take(MAX_SANITIZE_CANDIDATES)
        // In regular OurWave, skip the LLM call completely on clean studio batches.
        if (aiContext == null && !needsRegularBatchSanitize(
                candidates = cappedCandidates,
                preferLatinScript = preferLatinScript,
                allowOtherScripts = allowOtherScripts,
                likedKeys = likedKeys,
            )
        ) {
            return AiSanitizeOutcome(candidates, droppedCount = 0, pickedCount = 0, applied = false)
        }

        // Throttle trash-filter calls in regular wave so rapid skipping never exhausts provider RPM limits.
        val now = nowMs()
        if (aiContext == null && lastRegularSanitizeAtMs > 0L && (now - lastRegularSanitizeAtMs) < REGULAR_SANITIZE_COOLDOWN_MS) {
            return AiSanitizeOutcome(candidates, droppedCount = 0, pickedCount = 0, applied = false)
        }
        if (aiContext == null) {
            lastRegularSanitizeAtMs = now
        }

        val overflowCandidates = if (candidates.size > MAX_SANITIZE_CANDIDATES) {
            candidates.drop(MAX_SANITIZE_CANDIDATES)
        } else {
            emptyList()
        }
        val (sysPrompt, usrPrompt) = AiWavePromptBuilder.buildBatchSanitizerPrompts(
            timeline = timeline,
            candidates = cappedCandidates,
            vibeNote = aiContext?.plan?.vibeNote,
            userPrompt = aiContext?.prompt,
        )

        val routed = try {
            router.executeStructured(
                request = LlmCompletionRequest(
                    systemPrompt = sysPrompt,
                    userPrompt = usrPrompt,
                    maxTokens = 320,
                    temperature = 0.15,
                    timeoutMs = SANITIZE_TIMEOUT_MS,
                    taskProfile = LlmTaskProfile.FAST_STRUCTURED,
                ),
                parse = { raw -> decodeJson(raw, AiBatchRerankResponse.serializer()) },
                onFailure = { recordFailure("sanitize", it) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.w(TAG, "AI-санитар пропущен: ${e.message}")
            null
        } ?: return AiSanitizeOutcome(candidates, droppedCount = 0, pickedCount = 0, applied = false)

        // Only allow AI picks to bias ranking in explicit AI waves; in regular exploration keep pure trash-filter.
        val effectiveResponse = if (aiContext == null) routed.value.copy(pick = emptyList()) else routed.value
        val applied = AiWaveRerankApplier.apply(
            candidates = cappedCandidates,
            response = effectiveResponse,
            promotePickedToFront = false,
        )
        val pickedIds = applied.pickedTracks
            .mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
        traceLogger?.recordAiSanitize(
            AiSanitizeTrace(
                ts = nowMs(),
                mode = mode.name,
                phase = sessionMood.phase.name,
                provider = routed.response.providerLabel,
                model = routed.response.model,
                latencyMs = routed.response.latencyMs,
                promptTokens = routed.response.promptTokens,
                completionTokens = routed.response.completionTokens,
                fallbackAttempts = routed.fallbackAttempts,
                inputCount = cappedCandidates.size,
                pickedCount = applied.pickedCount,
                droppedCount = applied.droppedCount,
                vibe = effectiveResponse.vibe?.takeIf { it.isNotBlank() },
                picked = applied.pickedTracks.take(8).map(::formatTrackLabel),
                dropped = applied.droppedTracks.take(8).map(::formatTrackLabel),
            )
        )
        AppLogger.i(
            TAG,
            "AI-санитар (${routed.response.providerLabel}): pick=${applied.pickedCount}, drop=${applied.droppedCount} " +
                "из ${cappedCandidates.size}${effectiveResponse.vibe?.let { ", vibe='$it'" }.orEmpty()}",
        )
        return AiSanitizeOutcome(
            tracks = applied.tracks + overflowCandidates,
            droppedCount = applied.droppedCount,
            pickedCount = applied.pickedCount,
            pickedTrackIds = pickedIds,
            vibe = effectiveResponse.vibe,
            providerLabel = routed.response.providerLabel,
            applied = true,
        )
    }

    suspend fun recoverAfterSkipStreak(
        timeline: List<AiTimelineEntry>,
        aiContext: AiWaveSessionContext?,
        cooledArtists: Set<String> = emptySet(),
    ): AiRecoveryOutcome? {
        val settings = getSettings()
        if (aiContext == null || !settings.isReady || !settings.enableSkipRecovery || timeline.size < 3) return null

        val avoidArtists = LinkedHashSet<String>(cooledArtists.size + recentRecoveryPivotArtists.size).apply {
            for (artist in cooledArtists) {
                val norm = normalizeTrackTastePart(artist)
                if (norm.isNotEmpty()) add(norm)
            }
            addAll(recentRecoveryPivotArtists)
        }
        val (likes, stats, _) = loadTasteInputs()
        val digest = AiWavePromptBuilder.buildTasteDigest(likes, stats)
        val (sysPrompt, usrPrompt) = AiWavePromptBuilder.buildSkipRecoveryPrompts(
            tasteDigest = digest,
            timeline = timeline,
            activePrompt = aiContext?.prompt,
            avoidArtists = avoidArtists,
        )
        val routed = try {
            router.executeStructured(
                request = LlmCompletionRequest(
                    systemPrompt = sysPrompt,
                    userPrompt = usrPrompt,
                    maxTokens = 420,
                    temperature = 0.25,
                    timeoutMs = RECOVERY_TIMEOUT_MS,
                    taskProfile = LlmTaskProfile.FAST_STRUCTURED,
                ),
                parse = { raw -> decodeJson(raw, AiSkipRecoveryResponse.serializer()) },
                onFailure = { recordFailure("recovery", it) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.w(TAG, "AI skip-recovery пропущен: ${e.message}")
            null
        } ?: return null

        val resp = routed.value
        val safeSeedQueries = AiWaveRerankApplier.filterOutSkippedSeeds(
            rawSeeds = resp.pivotSeeds,
            recentTimeline = timeline,
            oftenSkippedLabels = buildOftenSkippedLabels(stats),
            avoidArtists = avoidArtists,
        ).take(4)

        val resolvedSeeds = resolveSeedQueries(safeSeedQueries)
        if (resolvedSeeds.isEmpty()) {
            AppLogger.i(TAG, "AI skip-recovery (${routed.response.providerLabel}): все предложенные сиды отфильтрованы, используем локальный подбор")
            return null
        }
        for (seed in resolvedSeeds) {
            val primary = normalizeTrackTastePart(seed.artists.firstOrNull()?.name.orEmpty())
            if (primary.isNotEmpty()) {
                recentRecoveryPivotArtists.remove(primary)
                recentRecoveryPivotArtists.addLast(primary)
                while (recentRecoveryPivotArtists.size > MAX_RECENT_RECOVERY_ARTISTS) {
                    recentRecoveryPivotArtists.removeFirst()
                }
            }
        }
        val avoidGenres = resp.avoidGenres
            .map { normalizeTrackTastePart(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        // Targeted AI wave must stay inside the user's prompt instead of switching to an unrelated taste cluster.
        val strategy = if (aiContext.prompt.isNotBlank()) {
            AiRecoveryStrategy.CLEAN_CURRENT_CLUSTER
        } else {
            resp.parsedStrategy()
        }

        traceLogger?.recordAiRecovery(
            AiRecoveryTrace(
                ts = nowMs(),
                provider = routed.response.providerLabel,
                model = routed.response.model,
                latencyMs = routed.response.latencyMs,
                promptTokens = routed.response.promptTokens,
                completionTokens = routed.response.completionTokens,
                fallbackAttempts = routed.fallbackAttempts,
                strategy = strategy.name,
                diagnosis = resp.diagnosis.take(180),
                targetVibe = resp.targetVibe.takeIf { it.isNotBlank() },
                pivotSeeds = safeSeedQueries,
                resolvedSeeds = resolvedSeeds.map(::formatTrackLabel),
                avoidGenres = avoidGenres.toList(),
            )
        )
        if (resp.diagnosis.isNotBlank()) {
            lastAiNotice = "ИИ (${routed.response.providerLabel}): ${resp.diagnosis}"
        }
        AppLogger.i(
            TAG,
            "AI skip-recovery (${routed.response.providerLabel}): strategy=$strategy, seeds=${resolvedSeeds.size}, diag='${resp.diagnosis}'",
        )
        return AiRecoveryOutcome(
            diagnosis = resp.diagnosis,
            strategy = strategy,
            targetVibe = resp.targetVibe,
            resolvedSeeds = resolvedSeeds,
            avoidGenres = avoidGenres,
            providerLabel = routed.response.providerLabel,
        )
    }

    suspend fun loadDailyWaves(forceRefresh: Boolean = false) {
        val settings = getSettings()
        if (!settings.isReady || !settings.enableDailyWaves) {
            dailyWaves = emptyList()
            dailyWavesError = null
            return
        }
        if (isDailyWavesLoading) return

        val (likes, stats, _) = loadTasteInputs()
        val signature = "${likes.size}:${stats.size}:${likes.firstOrNull()?.key.orEmpty()}"
        val cachePath = dailyWavesCachePath()
        val now = nowMs()

        if (!forceRefresh && cachePath != null) {
            val cached = readDailyCache(cachePath)
            if (cached != null &&
                cached.tasteSignature == signature && cached.waves.isNotEmpty() &&
                now - cached.generatedAtMs in 0L until DAILY_CACHE_TTL_MS
            ) {
                dailyWaves = cached.waves
                dailyWavesError = null
                return
            }
        }

        isDailyWavesLoading = true
        dailyWavesError = null
        try {
            val digest = AiWavePromptBuilder.buildTasteDigest(likes, stats)
            val (sysPrompt, usrPrompt) = AiWavePromptBuilder.buildDailyWavesPrompts(digest)
            val routed = router.executeStructured(
                request = LlmCompletionRequest(
                    systemPrompt = sysPrompt,
                    userPrompt = usrPrompt,
                    maxTokens = 650,
                    temperature = 0.35,
                    timeoutMs = DAILY_WAVES_TIMEOUT_MS,
                    taskProfile = LlmTaskProfile.CREATIVE,
                ),
                parse = { raw -> decodeJson(raw, AiDailyWavesResponse.serializer()) },
                onFailure = { recordFailure("daily", it) },
            )
            val generated = routed?.value?.waves
                ?.filter { it.title.isNotBlank() && it.seeds.isNotEmpty() }
                ?.take(4)
                ?.mapIndexed { idx, card ->
                    card.copy(id = card.id.ifBlank { "daily_${now}_$idx" })
                }
                .orEmpty()

            if (generated.isNotEmpty()) {
                if (routed != null) {
                    traceLogger?.recordAiDailyWaves(
                        AiDailyWavesTrace(
                            ts = nowMs(),
                            provider = routed.response.providerLabel,
                            model = routed.response.model,
                            latencyMs = routed.response.latencyMs,
                            promptTokens = routed.response.promptTokens,
                            completionTokens = routed.response.completionTokens,
                            fallbackAttempts = routed.fallbackAttempts,
                            cardTitles = generated.map { it.title },
                        )
                    )
                }
                dailyWaves = generated
                dailyWavesError = null
                if (cachePath != null) {
                    writeDailyCache(
                        cachePath,
                        AiDailyWavesCache(
                            generatedAtMs = now,
                            tasteSignature = signature,
                            waves = generated,
                        ),
                    )
                }
            } else {
                dailyWavesError = "Не удалось обновить ИИ-волны дня"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.w(TAG, "Ошибка генерации ИИ-волн дня: ${e.message}")
            dailyWavesError = e.message ?: "Ошибка ИИ"
        } finally {
            isDailyWavesLoading = false
        }
    }

    private fun recordFailure(task: String, attempt: LlmFailedAttempt) {
        traceLogger?.recordAiError(
            AiErrorTrace(
                ts = nowMs(),
                task = task,
                provider = attempt.providerLabel,
                model = attempt.model,
                httpStatus = attempt.httpStatus,
                reason = attempt.reason,
            )
        )
    }

    private fun formatTrackLabel(track: FullTrackInfo): String {
        val artist = track.artists.joinToString(", ") { it.name }.trim()
        return if (artist.isNotEmpty()) "$artist — ${track.title}" else track.title
    }

    private suspend fun resolveSeedQueries(queries: List<String>): List<FullTrackInfo> {
        if (queries.isEmpty()) return emptyList()
        return coroutineScope {
            queries.map { query ->
                async(io) { resolveSingleSeed(query) }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun resolveSingleSeed(rawQuery: String): FullTrackInfo? {
        val cleanQuery = rawQuery.replace("—", "-").trim()
        if (cleanQuery.isEmpty()) return null
        val artistOnly = rawQuery.split(SEED_QUERY_SEP_REGEX).firstOrNull()?.trim().orEmpty()

        suspend fun searchTrack(q: String, matchQuery: String): FullTrackInfo? {
            if (isYouTubeEnabled()) {
                try {
                    val ytCandidates = searchYoutube(q, 5)
                    selectBestSeedCandidate(matchQuery, ytCandidates)?.let { return it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
            }
            if (hasYandexAccessToken()) {
                try {
                    val ymCandidates = searchYandex(q)
                    selectBestSeedCandidate(matchQuery, ymCandidates)?.let { return it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
            }
            return null
        }

        return searchTrack(cleanQuery, rawQuery)
            ?: artistOnly.takeIf { it.length >= 2 && !it.equals(cleanQuery, ignoreCase = true) }?.let { searchTrack(it, it) }
    }

    private suspend fun loadTasteInputs() = Triple(getLikes(), getStats(), getHistory())

    private fun buildOftenSkippedLabels(stats: List<io.github.audiz.player.TrackPlayStatEntry>): Set<String> =
        stats.filter { it.skipCount >= 2 && it.completedCount == 0 }
            .mapTo(HashSet()) { "${it.artist} ${it.title}" }

    private fun deduplicateTracks(tracks: List<FullTrackInfo>): List<FullTrackInfo> {
        val seen = HashSet<String>(tracks.size * 2)
        return tracks.filter { t ->
            val key = "${normalizeTrackTastePart(t.artists.firstOrNull()?.name.orEmpty())}|${normalizeTrackTastePart(t.title)}"
            t.id.isNotBlank() && seen.add(t.id) && (key == "|" || seen.add(key))
        }
    }

    private fun <T> decodeJson(raw: String, serializer: kotlinx.serialization.KSerializer<T>): T? {
        val extracted = AiWavePromptBuilder.extractJsonObject(raw) ?: return null
        return try {
            json.decodeFromString(serializer, extracted)
        } catch (_: Throwable) {
            null
        }
    }

    private fun dailyWavesCachePath(): String? {
        val base = getMusicStoragePath().trim()
        if (base.isEmpty()) return null
        return "${base.trimEnd('/', '\\')}/playlists/$DAILY_CACHE_FILE"
    }

    private suspend fun readDailyCache(path: String): AiDailyWavesCache? = withContext(io) {
        try {
            readTextFile(path)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                json.decodeFromString(AiDailyWavesCache.serializer(), it)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun writeDailyCache(path: String, cache: AiDailyWavesCache) = withContext(io) {
        try {
            writeTextFileAtomic(path, json.encodeToString(AiDailyWavesCache.serializer(), cache))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.w(TAG, "Не удалось сохранить кэш ИИ-волн дня: ${e.message}")
        }
    }

    internal companion object {
        private const val TAG = "AiWaveCoordinator"
        private const val DAILY_CACHE_FILE = "ai_daily_waves_cache.json"
        private const val DAILY_CACHE_TTL_MS = 24 * 60 * 60_000L
        private const val MAX_SANITIZE_CANDIDATES = 35
        private const val MAX_RECENT_RECOVERY_ARTISTS = 12
        private const val PLAN_TIMEOUT_MS = 10_000L
        private const val SANITIZE_TIMEOUT_MS = 6_000L
        private const val REGULAR_SANITIZE_COOLDOWN_MS = 25_000L
        private const val RECOVERY_TIMEOUT_MS = 7_000L
        private const val DAILY_WAVES_TIMEOUT_MS = 14_000L
        private val EXPLICIT_NEGATION_REGEX = Regex("(^|\\s)(без|кроме|исключи|убери|without|except|no\\s)", RegexOption.IGNORE_CASE)
        private val SEED_QUERY_SEP_REGEX = Regex("""\s*(?:—|–)\s*|\s+-\s+""")
        private val ARTIST_SPLIT_REGEX = Regex("""\s*(?:,|&|\bfeat\.?|\bft\.?)\s*""", RegexOption.IGNORE_CASE)
        private val EDIT_VERSION_REGEX = Regex("""\b(?:remix|live|cover|acoustic)\b""", RegexOption.IGNORE_CASE)
        private val FULL_ALBUM_SEED_REGEX = Regex(
            """\b(?:full\s+album|full\s+concert|megamix|nonstop|1\s*hour|2\s*hours?|compilation|playlist\s+mix|dj\s+set)\b|весь\s+альбом|полный\s+альбом""",
            RegexOption.IGNORE_CASE,
        )
        private const val MAX_SEED_DURATION_MS = 12 * 60_000L
        private val SUSPICIOUS_SANITIZE_TITLE_REGEX = Regex(
            """\b(?:cover|tribute|megamix|nonstop|medley|playthrough|gameplay|no\s+copyright|background\s+music|type\s+beat|tiktok|phonk|drill|bass\s*boosted|dj\s+set|full\s+album|mashup|reverb|amv|gmv|ost\s+mix)\b|кавер|фонк|подборка|нарезка|мегамикс|басс""",
            RegexOption.IGNORE_CASE,
        )
        private val SOFT_EDIT_OR_LIVE_REGEX = Regex(
            """\b(?:remix|rework|flip|live\s+at|live\s+in|concert|bootleg)\b|ремикс|концерт""",
            RegexOption.IGNORE_CASE,
        )
        private const val MAX_NORMAL_DURATION_MS = 9 * 60_000L
        private const val MIN_NORMAL_DURATION_MS = 55_000L

        internal fun needsRegularBatchSanitize(
            candidates: List<FullTrackInfo>,
            preferLatinScript: Boolean,
            allowOtherScripts: Boolean = true,
            likedKeys: Set<String> = emptySet(),
        ): Boolean {
            var softEditCount = 0
            for (track in candidates) {
                if (likedKeys.isNotEmpty() && OurWaveRanker.trackTasteKeys(track).any { it in likedKeys }) {
                    continue
                }
                if (track.durationMs > MAX_NORMAL_DURATION_MS || track.durationMs in 1L..MIN_NORMAL_DURATION_MS) {
                    return true
                }
                val title = track.title
                val artist = track.artists.joinToString(" ") { it.name }
                if (title.length > 75 || "//" in title || " | " in title || isShoutingAllCapsTitle(title)) {
                    return true
                }
                if (SUSPICIOUS_SANITIZE_TITLE_REGEX.containsMatchIn(title) ||
                    SUSPICIOUS_SANITIZE_TITLE_REGEX.containsMatchIn(artist)
                ) {
                    return true
                }
                if (SOFT_EDIT_OR_LIVE_REGEX.containsMatchIn(title)) {
                    softEditCount++
                    if (softEditCount >= 2) return true
                }
                if (preferLatinScript && OurWaveRanker.hasCyrillicText(track)) {
                    return true
                }
                if (!allowOtherScripts && OurWaveRanker.hasOtherNonLatinScript(track)) {
                    return true
                }
            }
            return false
        }

        private fun isShoutingAllCapsTitle(title: String): Boolean {
            var letterCount = 0
            var hasLower = false
            for (ch in title) {
                if (ch.isLetter()) {
                    letterCount++
                    if (ch.isLowerCase()) {
                        hasLower = true
                        break
                    }
                }
            }
            if (hasLower || letterCount < 12) return false
            val words = title.trim().split(' ').count { it.any(Char::isLetter) }
            return words >= 3
        }

        internal fun selectBestSeedCandidate(rawQuery: String, candidates: List<FullTrackInfo>): FullTrackInfo? {
            if (candidates.isEmpty()) return null
            val parts = rawQuery.trim().split(SEED_QUERY_SEP_REGEX, limit = 2)
            val expectedArtistRaw = parts.firstOrNull().orEmpty().trim()
            val expectedTitle = foldSeedText(parts.getOrNull(1).orEmpty())
            val expectedArtists = splitNormalizedArtists(expectedArtistRaw)
            val queryAllowsEdits = EDIT_VERSION_REGEX.containsMatchIn(rawQuery)

            var best: FullTrackInfo? = null
            var bestScore = Int.MIN_VALUE
            val expectedTitleWords = expectedTitle.split(' ').filter { it.length >= 3 }
            for (candidate in candidates) {
                if (OurWaveRanker.isLowQualityUpload(candidate)) continue
                if (candidate.durationMs > MAX_SEED_DURATION_MS) continue
                if (FULL_ALBUM_SEED_REGEX.containsMatchIn(candidate.title)) continue
                val candArtists = candidate.artists.flatMap { splitNormalizedArtists(it.name) }
                var artistScore = 0
                if (expectedArtists.isNotEmpty()) {
                    var matched = false
                    for (exp in expectedArtists) {
                        for (cand in candArtists) {
                            if (cand == exp) {
                                matched = true
                                artistScore = maxOf(artistScore, 3)
                            } else if (minOf(exp.length, cand.length) >= 3 && (exp in cand || cand in exp)) {
                                matched = true
                                artistScore = maxOf(artistScore, 2)
                            }
                        }
                    }
                    if (!matched) continue
                }
                val candTitle = foldSeedText(candidate.title)
                val titleMatched = expectedTitle.length < 3 ||
                    expectedTitle in candTitle ||
                    candTitle in expectedTitle ||
                    (expectedTitleWords.isNotEmpty() &&
                        expectedTitleWords.count { it in candTitle } * 2 >= expectedTitleWords.size)
                if (expectedTitle.length >= 4 && !titleMatched) continue
                val titleScore = if (expectedTitle.length >= 3 && (expectedTitle in candTitle || candTitle in expectedTitle)) {
                    4
                } else if (expectedTitle.length >= 3 && titleMatched) {
                    2
                } else {
                    0
                }
                val editPenalty = if (!queryAllowsEdits && EDIT_VERSION_REGEX.containsMatchIn(candidate.title)) -2 else 0
                val total = artistScore + titleScore + editPenalty
                if (total > bestScore) {
                    bestScore = total
                    best = candidate
                }
            }
            return best
        }

        private fun splitNormalizedArtists(raw: String): List<String> {
            val full = foldSeedText(raw)
            if (full.isEmpty()) return emptyList()
            val split = raw.split(ARTIST_SPLIT_REGEX).map(::foldSeedText).filter { it.isNotEmpty() }
            return (listOf(full) + split).distinct()
        }

        private fun foldSeedText(raw: String): String {
            val normalized = normalizeTrackTastePart(raw)
            if (normalized.isEmpty()) return ""
            return buildString(normalized.length) {
                for (ch in normalized) {
                    append(
                        when (ch) {
                            'á', 'à', 'â', 'ä', 'ã', 'å' -> 'a'
                            'é', 'è', 'ê', 'ë' -> 'e'
                            'í', 'ì', 'î', 'ï' -> 'i'
                            'ó', 'ò', 'ô', 'ö', 'õ', 'ø' -> 'o'
                            'ú', 'ù', 'û', 'ü' -> 'u'
                            'ñ' -> 'n'
                            'ç' -> 'c'
                            'ý', 'ÿ' -> 'y'
                            else -> ch
                        }
                    )
                }
            }
        }
    }
}
