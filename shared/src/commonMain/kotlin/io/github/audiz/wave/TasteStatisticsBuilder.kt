package io.github.audiz.wave

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.TrackPlayStatEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.roundToInt

data class TasteGenreStat(
    val name: String,
    val share: Float,
    val count: Int,
)

data class TasteArtistNeighbor(
    val name: String,
    val weightPercent: Int,
)

data class TasteArtistStat(
    val name: String,
    val score: Float,
    val share: Float,
    val likesCount: Int,
    val completedCount: Int,
    val topNeighbors: List<String>,
    val neighbors: List<TasteArtistNeighbor> = emptyList(),
)

data class TasteTrackStat(
    val artist: String,
    val title: String,
    val completedCount: Int,
    val isLiked: Boolean,
    val softLikeLevel: Float,
    val track: FullTrackInfo,
)

data class TasteDecadeStat(
    val decade: Int,
    val label: String,
    val count: Int,
    val share: Float,
)

data class TasteSourceStat(
    val key: String,
    val label: String,
    val count: Int,
    val share: Float,
)

@Serializable
data class AiProviderTelemetryStat(
    val provider: String,
    val calls: Int = 0,
    val errors: Int = 0,
    val totalTokens: Int = 0,
    val avgLatencyMs: Long = 0L,
)

@Serializable
data class AiWaveTelemetrySummary(
    val totalCalls: Int = 0,
    val planCalls: Int = 0,
    val sanitizeCalls: Int = 0,
    val recoveryCalls: Int = 0,
    val dailyCalls: Int = 0,
    val dailyCardLaunches: Int = 0,
    val fallbackSwitches: Int = 0,
    val errorCount: Int = 0,
    val totalTokens: Int = 0,
    val avgLatencyMs: Long = 0L,
    val totalPickedTracks: Int = 0,
    val totalDroppedTracks: Int = 0,
    val aiWaveHitRatePercent: Int? = null,
    val aiWaveEvaluatedTracks: Int = 0,
    val postSanitizeHitRatePercent: Int? = null,
    val postSanitizeEvaluatedTracks: Int = 0,
    val postRecoveryHitRatePercent: Int? = null,
    val postRecoveryEvaluatedTracks: Int = 0,
    val providers: List<AiProviderTelemetryStat> = emptyList(),
) {
    val hasAnyActivity: Boolean
        get() = totalCalls > 0 || dailyCardLaunches > 0 || errorCount > 0 || aiWaveEvaluatedTracks > 0
}

data class TasteStatisticsSnapshot(
    val totalTrackedTracks: Int = 0,
    val totalCompletedPlays: Int = 0,
    val estimatedListeningMinutes: Long = 0L,
    val likesCount: Int = 0,
    val softLikesCount: Int = 0,
    val graphArtistCount: Int = 0,
    val graphEdgeCount: Int = 0,
    val likedArtistsCovered: Int = 0,
    val likedArtistsTotal: Int = 0,
    val waveLockedHitRatePercent: Int? = null,
    val waveExploringHitRatePercent: Int? = null,
    val waveAvgTimeToVibe: Float? = null,
    val waveEvaluatedTracks: Int = 0,
    val fatiguedTracksCount: Int = 0,
    val rediscoveryTracksCount: Int = 0,
    val decades: List<TasteDecadeStat> = emptyList(),
    val sources: List<TasteSourceStat> = emptyList(),
    val topGenres: List<TasteGenreStat> = emptyList(),
    val topArtists: List<TasteArtistStat> = emptyList(),
    val topTracks: List<TasteTrackStat> = emptyList(),
    val topSoftLikedTracks: List<TasteTrackStat> = emptyList(),
    val aiTelemetry: AiWaveTelemetrySummary = AiWaveTelemetrySummary(),
)

