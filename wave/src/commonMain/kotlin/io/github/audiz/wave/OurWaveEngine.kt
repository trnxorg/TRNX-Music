package io.github.audiz.wave

import io.github.audiz.external.normalizeCanonicalTrackId
import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.likes.PROVIDER_YOUTUBE
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.likes.toPlaybackTrackInfo
import io.github.audiz.player.TrackPlayStatsView
import io.github.audiz.player.TrackPlayStatEntry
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
    AI_PROMPT,
}

object OurWaveSeeds {
    const val PREFIX = "our:"
    const val PERSONAL = "our:personal"
    const val DISCOVER = "our:discover"
    const val OFFLINE = "our:offline"
    const val TRACK_PREFIX = "our:track:"
    const val AI_PREFIX = "our:ai:"

    val PRESETS: List<ThematicWavePreset> = listOf(
        ThematicWavePreset("Наша Волна", listOf(PERSONAL), "По лайкам, истории и библиотеке"),
        ThematicWavePreset("Открытия", listOf(DISCOVER), "Свежие похожие треки без повторов"),
        ThematicWavePreset("Офлайн-волна", listOf(OFFLINE), "Умный поток с диска без интернета"),
    )

    fun isOurWaveSeeds(seeds: List<String>): Boolean =
        seeds.any { it.startsWith(PREFIX) }

    fun isAiWaveSeeds(seeds: List<String>): Boolean =
        seeds.any { it.startsWith(AI_PREFIX) }

    fun trackSeed(trackId: String): String = "$TRACK_PREFIX$trackId"

    fun aiSeed(slug: String): String = "$AI_PREFIX$slug"

    fun extractAnchorTrackId(seeds: List<String>): String? =
        seeds.firstOrNull { it.startsWith(TRACK_PREFIX) }?.removePrefix(TRACK_PREFIX)?.takeIf { it.isNotBlank() }

    fun modeForSeeds(seeds: List<String>): OurWaveMode {
        val first = seeds.firstOrNull { it.startsWith(PREFIX) }.orEmpty()
        return when {
            first == OFFLINE -> OurWaveMode.OFFLINE
            first == DISCOVER -> OurWaveMode.DISCOVER
            first.startsWith(TRACK_PREFIX) -> OurWaveMode.TRACK
            first.startsWith(AI_PREFIX) -> OurWaveMode.AI_PROMPT
            else -> OurWaveMode.PERSONAL
        }
    }
}

data class OurWaveTasteProfile(
    val artistWeights: Map<String, Float>,
    val genreWeights: Map<String, Float>,
    val likedKeys: Set<String>,
    val softLikedKeys: Set<String> = emptySet(),
)

object OurWaveRanker {

    fun buildTasteProfile(
        likes: List<LikedTrackEntry>,
        implicitArtistScores: Map<String, Float>,
        nowMs: Long,
        softLikedEntries: List<TrackPlayStatEntry> = emptyList(),
    ): OurWaveTasteProfile {
        val artistWeights = HashMap<String, Float>()
        val genreWeights = HashMap<String, Float>()
        val likedKeys = HashSet<String>(likes.size * 2)
        val softLikedKeys = HashSet<String>(softLikedEntries.size * 2)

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

        // Потенциально нравящиеся нелайкнутые треки (многократные дослушивания) дают мягкий долгосрочный вклад.
        for (entry in softLikedEntries) {
            if (entry.key in likedKeys) continue
            softLikedKeys.add(entry.key)
            val softWeight = 0.45f * (minOf(entry.completedCount, 5) / 2f)
            for (rawArtist in entry.artist.split(",")) {
                val norm = normalizeTrackTastePart(rawArtist)
                if (norm.isNotEmpty()) {
                    artistWeights[norm] = (artistWeights[norm] ?: 0f) + softWeight
                }
            }
            val normGenre = entry.genre?.let(::normalizeTrackTastePart).orEmpty()
            if (normGenre.isNotEmpty()) {
                genreWeights[normGenre] = (genreWeights[normGenre] ?: 0f) + 0.4f
            }
        }

        val likedArtistWeights = HashMap(artistWeights)
        for ((artist, score) in implicitArtistScores) {
            if (artist.isNotBlank()) {
                val likedBase = likedArtistWeights[artist]
                val updated = (artistWeights[artist] ?: 0f) + score
                // Лайкнутый артист не должен уходить в долгосрочный минус из-за скипов под другое настроение;
                // для отказа «прямо сейчас» работает сессионный cooledArtists + similarityGraph.
                artistWeights[artist] = if (likedBase != null && likedBase > 0f) {
                    maxOf(likedBase * 0.35f, updated)
                } else {
                    updated
                }
            }
        }

        return OurWaveTasteProfile(
            artistWeights = artistWeights,
            genreWeights = genreWeights,
            likedKeys = likedKeys,
            softLikedKeys = softLikedKeys,
        )
    }

    internal val BROAD_UMBRELLA_GENRES: Set<String> = setOf(
        "pop", "rock", "electronics", "electronic", "indie", "alternative", "dance", "metal",
    )

    internal fun eraBucketFor(year: Int?): String? {
        if (year == null || year <= 1900) return null
        return when {
            year < 2000 -> "retro"
            year <= 2013 -> "2000s"
            else -> "modern"
        }
    }

    internal fun clusterKeyFor(genre: String?, year: Int?): String {
        val normGenre = genre?.let(::normalizeTrackTastePart).orEmpty()
        if (normGenre.isEmpty()) return ""
        if (normGenre in BROAD_UMBRELLA_GENRES) {
            val era = eraBucketFor(year)
            if (era != null) return "$normGenre:$era"
        }
        return normGenre
    }

    internal fun containsCyrillic(text: String): Boolean {
        for (ch in text) {
            if (ch in '\u0400'..'\u04FF') return true
        }
        return false
    }

    fun hasCyrillicText(track: FullTrackInfo): Boolean =
        containsCyrillic(track.title) || track.artists.any { containsCyrillic(it.name) }

