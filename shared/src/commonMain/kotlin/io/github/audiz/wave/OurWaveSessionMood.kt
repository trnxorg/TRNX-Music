package io.github.audiz.wave

import io.github.audiz.external.normalizeCanonicalTrackId
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullTrackInfo
import kotlin.math.abs

enum class WaveMoodPhase {
    EXPLORING,
    LOCKED,
}

enum class TrackListenVerdict {
    SKIP_NOT_IN_MOOD,
    NEUTRAL,
    POSITIVE_VIBE,
}

data class SessionMoodAction(
    val shouldRebuildTail: Boolean = false,
    val dropOriginSeedId: String? = null,
    val reason: String? = null,
    val triggeredSkipStreak: Int = 0,
)

data class OurWaveSessionSnapshot(
    val phase: WaveMoodPhase = WaveMoodPhase.EXPLORING,
    val moodConfidence: Float = 0f,
    val positiveAnchors: List<FullTrackInfo> = emptyList(),
    val softAttentionAnchors: List<FullTrackInfo> = emptyList(),
    val rejectedSeedIds: Set<String> = emptySet(),
    val cooledGenres: Set<String> = emptySet(),
    val cooledArtists: Set<String> = emptySet(),
    val lockedGenres: Set<String> = emptySet(),
    val lockedYears: List<Int> = emptyList(),
    val triedExploreClusters: Set<String> = emptySet(),
) {
    companion object {
        val EMPTY = OurWaveSessionSnapshot()
    }
}

fun classifyTrackListen(
    listenedMs: Long,
    durationMs: Long,
    completed: Boolean,
    liked: Boolean = false,
): TrackListenVerdict {
    if (liked || completed) return TrackListenVerdict.POSITIVE_VIBE
    val safeListened = listenedMs.coerceAtLeast(0L)
    if (durationMs > 0L) {
        val ratio = safeListened.toDouble() / durationMs.toDouble()
        if (ratio >= 0.65) return TrackListenVerdict.POSITIVE_VIBE
        val skipCutoffMs = minOf(65_000L, (durationMs * 0.40).toLong().coerceAtLeast(15_000L))
        if (safeListened < skipCutoffMs) return TrackListenVerdict.SKIP_NOT_IN_MOOD
        return TrackListenVerdict.NEUTRAL
    }
    return when {
        safeListened >= 90_000L -> TrackListenVerdict.POSITIVE_VIBE
        safeListened < 60_000L -> TrackListenVerdict.SKIP_NOT_IN_MOOD
        else -> TrackListenVerdict.NEUTRAL
    }
}

internal class OurWaveSessionMood {
    private data class WeightedAnchor(
        val track: FullTrackInfo,
        var weight: Float,
    )

    private data class WeightedYear(
        val year: Int,
        var weight: Float,
    )

    var moodConfidence: Float = 0f
        private set
    var consecutiveMoodSkips: Int = 0
        private set
    // Непрерывная серия скипов до первого положительного/нейтрального трека (не сбрасывается на промежуточных rebuild).
    var totalSkipStreak: Int = 0
        private set
    var generation: Long = 0L
        private set
    // Меняется только при сбросе, AI-recovery или позитивном/нейтральном отклике — не инвалидирует rebuild на очередном скипе.
    var positiveMoodGeneration: Long = 0L
        private set

    val phase: WaveMoodPhase
        get() = if (moodConfidence >= LOCK_CONFIDENCE_THRESHOLD && weightedAnchors.isNotEmpty()) {
            WaveMoodPhase.LOCKED
        } else {
            WaveMoodPhase.EXPLORING
        }

    private val weightedAnchors = LinkedHashMap<String, WeightedAnchor>()
    private val genreWeights = HashMap<String, Float>()
    private val cooledArtistWeights = HashMap<String, Float>()
    private val weightedYears = ArrayList<WeightedYear>()
    private val trackOriginSeeds = HashMap<String, String>()
    private val seedSkipCounts = HashMap<String, Int>()
    private val rejectedSeedIds = LinkedHashSet<String>()
    private val triedExploreClusters = LinkedHashSet<String>()

