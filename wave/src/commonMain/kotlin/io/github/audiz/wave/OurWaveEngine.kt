package io.github.audiz.wave

import io.github.audiz.external.normalizeCanonicalTrackId
import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.likes.PROVIDER_YOUTUBE
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.likes.toPlaybackTrackInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.ThematicWavePreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random

enum class OurWaveMode {
    PERSONAL,
    DISCOVER,
    OFFLINE,
    TRACK,
}

object OurWaveSeeds {
    const val PREFIX = "our:"
    const val PERSONAL = "our:personal"
    const val DISCOVER = "our:discover"
    const val OFFLINE = "our:offline"
    const val TRACK_PREFIX = "our:track:"

    val PRESETS: List<ThematicWavePreset> = listOf(
        ThematicWavePreset("Для меня", listOf(PERSONAL), "По лайкам и истории"),
        ThematicWavePreset("Открытия", listOf(DISCOVER), "Похожие треки без избранного"),
        ThematicWavePreset("Офлайн", listOf(OFFLINE), "Из локальной библиотеки"),
    )

    fun isOurWaveSeeds(seeds: List<String>): Boolean =
        seeds.any { it.startsWith(PREFIX) }

    fun trackSeed(trackId: String): String = "$TRACK_PREFIX$trackId"

    fun extractAnchorTrackId(seeds: List<String>): String? =
        seeds.firstOrNull { it.startsWith(TRACK_PREFIX) }?.removePrefix(TRACK_PREFIX)?.takeIf { it.isNotBlank() }

    fun modeForSeeds(seeds: List<String>): OurWaveMode {
        val first = seeds.firstOrNull { it.startsWith(PREFIX) }.orEmpty()
        return when {
            first == OFFLINE -> OurWaveMode.OFFLINE
            first == DISCOVER -> OurWaveMode.DISCOVER
            first.startsWith(TRACK_PREFIX) -> OurWaveMode.TRACK
            else -> OurWaveMode.PERSONAL
        }
    }
}

internal data class OurWaveTasteProfile(
    val artistWeights: Map<String, Float>,
    val genreWeights: Map<String, Float>,
    val likedKeys: Set<String>,
)

internal object OurWaveRanker {

    fun buildTasteProfile(
        likes: List<LikedTrackEntry>,
        implicitArtistScores: Map<String, Float>,
        nowMs: Long,
    ): OurWaveTasteProfile {
        val artistWeights = HashMap<String, Float>()
        val genreWeights = HashMap<String, Float>()
        val likedKeys = HashSet<String>(likes.size * 2)

        for (entry in likes) {
            likedKeys.add(entry.key)
            val ageDays = ((nowMs - entry.likedAt).coerceAtLeast(0L) / 86_400_000f)
            val freshness = if (entry.likedAt > 0L) 0.7f + 1.3f / (1f + ageDays / 45f) else 1.0f
            for (rawArtist in entry.artist.split(",")) {
                val norm = normalizeTrackTastePart(rawArtist)
                if (norm.isNotEmpty()) {
                    artistWeights[norm] = (artistWeights[norm] ?: 0f) + freshness
                }
            }
            val normGenre = entry.genre?.let(::normalizeTrackTastePart).orEmpty()
            if (normGenre.isNotEmpty()) {
                genreWeights[normGenre] = (genreWeights[normGenre] ?: 0f) + freshness
            }
        }

        for ((artist, score) in implicitArtistScores) {
            if (artist.isNotBlank()) {
                artistWeights[artist] = (artistWeights[artist] ?: 0f) + score
            }
        }

        return OurWaveTasteProfile(
            artistWeights = artistWeights,
            genreWeights = genreWeights,
            likedKeys = likedKeys,
        )
    }