    internal fun containsOtherNonLatinScript(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            val isOtherScript = code in 0x0590..0x08FF ||
                code in 0x0900..0x0EFF ||
                code in 0x3040..0x30FF ||
                code in 0x3400..0x4DBF ||
                code in 0x4E00..0x9FFF ||
                code in 0xAC00..0xD7AF
            if (isOtherScript) return true
        }
        return false
    }

    fun hasOtherNonLatinScript(track: FullTrackInfo): Boolean =
        containsOtherNonLatinScript(track.title) || track.artists.any { containsOtherNonLatinScript(it.name) }

    internal fun computeScriptRatios(likes: List<LikedTrackEntry>): Pair<Float, Float> {
        if (likes.isEmpty()) return 0f to 0f
        var cyrillic = 0
        var other = 0
        for (entry in likes) {
            if (containsCyrillic(entry.artist) || containsCyrillic(entry.title)) cyrillic++
            if (containsOtherNonLatinScript(entry.artist) || containsOtherNonLatinScript(entry.title)) other++
        }
        val total = likes.size.toFloat()
        return (cyrillic / total) to (other / total)
    }

    internal fun filterPoisonedRadioTracks(
        seed: FullTrackInfo?,
        tracks: List<FullTrackInfo>,
        userLikesCyrillicRatio: Float,
    ): List<FullTrackInfo> {
        if (tracks.isEmpty() || userLikesCyrillicRatio >= 0.20f) return tracks
        if (seed != null && hasCyrillicText(seed)) return tracks
        var cyrillicCount = 0
        for (t in tracks) {
            if (hasCyrillicText(t)) cyrillicCount++
        }
        val ratio = cyrillicCount.toFloat() / tracks.size.toFloat()
        if (ratio < 0.40f) return tracks
        val clean = tracks.filterNot(::hasCyrillicText)
        // If almost the entire radio response is regional backfill, the few remaining non-Cyrillic
        // tracks are usually regional Latin chart spam too — discard the polluted response.
        return if (clean.size >= 3) clean else emptyList()
    }

    internal fun isCompatibleLockedExtraSeed(
        entry: LikedTrackEntry,
        anchorArtists: Set<String>,
        anchorGenres: Set<String>,
        anchorYears: Set<Int>,
        avoidArtists: Set<String>,
        cooledGenres: Set<String>,
        similarityGraph: ArtistSimilarityGraph,
    ): Boolean {
        val primary = normalizeTrackTastePart(entry.artist.substringBefore(","))
        if (primary.isNotEmpty() && primary in avoidArtists) return false
        val g = entry.genre?.let(::normalizeTrackTastePart).orEmpty()
        if (g.isNotEmpty() && g in cooledGenres) return false
        val similarArtist = primary.isNotEmpty() && !similarityGraph.isEmpty() && anchorArtists.any { a ->
            a != primary && similarityGraph.similarity(a, primary) >= 0.25f
        }
        if (similarArtist) return true
        val sameGenre = g.isNotEmpty() && g in anchorGenres
        if (!sameGenre) return false
        if (g in BROAD_UMBRELLA_GENRES) {
            val entryYear = entry.year?.takeIf { it > 1900 } ?: return false
            return anchorYears.isNotEmpty() && anchorYears.any { abs(it - entryYear) <= 10 }
        }
        return true
    }

    internal fun isVibeMatchedLike(
        entry: LikedTrackEntry,
        radioArtists: Set<String>,
        anchorArtists: Set<String>,
        lockedGenres: Set<String>,
        lockedYears: Collection<Int>,
        similarityGraph: ArtistSimilarityGraph,
    ): Boolean {
        val primaryArtist = normalizeTrackTastePart(entry.artist.substringBefore(","))
        if (primaryArtist.isNotEmpty() && primaryArtist in radioArtists) return true
        if (primaryArtist.isNotEmpty() && !similarityGraph.isEmpty() && anchorArtists.any { a ->
                a != primaryArtist && similarityGraph.similarity(a, primaryArtist) >= 0.30f
            }
        ) {
            return true
        }
        val g = entry.genre?.let(::normalizeTrackTastePart).orEmpty()
        if (g.isEmpty() || g !in lockedGenres) return false
        if (g in BROAD_UMBRELLA_GENRES) {
            val entryYear = entry.year?.takeIf { it > 1900 } ?: return false
            return lockedYears.isNotEmpty() && lockedYears.any { abs(it - entryYear) <= 7 }
        }
        return true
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
        avoidClusters: Set<String> = emptySet(),
        artistWeights: Map<String, Float> = emptyMap(),
        preferDistinctGenres: Boolean = false,
        softLikeSeeds: List<FullTrackInfo> = emptyList(),
        allowSoftLikeSeed: Boolean = true,
        allowDuplicateArtists: Boolean = true,
        random: Random = Random.Default,
    ): List<FullTrackInfo> {
        val jitterScale = if (preferDistinctGenres) 0.85f else 0.95f
        val artistLikeCounts = HashMap<String, Int>(likes.size)
        for (entry in likes) {
            val primary = normalizeTrackTastePart(entry.artist.substringBefore(","))
            if (primary.isNotEmpty()) {
                artistLikeCounts[primary] = (artistLikeCounts[primary] ?: 0) + 1
            }
        }
        data class SeedPoolEntry(
            val track: FullTrackInfo,
            val primaryArtist: String,
            val genre: String,
            val clusterKey: String,
            val score: Float,
        )
        val pool: List<SeedPoolEntry> = if (likes.isNotEmpty()) {
            likes.map { entry ->
                val ageDays = ((nowMs - entry.likedAt).coerceAtLeast(0L) / 86_400_000f)
                // В фазе исследования мягко сглаживаем преимущество свежих лайков, чтобы давние любимые группы не вытеснялись.
                val baseWeight = if (entry.likedAt > 0L) {
                    if (preferDistinctGenres) {
                        0.55f + 0.35f / (1f + ageDays / 120f)
                    } else {
                        0.35f + 0.65f / (1f + ageDays / 90f)
                    }
                } else {
                    0.55f
                }
                val primaryArtist = normalizeTrackTastePart(entry.artist.substringBefore(","))
                val genre = entry.genre?.let(::normalizeTrackTastePart).orEmpty()
                val clusterKey = clusterKeyFor(entry.genre, entry.year)
                val playback = entry.toPlaybackTrackInfo()
                val normId = normalizeCanonicalTrackId(playback.id)
                val ytSeed = entry.sourceIds[PROVIDER_YOUTUBE]?.let { "yt:$it" }
                // Flagship liked artists with cached YouTube IDs produce cleaner radio graphs than 1-track obscurities.
                val flagshipBoost = if (preferDistinctGenres) {
                    val likeCount = artistLikeCounts[primaryArtist] ?: 1
                    val artistWeight = artistWeights[primaryArtist] ?: 0f
                    minOf(0.55f, ln(likeCount.toDouble()).toFloat() * 0.30f) +
                        (if (ytSeed != null) 0.25f else 0f) +
                        (if (artistWeight < -0.5f) -0.8f else 0f)
                } else {
                    0f
                }
                val artistPenalty = if (primaryArtist.isNotEmpty() && primaryArtist in avoidArtists) -2.2f else 0f
                val seedPenalty = if (normId in avoidSeedIds || (ytSeed != null && ytSeed in avoidSeedIds)) -2.4f else 0f
                val clusterPenalty = if (clusterKey.isNotEmpty() && clusterKey in avoidClusters) -2.5f else 0f
                val genreBoost = when {
                    genre.isNotEmpty() && genre in preferredGenres -> 1.1f
                    genre.isNotEmpty() && genre in avoidGenres -> -1.2f
                    else -> 0f
                }
                SeedPoolEntry(
                    track = playback,
                    primaryArtist = primaryArtist,
                    genre = genre,
                    clusterKey = clusterKey,
                    score = baseWeight + flagshipBoost + artistPenalty + seedPenalty + clusterPenalty + genreBoost + random.nextFloat() * jitterScale,
                )
            }.sortedByDescending { it.score }
        } else {
            historyFallback.shuffled(random).map { track ->
                val primaryArtist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
                val album = track.albums.firstOrNull()
                val genre = album?.genre?.let(::normalizeTrackTastePart).orEmpty()
                SeedPoolEntry(
                    track = track,
                    primaryArtist = primaryArtist,
                    genre = genre,
                    clusterKey = clusterKeyFor(album?.genre, album?.year),
                    score = 0f,
                )
            }
        }

        val chosen = mutableListOf<FullTrackInfo>()
        val usedArtists = HashSet<String>()
        val usedClusters = HashSet<String>()

        if (allowSoftLikeSeed && maxSeeds >= 3 && softLikeSeeds.isNotEmpty()) {
            val softCandidate = softLikeSeeds.shuffled(random).firstOrNull { track ->
                val artist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
                val normId = normalizeCanonicalTrackId(track.id)
                normId.isNotBlank() &&
                    normId !in avoidSeedIds &&
                    (artist.isEmpty() || artist !in avoidArtists)
            }
            if (softCandidate != null) {
                chosen.add(softCandidate)
                val artist = normalizeTrackTastePart(softCandidate.artists.firstOrNull()?.name.orEmpty())
                val album = softCandidate.albums.firstOrNull()
                val cluster = clusterKeyFor(album?.genre, album?.year)
                if (artist.isNotBlank()) usedArtists.add(artist)
                if (cluster.isNotBlank()) usedClusters.add(cluster)
            }
        }
        if (preferDistinctGenres) {
            // Pass 1: prioritize genuinely unvisited taste clusters with non-cooled artists/genres.
            for (item in pool) {
                if (chosen.size >= maxSeeds) break
                val artistOk = item.primaryArtist.isBlank() ||
                    (item.primaryArtist !in usedArtists && item.primaryArtist !in avoidArtists)
                val genreOk = item.genre.isBlank() || item.genre !in avoidGenres
                val clusterOk = item.clusterKey.isNotEmpty() &&
                    item.clusterKey !in avoidClusters &&
                    item.clusterKey !in usedClusters
                if (artistOk && genreOk && clusterOk) {
                    if (item.primaryArtist.isNotBlank()) usedArtists.add(item.primaryArtist)
                    usedClusters.add(item.clusterKey)
                    chosen.add(item.track)
                }
            }
            // Pass 2: wrap around cleanly when fewer than maxSeeds unvisited clusters remain.
            for (item in pool) {
                if (chosen.size >= maxSeeds) break
                if (chosen.any { it.id == item.track.id }) continue
                val artistOk = item.primaryArtist.isBlank() ||
                    (item.primaryArtist !in usedArtists && item.primaryArtist !in avoidArtists)
                val clusterOk = item.clusterKey.isBlank() || item.clusterKey !in usedClusters
                if (artistOk && clusterOk) {
                    if (item.primaryArtist.isNotBlank()) usedArtists.add(item.primaryArtist)
                    if (item.clusterKey.isNotBlank()) usedClusters.add(item.clusterKey)
                    chosen.add(item.track)
                }
            }
        }
        for (item in pool) {
            if (chosen.size >= maxSeeds) break
            if (chosen.none { it.id == item.track.id } &&
                (item.primaryArtist.isBlank() || usedArtists.add(item.primaryArtist))
            ) {
                chosen.add(item.track)
            }
        }
        if (allowDuplicateArtists && chosen.size < maxSeeds) {
            for (item in pool) {
                if (chosen.size >= maxSeeds) break
                if (chosen.none { it.id == item.track.id }) {
                    chosen.add(item.track)
                }
            }
        }
        return chosen
    }

    internal data class RankedWaveResult(
        val tracks: List<FullTrackInfo>,
        val traceItems: List<WaveScoreTraceItem>,
    )

    private data class MoodBreakdown(
        val moodOther: Float,
        val graphPos: Float,
        val graphCool: Float,
    ) {
        val total: Float get() = moodOther + graphPos + graphCool
    }

    fun rankAndDiversify(
        candidates: List<FullTrackInfo>,
        profile: OurWaveTasteProfile,
        mode: OurWaveMode,
        limit: Int,
        recentArtistNames: List<String> = emptyList(),
        sessionMood: OurWaveSessionSnapshot = OurWaveSessionSnapshot.EMPTY,
        originSeedsByTrackId: Map<String, String> = emptyMap(),
        anchorOriginSeedKeys: Set<String> = emptySet(),
        startsAfterFamiliar: Boolean = false,
        similarityGraph: ArtistSimilarityGraph = ArtistSimilarityGraph.EMPTY,
        lastPlayedAtByTasteKey: Map<String, Long> = emptyMap(),
        trackStats: TrackPlayStatsView = TrackPlayStatsView.EMPTY,
        aiPickedTrackIds: Set<String> = emptySet(),
        nowMs: Long = 0L,
        random: Random = Random.Default,
    ): List<FullTrackInfo> = rankAndDiversifyDetailed(
        candidates = candidates,
        profile = profile,
        mode = mode,
        limit = limit,
        recentArtistNames = recentArtistNames,
        sessionMood = sessionMood,
        originSeedsByTrackId = originSeedsByTrackId,
        anchorOriginSeedKeys = anchorOriginSeedKeys,
        startsAfterFamiliar = startsAfterFamiliar,
        similarityGraph = similarityGraph,
        lastPlayedAtByTasteKey = lastPlayedAtByTasteKey,
        trackStats = trackStats,
        aiPickedTrackIds = aiPickedTrackIds,
        nowMs = nowMs,
        random = random,
    ).tracks

    internal fun rankAndDiversifyDetailed(
        candidates: List<FullTrackInfo>,
        profile: OurWaveTasteProfile,
        mode: OurWaveMode,
        limit: Int,
        recentArtistNames: List<String> = emptyList(),
        sessionMood: OurWaveSessionSnapshot = OurWaveSessionSnapshot.EMPTY,
        originSeedsByTrackId: Map<String, String> = emptyMap(),
        anchorOriginSeedKeys: Set<String> = emptySet(),
        startsAfterFamiliar: Boolean = false,
        similarityGraph: ArtistSimilarityGraph = ArtistSimilarityGraph.EMPTY,
        lastPlayedAtByTasteKey: Map<String, Long> = emptyMap(),
        trackStats: TrackPlayStatsView = TrackPlayStatsView.EMPTY,
        aiPickedTrackIds: Set<String> = emptySet(),
        focusedArtist: String? = null,
        nowMs: Long = 0L,
        random: Random = Random.Default,
    ): RankedWaveResult {
        if (candidates.isEmpty() || limit <= 0) return RankedWaveResult(emptyList(), emptyList())

        val maxPerArtistInBatch = when (mode) {
            OurWaveMode.DISCOVER -> 1
            OurWaveMode.PERSONAL, OurWaveMode.OFFLINE, OurWaveMode.TRACK, OurWaveMode.AI_PROMPT -> 2
        }
        val minArtistSpacing = when (mode) {
            OurWaveMode.DISCOVER -> 10
            OurWaveMode.PERSONAL, OurWaveMode.OFFLINE, OurWaveMode.TRACK, OurWaveMode.AI_PROMPT -> 6
        }
        val sessionCooldownArtists = recentArtistNames
            .takeLast(SESSION_COOLDOWN_WINDOW)
            .map(::normalizeTrackTastePart)
            .filterTo(HashSet()) { it.isNotEmpty() }

        val scored = candidates.map { track ->
            val primaryArtist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
            val rawArtistScore = profile.artistWeights[primaryArtist] ?: 0f
            val normTrackId = normalizeCanonicalTrackId(track.id)
            val originSeed = originSeedsByTrackId[normTrackId]
            val anchorOriginBoost = if (sessionMood.phase == WaveMoodPhase.LOCKED &&
                originSeed != null &&
                originSeed in anchorOriginSeedKeys
            ) {
                2.4f
            } else {
                0f
            }
            val isNonAnchorInLocked = sessionMood.phase == WaveMoodPhase.LOCKED &&
                anchorOriginSeedKeys.isNotEmpty() &&
                anchorOriginBoost == 0f
            val artistContribution = when (mode) {
                OurWaveMode.DISCOVER -> when {
                    rawArtistScore < 0f -> rawArtistScore * 1.3f
                    rawArtistScore == 0f -> 0.9f
                    else -> 0.25f * minOf(rawArtistScore, 2.0f)
                }
                OurWaveMode.AI_PROMPT -> {
                    if (rawArtistScore > 0f) ln(1.0 + rawArtistScore.toDouble()).toFloat() * 0.55f
                    else rawArtistScore * 1.1f
                }
                OurWaveMode.PERSONAL, OurWaveMode.OFFLINE, OurWaveMode.TRACK -> {
                    val posMult = if (isNonAnchorInLocked) 0.7f else 1.1f
                    if (rawArtistScore > 0f) ln(1.0 + rawArtistScore.toDouble()).toFloat() * posMult
                    else rawArtistScore * 1.2f
                }
            }
            val normGenre = track.albums.firstOrNull()?.genre?.let(::normalizeTrackTastePart).orEmpty()
            val rawGenreScore = if (normGenre.isNotEmpty()) profile.genreWeights[normGenre] ?: 0f else 0f
            // В онлайн-режиме YouTube-кандидаты почти не имеют тега жанра: уменьшаем вес жанра,
            // чтобы подмешанные знакомые лайки с жанром не получали несправедливый перекос.
            val genreMultiplier = if (mode == OurWaveMode.OFFLINE) 0.45f else 0.15f
            val genreContribution = if (rawGenreScore > 0f) ln(1.0 + rawGenreScore.toDouble()).toFloat() * genreMultiplier else 0f
            val moodBreakdown = computeMoodAdjustment(
                track = track,
                primaryArtist = primaryArtist,
                normGenre = normGenre,
                mode = mode,
                sessionMood = sessionMood,
                similarityGraph = similarityGraph,
            ).let { base ->
                if (anchorOriginBoost > 0f) base.copy(moodOther = base.moodOther + anchorOriginBoost) else base
            }
            val tasteKeys = trackTasteKeys(track)
            val isLiked = tasteKeys.any { it in profile.likedKeys }
            val isSoftLiked = !isLiked && tasteKeys.any { it in profile.softLikedKeys }
            val isVibeMatchedLike = isLiked && originSeed != null
            val isAiPicked = normTrackId in aiPickedTrackIds
            val aiPickBoost = if (isAiPicked) {
                if (mode == OurWaveMode.AI_PROMPT) 2.2f else 0.45f
            } else {
                0f
            }
            val modeAdjustment = when (mode) {
                OurWaveMode.DISCOVER -> when {
                    isLiked -> -4.5f
                    isSoftLiked -> -2.0f
                    else -> 0.5f
                }
                OurWaveMode.OFFLINE -> if (isLiked) 1.2f else 0.2f
                OurWaveMode.PERSONAL -> when {
                    isVibeMatchedLike -> 0.85f
                    isLiked -> 0.35f
                    else -> 0.4f
                }
                OurWaveMode.TRACK -> 0.2f
                OurWaveMode.AI_PROMPT -> if (isLiked) 0.25f else 0.45f
            } + aiPickBoost
            val freshnessAdjustment = when {
                nowMs > 0L && !trackStats.isEmpty() -> {
                    trackStats.freshnessAdjustment(tasteKeys, nowMs, isOffline = mode == OurWaveMode.OFFLINE)
                }
                mode == OurWaveMode.OFFLINE && nowMs > 0L && lastPlayedAtByTasteKey.isNotEmpty() -> {
                    computeOfflineFreshness(tasteKeys, lastPlayedAtByTasteKey, nowMs)
                }
                else -> 0f
            }
            val isFocusedArtist = focusedArtist != null && primaryArtist == focusedArtist
            val sessionCooldown = if (!isFocusedArtist && primaryArtist.isNotEmpty() && primaryArtist in sessionCooldownArtists) {
                if (mode == OurWaveMode.AI_PROMPT && isAiPicked) -0.8f else -1.8f
            } else {
                0f
            }
            val jitter = random.nextFloat() * 0.65f
            val baseScore = artistContribution + genreContribution + moodBreakdown.total + modeAdjustment +
                freshnessAdjustment + sessionCooldown + jitter
            RankedCandidate(
                track = track,
                primaryArtist = primaryArtist,
                originSeed = originSeed,
                isFamiliar = isLiked,
                baseScore = baseScore,
                artistW = artistContribution,
                genreW = genreContribution,
                moodW = moodBreakdown.moodOther,
                graphPos = moodBreakdown.graphPos,
                graphCool = moodBreakdown.graphCool,
                modeW = modeAdjustment,
                freshW = freshnessAdjustment,
                cooldownW = sessionCooldown,
                jitter = jitter,
            )
        }.toMutableList()

        val selected = ArrayList<FullTrackInfo>(minOf(limit, scored.size))
        val traceItems = ArrayList<WaveScoreTraceItem>(minOf(limit, scored.size))
        val recentWindow = ArrayDeque<String>()
        for (name in recentArtistNames.takeLast(minArtistSpacing)) {
            val norm = normalizeTrackTastePart(name)
            if (norm.isNotEmpty()) recentWindow.addLast(norm)
        }
        val artistCountsInBatch = HashMap<String, Int>()
        val originCountsInBatch = HashMap<String, Int>()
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
                val isFocused = focusedArtist != null && artist == focusedArtist
                val batchCount = if (artist.isEmpty()) 0 else artistCountsInBatch[artist] ?: 0
                val recentOccurrences = if (artist.isEmpty()) 0 else recentWindow.count { it == artist }
                val familiarSpacingOk = isFocused || !cand.isFamiliar || mode == OurWaveMode.OFFLINE || tracksSinceLastFamiliar >= FAMILIAR_MIN_SPACING
                val satisfiesStrict = isFocused || ((artist.isEmpty() || (batchCount < maxPerArtistInBatch && recentOccurrences == 0)) && familiarSpacingOk)
                val clusterBonus = if (interleaveClusters && cand.originSeed != null) {
                    val originCount = originCountsInBatch[cand.originSeed] ?: 0
                    val coverageBoost = when (originCount) {
                        0 -> 1.4f
                        1 -> 0.4f
                        else -> 0f
                    }
                    val alternateBoost = if (cand.originSeed != lastOriginSeed) 0.55f else 0f
                    coverageBoost + alternateBoost
                } else {
                    0f
                }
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
            traceItems.add(picked.toTraceItem())
            lastOriginSeed = picked.originSeed
            if (picked.originSeed != null) {
                originCountsInBatch[picked.originSeed] = (originCountsInBatch[picked.originSeed] ?: 0) + 1
            }
            tracksSinceLastFamiliar = if (picked.isFamiliar) 0 else (tracksSinceLastFamiliar + 1)
            if (picked.primaryArtist.isNotEmpty()) {
                artistCountsInBatch[picked.primaryArtist] = (artistCountsInBatch[picked.primaryArtist] ?: 0) + 1
                if (recentWindow.size >= minArtistSpacing) recentWindow.removeFirst()
                recentWindow.addLast(picked.primaryArtist)
            }
        }
        return RankedWaveResult(selected, traceItems)
    }

    private fun computeMoodAdjustment(
        track: FullTrackInfo,
        primaryArtist: String,
        normGenre: String,
        mode: OurWaveMode,
        sessionMood: OurWaveSessionSnapshot,
        similarityGraph: ArtistSimilarityGraph,
    ): MoodBreakdown {
        var moodOther = 0f
        var graphPos = 0f
        var graphCool = 0f
        val isOffline = mode == OurWaveMode.OFFLINE
        if (normGenre.isNotEmpty()) {
            if (sessionMood.phase == WaveMoodPhase.LOCKED && normGenre in sessionMood.lockedGenres) {
                moodOther += if (isOffline) 1.5f else 0.7f
            } else if (normGenre in sessionMood.cooledGenres) {
                moodOther -= if (isOffline) 1.3f else 0.75f
            }
        }
        if (sessionMood.phase == WaveMoodPhase.LOCKED && sessionMood.lockedYears.isNotEmpty()) {
            val year = track.albums.firstOrNull()?.year?.takeIf { it > 1900 }
            val genreCompatible = normGenre.isEmpty() ||
                sessionMood.lockedGenres.isEmpty() ||
                normGenre in sessionMood.lockedGenres
            if (year != null && genreCompatible && sessionMood.lockedYears.any { abs(it - year) <= 7 }) {
                moodOther += if (isOffline) 0.65f else 0.4f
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
                    val lockedMult = if (isOffline) 2.6f else 1.8f
                    val exploringMult = if (isOffline) 1.5f else 1.0f
                    graphPos += bestPositiveSim * if (sessionMood.phase == WaveMoodPhase.LOCKED) lockedMult else exploringMult
                }
                var bestSoftSim = 0f
                for (anchor in sessionMood.softAttentionAnchors) {
                    val anchorArtist = normalizeTrackTastePart(anchor.artists.firstOrNull()?.name.orEmpty())
                    if (anchorArtist.isEmpty() || anchorArtist == primaryArtist) continue
                    val sim = similarityGraph.similarity(anchorArtist, primaryArtist)
                    if (sim > bestSoftSim) bestSoftSim = sim
                }
                if (bestSoftSim > 0f) {
                    graphPos += bestSoftSim * if (isOffline) 1.1f else 0.75f
                }
            }
            if (primaryArtist in sessionMood.cooledArtists) {
                moodOther -= if (isOffline) 2.2f else 2.6f
            } else if (!similarityGraph.isEmpty() && bestPositiveSim < 0.2f && sessionMood.cooledArtists.isNotEmpty()) {
                var maxCooledSim = 0f
                for (cooled in sessionMood.cooledArtists) {
                    val sim = similarityGraph.similarity(cooled, primaryArtist)
                    if (sim > maxCooledSim) maxCooledSim = sim
                }
                if (maxCooledSim > 0.35f) {
                    graphCool -= maxCooledSim * if (isOffline) 0.9f else 1.15f
                }
            }
        }
        return MoodBreakdown(moodOther = moodOther, graphPos = graphPos, graphCool = graphCool)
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
        val artistW: Float,
        val genreW: Float,
        val moodW: Float,
        val graphPos: Float,
        val graphCool: Float,
        val modeW: Float,
        val freshW: Float,
        val cooldownW: Float,
        val jitter: Float,
    ) {
        fun toTraceItem(): WaveScoreTraceItem = WaveScoreTraceItem(
            id = track.id,
            artist = track.artists.joinToString(", ") { it.name },
            title = track.title,
            genre = track.albums.firstOrNull()?.genre,
            year = track.albums.firstOrNull()?.year,
            originSeed = originSeed,
            isLiked = isFamiliar,
            score = round2(baseScore),
            artistW = round2(artistW),
            genreW = round2(genreW),
            moodW = round2(moodW),
            graphPos = round2(graphPos),
            graphCool = round2(graphCool),
            modeW = round2(modeW),
            freshW = round2(freshW),
            cooldownW = round2(cooldownW),
            jitter = round2(jitter),
        )
    }

    fun isLowQualityUpload(track: FullTrackInfo): Boolean {
        val titleNorm = foldFancyLatin(track.title)
        val artistNorm = foldFancyLatin(track.artists.joinToString(" ") { it.name })
        return LOW_QUALITY_TITLE_REGEX.containsMatchIn(titleNorm) ||
            LOW_QUALITY_ARTIST_REGEX.containsMatchIn(artistNorm)
    }

    private fun foldFancyLatin(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c in '\uD800'..'\uDBFF' && i + 1 < raw.length && raw[i + 1] in '\uDC00'..'\uDFFF') {
                val cp = 0x10000 + ((c.code - 0xD800) shl 10) + (raw[i + 1].code - 0xDC00)
                if (cp in 0x1D400..0x1D6A3) {
                    val idx = (cp - 0x1D400) % 52
                    sb.append(if (idx < 26) ('A'.code + idx).toChar() else ('a'.code + idx - 26).toChar())
                } else {
                    sb.append(c).append(raw[i + 1])
                }
                i += 2
                continue
            }
            when (c.code) {
                in 0xFF21..0xFF3A -> sb.append(('A'.code + (c.code - 0xFF21)).toChar())
                in 0xFF41..0xFF5A -> sb.append(('a'.code + (c.code - 0xFF41)).toChar())
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    private val LOW_QUALITY_TITLE_REGEX = Regex(
        """\b(?:over\s*slowed|slowed|sped\s*up|speed\s*up|nightcore|8d\s*audio|16d\s*audio|bootleg|mashup|mash\s*up|free\s*download|1\s*hour|10\s*hours?|karaoke)\b|\b(?:128|192|256|320)kbit|[\(\[]\s*lyrics?\s*[\)\]]|\blyrics?\s+video\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LOW_QUALITY_ARTIST_REGEX = Regex(
        """\b(?:7clouds|tribute\s+band)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PROMPT_ALLOWS_EDITS_REGEX = Regex(
        """slowed|sped|nightcore|ремикс|remix|лайв|live|кавер|cover|bootleg|mashup|мешап|мэшап""",
        RegexOption.IGNORE_CASE,
    )

    internal fun promptAllowsEdits(prompt: String?): Boolean =
        !prompt.isNullOrBlank() && PROMPT_ALLOWS_EDITS_REGEX.containsMatchIn(prompt)

    private fun round2(value: Float): Float = kotlin.math.round(value * 100f) / 100f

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
    val exploredClusterKeys: Set<String> = emptySet(),
    val totalAvailableClusters: Int = 0,
)

data class WaveRadio(val radioId: String, val tracks: List<FullTrackInfo>, val cached: Boolean = false)

/** The app supplies catalogues and storage. No Android player or network client is started here. */
class OurWaveEngine(
    private val getLikes: suspend () -> List<LikedTrackEntry>,
    private val getHistory: () -> List<FullTrackInfo>,
    private val getArtistScores: (Long, Set<String>) -> Map<String, Float>,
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
    private val getStats: suspend () -> TrackPlayStatsView = { TrackPlayStatsView.EMPTY },
    private val allowRediscovery: (FullTrackInfo) -> Boolean = { false },
    private val deezerRadio: (suspend (FullTrackInfo) -> WaveRadio?)? = null,
    private val onBatch: ((WaveBatchTrace) -> Unit)? = null,
    private val soundCloudRadio: (suspend (FullTrackInfo) -> WaveRadio?)? = null,
    private val soundCloudEnabled: () -> Boolean = { false },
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
        guidance: WaveGuidance? = null,
        batchSize: Int = 18,
    ): OurWaveBatchResult {
        awaitHiddenStoreLoaded()

        val mode = OurWaveSeeds.modeForSeeds(seeds)
        val now = nowMs()
        val likes = getLikes()
        val statsView = getStats()
        val softLikedEntries = statsView.softLikedEntries()
        val profile = OurWaveRanker.buildTasteProfile(
            likes, getArtistScores(now, statsView.fatiguedKeys(now)), now, softLikedEntries,
        )
        val onlineSimilarityGraph = getSimilarityGraph()

        fun traceBatch(source: String, poolSize: Int, result: OurWaveRanker.RankedWaveResult,
                       fallback: String? = null, seeds: List<FullTrackInfo> = emptyList()) {
            onBatch?.invoke(WaveBatchTrace(
                ts = now, mode = mode.name, source = source,
                isFallback = fallback != null, fallbackReason = fallback,
                phase = sessionMood.phase.name, moodConfidence = sessionMood.moodConfidence,
                seedTracks = seeds.map(::formatTraceTrack),
                positiveAnchors = sessionMood.positiveAnchors.map(::formatTraceTrack),
                cooledArtists = sessionMood.cooledArtists.toList(),
                lockedGenres = sessionMood.lockedGenres.toList(),
                cooledGenres = sessionMood.cooledGenres.toList(),
                poolSize = poolSize, picked = result.traceItems,
            ))
        }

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
            return withContext(Dispatchers.Default) {
                val enriched = OfflineWaveMetadataTools.enrichLocalTracksMetadata(files, likes, history)
                val graph = onlineSimilarityGraph
                    .mergedWith(OfflineWaveMetadataTools.buildPlaylistCoOccurrenceEdges(playlists, enriched))
                    .mergedWith(OfflineWaveMetadataTools.buildHistoryCoListeningEdges(getCoListens()))
                val filtered = filterCandidates(enriched, excludedNormalized, excludedTasteKeys)
                val eligible = if (mode == OurWaveMode.DISCOVER) {
                    filtered.filterNot { track -> OurWaveRanker.trackTasteKeys(track).any { it in profile.likedKeys } }
                } else filtered
                val result = OurWaveRanker.rankAndDiversifyDetailed(
                    candidates = eligible,
                    profile = profile,
                    mode = OurWaveMode.OFFLINE,
                    similarityGraph = graph,
                    lastPlayedAtByTasteKey = getLastPlays(),
                    nowMs = now,
                    limit = batchSize,
                    recentArtistNames = recentPastTracks.mapNotNull { it.artists.firstOrNull()?.name },
                    sessionMood = sessionMood,
                    trackStats = statsView,
                )
                traceBatch("OUR_OFFLINE", eligible.size, result, reason)
                OurWaveBatchResult(result.tracks, fallbackReason = reason)
            }
        }
        if (mode == OurWaveMode.OFFLINE) return localBatch()

        val recoverySeeds = guidance?.recoverySeeds.orEmpty()
        val effectiveSessionMood = if (guidance != null) {
            val aiAvoid = guidance.avoidGenres.map(::normalizeTrackTastePart).filter { it.isNotEmpty() }.toSet()
            val aiPrefer = guidance.preferGenres.map(::normalizeTrackTastePart).filter { it.isNotEmpty() }.toSet()
            sessionMood.copy(
                cooledGenres = sessionMood.cooledGenres + aiAvoid,
                lockedGenres = sessionMood.lockedGenres + aiPrefer,
            )
        } else {
            sessionMood
        }

        val (userLikesCyrillicRatio, userLikesOtherScriptRatio) = OurWaveRanker.computeScriptRatios(likes)
        val isExploringRotation = effectiveSessionMood.phase == WaveMoodPhase.EXPLORING &&
            mode != OurWaveMode.TRACK &&
            mode != OurWaveMode.AI_PROMPT &&
            recoverySeeds.isEmpty()

        val seedTracks = when {
            recoverySeeds.isNotEmpty() -> {
                recoverySeeds.take(5)
            }
            mode == OurWaveMode.TRACK -> listOfNotNull(anchorTrack)
            mode == OurWaveMode.AI_PROMPT && guidance != null && guidance.resolvedSeeds.isNotEmpty() -> {
                val baseAiSeeds = guidance.resolvedSeeds
                val liveAnchors = if (effectiveSessionMood.phase == WaveMoodPhase.LOCKED) {
                    effectiveSessionMood.positiveAnchors.take(2)
                } else {
                    emptyList()
                }
                (liveAnchors + baseAiSeeds).distinctBy { normalizeCanonicalTrackId(it.id) }.take(5)
            }
            mode == OurWaveMode.AI_PROMPT && anchorTrack != null -> {
                // Если AI-сессия восстановилась без сохранённого контекста (старый формат),
                // держимся за восстановленный якорный трек вместо сваливания в общую персональную волну.
                listOf(anchorTrack)
            }
            else -> {
                val historyTracks = getHistory()
                val avoidArtists = recentPastTracks
                    .takeLast(12)
                    .mapNotNull { it.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart) }
                    .filterTo(HashSet()) { it.isNotEmpty() }
                    .apply { addAll(sessionMood.cooledArtists) }

                val softLikeSeeds = softLikedEntries
                    .filter { it.completedCount >= 3 && it.key !in profile.likedKeys && it.trackId.isNotBlank() && !it.trackId.startsWith("liked:") }
                    .map { it.toFullTrackInfo() }
                    .filter { allowRediscovery(it) && !isTrackDisliked(it) && !shouldSkipTrack(it) }
                val similarityGraph = onlineSimilarityGraph

                val lockedAnchors = if (sessionMood.phase == WaveMoodPhase.LOCKED) {
                    sessionMood.positiveAnchors.ifEmpty { sessionMood.softAttentionAnchors.take(2) }
                } else {
                    emptyList()
                }
                val moodSeeds = if (lockedAnchors.isNotEmpty()) {
                    val anchors = lockedAnchors.take(3)
                    val anchorIds = anchors.mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
                    val softExtra = if (anchors.size < 2) {
                        sessionMood.softAttentionAnchors
                            .filter { normalizeCanonicalTrackId(it.id) !in anchorIds }
                            .take(1)
                    } else {
                        emptyList()
                    }
                    val combinedAnchors = anchors + softExtra
                    val combinedAnchorIds = combinedAnchors.mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
                    val anchorArtists = combinedAnchors
                        .mapNotNull { it.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart) }
                        .filterTo(HashSet()) { it.isNotEmpty() }
                    // У YouTube-якорей часто нет тега жанра и года — восстанавливаем их по лайкам того же артиста.
                    val inferredAnchorGenres = HashSet<String>(sessionMood.lockedGenres).apply {
                        for (anchor in combinedAnchors) {
                            anchor.albums.firstOrNull()?.genre?.let(::normalizeTrackTastePart)?.takeIf { it.isNotEmpty() }?.let(::add)
                        }
                        for (entry in likes) {
                            val primary = normalizeTrackTastePart(entry.artist.substringBefore(","))
                            if (primary in anchorArtists) {
                                entry.genre?.let(::normalizeTrackTastePart)?.takeIf { it.isNotEmpty() }?.let(::add)
                            }
                        }
                    }
                    val inferredAnchorYears = HashSet<Int>(sessionMood.lockedYears).apply {
                        for (anchor in combinedAnchors) {
                            anchor.albums.firstOrNull()?.year?.takeIf { it > 1900 }?.let(::add)
                        }
                        for (entry in likes) {
                            val primary = normalizeTrackTastePart(entry.artist.substringBefore(","))
                            if (primary in anchorArtists) {
                                entry.year?.takeIf { it > 1900 }?.let(::add)
                            }
                        }
                    }
                    val extraCount = (MAX_RADIO_SEEDS - combinedAnchors.size).coerceIn(0, 2)
                    val extra = if (extraCount > 0) {
                        val extraAvoidArtists = avoidArtists + anchorArtists
                        val vibeCompatibleLikes = likes.filter { entry ->
                            OurWaveRanker.isCompatibleLockedExtraSeed(
                                entry = entry,
                                anchorArtists = anchorArtists,
                                anchorGenres = inferredAnchorGenres,
                                anchorYears = inferredAnchorYears,
                                avoidArtists = extraAvoidArtists,
                                cooledGenres = sessionMood.cooledGenres,
                                similarityGraph = similarityGraph,
                            )
                        }
                        if (vibeCompatibleLikes.isNotEmpty()) {
                            OurWaveRanker.selectDiverseSeeds(
                                likes = vibeCompatibleLikes,
                                historyFallback = emptyList(),
                                maxSeeds = extraCount,
                                nowMs = now,
                                avoidArtists = extraAvoidArtists,
                                preferredGenres = inferredAnchorGenres,
                                avoidGenres = sessionMood.cooledGenres,
                                avoidSeedIds = sessionMood.rejectedSeedIds + combinedAnchorIds,
                                softLikeSeeds = emptyList(),
                                allowSoftLikeSeed = false,
                                allowDuplicateArtists = false,
                            ).filter { normalizeCanonicalTrackId(it.id) !in combinedAnchorIds }
                        } else {
                            emptyList()
                        }
                    } else {
                        emptyList()
                    }
                    combinedAnchors + extra
                } else {
                    val softProbe = sessionMood.softAttentionAnchors.take(1)
                    val softIds = softProbe.mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
                    // Как только пользователь начал скипать в EXPLORING, не занимаем первый слот «мягкими лайками».
                    val allowSoftLike = sessionMood.cooledArtists.isEmpty() && sessionMood.rejectedSeedIds.isEmpty()
                    val exploreSeeds = OurWaveRanker.selectDiverseSeeds(
                        likes = likes,
                        historyFallback = historyTracks,
                        maxSeeds = (4 - softProbe.size).coerceAtLeast(1),
                        nowMs = now,
                        avoidArtists = avoidArtists,
                        preferredGenres = sessionMood.lockedGenres,
                        avoidGenres = sessionMood.cooledGenres,
                        avoidSeedIds = sessionMood.rejectedSeedIds + softIds,
                        avoidClusters = sessionMood.triedExploreClusters,
                        artistWeights = profile.artistWeights,
                        preferDistinctGenres = true,
                        softLikeSeeds = softLikeSeeds,
                        allowSoftLikeSeed = allowSoftLike,
                    ).filter { normalizeCanonicalTrackId(it.id) !in softIds }
                    softProbe + exploreSeeds
                }

                moodSeeds
            }
        }

        val seedsForRadio = seedTracks.filterNot(isTrackDisliked)
        val youtube = collectRadioCandidates(seedsForRadio, radio, "yt", exploring = isExploringRotation, cyrillicRatio = userLikesCyrillicRatio)
        // A request for a specific song must not become a station for the artist.
        val backup = if (youtube.candidates.isEmpty() && mode != OurWaveMode.TRACK && deezerRadio != null) {
            val artists = seedsForRadio.distinctBy { normalizeGraphArtist(it.artists.firstOrNull()?.name.orEmpty()) }
            collectRadioCandidates(artists, deezerRadio, "dz:artist", timeoutMs = 5_000L)
                .takeIf { it.candidates.isNotEmpty() }
        } else null
        val primary = backup ?: youtube
        val reserve = primary.candidates.isEmpty()
        val cloud = if (soundCloudRadio != null && mode != OurWaveMode.TRACK && soundCloudEnabled()) {
            collectRadioCandidates(
                seedsForRadio.take(if (reserve) 2 else 1), soundCloudRadio,
                if (reserve) "sc:reserve" else "sc:similar", timeoutMs = if (reserve) 5_000L else 1_500L,
            ).candidates.take(if (reserve) 24 else 8).takeIf { soundCloudEnabled() }.orEmpty()
        } else emptyList()
        val radioResult = if (cloud.isEmpty()) primary else primary.copy(candidates = primary.candidates + cloud)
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
            val rediscovery = statsView.rediscoveryTracks(now, limit = 16).filter { track ->
                if (!allowRediscovery(track)) return@filter false
                val primaryArtist = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
                if (primaryArtist.isEmpty() || primaryArtist in sessionMood.cooledArtists) return@filter false
                primaryArtist in radioArtists || sessionMood.positiveAnchors.any { anchor ->
                    val anchorArtist = normalizeTrackTastePart(anchor.artists.firstOrNull()?.name.orEmpty())
                    anchorArtist.isNotEmpty() && onlineSimilarityGraph.similarity(anchorArtist, primaryArtist) >= 0.35f
                }
            }
            val prioritizedFamiliar = if (sessionMood.phase == WaveMoodPhase.LOCKED) {
                rediscovery.shuffled() + vibeMatchedEntries.shuffled().map { it.toPlaybackTrackInfo() }
            } else {
                rediscovery.shuffled() +
                    vibeMatchedEntries.shuffled().map { it.toPlaybackTrackInfo() } +
                    otherEntries.shuffled().map { it.toPlaybackTrackInfo() }
            }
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

        val dominantSeedArtistPair: Pair<String, String>? = if (mode == OurWaveMode.AI_PROMPT) {
            val counts = LinkedHashMap<String, Pair<String, Int>>()
            for (seed in seedTracks) {
                val rawName = seed.artists.firstOrNull()?.name?.trim().orEmpty()
                val norm = normalizeTrackTastePart(rawName)
                if (norm.isNotEmpty()) {
                    val prev = counts[norm]
                    counts[norm] = (prev?.first ?: rawName) to ((prev?.second ?: 0) + 1)
                }
            }
            val top = counts.entries.maxByOrNull { it.value.second }
            if (top != null && (seedTracks.size == 1 || top.value.second * 2 >= seedTracks.size)) {
                top.key to top.value.first
            } else {
                null
            }
        } else {
            null
        }
        val exclusiveArtist: String? = if (
            mode == OurWaveMode.AI_PROMPT &&
            dominantSeedArtistPair != null &&
            guidance?.singleArtist == true
        ) {
            dominantSeedArtistPair.first
        } else {
            null
        }

        // Для строгого запроса одного артиста или истощённого пула AI-волны добираем треки прямым поиском.
        if (mode == OurWaveMode.AI_PROMPT &&
            dominantSeedArtistPair != null &&
            (exclusiveArtist != null || combinedPool.size < batchSize)
        ) {
            try {
                val extraTracks = guidance?.searchArtist?.invoke(dominantSeedArtistPair.second).orEmpty()
                for (track in extraTracks) {
                    addCandidate(track)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
        val anchorTracks = calibrationAnchors.map { it.second }
        val tailLimit = (batchSize - anchorTracks.size).coerceAtLeast(0)
        val allowLowQualityUploads = mode == OurWaveMode.OFFLINE ||
            (mode == OurWaveMode.AI_PROMPT && OurWaveRanker.promptAllowsEdits(guidance?.prompt))
        val initialFiltered = filterCandidates(
            candidates = combinedPool.values.toList(),
            excludedNormalizedIds = excludedNormalized,
            excludedTasteKeys = excludedTasteKeys,
            likedKeys = profile.likedKeys,
            filterLowQualityUploads = !allowLowQualityUploads,
        )
        // Если AI-волна исчерпала все неслушанные треки из пула, ослабляем исключения до последних 3 треков,
        // чтобы волна не обрывалась с pool=0.
        val rawFiltered = if (mode == OurWaveMode.AI_PROMPT && initialFiltered.isEmpty() && combinedPool.isNotEmpty()) {
            val minimalExcludedIds = recentPastTracks.takeLast(3).mapTo(HashSet()) { normalizeCanonicalTrackId(it.id) }
            val minimalExcludedKeys = recentPastTracks.takeLast(3).flatMapTo(HashSet()) { OurWaveRanker.trackTasteKeys(it) }
            filterCandidates(
                candidates = combinedPool.values.toList(),
                excludedNormalizedIds = minimalExcludedIds,
                excludedTasteKeys = minimalExcludedKeys,
                likedKeys = profile.likedKeys,
                filterLowQualityUploads = !allowLowQualityUploads,
            )
        } else {
            initialFiltered
        }
        val modeFiltered = when {
            exclusiveArtist != null -> {
                val exactArtist = rawFiltered.filter { track ->
                    val primary = normalizeTrackTastePart(track.artists.firstOrNull()?.name.orEmpty())
                    primary == exclusiveArtist
                }
                if (exactArtist.size >= 3) {
                    exactArtist
                } else {
                    val looseArtist = rawFiltered.filter { track ->
                        track.artists.any { a ->
                            val norm = normalizeTrackTastePart(a.name)
                            norm == exclusiveArtist || (exclusiveArtist.length >= 4 && exclusiveArtist in norm)
                        }
                    }
                    looseArtist
                }
            }
            mode == OurWaveMode.DISCOVER -> {
                val nonLiked = rawFiltered.filterNot { track ->
                    OurWaveRanker.trackTasteKeys(track).any { it in profile.likedKeys }
                }
                nonLiked
            }
            guidance?.yearRange?.size == 2 -> {
                val minYear = guidance.yearRange[0]
                val maxYear = guidance.yearRange[1]
                val byYear = rawFiltered.filter { track ->
                    val y = track.albums.firstOrNull()?.year
                    y == null || y <= 0 || y in minOf(minYear, maxYear)..maxOf(minYear, maxYear)
                }
                byYear.ifEmpty { rawFiltered }
            }
            else -> rawFiltered
        }
        val selected = guidance?.select?.invoke(
            modeFiltered, effectiveSessionMood, profile.likedKeys,
            !seedTracks.any(OurWaveRanker::hasCyrillicText) && userLikesCyrillicRatio < 0.20f,
            seedTracks.any(OurWaveRanker::hasOtherNonLatinScript) || userLikesOtherScriptRatio >= 0.05f,
        )
        val filtered = selected?.tracks?.takeIf { it.isNotEmpty() } ?: modeFiltered
        val recentArtists = recentPastTracks.mapNotNull { it.artists.firstOrNull()?.name } +
            anchorTracks.mapNotNull { it.artists.firstOrNull()?.name }
        val delayFamiliarAtFront = anchorTracks.isNotEmpty() || !allowCalibrationAnchor
        val anchorOriginSeedKeys = if (effectiveSessionMood.phase == WaveMoodPhase.LOCKED) {
            val activeAnchors = effectiveSessionMood.positiveAnchors.ifEmpty { effectiveSessionMood.softAttentionAnchors.take(2) }
            activeAnchors.mapNotNullTo(HashSet()) { anchor ->
                val vid = radioResult.resolvedVideoIdsBySeedId[anchor.id] ?: normalizeCanonicalTrackId(anchor.id).takeIf { it.startsWith("yt:") }?.removePrefix("yt:")
                vid?.let { "yt:$it" } ?: normalizeCanonicalTrackId(anchor.id).takeIf { it.isNotBlank() }
            }
        } else {
            emptySet()
        }
        val tailRanked = OurWaveRanker.rankAndDiversifyDetailed(
            candidates = filtered,
            profile = profile,
            mode = mode,
            limit = tailLimit,
            recentArtistNames = recentArtists,
            sessionMood = effectiveSessionMood,
            originSeedsByTrackId = originByTrackId,
            anchorOriginSeedKeys = anchorOriginSeedKeys,
            startsAfterFamiliar = delayFamiliarAtFront,
            similarityGraph = onlineSimilarityGraph,
            trackStats = statsView,
            aiPickedTrackIds = selected?.pickedTrackIds.orEmpty(),
            focusedArtist = exclusiveArtist,
            nowMs = now,
        )
        val finalTracks = anchorTracks + tailRanked.tracks
        if (finalTracks.isEmpty() && mode != OurWaveMode.TRACK && mode != OurWaveMode.AI_PROMPT && batchSize > 0) {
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
        val source = when {
            reserve && cloud.isNotEmpty() -> "OUR_SOUNDCLOUD"
            backup != null -> "OUR_DEEZER"
            else -> "OUR_YOUTUBE"
        }
        val reason = if (source == "OUR_YOUTUBE") null else radioUnavailable() ?: "нет рекомендаций YouTube Music"
        traceBatch(source, filtered.size, tailRanked, reason, seedTracks)
        val exploredClusterKeys: Set<String>
        val totalAvailableClusters: Int
        if (isExploringRotation) {
            val activeOrigins = radioResult.candidates.mapTo(HashSet()) { it.first }
            val clusterByLikeKey = HashMap<String, String>(likes.size)
            val allClusters = HashSet<String>()
            for (entry in likes) {
                val ck = OurWaveRanker.clusterKeyFor(entry.genre, entry.year)
                if (ck.isNotEmpty()) {
                    allClusters.add(ck)
                    clusterByLikeKey[entry.key] = ck
                }
            }
            totalAvailableClusters = allClusters.size
            exploredClusterKeys = LinkedHashSet<String>().apply {
                for (seed in seedTracks) {
                    val vid = radioResult.resolvedVideoIdsBySeedId[seed.id]
                    if (vid == null || "yt:$vid" !in activeOrigins) continue
                    val directCluster = OurWaveRanker.clusterKeyFor(
                        genre = seed.albums.firstOrNull()?.genre,
                        year = seed.albums.firstOrNull()?.year,
                    )
                    val resolvedCluster = directCluster.ifEmpty {
                        OurWaveRanker.trackTasteKeys(seed).firstNotNullOfOrNull { clusterByLikeKey[it] }.orEmpty()
                    }
                    if (resolvedCluster.isNotEmpty()) add(resolvedCluster)
                }
            }
        } else {
            exploredClusterKeys = emptySet()
            totalAvailableClusters = 0
        }
        return OurWaveBatchResult(finalTracks, rankedOrigins, reason, exploredClusterKeys, totalAvailableClusters)
    }

    private fun formatTraceTrack(track: FullTrackInfo): String {
        val artist = track.artists.firstOrNull()?.name?.trim().orEmpty()
        return if (artist.isNotEmpty()) "$artist — ${track.title}" else track.title
    }

    private companion object {
        const val MAX_RADIO_SEEDS = 3
    }

    private data class RadioCollectionResult(
        val candidates: List<Pair<String, FullTrackInfo>>,
        val resolvedVideoIdsBySeedId: Map<String, String>,
    )

    private suspend fun collectRadioCandidates(
        seedTracks: List<FullTrackInfo>,
        fetch: suspend (FullTrackInfo) -> WaveRadio?,
        source: String,
        timeoutMs: Long = 12_000L,
        exploring: Boolean = false,
        cyrillicRatio: Float = 0f,
    ): RadioCollectionResult {
        val ids = LinkedHashMap<String, String>()
        val seen = hashSetOf<String>()
        val candidates = mutableListOf<Pair<String, FullTrackInfo>>()
        // Stop once we have enough options. Keep partial results on a slow network.
        withTimeoutOrNull(timeoutMs) {
            for (seed in seedTracks.take(MAX_RADIO_SEEDS)) {
                if (candidates.size >= (if (exploring) 36 else 28)) break
                val result = try {
                    // A cold seed can need both search and radio. Extra diversity must not delay a usable batch.
                    val budget = if (candidates.isEmpty()) 9_000L else 2_500L
                    withTimeoutOrNull(budget) { fetch(seed) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: continue
                if (!seen.add(result.radioId)) continue
                val clean = if (source == "yt") OurWaveRanker.filterPoisonedRadioTracks(
                seed, result.tracks, cyrillicRatio,
            ) else result.tracks
            if (clean.isEmpty()) continue
            if (!result.cached) seed.artists.firstOrNull()?.name?.let { artist ->
                    recordRadio(artist, clean.take(18).mapNotNull { it.artists.firstOrNull()?.name })
                }
                if (source == "yt") ids[seed.id] = result.radioId
                val origin = "$source:${result.radioId}"
                candidates += clean.take(if (exploring) 10 else 18).map { origin to it }
            }
        }
        return RadioCollectionResult(candidates, ids)
    }

    private fun filterCandidates(
        candidates: List<FullTrackInfo>,
        excludedNormalizedIds: Set<String>,
        excludedTasteKeys: Set<String>,
        likedKeys: Set<String> = emptySet(),
        filterLowQualityUploads: Boolean = false,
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
            if (filterLowQualityUploads && normalizeCanonicalTrackId(track.id).startsWith("yt:") &&
                keys.none { it in likedKeys } &&
                OurWaveRanker.isLowQualityUpload(track)
            ) continue
            if (!seenIds.add(normId)) continue
            val primaryKey = keys.firstOrNull() ?: normId
            if (!seenTaste.add(primaryKey)) continue
            deduped.add(track)
        }
        return deduped
    }
}