    fun reset() {
        generation++
        positiveMoodGeneration++
        moodConfidence = 0f
        consecutiveMoodSkips = 0
        totalSkipStreak = 0
        weightedAnchors.clear()
        genreWeights.clear()
        cooledArtistWeights.clear()
        weightedYears.clear()
        trackOriginSeeds.clear()
        seedSkipCounts.clear()
        rejectedSeedIds.clear()
        triedExploreClusters.clear()
    }

    fun recordExploredClusters(clusters: Collection<String>, totalAvailableClusters: Int = 0) {
        if (clusters.isEmpty()) return
        val clean = clusters.filter { it.isNotBlank() }
        if (clean.isEmpty()) return
        // Once every taste cluster in the library has been probed, start a new cycle keeping only
        // the latest batch so the immediately following rebuild never repeats the same clusters.
        val newUnvisited = clean.count { it !in triedExploreClusters }
        if (totalAvailableClusters > 0 && triedExploreClusters.size + newUnvisited >= totalAvailableClusters) {
            triedExploreClusters.clear()
        }
        for (cluster in clean) {
            triedExploreClusters.add(cluster)
        }
        while (triedExploreClusters.size > MAX_TRIED_CLUSTERS) {
            val first = triedExploreClusters.firstOrNull() ?: break
            triedExploreClusters.remove(first)
        }
    }

    fun applyAiRecovery(avoidGenres: Set<String>, switchCluster: Boolean) {
        generation++
        positiveMoodGeneration++
        consecutiveMoodSkips = 0
        totalSkipStreak = 0
        if (switchCluster) {
            moodConfidence = 0f
            weightedAnchors.clear()
            weightedYears.clear()
        }
        for (genre in avoidGenres) {
            val norm = normalizeTrackTastePart(genre)
            if (norm.isNotEmpty()) {
                genreWeights[norm] = -1.3f
            }
        }
    }