@Serializable
data class OurWaveDiagnosticSummary(
    val exportedAtMs: Long,
    val totalTrackedTracks: Int,
    val totalCompletedPlays: Int,
    val estimatedListeningMinutes: Long,
    val likesCount: Int,
    val softLikesCount: Int,
    val graphArtistCount: Int,
    val graphEdgeCount: Int,
    val likedArtistsCovered: Int,
    val likedArtistsTotal: Int,
    val waveLockedHitRatePercent: Int? = null,
    val waveExploringHitRatePercent: Int? = null,
    val waveEvaluatedTracks: Int = 0,
)

@Serializable
data class OurWaveSanitizedTrackStat(
    val key: String,
    val source: String,
    val artist: String = "",
    val title: String = "",
    val year: Int? = null,
    val genre: String? = null,
    val durationMs: Long = 0L,
    val playCount: Int = 0,
    val completedCount: Int = 0,
    val skipCount: Int = 0,
    val recentSkips: Int = 0,
    val decayedRecentPlays: Float = 0f,
    val lastPlayedAt: Long = 0L,
    val lastCompletedAt: Long = 0L,
    val lastSkippedAt: Long = 0L,
)

@Serializable
data class OurWaveDiagnosticExport(
    val version: Int = 2,
    val summary: OurWaveDiagnosticSummary,
    val aiSummary: AiWaveTelemetrySummary? = null,
    val similarityEdges: Map<String, Map<String, Float>> = emptyMap(),
    val trackStats: List<OurWaveSanitizedTrackStat> = emptyList(),
    val traceEvents: List<String> = emptyList(),
)