    fun selectDiverseSeeds(
        likes: List<LikedTrackEntry>,
        historyFallback: List<FullTrackInfo>,
        maxSeeds: Int = 5,
        nowMs: Long,
        avoidArtists: Set<String> = emptySet(),
        preferredGenres: Set<String> = emptySet(),
        avoidGenres: Set<String> = emptySet(),
        avoidSeedIds: Set<String> = emptySet(),
        preferDistinctGenres: Boolean = false,
        random: Random = Random.Default,
    ): List<FullTrackInfo> {
        val pool = if (likes.isNotEmpty()) {
            likes.map { entry ->
                val ageDays = ((nowMs - entry.likedAt).coerceAtLeast(0L) / 86_400_000f)
                val baseWeight = if (entry.likedAt > 0L) 1f / (1f + ageDays / 30f) else 0.5f
                val primaryArtist = normalizeTrackTastePart(entry.artist.substringBefore(","))
                val genre = entry.genre?.let(::normalizeTrackTastePart).orEmpty()
                val playback = entry.toPlaybackTrackInfo()
                val normId = normalizeCanonicalTrackId(playback.id)
                val ytSeed = entry.sourceIds[PROVIDER_YOUTUBE]?.let { "yt:$it" }
                val artistPenalty = if (primaryArtist.isNotEmpty() && primaryArtist in avoidArtists) -0.9f else 0f
                val seedPenalty = if (normId in avoidSeedIds || (ytSeed != null && ytSeed in avoidSeedIds)) -2.2f else 0f
                val genreBoost = when {
                    genre.isNotEmpty() && genre in preferredGenres -> 1.1f
                    genre.isNotEmpty() && genre in avoidGenres -> -1.1f
                    else -> 0f
                }
                playback to (baseWeight + artistPenalty + seedPenalty + genreBoost + random.nextFloat() * 0.95f)
            }
                .sortedByDescending { it.second }
                .map { it.first }
        } else {
            historyFallback.shuffled(random)
        }

        val chosen = mutableListOf<FullTrackInfo>()
        val usedArtists = HashSet<String>()
        val usedGenres = HashSet<String>()
        if (preferDistinctGenres) {
            for (track in pool) {
                if (chosen.size >= maxSeeds) break
                val primaryArtist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
                val genre = track.albums.firstOrNull()?.genre?.let(::normalizeTrackTastePart).orEmpty()
                val artistOk = primaryArtist.isBlank() || primaryArtist !in usedArtists
                val genreOk = genre.isBlank() || genre !in usedGenres
                if (artistOk && genreOk) {
                    if (primaryArtist.isNotBlank()) usedArtists.add(primaryArtist)
                    if (genre.isNotBlank()) usedGenres.add(genre)
                    chosen.add(track)
                }
            }
        }
        for (track in pool) {
            if (chosen.size >= maxSeeds) break
            val primaryArtist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
            if (chosen.none { it.id == track.id } && (primaryArtist.isBlank() || usedArtists.add(primaryArtist))) {
                chosen.add(track)
            }
        }
        if (chosen.size < maxSeeds) {
            for (track in pool) {
                if (chosen.size >= maxSeeds) break
                if (chosen.none { it.id == track.id }) {
                    chosen.add(track)
                }
            }
        }
        return chosen
    }

    /**
     * Ранжирует кандидатов по профилю вкуса и применяет жёсткий лимит на артиста в батче
     * плюс окно охлаждения, чтобы одни и те же исполнители не ходили по кругу.
     */
    fun rankAndDiversify(
        candidates: List<FullTrackInfo>,
        profile: OurWaveTasteProfile,
        mode: OurWaveMode,
        limit: Int,
        recentArtistNames: List<String> = emptyList(),
        sessionMood: OurWaveSessionSnapshot = OurWaveSessionSnapshot.EMPTY,
        originSeedsByTrackId: Map<String, String> = emptyMap(),
        startsAfterFamiliar: Boolean = false,
        similarityGraph: ArtistSimilarityGraph = ArtistSimilarityGraph.EMPTY,
        lastPlayedAtByTasteKey: Map<String, Long> = emptyMap(),
        nowMs: Long = 0L,
        random: Random = Random.Default,
    ): List<FullTrackInfo> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()

        val maxPerArtistInBatch = when (mode) {
            OurWaveMode.DISCOVER -> 1
            OurWaveMode.PERSONAL, OurWaveMode.OFFLINE, OurWaveMode.TRACK -> 2
        }
        val minArtistSpacing = when (mode) {
            OurWaveMode.DISCOVER -> 10
            OurWaveMode.PERSONAL, OurWaveMode.OFFLINE, OurWaveMode.TRACK -> 6
        }
        val sessionCooldownArtists = recentArtistNames
            .takeLast(SESSION_COOLDOWN_WINDOW)
            .map(::normalizeTrackTastePart)
            .filterTo(HashSet()) { it.isNotEmpty() }