    fun registerBatchOrigins(origins: Map<String, String>) {
        if (origins.isEmpty()) return
        for ((trackId, seedId) in origins) {
            val normTrack = normalizeCanonicalTrackId(trackId)
            if (normTrack.isNotEmpty() && seedId.isNotBlank()) {
                trackOriginSeeds[normTrack] = seedId
            }
        }
        if (trackOriginSeeds.size > MAX_TRACKED_ORIGINS) {
            val toDrop = trackOriginSeeds.size - MAX_TRACKED_ORIGINS
            val iterator = trackOriginSeeds.keys.iterator()
            repeat(toDrop) {
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
        }
    }

    fun originSeedFor(trackId: String): String? =
        trackOriginSeeds[normalizeCanonicalTrackId(trackId)]

    fun onTrackLiked(track: FullTrackInfo): SessionMoodAction =
        applyPositiveVibe(track, liked = true, reason = "лайк «${track.title}»")

    fun onTrackOutcome(
        track: FullTrackInfo,
        listenedMs: Long,
        durationMs: Long,
        completed: Boolean,
    ): SessionMoodAction {
        val verdict = classifyTrackListen(
            listenedMs = listenedMs,
            durationMs = durationMs,
            completed = completed,
        )
        return when (verdict) {
            TrackListenVerdict.POSITIVE_VIBE -> {
                applyPositiveVibe(track, liked = false, reason = "дослушивание «${track.title}»")
            }
            TrackListenVerdict.NEUTRAL -> {
                generation++
                positiveMoodGeneration++
                val wasLocked = phase == WaveMoodPhase.LOCKED
                decayAll(NEUTRAL_DECAY)
                consecutiveMoodSkips = 0
                totalSkipStreak = 0
                moodConfidence = (moodConfidence + 0.18f).coerceAtMost(1.0f)
                recordWeightedTrack(track, targetWeight = 0.52f, genreDelta = 0.45f, yearWeight = 0.50f)
                val newlyLocked = !wasLocked && phase == WaveMoodPhase.LOCKED
                if (newlyLocked) {
                    // Leave headroom for 1 stray stale-tail skip while the LOCKED rebuild is in flight.
                    moodConfidence = maxOf(moodConfidence, 0.46f)
                }
                SessionMoodAction(
                    shouldRebuildTail = newlyLocked,
                    reason = if (newlyLocked) "вайб пойман (внимательное прослушивание «${track.title}»)" else null,
                )
            }
            TrackListenVerdict.SKIP_NOT_IN_MOOD -> {
                generation++
                val wasLocked = phase == WaveMoodPhase.LOCKED
                // Порог смены настроения зависит от инерции текущего вайба до вычитания штрафа.
                // В EXPLORING батч уже содержит разные кластеры, поэтому ждём 4 скипа,
                // чтобы не сносить непрослушанные кластеры каждые 2 секунды.
                val requiredSkipsForShift = when {
                    moodConfidence >= STRONG_VIBE_CONFIDENCE -> 4
                    moodConfidence >= LOCK_CONFIDENCE_THRESHOLD || weightedAnchors.isNotEmpty() -> 3
                    else -> 4
                }
                val normId = normalizeCanonicalTrackId(track.id)
                val originSeed = trackOriginSeeds[normId]
                val isNewlyLocked = moodConfidence >= LOCK_CONFIDENCE_THRESHOLD &&
                    moodConfidence < STRONG_VIBE_CONFIDENCE
                val skipPenalty = if (isNewlyLocked) 0.10f else 0.16f
                val isActiveAnchorSeed = originSeed != null &&
                    wasLocked &&
                    normalizeCanonicalTrackId(originSeed) in weightedAnchors

                decayAll(anchorFactor = SKIP_DECAY, negativeFactor = COOLED_SKIP_DECAY)
                consecutiveMoodSkips++
                totalSkipStreak++
                moodConfidence = (moodConfidence - skipPenalty).coerceAtLeast(0f)

                var seedSkips = 0
                if (originSeed != null && !isActiveAnchorSeed) {
                    seedSkips = (seedSkipCounts[originSeed] ?: 0) + 1
                    seedSkipCounts[originSeed] = seedSkips
                    if (seedSkips >= 2) {
                        addRejectedSeed(originSeed)
                    }
                }
                val primaryArtist = track.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart).orEmpty()
                if (primaryArtist.isNotEmpty()) {
                    cooledArtistWeights[primaryArtist] = ((cooledArtistWeights[primaryArtist] ?: 0f) + 1.0f).coerceAtMost(2.5f)
                }
                val genre = track.albums.firstOrNull()?.genre?.let(::normalizeTrackTastePart).orEmpty()
                if (genre.isNotEmpty()) {
                    genreWeights[genre] = ((genreWeights[genre] ?: 0f) - 0.80f).coerceAtLeast(-2.0f)
                }

                val droppedOutOfLocked = wasLocked && phase == WaveMoodPhase.EXPLORING
                if (consecutiveMoodSkips >= requiredSkipsForShift || droppedOutOfLocked) {
                    val skippedCount = consecutiveMoodSkips
                    val streakSnapshot = totalSkipStreak
                    for ((anchorId, weighted) in weightedAnchors) {
                        addRejectedSeed(anchorId)
                        trackOriginSeeds[anchorId]?.let(::addRejectedSeed)
                        val anchorCluster = OurWaveRanker.clusterKeyFor(
                            genre = weighted.track.albums.firstOrNull()?.genre,
                            year = weighted.track.albums.firstOrNull()?.year,
                        )
                        if (anchorCluster.isNotEmpty()) {
                            triedExploreClusters.add(anchorCluster)
                        }
                    }
                    if (originSeed != null) addRejectedSeed(originSeed)
                    weightedAnchors.clear()
                    weightedYears.clear()
                    genreWeights.entries.removeAll { it.value > 0f }
                    moodConfidence = 0f
                    consecutiveMoodSkips = 0
                    SessionMoodAction(
                        shouldRebuildTail = true,
                        dropOriginSeedId = originSeed,
                        reason = "смена настроения после $skippedCount скипов",
                        triggeredSkipStreak = streakSnapshot,
                    )
                } else if (originSeed != null && !isActiveAnchorSeed && seedSkips >= 2) {
                    SessionMoodAction(
                        shouldRebuildTail = false,
                        dropOriginSeedId = originSeed,
                        reason = "убран кластер после 2 скипов",
                        triggeredSkipStreak = totalSkipStreak,
                    )
                } else {
                    SessionMoodAction(triggeredSkipStreak = totalSkipStreak)
                }
            }
        }
    }