object TasteStatisticsBuilder {

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val compactJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun build(
        likes: List<LikedTrackEntry>,
        trackStats: List<TrackPlayStatEntry>,
        graphEdges: Map<String, Map<String, Float>>,
        traceLines: List<String> = emptyList(),
        nowMs: Long = 0L,
    ): TasteStatisticsSnapshot {
        val likedLookupKeys = HashSet<String>(likes.size * 4)
        val displayArtistByNorm = HashMap<String, String>()
        val artistLikes = HashMap<String, Int>()
        val artistCompleted = HashMap<String, Int>()
        val genreWeights = HashMap<String, Int>()
        val decadeWeights = HashMap<Int, Int>()
        val sourceWeights = HashMap<String, Int>()
        val likedPrimaryArtists = HashSet<String>()

        fun registerDisplayArtist(raw: String): String {
            val clean = raw.trim()
            val norm = normalizeGraphArtist(clean)
            if (norm.isNotEmpty() && norm !in displayArtistByNorm && clean.isNotEmpty()) {
                displayArtistByNorm[norm] = clean
            }
            return norm
        }

        for (like in likes) {
            likedLookupKeys.add(like.key)
            likedLookupKeys.addAll(
                buildExpandedLookupKeys(like.artist, like.title, like.version)
            )
            val primaryRaw = like.artist.substringBefore(",").trim()
            val primaryNorm = registerDisplayArtist(primaryRaw)
            if (primaryNorm.isNotEmpty()) {
                likedPrimaryArtists.add(primaryNorm)
                artistLikes[primaryNorm] = (artistLikes[primaryNorm] ?: 0) + 1
            }
            val genre = like.genre?.trim()?.takeIf { it.isNotEmpty() }
            if (genre != null) {
                val gNorm = normalizeTrackTastePart(genre)
                if (gNorm.isNotEmpty()) {
                    genreWeights[gNorm] = (genreWeights[gNorm] ?: 0) + 2
                }
            }
            val year = like.year ?: 0
            if (year in 1950..2035) {
                val decade = (year / 10) * 10
                decadeWeights[decade] = (decadeWeights[decade] ?: 0) + 1
            }
        }

        var totalCompletedPlays = 0
        var estimatedListeningMs = 0L
        var fatiguedTracksCount = 0
        var rediscoveryTracksCount = 0

        data class MergedTrackAggregate(
            var bestEntry: TrackPlayStatEntry,
            var cleanTitle: String,
            var totalCompleted: Int,
            var totalSkips: Int,
            var anyRecentSkips: Boolean,
            var isLiked: Boolean,
            var bestSoftLevel: Float,
        )

        val mergedByCanonicalKey = LinkedHashMap<String, MergedTrackAggregate>()

        for (stat in trackStats) {
            totalCompletedPlays += stat.completedCount
            val dur = if (stat.durationMs > 0L) stat.durationMs else 210_000L
            estimatedListeningMs += stat.completedCount.toLong() * dur

            if (nowMs > 0L) {
                if (stat.isFatigued(nowMs)) fatiguedTracksCount++
                if (stat.isRediscoveryCandidate(nowMs)) rediscoveryTracksCount++
            }

            val primaryRaw = stat.artist.substringBefore(",").trim()
            val primaryNorm = registerDisplayArtist(primaryRaw)
            if (primaryNorm.isNotEmpty() && stat.completedCount > 0) {
                artistCompleted[primaryNorm] = (artistCompleted[primaryNorm] ?: 0) + stat.completedCount
            }

            val genre = stat.genre?.trim()?.takeIf { it.isNotEmpty() }
            if (genre != null && stat.completedCount > 0) {
                val gNorm = normalizeTrackTastePart(genre)
                if (gNorm.isNotEmpty()) {
                    genreWeights[gNorm] = (genreWeights[gNorm] ?: 0) + stat.completedCount
                }
            }

            val year = stat.year ?: 0
            if (year in 1950..2035 && stat.completedCount > 0) {
                val decade = (year / 10) * 10
                decadeWeights[decade] = (decadeWeights[decade] ?: 0) + stat.completedCount
            }

            if (stat.completedCount > 0) {
                val srcKey = detectSourceKey(stat.trackId)
                sourceWeights[srcKey] = (sourceWeights[srcKey] ?: 0) + stat.completedCount
            }

            if (stat.completedCount <= 0 || stat.title.isBlank()) continue

            val cleanedTitle = stripRedundantArtistPrefix(stat.artist, stat.title)
            val statLookupKeys = buildExpandedLookupKeys(stat.artist, cleanedTitle, stat.version) + stat.key
            val isLiked = statLookupKeys.any { it in likedLookupKeys }
            val canonicalGroupKey = statLookupKeys.firstOrNull { it.isNotBlank() } ?: stat.key

            val existing = mergedByCanonicalKey[canonicalGroupKey]
            if (existing == null) {
                val softLvl = if (isLiked) 0f else stat.softLikeLevel()
                mergedByCanonicalKey[canonicalGroupKey] = MergedTrackAggregate(
                    bestEntry = stat,
                    cleanTitle = cleanedTitle,
                    totalCompleted = stat.completedCount,
                    totalSkips = stat.skipCount,
                    anyRecentSkips = stat.recentSkips > 0,
                    isLiked = isLiked,
                    bestSoftLevel = softLvl,
                )
            } else {
                existing.totalCompleted += stat.completedCount
                existing.totalSkips += stat.skipCount
                existing.anyRecentSkips = existing.anyRecentSkips || stat.recentSkips > 0
                existing.isLiked = existing.isLiked || isLiked
                if (stat.completedCount > existing.bestEntry.completedCount ||
                    (existing.bestEntry.coverUri.isNullOrBlank() && !stat.coverUri.isNullOrBlank())
                ) {
                    existing.bestEntry = stat
                    existing.cleanTitle = cleanedTitle
                }
                existing.bestSoftLevel = if (existing.isLiked) {
                    0f
                } else if (existing.totalCompleted >= 2 && existing.totalCompleted > existing.totalSkips && !existing.anyRecentSkips) {
                    (existing.totalCompleted.toFloat() / 20f).coerceIn(0.1f, 1f)
                } else {
                    0f
                }
            }
        }

        val allMergedTracks = mergedByCanonicalKey.values.map { agg ->
            val trackInfo = agg.bestEntry.toFullTrackInfo().copy(title = agg.cleanTitle)
            TasteTrackStat(
                artist = agg.bestEntry.artist.ifBlank { "Неизвестный исполнитель" },
                title = agg.cleanTitle,
                completedCount = agg.totalCompleted,
                isLiked = agg.isLiked,
                softLikeLevel = agg.bestSoftLevel,
                track = trackInfo,
            )
        }

        val softLikedList = allMergedTracks
            .filter { !it.isLiked && it.softLikeLevel > 0f }
            .sortedByDescending { it.completedCount }

        val topTracksList = allMergedTracks
            .sortedByDescending { it.completedCount }
            .take(30)

        val totalGraphEdges = graphEdges.values.sumOf { it.size }
        val likedArtistsCovered = likedPrimaryArtists.count { it in graphEdges }

        // Топ жанров
        val totalGenreScore = genreWeights.values.sum().coerceAtLeast(1)
        val topGenres = genreWeights.entries
            .sortedByDescending { it.value }
            .take(6)
            .map { (name, count) ->
                TasteGenreStat(
                    name = formatGenreLabel(name),
                    share = count.toFloat() / totalGenreScore.toFloat(),
                    count = count,
                )
            }

        // Десятилетия
        val maxDecadeCount = decadeWeights.values.maxOrNull()?.coerceAtLeast(1) ?: 1
        val decades = decadeWeights.entries
            .sortedBy { it.key }
            .map { (decade, count) ->
                TasteDecadeStat(
                    decade = decade,
                    label = "${decade % 100}-е".let { if (decade >= 2000) "$decade-е" else it },
                    count = count,
                    share = count.toFloat() / maxDecadeCount.toFloat(),
                )
            }

        // Источники прослушивания
        val totalSourceCount = sourceWeights.values.sum().coerceAtLeast(1)
        val sources = sourceWeights.entries
            .sortedByDescending { it.value }
            .map { (key, count) ->
                TasteSourceStat(
                    key = key,
                    label = formatSourceLabel(key),
                    count = count,
                    share = count.toFloat() / totalSourceCount.toFloat(),
                )
            }

        // Топ артистов + до 10 соседей из графа с весом в %
        val allArtists = HashSet<String>(artistLikes.size + artistCompleted.size)
        allArtists.addAll(artistLikes.keys)
        allArtists.addAll(artistCompleted.keys)
        val scoredArtists = allArtists.map { norm ->
            val l = artistLikes[norm] ?: 0
            val c = artistCompleted[norm] ?: 0
            val score = l * 2.5f + c * 1.0f
            Triple(norm, score, l to c)
        }.sortedByDescending { it.second }.take(20)
        val maxArtistScore = scoredArtists.firstOrNull()?.second?.coerceAtLeast(1f) ?: 1f
        val topArtists = scoredArtists.map { (norm, score, counts) ->
            val detailedNeighbors = graphEdges[norm]
                ?.entries
                ?.sortedByDescending { it.value }
                ?.take(10)
                ?.map { (nbrNorm, weight) ->
                    TasteArtistNeighbor(
                        name = displayArtistByNorm[nbrNorm] ?: capitalizeWords(nbrNorm),
                        weightPercent = (weight.coerceIn(0f, 1f) * 100f).roundToInt(),
                    )
                }
                .orEmpty()
            TasteArtistStat(
                name = displayArtistByNorm[norm] ?: capitalizeWords(norm),
                score = score,
                share = (score / maxArtistScore).coerceIn(0.08f, 1f),
                likesCount = counts.first,
                completedCount = counts.second,
                topNeighbors = detailedNeighbors.take(3).map { it.name },
                neighbors = detailedNeighbors,
            )
        }

        // Метрики Нашей Волны и ИИ-волны из единого трейса (EXPLORING vs LOCKED + Time-to-Vibe + AI telemetry)
        var lockedTotal = 0
        var lockedPositive = 0
        var exploringTotal = 0
        var exploringPositive = 0
        var totalOutcomes = 0
        val ttvValues = ArrayList<Int>()
        var currentSessionSkips = 0
        var sessionHitFound = false
        var lastEventTs = 0L
        var currentSessionMode: String? = null

        var aiPlanCalls = 0
        var aiSanitizeCalls = 0
        var aiRecoveryCalls = 0
        var aiDailyCalls = 0
        var aiDailyCardLaunches = 0
        var aiFallbackSwitches = 0
        var aiErrorCount = 0
        var aiTotalTokens = 0
        var aiTotalLatencyMs = 0L
        var aiLatencySamples = 0
        var aiTotalPicked = 0
        var aiTotalDropped = 0
        var aiWaveTotal = 0
        var aiWavePositive = 0
        var postSanitizeWindow = 0
        var postSanitizeTotal = 0
        var postSanitizePositive = 0
        var postRecoveryWindow = 0
        var postRecoveryTotal = 0
        var postRecoveryPositive = 0

        data class ProviderAcc(
            var calls: Int = 0,
            var errors: Int = 0,
            var totalTokens: Int = 0,
            var totalLatencyMs: Long = 0L,
            var latencySamples: Int = 0,
        )
        val providerAccs = LinkedHashMap<String, ProviderAcc>()

        fun recordAiCall(provider: String, latencyMs: Long, tokens: Int, fallbacks: Int) {
            aiTotalTokens += tokens.coerceAtLeast(0)
            aiFallbackSwitches += fallbacks.coerceAtLeast(0)
            if (latencyMs > 0L) {
                aiTotalLatencyMs += latencyMs
                aiLatencySamples++
            }
            if (provider.isNotBlank() && provider != "daily_cache") {
                val acc = providerAccs.getOrPut(provider) { ProviderAcc() }
                acc.calls++
                acc.totalTokens += tokens.coerceAtLeast(0)
                if (latencyMs > 0L) {
                    acc.totalLatencyMs += latencyMs
                    acc.latencySamples++
                }
            }
        }

        for (line in traceLines) {
            if (!line.contains("\"event\":\"")) continue
            try {
                val obj = compactJson.parseToJsonElement(line).jsonObject
                val event = obj["event"]?.jsonPrimitive?.content ?: continue
                val ts = obj["ts"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                val isNewSession = event == "session_start" || (lastEventTs > 0L && ts - lastEventTs > 30 * 60_000L)
                if (isNewSession) {
                    currentSessionSkips = 0
                    sessionHitFound = false
                    postSanitizeWindow = 0
                    postRecoveryWindow = 0
                    if (event == "session_start") {
                        currentSessionMode = obj["mode"]?.jsonPrimitive?.content
                    } else {
                        currentSessionMode = null
                    }
                }
                if (ts > 0L) lastEventTs = ts

                when (event) {
                    "outcome" -> {
                        totalOutcomes++
                        val phaseBefore = obj["phaseBefore"]?.jsonPrimitive?.content
                        val verdict = obj["verdict"]?.jsonPrimitive?.content
                        val isPositive = verdict == "POSITIVE_VIBE" || verdict == "LIKED"
                        if (phaseBefore == "LOCKED") {
                            lockedTotal++
                            if (isPositive) lockedPositive++
                        } else if (phaseBefore == "EXPLORING") {
                            exploringTotal++
                            if (isPositive) exploringPositive++
                        }
                        if (currentSessionMode == "AI_PROMPT") {
                            aiWaveTotal++
                            if (isPositive) aiWavePositive++
                        }
                        if (postSanitizeWindow > 0) {
                            postSanitizeWindow--
                            postSanitizeTotal++
                            if (isPositive) postSanitizePositive++
                        }
                        if (postRecoveryWindow > 0) {
                            postRecoveryWindow--
                            postRecoveryTotal++
                            if (isPositive) postRecoveryPositive++
                        }
                        if (!sessionHitFound) {
                            if (isPositive) {
                                ttvValues.add(currentSessionSkips)
                                sessionHitFound = true
                            } else if (verdict == "SKIP_NOT_IN_MOOD") {
                                currentSessionSkips++
                            }
                        }
                    }
                    "ai_plan" -> {
                        val source = obj["source"]?.jsonPrimitive?.content.orEmpty()
                        val provider = obj["provider"]?.jsonPrimitive?.content.orEmpty()
                        if (source == "daily_card" || provider == "daily_cache") {
                            aiDailyCardLaunches++
                        } else {
                            aiPlanCalls++
                            val latency = obj["latencyMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                            val pTok = obj["promptTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                            val cTok = obj["completionTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                            val fb = obj["fallbackAttempts"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                            recordAiCall(provider, latency, pTok + cTok, fb)
                        }
                    }
                    "ai_sanitize" -> {
                        aiSanitizeCalls++
                        postSanitizeWindow = 3
                        val provider = obj["provider"]?.jsonPrimitive?.content.orEmpty()
                        val latency = obj["latencyMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                        val pTok = obj["promptTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        val cTok = obj["completionTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        val fb = obj["fallbackAttempts"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        aiTotalPicked += obj["pickedCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        aiTotalDropped += obj["droppedCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        recordAiCall(provider, latency, pTok + cTok, fb)
                    }
                    "ai_recovery" -> {
                        aiRecoveryCalls++
                        postRecoveryWindow = 3
                        val provider = obj["provider"]?.jsonPrimitive?.content.orEmpty()
                        val latency = obj["latencyMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                        val pTok = obj["promptTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        val cTok = obj["completionTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        val fb = obj["fallbackAttempts"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        recordAiCall(provider, latency, pTok + cTok, fb)
                    }
                    "ai_daily" -> {
                        aiDailyCalls++
                        val provider = obj["provider"]?.jsonPrimitive?.content.orEmpty()
                        val latency = obj["latencyMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                        val pTok = obj["promptTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        val cTok = obj["completionTokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        val fb = obj["fallbackAttempts"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                        recordAiCall(provider, latency, pTok + cTok, fb)
                    }
                    "ai_error" -> {
                        aiErrorCount++
                        val provider = obj["provider"]?.jsonPrimitive?.content.orEmpty()
                        if (provider.isNotBlank()) {
                            providerAccs.getOrPut(provider) { ProviderAcc() }.errors++
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        val lockedHitRate = if (lockedTotal >= 5) {
            ((lockedPositive.toDouble() / lockedTotal.toDouble()) * 100.0).roundToInt()
        } else {
            null
        }
        val exploringHitRate = if (exploringTotal >= 5) {
            ((exploringPositive.toDouble() / exploringTotal.toDouble()) * 100.0).roundToInt()
        } else {
            null
        }
        val avgTtv = if (ttvValues.isNotEmpty()) {
            val sorted = ttvValues.sorted()
            val mid = sorted.size / 2
            if (sorted.size % 2 == 1) sorted[mid].toFloat() else (sorted[mid - 1] + sorted[mid]) / 2f
        } else {
            null
        }
        val aiTotalCalls = aiPlanCalls + aiSanitizeCalls + aiRecoveryCalls + aiDailyCalls
        val aiTelemetry = AiWaveTelemetrySummary(
            totalCalls = aiTotalCalls,
            planCalls = aiPlanCalls,
            sanitizeCalls = aiSanitizeCalls,
            recoveryCalls = aiRecoveryCalls,
            dailyCalls = aiDailyCalls,
            dailyCardLaunches = aiDailyCardLaunches,
            fallbackSwitches = aiFallbackSwitches,
            errorCount = aiErrorCount,
            totalTokens = aiTotalTokens,
            avgLatencyMs = if (aiLatencySamples > 0) aiTotalLatencyMs / aiLatencySamples else 0L,
            totalPickedTracks = aiTotalPicked,
            totalDroppedTracks = aiTotalDropped,
            aiWaveHitRatePercent = if (aiWaveTotal >= 3) {
                ((aiWavePositive.toDouble() / aiWaveTotal.toDouble()) * 100.0).roundToInt()
            } else null,
            aiWaveEvaluatedTracks = aiWaveTotal,
            postSanitizeHitRatePercent = if (postSanitizeTotal >= 3) {
                ((postSanitizePositive.toDouble() / postSanitizeTotal.toDouble()) * 100.0).roundToInt()
            } else null,
            postSanitizeEvaluatedTracks = postSanitizeTotal,
            postRecoveryHitRatePercent = if (postRecoveryTotal >= 3) {
                ((postRecoveryPositive.toDouble() / postRecoveryTotal.toDouble()) * 100.0).roundToInt()
            } else null,
            postRecoveryEvaluatedTracks = postRecoveryTotal,
            providers = providerAccs.entries
                .sortedByDescending { it.value.calls }
                .map { (name, acc) ->
                    AiProviderTelemetryStat(
                        provider = name,
                        calls = acc.calls,
                        errors = acc.errors,
                        totalTokens = acc.totalTokens,
                        avgLatencyMs = if (acc.latencySamples > 0) acc.totalLatencyMs / acc.latencySamples else 0L,
                    )
                },
        )

        return TasteStatisticsSnapshot(
            totalTrackedTracks = trackStats.size,
            totalCompletedPlays = totalCompletedPlays,
            estimatedListeningMinutes = estimatedListeningMs / 60_000L,
            likesCount = likes.size,
            softLikesCount = softLikedList.size,
            graphArtistCount = graphEdges.size,
            graphEdgeCount = totalGraphEdges,
            likedArtistsCovered = likedArtistsCovered,
            likedArtistsTotal = likedPrimaryArtists.size,
            waveLockedHitRatePercent = lockedHitRate,
            waveExploringHitRatePercent = exploringHitRate,
            waveAvgTimeToVibe = avgTtv,
            waveEvaluatedTracks = totalOutcomes,
            fatiguedTracksCount = fatiguedTracksCount,
            rediscoveryTracksCount = rediscoveryTracksCount,
            decades = decades,
            sources = sources,
            topGenres = topGenres,
            topArtists = topArtists,
            topTracks = topTracksList,
            topSoftLikedTracks = softLikedList.take(50),
            aiTelemetry = aiTelemetry,
        )
    }

    fun buildExportJson(
        snapshot: TasteStatisticsSnapshot,
        graphEdges: Map<String, Map<String, Float>>,
        trackStats: List<TrackPlayStatEntry>,
        traceLines: List<String>,
        exportedAtMs: Long,
    ): String {
        val sanitizedStats = trackStats.map { s ->
            OurWaveSanitizedTrackStat(
                key = s.key,
                source = detectSourceKey(s.trackId),
                artist = s.artist,
                title = s.title,
                year = s.year,
                genre = s.genre,
                durationMs = s.durationMs,
                playCount = s.playCount,
                completedCount = s.completedCount,
                skipCount = s.skipCount,
                recentSkips = s.recentSkips,
                decayedRecentPlays = s.decayedRecentPlays,
                lastPlayedAt = s.lastPlayedAt,
                lastCompletedAt = s.lastCompletedAt,
                lastSkippedAt = s.lastSkippedAt,
            )
        }
        val payload = OurWaveDiagnosticExport(
            version = 2,
            summary = OurWaveDiagnosticSummary(
                exportedAtMs = exportedAtMs,
                totalTrackedTracks = snapshot.totalTrackedTracks,
                totalCompletedPlays = snapshot.totalCompletedPlays,
                estimatedListeningMinutes = snapshot.estimatedListeningMinutes,
                likesCount = snapshot.likesCount,
                softLikesCount = snapshot.softLikesCount,
                graphArtistCount = snapshot.graphArtistCount,
                graphEdgeCount = snapshot.graphEdgeCount,
                likedArtistsCovered = snapshot.likedArtistsCovered,
                likedArtistsTotal = snapshot.likedArtistsTotal,
                waveLockedHitRatePercent = snapshot.waveLockedHitRatePercent,
                waveExploringHitRatePercent = snapshot.waveExploringHitRatePercent,
                waveEvaluatedTracks = snapshot.waveEvaluatedTracks,
            ),
            aiSummary = snapshot.aiTelemetry.takeIf { it.hasAnyActivity },
            similarityEdges = graphEdges,
            trackStats = sanitizedStats,
            traceEvents = traceLines.takeLast(800),
        )
        return prettyJson.encodeToString(OurWaveDiagnosticExport.serializer(), payload)
    }

    internal fun stripRedundantArtistPrefix(artist: String, title: String): String {
        val cleanTitle = title.trim()
        val primaryArtist = artist.substringBefore(",").trim()
        if (primaryArtist.length < 2 || cleanTitle.length <= primaryArtist.length + 3) return cleanTitle
        for (sep in listOf(" - ", " — ", " – ", ": ")) {
            val prefix = primaryArtist + sep
            if (cleanTitle.startsWith(prefix, ignoreCase = true)) {
                val stripped = cleanTitle.substring(prefix.length).trim()
                if (stripped.isNotEmpty()) return stripped
            }
        }
        return cleanTitle
    }

    private fun buildExpandedLookupKeys(artist: String, title: String, version: String?): List<String> {
        val artists = artist.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val keys = LinkedHashSet<String>()
        keys.addAll(buildTrackTasteLookupKeys(artist, title, artists, version))
        val stripped = stripRedundantArtistPrefix(artist, title)
        if (stripped != title) {
            keys.addAll(buildTrackTasteLookupKeys(artist, stripped, artists, version))
        }
        return keys.toList()
    }

    private fun detectSourceKey(trackId: String): String = when {
        trackId.startsWith("yt:") -> "yt"
        trackId.startsWith("sc:") -> "sc"
        trackId.startsWith("dz:") -> "dz"
        trackId.startsWith("local:") || trackId.contains('/') || trackId.contains('\\') -> "local"
        else -> "ym"
    }

    private fun formatSourceLabel(key: String): String = when (key) {
        "yt" -> "YouTube"
        "ym" -> "Яндекс"
        "sc" -> "SoundCloud"
        "dz" -> "Deezer"
        "local" -> "Диск"
        else -> key
    }

    private fun formatGenreLabel(raw: String): String = when (raw) {
        "electronics" -> "Электроника"
        "newage" -> "Нью-эйдж"
        "pop" -> "Поп"
        "rock" -> "Рок"
        "trance" -> "Транс"
        "epicmetal" -> "Эпик-метал"
        "gothicmetal" -> "Готик-метал"
        "alternativemetal" -> "Альт-метал"
        "classicmetal" -> "Классик-метал"
        "alternative" -> "Альтернатива"
        "dance" -> "Танцевальная"
        "disco" -> "Диско"
        "indie" -> "Инди"
        "estrada" -> "Эстрада"
        "soundtrack" -> "Саундтреки"
        "rusrock" -> "Русский рок"
        "ruspop" -> "Русский поп"
        "metal" -> "Метал"
        "hiphop", "rap" -> "Хип-хоп"
        "jazz" -> "Джаз"
        "classical" -> "Классика"
        else -> capitalizeWords(raw)
    }

    private fun capitalizeWords(text: String): String =
        text.split(" ").filter { it.isNotEmpty() }.joinToString(" ") { w ->
            w.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
}