        val scored = candidates.map { track ->
            val primaryArtist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
            val rawArtistScore = profile.artistWeights[primaryArtist] ?: 0f
            val artistContribution = when (mode) {
                OurWaveMode.DISCOVER -> when {
                    rawArtistScore < 0f -> rawArtistScore * 1.3f
                    rawArtistScore == 0f -> 0.9f
                    else -> 0.25f * minOf(rawArtistScore, 2.0f)
                }
                OurWaveMode.PERSONAL, OurWaveMode.OFFLINE, OurWaveMode.TRACK -> {
                    if (rawArtistScore > 0f) ln(1.0 + rawArtistScore.toDouble()).toFloat() * 1.1f
                    else rawArtistScore * 1.2f
                }
            }
            val normGenre = track.albums.firstOrNull()?.genre?.let(::normalizeTrackTastePart).orEmpty()
            val rawGenreScore = if (normGenre.isNotEmpty()) profile.genreWeights[normGenre] ?: 0f else 0f
            val genreContribution = if (rawGenreScore > 0f) ln(1.0 + rawGenreScore.toDouble()).toFloat() * 0.45f else 0f
            val moodAdjustment = computeMoodAdjustment(
                track = track,
                primaryArtist = primaryArtist,
                normGenre = normGenre,
                mode = mode,
                sessionMood = sessionMood,
                similarityGraph = similarityGraph,
            )
            val tasteKeys = trackTasteKeys(track)
            val isLiked = tasteKeys.any { it in profile.likedKeys }
            val originSeed = originSeedsByTrackId[normalizeCanonicalTrackId(track.id)]
            val isVibeMatchedLike = isLiked && originSeed != null
            val modeAdjustment = when (mode) {
                OurWaveMode.DISCOVER -> if (isLiked) -4.5f else 0.5f
                OurWaveMode.OFFLINE -> if (isLiked) 1.2f else 0.2f
                OurWaveMode.PERSONAL -> when {
                    isVibeMatchedLike -> 1.35f
                    isLiked -> 0.95f
                    else -> 0.4f
                }
                OurWaveMode.TRACK -> 0.2f
            }
            val freshnessAdjustment = if (mode == OurWaveMode.OFFLINE && nowMs > 0L && lastPlayedAtByTasteKey.isNotEmpty()) {
                computeOfflineFreshness(tasteKeys, lastPlayedAtByTasteKey, nowMs)
            } else {
                0f
            }
            val sessionCooldown = if (primaryArtist.isNotEmpty() && primaryArtist in sessionCooldownArtists) -1.8f else 0f
            val jitter = random.nextFloat() * 0.65f
            val baseScore = artistContribution + genreContribution + moodAdjustment + modeAdjustment +
                freshnessAdjustment + sessionCooldown + jitter
            RankedCandidate(track, primaryArtist, originSeed, isLiked, baseScore)
        }.toMutableList()

        val selected = ArrayList<FullTrackInfo>(minOf(limit, scored.size))
        val recentWindow = ArrayDeque<String>()
        for (name in recentArtistNames.takeLast(minArtistSpacing)) {
            val norm = normalizeTrackTastePart(name)
            if (norm.isNotEmpty()) recentWindow.addLast(norm)
        }
        val artistCountsInBatch = HashMap<String, Int>()
        var lastOriginSeed: String? = null
        var tracksSinceLastFamiliar = if (startsAfterFamiliar) 0 else FAMILIAR_MIN_SPACING
        val interleaveClusters = sessionMood.phase == WaveMoodPhase.EXPLORING && originSeedsByTrackId.isNotEmpty()