    fun snapshot(): OurWaveSessionSnapshot {
        val sortedAnchors = weightedAnchors.values.sortedByDescending { it.weight }
        val strongWeighted = sortedAnchors.filter { it.weight >= STRONG_ANCHOR_THRESHOLD }.take(MAX_POSITIVE_ANCHORS)
        // Пока фаза LOCKED, не оставляем positiveAnchors пустым после 1-2 скипов,
        // иначе движок проваливается в 5-жанровый EXPLORING прямо посреди пойманного вайба.
        val effectiveStrong = if (phase == WaveMoodPhase.LOCKED && strongWeighted.isEmpty()) {
            sortedAnchors.take(2)
        } else {
            strongWeighted
        }
        val strongIds = effectiveStrong.mapTo(HashSet()) { it.track.id }
        val strong = effectiveStrong.map { it.track }
        val soft = sortedAnchors.filter { it.track.id !in strongIds }.take(MAX_SOFT_ANCHORS).map { it.track }
        val lockedGenres = genreWeights.entries
            .filter { it.value >= ACTIVE_GENRE_THRESHOLD }
            .sortedByDescending { it.value }
            .mapTo(LinkedHashSet()) { it.key }
        val cooledGenres = genreWeights.entries
            .filter { it.value <= -ACTIVE_GENRE_THRESHOLD }
            .sortedBy { it.value }
            .mapTo(LinkedHashSet()) { it.key }
        val cooledArtists = cooledArtistWeights.entries
            .filter { it.value >= ACTIVE_GENRE_THRESHOLD }
            .sortedByDescending { it.value }
            .mapTo(LinkedHashSet()) { it.key }
        val years = weightedYears
            .filter { it.weight >= ACTIVE_GENRE_THRESHOLD }
            .sortedByDescending { it.weight }
            .map { it.year }
            .distinct()
            .take(MAX_POSITIVE_ANCHORS)

        return OurWaveSessionSnapshot(
            phase = phase,
            moodConfidence = moodConfidence,
            positiveAnchors = strong,
            softAttentionAnchors = soft,
            rejectedSeedIds = rejectedSeedIds.toSet(),
            cooledGenres = cooledGenres,
            cooledArtists = cooledArtists,
            lockedGenres = lockedGenres,
            lockedYears = years,
            triedExploreClusters = triedExploreClusters.toSet(),
        )
    }

    private fun applyPositiveVibe(track: FullTrackInfo, liked: Boolean, reason: String): SessionMoodAction {
        generation++
        positiveMoodGeneration++
        val wasLocked = phase == WaveMoodPhase.LOCKED
        decayAll(STEP_DECAY)
        consecutiveMoodSkips = 0
        totalSkipStreak = 0
        moodConfidence = (moodConfidence + if (liked) 0.65f else 0.55f).coerceAtMost(1.0f)
        recordWeightedTrack(
            track = track,
            targetWeight = if (liked) 1.2f else 1.0f,
            genreDelta = if (liked) 1.2f else 1.0f,
            yearWeight = 1.0f,
        )
        val newlyLocked = !wasLocked && phase == WaveMoodPhase.LOCKED
        return SessionMoodAction(
            shouldRebuildTail = newlyLocked,
            reason = if (newlyLocked) "вайб пойман ($reason)" else null,
        )
    }

    private fun recordWeightedTrack(
        track: FullTrackInfo,
        targetWeight: Float,
        genreDelta: Float,
        yearWeight: Float,
    ) {
        val normId = normalizeCanonicalTrackId(track.id)
        if (normId.isNotEmpty()) {
            val existing = weightedAnchors[normId]
            if (existing != null) {
                existing.weight = maxOf(existing.weight, targetWeight)
            } else {
                weightedAnchors[normId] = WeightedAnchor(track, targetWeight)
            }
            rejectedSeedIds.remove(normId)
            trimAnchors()
        }
        val primaryArtist = track.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart).orEmpty()
        if (primaryArtist.isNotEmpty()) {
            cooledArtistWeights.remove(primaryArtist)
        }
        val genre = track.albums.firstOrNull()?.genre?.let(::normalizeTrackTastePart).orEmpty()
        if (genre.isNotEmpty()) {
            val base = (genreWeights[genre] ?: 0f).coerceAtLeast(0f)
            genreWeights[genre] = (base + genreDelta).coerceAtMost(2.5f)
        }
        val year = track.albums.firstOrNull()?.year?.takeIf { it > 1900 }
        if (year != null) {
            val existingYear = weightedYears.firstOrNull { it.year == year }
            if (existingYear != null) {
                existingYear.weight = maxOf(existingYear.weight, yearWeight)
            } else {
                weightedYears.add(WeightedYear(year, yearWeight))
            }
        }
    }

    private fun decayAll(anchorFactor: Float, negativeFactor: Float = anchorFactor) {
        val anchorIt = weightedAnchors.entries.iterator()
        while (anchorIt.hasNext()) {
            val entry = anchorIt.next()
            entry.value.weight *= anchorFactor
            if (entry.value.weight < MIN_WEIGHT_CUTOFF) {
                anchorIt.remove()
            }
        }
        val genreIt = genreWeights.entries.iterator()
        while (genreIt.hasNext()) {
            val entry = genreIt.next()
            val factor = if (entry.value < 0f) negativeFactor else anchorFactor
            entry.setValue(entry.value * factor)
            if (abs(entry.value) < MIN_WEIGHT_CUTOFF) {
                genreIt.remove()
            }
        }
        val cooledIt = cooledArtistWeights.entries.iterator()
        while (cooledIt.hasNext()) {
            val entry = cooledIt.next()
            entry.setValue(entry.value * negativeFactor)
            if (entry.value < MIN_WEIGHT_CUTOFF) {
                cooledIt.remove()
            }
        }
        val yearIt = weightedYears.iterator()
        while (yearIt.hasNext()) {
            val item = yearIt.next()
            item.weight *= anchorFactor
            if (item.weight < MIN_WEIGHT_CUTOFF) {
                yearIt.remove()
            }
        }
    }

    private fun trimAnchors() {
        while (weightedAnchors.size > MAX_STORED_ANCHORS) {
            val weakestKey = weightedAnchors.entries.minByOrNull { it.value.weight }?.key ?: break
            weightedAnchors.remove(weakestKey)
        }
    }

    private fun addRejectedSeed(seedId: String) {
        rejectedSeedIds.add(seedId)
        while (rejectedSeedIds.size > MAX_REJECTED_SEEDS) {
            val first = rejectedSeedIds.firstOrNull() ?: break
            rejectedSeedIds.remove(first)
        }
    }

    private companion object {
        const val LOCK_CONFIDENCE_THRESHOLD = 0.35f
        const val STRONG_VIBE_CONFIDENCE = 0.75f
        const val STEP_DECAY = 0.78f
        const val NEUTRAL_DECAY = 0.82f
        const val SKIP_DECAY = 0.65f
        const val COOLED_SKIP_DECAY = 0.94f
        const val MIN_WEIGHT_CUTOFF = 0.12f
        const val STRONG_ANCHOR_THRESHOLD = 0.60f
        const val ACTIVE_GENRE_THRESHOLD = 0.25f
        const val MAX_POSITIVE_ANCHORS = 3
        const val MAX_SOFT_ANCHORS = 2
        const val MAX_STORED_ANCHORS = 8
        const val MAX_REJECTED_SEEDS = 40
        const val MAX_TRACKED_ORIGINS = 300
        const val MAX_TRIED_CLUSTERS = 64
    }
}