        while (selected.size < limit && scored.isNotEmpty()) {
            var bestStrictIdx = -1
            var bestStrictScore = Float.NEGATIVE_INFINITY
            var bestFallbackIdx = 0
            var bestFallbackScore = Float.NEGATIVE_INFINITY

            for (i in scored.indices) {
                val cand = scored[i]
                val artist = cand.primaryArtist
                val batchCount = if (artist.isEmpty()) 0 else artistCountsInBatch[artist] ?: 0
                val recentOccurrences = if (artist.isEmpty()) 0 else recentWindow.count { it == artist }
                val familiarSpacingOk = !cand.isFamiliar || mode == OurWaveMode.OFFLINE || tracksSinceLastFamiliar >= FAMILIAR_MIN_SPACING
                val satisfiesStrict = (artist.isEmpty() || (batchCount < maxPerArtistInBatch && recentOccurrences == 0)) && familiarSpacingOk
                val clusterBonus = if (interleaveClusters && cand.originSeed != null && cand.originSeed != lastOriginSeed) 0.55f else 0f
                val effectiveBase = cand.baseScore + clusterBonus

                if (satisfiesStrict && effectiveBase > bestStrictScore) {
                    bestStrictScore = effectiveBase
                    bestStrictIdx = i
                }

                val familiarPenalty = if (!familiarSpacingOk) 5.0f else 0f
                val fallbackScore = effectiveBase - recentOccurrences * 8.0f - batchCount * 6.0f - familiarPenalty
                if (fallbackScore > bestFallbackScore) {
                    bestFallbackScore = fallbackScore
                    bestFallbackIdx = i
                }
            }

            val chosenIdx = if (bestStrictIdx >= 0) bestStrictIdx else bestFallbackIdx
            val picked = scored.removeAt(chosenIdx)
            selected.add(picked.track)
            lastOriginSeed = picked.originSeed
            tracksSinceLastFamiliar = if (picked.isFamiliar) 0 else (tracksSinceLastFamiliar + 1)
            if (picked.primaryArtist.isNotEmpty()) {
                artistCountsInBatch[picked.primaryArtist] = (artistCountsInBatch[picked.primaryArtist] ?: 0) + 1
                if (recentWindow.size >= minArtistSpacing) recentWindow.removeFirst()
                recentWindow.addLast(picked.primaryArtist)
            }
        }
        return selected
    }

    private fun computeMoodAdjustment(
        track: FullTrackInfo,
        primaryArtist: String,
        normGenre: String,
        mode: OurWaveMode,
        sessionMood: OurWaveSessionSnapshot,
        similarityGraph: ArtistSimilarityGraph,
    ): Float {
        var delta = 0f
        if (normGenre.isNotEmpty()) {
            if (sessionMood.phase == WaveMoodPhase.LOCKED && normGenre in sessionMood.lockedGenres) {
                delta += if (mode == OurWaveMode.OFFLINE) 1.5f else 0.7f
            } else if (normGenre in sessionMood.cooledGenres) {
                delta -= if (mode == OurWaveMode.OFFLINE) 1.3f else 0.75f
            }
        }
        if (mode == OurWaveMode.OFFLINE) {
            if (sessionMood.phase == WaveMoodPhase.LOCKED && sessionMood.lockedYears.isNotEmpty()) {
                val year = track.albums.firstOrNull()?.year?.takeIf { it > 1900 }
                if (year != null && sessionMood.lockedYears.any { abs(it - year) <= 7 }) {
                    delta += 0.65f
                }
            }
            if (primaryArtist.isNotEmpty()) {
                var bestPositiveSim = 0f
                if (!similarityGraph.isEmpty()) {
                    for (anchor in sessionMood.positiveAnchors) {
                        val anchorArtist = normalizeTrackTastePart(anchor.artists.firstOrNull()?.name.orEmpty())
                        if (anchorArtist.isEmpty() || anchorArtist == primaryArtist) continue
                        val sim = similarityGraph.similarity(anchorArtist, primaryArtist)
                        if (sim > bestPositiveSim) bestPositiveSim = sim
                    }
                    if (bestPositiveSim > 0f) {
                        delta += bestPositiveSim * if (sessionMood.phase == WaveMoodPhase.LOCKED) 2.6f else 1.5f
                    }
                    var bestSoftSim = 0f
                    for (anchor in sessionMood.softAttentionAnchors) {
                        val anchorArtist = normalizeTrackTastePart(anchor.artists.firstOrNull()?.name.orEmpty())
                        if (anchorArtist.isEmpty() || anchorArtist == primaryArtist) continue
                        val sim = similarityGraph.similarity(anchorArtist, primaryArtist)
                        if (sim > bestSoftSim) bestSoftSim = sim
                    }
                    if (bestSoftSim > 0f) {
                        delta += bestSoftSim * 1.1f
                    }
                }
                if (primaryArtist in sessionMood.cooledArtists) {
                    delta -= 1.8f
                } else if (!similarityGraph.isEmpty() && bestPositiveSim < 0.2f && sessionMood.cooledArtists.isNotEmpty()) {
                    var maxCooledSim = 0f
                    for (cooled in sessionMood.cooledArtists) {
                        val sim = similarityGraph.similarity(cooled, primaryArtist)
                        if (sim > maxCooledSim) maxCooledSim = sim
                    }
                    if (maxCooledSim > 0.35f) {
                        delta -= maxCooledSim * 0.9f
                    }
                }
            }
        }
        return delta
    }

    private fun computeOfflineFreshness(
        tasteKeys: List<String>,
        lastPlayedAtByTasteKey: Map<String, Long>,
        nowMs: Long,
    ): Float {
        var latestPlayedAt = 0L
        for (k in tasteKeys) {
            val ts = lastPlayedAtByTasteKey[k] ?: continue
            if (ts > latestPlayedAt) latestPlayedAt = ts
        }
        if (latestPlayedAt <= 0L) return 0.55f
        val ageHours = (nowMs - latestPlayedAt).coerceAtLeast(0L) / 3_600_000.0
        return when {
            ageHours < 12.0 -> -0.95f
            ageHours < 48.0 -> -0.35f
            ageHours > 24.0 * 14 -> 0.45f
            else -> 0f
        }
    }

    private data class RankedCandidate(
        val track: FullTrackInfo,
        val primaryArtist: String,
        val originSeed: String?,
        val isFamiliar: Boolean,
        val baseScore: Float,
    )

    fun buildCalibrationAnchors(
        seedTracks: List<FullTrackInfo>,
        resolvedVideoIdsBySeedId: Map<String, String>,
        mode: OurWaveMode,
        sessionMood: OurWaveSessionSnapshot,
        excludedNormalizedIds: Set<String>,
        excludedTasteKeys: Set<String>,
        isDisliked: (FullTrackInfo) -> Boolean = { false },
    ): List<Pair<String, FullTrackInfo>> {
        if (sessionMood.phase != WaveMoodPhase.EXPLORING) return emptyList()
        if (mode != OurWaveMode.PERSONAL) return emptyList()
        for (seed in seedTracks) {
            val resolvedVid = resolvedVideoIdsBySeedId[seed.id]
            val playable = if (seed.id.startsWith("liked:")) {
                if (resolvedVid.isNullOrBlank()) continue
                seed.copy(id = "yt:$resolvedVid")
            } else {
                seed
            }
            val normId = normalizeCanonicalTrackId(playable.id)
            if (normId.isBlank() || normId in excludedNormalizedIds) continue
            val keys = trackTasteKeys(playable)
            if (keys.any { it in excludedTasteKeys }) continue
            if (isDisliked(playable)) continue
            val originSeedKey = resolvedVid?.let { "yt:$it" } ?: normId
            return listOf(originSeedKey to playable)
        }
        return emptyList()
    }

    fun trackTasteKeys(track: FullTrackInfo): List<String> {
        val artists = track.artists.map { it.name }
        return buildTrackTasteLookupKeys(artists.joinToString(", "), track.title, artists, track.version)
    }

    private const val SESSION_COOLDOWN_WINDOW = 14
    private const val FAMILIAR_MIN_SPACING = 5
}

data class OurWaveBatchResult(
    val tracks: List<FullTrackInfo>,
    val trackOriginSeeds: Map<String, String> = emptyMap(),
    val fallbackReason: String? = null,
)

data class WaveRadio(val videoId: String, val tracks: List<FullTrackInfo>, val cached: Boolean = false)

/** The app supplies catalogues and storage. No Android player or network client is started here. */
class OurWaveEngine(
    private val getLikes: suspend () -> List<LikedTrackEntry>,
    private val getHistory: () -> List<FullTrackInfo>,
    private val getArtistScores: (Long) -> Map<String, Float>,
    private val radio: suspend (FullTrackInfo) -> WaveRadio?,
    private val getDownloadedTracks: suspend () -> List<FullTrackInfo>,
    private val isTrackDisliked: (FullTrackInfo) -> Boolean,
    private val shouldSkipTrack: (FullTrackInfo) -> Boolean,
    private val isRecentRepeat: (FullTrackInfo) -> Boolean,
    private val awaitHiddenStoreLoaded: suspend () -> Unit = {},
    private val nowMs: () -> Long,
    private val getSimilarityGraph: suspend () -> ArtistSimilarityGraph = { ArtistSimilarityGraph.EMPTY },
    private val getLocalPlaylists: () -> List<LocalPlaylist> = { emptyList() },
    private val getCoListens: () -> List<Pair<String, String>> = { emptyList() },
    private val getLastPlays: () -> Map<String, Long> = { emptyMap() },
    private val radioUnavailable: () -> String? = { null },
    private val recordRadio: (String, List<String>) -> Unit = { _, _ -> },
) {
    suspend fun generateBatch(
        seeds: List<String>,
        anchorTrack: FullTrackInfo? = null,
        excludedIds: Set<String> = emptySet(),
        recentPastTracks: List<FullTrackInfo> = emptyList(),
        sessionMood: OurWaveSessionSnapshot = OurWaveSessionSnapshot.EMPTY,
        batchSize: Int = 18,
    ): List<FullTrackInfo> = generateBatchWithMeta(
        seeds = seeds,
        anchorTrack = anchorTrack,
        excludedIds = excludedIds,
        recentPastTracks = recentPastTracks,
        sessionMood = sessionMood,
        batchSize = batchSize,
    ).tracks

    suspend fun generateBatchWithMeta(
        seeds: List<String>,
        anchorTrack: FullTrackInfo? = null,
        excludedIds: Set<String> = emptySet(),
        recentPastTracks: List<FullTrackInfo> = emptyList(),
        sessionMood: OurWaveSessionSnapshot = OurWaveSessionSnapshot.EMPTY,
        allowCalibrationAnchor: Boolean = false,
        batchSize: Int = 18,
    ): OurWaveBatchResult {
        awaitHiddenStoreLoaded()

        val mode = OurWaveSeeds.modeForSeeds(seeds)
        val now = nowMs()
        val likes = getLikes()
        val profile = OurWaveRanker.buildTasteProfile(likes, getArtistScores(now), now)
        var library: List<FullTrackInfo>? = null
        suspend fun localTracks(): List<FullTrackInfo> {
            library?.let { return it }
            return getDownloadedTracks().also { library = it }
        }

        val excludedNormalized = excludedIds.mapTo(HashSet()) { normalizeCanonicalTrackId(it) }
        val excludedTasteKeys = HashSet<String>(recentPastTracks.size * 2)
        for (past in recentPastTracks) {
            excludedNormalized.add(normalizeCanonicalTrackId(past.id))
            excludedTasteKeys.addAll(OurWaveRanker.trackTasteKeys(past))
        }

        suspend fun localBatch(reason: String? = null): OurWaveBatchResult {
            val files = localTracks()
            val playlists = getLocalPlaylists()
            val history = getHistory()
            val storedGraph = getSimilarityGraph()
            return withContext(Dispatchers.Default) {
                val enriched = OfflineWaveMetadataTools.enrichLocalTracksMetadata(files, likes, history)
                val graph = storedGraph
                    .mergedWith(OfflineWaveMetadataTools.buildPlaylistCoOccurrenceEdges(playlists, enriched))
                    .mergedWith(OfflineWaveMetadataTools.buildHistoryCoListeningEdges(getCoListens()))
                val filtered = filterCandidates(enriched, excludedNormalized, excludedTasteKeys)
                val eligible = if (mode == OurWaveMode.DISCOVER) {
                    filtered.filterNot { track -> OurWaveRanker.trackTasteKeys(track).any { it in profile.likedKeys } }
                } else filtered
                OurWaveBatchResult(tracks = OurWaveRanker.rankAndDiversify(
                    candidates = eligible,
                    profile = profile,
                    mode = OurWaveMode.OFFLINE,
                    similarityGraph = graph,
                    lastPlayedAtByTasteKey = getLastPlays(),
                    nowMs = now,
                    limit = batchSize,
                    recentArtistNames = recentPastTracks.mapNotNull { it.artists.firstOrNull()?.name },
                    sessionMood = sessionMood,
                ), fallbackReason = reason)
            }
        }
        if (mode == OurWaveMode.OFFLINE) return localBatch()

        val seedTracks = when (mode) {
            OurWaveMode.TRACK -> listOfNotNull(anchorTrack)
            else -> {
                val historyTracks = getHistory()
                val avoidArtists = recentPastTracks
                    .takeLast(12)
                    .mapNotNull { it.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart) }
                    .filterTo(HashSet()) { it.isNotEmpty() }

                val moodSeeds = if (sessionMood.phase == WaveMoodPhase.LOCKED && sessionMood.positiveAnchors.isNotEmpty()) {
                    val anchors = sessionMood.positiveAnchors.take(3)
                    val anchorIds = anchors.mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
                    val softExtra = sessionMood.softAttentionAnchors
                        .filter { normalizeCanonicalTrackId(it.id) !in anchorIds }
                        .take(1)
                    val combinedAnchors = anchors + softExtra
                    val combinedAnchorIds = combinedAnchors.mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
                    val extraCount = (5 - combinedAnchors.size).coerceAtLeast(1)
                    val extra = OurWaveRanker.selectDiverseSeeds(
                        likes = likes,
                        historyFallback = historyTracks,
                        maxSeeds = extraCount,
                        nowMs = now,
                        avoidArtists = avoidArtists,
                        preferredGenres = sessionMood.lockedGenres,
                        avoidGenres = sessionMood.cooledGenres,
                        avoidSeedIds = sessionMood.rejectedSeedIds + combinedAnchorIds,
                    ).filter { normalizeCanonicalTrackId(it.id) !in combinedAnchorIds }
                    combinedAnchors + extra
                } else {
                    val softProbe = sessionMood.softAttentionAnchors.take(1)
                    val softIds = softProbe.mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
                    val exploreSeeds = OurWaveRanker.selectDiverseSeeds(
                        likes = likes,
                        historyFallback = historyTracks,
                        maxSeeds = (5 - softProbe.size).coerceAtLeast(1),
                        nowMs = now,
                        avoidArtists = avoidArtists,
                        preferredGenres = sessionMood.lockedGenres,
                        avoidGenres = sessionMood.cooledGenres,
                        avoidSeedIds = sessionMood.rejectedSeedIds + softIds,
                        preferDistinctGenres = true,
                    ).filter { normalizeCanonicalTrackId(it.id) !in softIds }
                    softProbe + exploreSeeds
                }

                moodSeeds
            }
        }

        val radioResult = collectYouTubeRadioCandidates(seedTracks.filterNot(isTrackDisliked))
        val calibrationAnchors = if (allowCalibrationAnchor && radioResult.candidates.isNotEmpty()) {
            OurWaveRanker.buildCalibrationAnchors(
                seedTracks = seedTracks,
                resolvedVideoIdsBySeedId = radioResult.resolvedVideoIdsBySeedId,
                mode = mode,
                sessionMood = sessionMood,
                excludedNormalizedIds = excludedNormalized,
                excludedTasteKeys = excludedTasteKeys,
                isDisliked = { isTrackDisliked(it) || shouldSkipTrack(it) || isRecentRepeat(it) },
            )
        } else {
            emptyList()
        }
        val combinedPool = LinkedHashMap<String, FullTrackInfo>()
        val originByTrackId = HashMap<String, String>()
        val seenIds = HashSet<String>()

        for ((originSeed, anchor) in calibrationAnchors) {
            val normId = normalizeCanonicalTrackId(anchor.id)
            excludedNormalized.add(normId)
            excludedTasteKeys.addAll(OurWaveRanker.trackTasteKeys(anchor))
            originByTrackId[normId] = originSeed
        }

        fun addCandidate(track: FullTrackInfo, originSeed: String? = null) {
            val normId = normalizeCanonicalTrackId(track.id)
            if (!seenIds.add(normId)) return
            val tasteKey = OurWaveRanker.trackTasteKeys(track).firstOrNull() ?: normId
            if (!combinedPool.containsKey(tasteKey)) {
                combinedPool[tasteKey] = track
                if (!originSeed.isNullOrBlank()) {
                    originByTrackId[normId] = originSeed
                }
            }
        }

        for ((originSeed, candidate) in radioResult.candidates) {
            addCandidate(candidate, originSeed = originSeed)
        }

        if (mode == OurWaveMode.PERSONAL && radioResult.candidates.isNotEmpty()) {
            val familiarLimit = if (calibrationAnchors.isNotEmpty()) 2 else 3
            val radioArtists = radioResult.candidates
                .mapNotNull { (_, track) -> track.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart) }
                .filterTo(HashSet()) { it.isNotEmpty() }
            val (vibeMatchedEntries, otherEntries) = likes.partition { entry ->
                val primaryArtist = normalizeTrackTastePart(entry.artist.substringBefore(","))
                val artistHit = primaryArtist.isNotEmpty() && primaryArtist in radioArtists
                val g = entry.genre?.let(::normalizeTrackTastePart).orEmpty()
                val genreHit = g.isNotEmpty() && g in sessionMood.lockedGenres
                val yearHit = entry.year != null && entry.year > 1900 &&
                    sessionMood.lockedYears.any { abs(it - entry.year) <= 7 }
                artistHit || genreHit || yearHit
            }
            val prioritizedFamiliar = vibeMatchedEntries.shuffled().map { it.toPlaybackTrackInfo() } +
                otherEntries.shuffled().map { it.toPlaybackTrackInfo() }
            var addedFamiliar = 0
            for (fam in prioritizedFamiliar) {
                if (addedFamiliar >= familiarLimit) break
                if (fam.id.startsWith("liked:")) continue
                if (normalizeCanonicalTrackId(fam.id) !in excludedNormalized &&
                    !isTrackDisliked(fam) && !shouldSkipTrack(fam) && !isRecentRepeat(fam)
                ) {
                    addCandidate(fam)
                    addedFamiliar++
                }
            }
        }

        val anchorTracks = calibrationAnchors.map { it.second }
        val tailLimit = (batchSize - anchorTracks.size).coerceAtLeast(0)
        val rawFiltered = filterCandidates(combinedPool.values.toList(), excludedNormalized, excludedTasteKeys)
        val filtered = if (mode == OurWaveMode.DISCOVER) {
            rawFiltered.filterNot { track ->
                OurWaveRanker.trackTasteKeys(track).any { it in profile.likedKeys }
            }
        } else {
            rawFiltered
        }
        val recentArtists = recentPastTracks.mapNotNull { it.artists.firstOrNull()?.name } +
            anchorTracks.mapNotNull { it.artists.firstOrNull()?.name }
        val delayFamiliarAtFront = anchorTracks.isNotEmpty() || !allowCalibrationAnchor
        val tailRanked = OurWaveRanker.rankAndDiversify(
            candidates = filtered,
            profile = profile,
            mode = mode,
            limit = tailLimit,
            recentArtistNames = recentArtists,
            sessionMood = sessionMood,
            originSeedsByTrackId = originByTrackId,
            startsAfterFamiliar = delayFamiliarAtFront,
        )
        val finalTracks = anchorTracks + tailRanked
        if (finalTracks.isEmpty() && mode != OurWaveMode.TRACK && batchSize > 0) {
            val reason = radioUnavailable() ?: when {
                seedTracks.isEmpty() -> "пока мало лайков и прослушиваний"
                radioResult.candidates.isEmpty() -> "нет рекомендаций из сети"
                else -> "нет подходящих треков после фильтрации"
            }
            return localBatch(reason)
        }
        val rankedOrigins = buildMap {
            for (track in finalTracks) {
                val normId = normalizeCanonicalTrackId(track.id)
                originByTrackId[normId]?.let { put(normId, it) }
            }
        }
        return OurWaveBatchResult(tracks = finalTracks, trackOriginSeeds = rankedOrigins)
    }

    private data class RadioCollectionResult(
        val candidates: List<Pair<String, FullTrackInfo>>,
        val resolvedVideoIdsBySeedId: Map<String, String>,
    )

    private suspend fun collectYouTubeRadioCandidates(seedTracks: List<FullTrackInfo>): RadioCollectionResult {
        val ids = LinkedHashMap<String, String>()
        val seen = hashSetOf<String>()
        val candidates = mutableListOf<Pair<String, FullTrackInfo>>()
        // Stop once we have enough options. Keep partial results on a slow network.
        withTimeoutOrNull(12_000L) {
            for (seed in seedTracks.take(3)) {
                if (candidates.size >= 28) break
                val result = try {
                    // A cold seed can need both search and radio. Extra diversity must not delay a usable batch.
                    val budget = if (candidates.isEmpty()) 9_000L else 2_500L
                    withTimeoutOrNull(budget) { radio(seed) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: continue
                if (!seen.add(result.videoId)) continue
                if (!result.cached) seed.artists.firstOrNull()?.name?.let { artist ->
                    recordRadio(artist, result.tracks.take(18).mapNotNull { it.artists.firstOrNull()?.name })
                }
                ids[seed.id] = result.videoId
                val origin = "yt:${result.videoId}"
                candidates += result.tracks.take(18).map { origin to it }
            }
        }
        return RadioCollectionResult(candidates, ids)
    }

    private fun filterCandidates(
        candidates: List<FullTrackInfo>,
        excludedNormalizedIds: Set<String>,
        excludedTasteKeys: Set<String>,
    ): List<FullTrackInfo> {
        val deduped = ArrayList<FullTrackInfo>(candidates.size)
        val seenIds = HashSet<String>(candidates.size)
        val seenTaste = HashSet<String>(candidates.size)
        for (track in candidates) {
            val normId = normalizeCanonicalTrackId(track.id)
            if (normId.isBlank() || normId in excludedNormalizedIds) continue
            val keys = OurWaveRanker.trackTasteKeys(track)
            if (keys.any { it in excludedTasteKeys }) continue
            if (isTrackDisliked(track) || shouldSkipTrack(track) || isRecentRepeat(track)) continue
            if (!seenIds.add(normId)) continue
            val primaryKey = keys.firstOrNull() ?: normId
            if (!seenTaste.add(primaryKey)) continue
            deduped.add(track)
        }
        return deduped
    }
}
