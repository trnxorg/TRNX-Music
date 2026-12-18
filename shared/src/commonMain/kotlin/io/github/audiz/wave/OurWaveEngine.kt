package io.github.audiz.wave

import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.currentTimeMillis
import io.github.audiz.external.extractSoundCloudTrackId
import io.github.audiz.external.extractYouTubeVideoId
import io.github.audiz.external.normalizeCanonicalTrackId
import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.likes.LikedTracksStore
import io.github.audiz.likes.PROVIDER_YOUTUBE
import io.github.audiz.likes.buildTrackTasteLookupKeys
import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.likes.toPlaybackTrackInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.ThematicWavePreset
import io.github.audiz.player.RecentPlaybackHistory
import io.github.audiz.player.TrackPlayStatEntry
import io.github.audiz.player.TrackPlayStatsStore
import io.github.audiz.player.TrackPlayStatsView
import io.github.audiz.util.AppLogger
import io.github.audiz.wave.ai.AiTimelineEntry
import io.github.audiz.wave.ai.AiWaveCoordinator
import io.github.audiz.wave.ai.AiWaveSessionContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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

internal data class OurWaveTasteProfile(
    val artistWeights: Map<String, Float>,
    val genreWeights: Map<String, Float>,
    val likedKeys: Set<String>,
    val softLikedKeys: Set<String> = emptySet(),
)

internal object OurWaveRanker {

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

    internal fun hasCyrillicText(track: FullTrackInfo): Boolean =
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

    internal fun hasOtherNonLatinScript(track: FullTrackInfo): Boolean =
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
    val effectiveSource: WaveEngineSource = WaveEngineSource.OUR_YOUTUBE,
    val isFallback: Boolean = false,
    val fallbackReason: String? = null,
    val exploredClusterKeys: Set<String> = emptySet(),
    val totalAvailableClusters: Int = 0,
)

class OurWaveEngine internal constructor(
    private val repository: MusicRepository,
    private val likedTracksStore: LikedTracksStore,
    private val recentPlaybackHistory: RecentPlaybackHistory,
    private val getDownloadedTracks: suspend () -> List<FullTrackInfo>,
    private val isTrackDisliked: (FullTrackInfo) -> Boolean,
    private val shouldSkipTrack: (FullTrackInfo) -> Boolean,
    private val isRecentRepeat: (FullTrackInfo) -> Boolean,
    private val awaitHiddenStoreLoaded: suspend () -> Unit = {},
    private val artistSimilarityStore: ArtistSimilarityStore? = null,
    private val getLocalPlaylists: () -> List<LocalPlaylist> = { emptyList() },
    private val checkYouTubeAvailable: suspend () -> Boolean = { true },
    private val isSoundCloudWaveEnabled: () -> Boolean = { false },
    private val traceLogger: OurWaveTraceLogger? = null,
    private val trackPlayStatsStore: TrackPlayStatsStore? = null,
    private val aiWaveCoordinator: AiWaveCoordinator? = null,
    private val nowMs: () -> Long = ::currentTimeMillis,
) {
    private data class CachedRadioEntry(
        val tracks: List<FullTrackInfo>,
        val cachedAtMs: Long,
    )

    private data class CachedSeedResolution(
        val videoId: String?,
        val cachedAtMs: Long,
    )

    private val radioCache = LinkedHashMap<String, CachedRadioEntry>()
    private val deezerRadioCache = LinkedHashMap<String, CachedRadioEntry>()
    private val soundCloudRadioCache = LinkedHashMap<String, CachedRadioEntry>()
    private val soundCloudSeedCache = LinkedHashMap<String, CachedSeedResolution>()
    private val seedSearchCache = LinkedHashMap<String, CachedSeedResolution>()
    private var rateLimitedUntilMs: Long = 0L
    private var lastRateLimitReason: String? = null

    fun clearYouTubeFailureCaches() {
        rateLimitedUntilMs = 0L
        lastRateLimitReason = null
        seedSearchCache.entries.removeAll { it.value.videoId == null }
        radioCache.entries.removeAll { it.value.tracks.isEmpty() }
    }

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
        aiContext: AiWaveSessionContext? = null,
        aiRecoverySeeds: List<FullTrackInfo> = emptyList(),
        recentOutcomeTimeline: List<AiTimelineEntry> = emptyList(),
    ): OurWaveBatchResult {
        likedTracksStore.awaitLoaded()
        recentPlaybackHistory.awaitLoaded()
        awaitHiddenStoreLoaded()
        artistSimilarityStore?.awaitLoaded()
        trackPlayStatsStore?.awaitLoaded()

        val mode = OurWaveSeeds.modeForSeeds(seeds)
        val now = nowMs()
        val statsView = trackPlayStatsStore?.snapshot() ?: TrackPlayStatsView.EMPTY
        val fatiguedKeys = statsView.fatiguedKeys(now)
        val softLikedEntries = statsView.softLikedEntries(minCompletions = 2)
        val likes = likedTracksStore.allEntriesSortedNewestFirst()
        val implicitScores = recentPlaybackHistory.artistImplicitScores(
            currentNowMs = now,
            fatiguedTrackKeys = fatiguedKeys,
        )
        val profile = OurWaveRanker.buildTasteProfile(likes, implicitScores, now, softLikedEntries = softLikedEntries)
        val downloaded = withContext(DispatcherIO) {
            try {
                getDownloadedTracks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Не удалось просканировать офлайн-библиотеку: ${e.message}")
                emptyList()
            }
        }
        val excludedNormalized = excludedIds.mapTo(HashSet()) { normalizeCanonicalTrackId(it) }
        val excludedTasteKeys = HashSet<String>(recentPastTracks.size * 2)
        for (past in recentPastTracks) {
            excludedNormalized.add(normalizeCanonicalTrackId(past.id))
            excludedTasteKeys.addAll(OurWaveRanker.trackTasteKeys(past))
        }

        if (mode == OurWaveMode.OFFLINE) {
            return generateOfflineBatch(
                downloaded = downloaded,
                likes = likes,
                profile = profile,
                excludedNormalized = excludedNormalized,
                excludedTasteKeys = excludedTasteKeys,
                recentPastTracks = recentPastTracks,
                sessionMood = sessionMood,
                batchSize = batchSize,
                now = now,
            )
        }

        val effectiveSessionMood = if (aiContext != null) {
            val aiAvoid = aiContext.plan.avoidGenres.map(::normalizeTrackTastePart).filter { it.isNotEmpty() }.toSet()
            val aiPrefer = aiContext.plan.preferGenres.map(::normalizeTrackTastePart).filter { it.isNotEmpty() }.toSet()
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
            aiRecoverySeeds.isEmpty()

        val seedTracks = when {
            aiRecoverySeeds.isNotEmpty() -> {
                aiRecoverySeeds.take(5)
            }
            mode == OurWaveMode.TRACK -> listOfNotNull(anchorTrack)
            mode == OurWaveMode.AI_PROMPT && aiContext != null && aiContext.resolvedSeeds.isNotEmpty() -> {
                val baseAiSeeds = aiContext.resolvedSeeds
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
                val historyTracks = recentPlaybackHistory.toUniqueTracksNewestFirst(onlyMeaningfulListens = true)
                val avoidArtists = recentPastTracks
                    .takeLast(12)
                    .mapNotNull { it.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart) }
                    .filterTo(HashSet()) { it.isNotEmpty() }
                    .apply { addAll(sessionMood.cooledArtists) }

                val softLikeSeeds = softLikedEntries
                    .filter { it.completedCount >= 3 && it.key !in profile.likedKeys && it.trackId.isNotBlank() && !it.trackId.startsWith("liked:") }
                    .map { it.toFullTrackInfo() }
                    .filterNot { isTrackDisliked(it) }
                val similarityGraph = artistSimilarityStore?.snapshotGraph() ?: ArtistSimilarityGraph.EMPTY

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
                    val extraCount = (MAX_RADIO_SEEDS_PER_BATCH - combinedAnchors.size).coerceIn(0, 2)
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
                        maxSeeds = (EXPLORE_RADIO_SEEDS_PER_BATCH - softProbe.size).coerceAtLeast(1),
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

                moodSeeds.ifEmpty {
                    downloaded.shuffled().take(2)
                }
            }
        }

        val ytRadioResult = if (checkYouTubeAvailable()) {
            collectYouTubeRadioCandidates(
                seedTracks = seedTracks,
                userLikesCyrillicRatio = userLikesCyrillicRatio,
                maxSeeds = if (isExploringRotation) EXPLORE_RADIO_SEEDS_PER_BATCH else MAX_RADIO_SEEDS_PER_BATCH,
                limitPerSeed = if (isExploringRotation) EXPLORE_CANDIDATES_PER_SEED else RADIO_FETCH_LIMIT,
                targetCandidates = if (isExploringRotation) EXPLORE_TARGET_RADIO_CANDIDATES else TARGET_RADIO_CANDIDATES,
            )
        } else {
            AppLogger.w(TAG, "YouTube недоступен — пропускаем YouTube Radio и пробуем Deezer")
            RadioCollectionResult(
                candidates = emptyList(),
                resolvedVideoIdsBySeedId = emptyMap(),
                failureReason = "YouTube Music недоступен (проверьте сеть или прокси)",
            )
        }
        val usingDeezerFallback: Boolean
        val baseRadioResult: RadioCollectionResult = if (ytRadioResult.candidates.isNotEmpty()) {
            usingDeezerFallback = false
            ytRadioResult
        } else {
            val deezerResult = collectDeezerRadioCandidates(seedTracks)
            if (deezerResult.candidates.isNotEmpty()) {
                usingDeezerFallback = true
                AppLogger.i(TAG, "Переключились на Deezer Radio (${deezerResult.candidates.size} кандидатов)")
                deezerResult.copy(failureReason = ytRadioResult.failureReason)
            } else {
                usingDeezerFallback = false
                ytRadioResult
            }
        }
        val usingSoundCloudFallback: Boolean
        val radioResult: RadioCollectionResult = if (isSoundCloudWaveEnabled() && baseRadioResult.candidates.isEmpty()) {
            val scFallback = collectSoundCloudRelatedCandidates(seedTracks, maxSeeds = 2, maxCandidates = 24)
            if (scFallback.candidates.isNotEmpty()) {
                usingSoundCloudFallback = true
                AppLogger.i(TAG, "Переключились на SoundCloud Related (${scFallback.candidates.size} кандидатов)")
                scFallback.copy(failureReason = baseRadioResult.failureReason)
            } else {
                usingSoundCloudFallback = false
                baseRadioResult
            }
        } else {
            usingSoundCloudFallback = false
            baseRadioResult
        }
        if (radioResult.candidates.isEmpty() && downloaded.isNotEmpty()) {
            return generateOfflineBatch(
                downloaded = downloaded,
                likes = likes,
                profile = profile,
                excludedNormalized = excludedNormalized,
                excludedTasteKeys = excludedTasteKeys,
                recentPastTracks = recentPastTracks,
                sessionMood = sessionMood,
                batchSize = batchSize,
                now = now,
                isFallback = true,
                fallbackReason = radioResult.failureReason ?: "YouTube Music и Deezer не вернули рекомендации",
            )
        }
        recordRadioSimilarityEdges(seedTracks, radioResult, likes)
        val calibrationAnchors = if (allowCalibrationAnchor) {
            OurWaveRanker.buildCalibrationAnchors(
                seedTracks = seedTracks,
                resolvedVideoIdsBySeedId = radioResult.resolvedVideoIdsBySeedId,
                mode = mode,
                sessionMood = sessionMood,
                excludedNormalizedIds = excludedNormalized,
                excludedTasteKeys = excludedTasteKeys,
                isDisliked = isTrackDisliked,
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

        val onlineSimilarityGraph = artistSimilarityStore?.snapshotGraph() ?: ArtistSimilarityGraph.EMPTY

        if (mode == OurWaveMode.PERSONAL && radioResult.candidates.isNotEmpty()) {
            val familiarLimit = if (calibrationAnchors.isNotEmpty()) 2 else 3
            val radioArtists = radioResult.candidates
                .mapNotNull { (_, track) -> track.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart) }
                .filterTo(HashSet()) { it.isNotEmpty() }
            val eligibleLikes = likes.filter { entry ->
                val primaryArtist = normalizeTrackTastePart(entry.artist.substringBefore(","))
                primaryArtist !in sessionMood.cooledArtists && entry.key !in fatiguedKeys
            }
            val anchorArtistsForMix = sessionMood.positiveAnchors
                .mapNotNull { it.artists.firstOrNull()?.name?.let(::normalizeTrackTastePart) }
                .filterTo(HashSet()) { it.isNotEmpty() }
            val effectiveLockedGenres = HashSet<String>(sessionMood.lockedGenres).apply {
                for (anchor in sessionMood.positiveAnchors) {
                    anchor.albums.firstOrNull()?.genre?.let(::normalizeTrackTastePart)?.takeIf { it.isNotEmpty() }?.let(::add)
                }
                if (anchorArtistsForMix.isNotEmpty()) {
                    for (entry in likes) {
                        val primary = normalizeTrackTastePart(entry.artist.substringBefore(","))
                        if (primary in anchorArtistsForMix) {
                            entry.genre?.let(::normalizeTrackTastePart)?.takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }
                }
            }
            val effectiveLockedYears = HashSet<Int>(sessionMood.lockedYears).apply {
                for (anchor in sessionMood.positiveAnchors) {
                    anchor.albums.firstOrNull()?.year?.takeIf { it > 1900 }?.let(::add)
                }
                if (anchorArtistsForMix.isNotEmpty()) {
                    for (entry in likes) {
                        val primary = normalizeTrackTastePart(entry.artist.substringBefore(","))
                        if (primary in anchorArtistsForMix) {
                            entry.year?.takeIf { it > 1900 }?.let(::add)
                        }
                    }
                }
            }
            val (vibeMatchedEntries, otherEntries) = eligibleLikes.partition { entry ->
                OurWaveRanker.isVibeMatchedLike(
                    entry = entry,
                    radioArtists = radioArtists,
                    anchorArtists = anchorArtistsForMix,
                    lockedGenres = effectiveLockedGenres,
                    lockedYears = effectiveLockedYears,
                    similarityGraph = onlineSimilarityGraph,
                )
            }
            // Приоритет: давно не слышанные любимые треки (rediscovery) в текущем вайбе, затем свежие лайки.
            val rediscovery = statsView.rediscoveryTracks(now, limit = 16).filter { track ->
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
            io.github.audiz.wave.ai.AiWavePromptBuilder.isStrictSingleArtistPrompt(aiContext?.prompt)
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
                val extraTracks = repository.searchYouTubeTracks(dominantSeedArtistPair.second, limit = 30)
                    .map { it.toFullTrackInfo() }
                for (track in extraTracks) {
                    addCandidate(track)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }

        // Если сеть недоступна — мягко откатываемся на офлайн-треки с диска.
        if (combinedPool.isEmpty() && downloaded.isNotEmpty()) {
            for (track in downloaded) {
                addCandidate(track)
            }
        }

        val anchorTracks = calibrationAnchors.map { it.second }
        val tailLimit = (batchSize - anchorTracks.size).coerceAtLeast(0)
        val allowLowQualityUploads = mode == OurWaveMode.OFFLINE ||
            (mode == OurWaveMode.AI_PROMPT && OurWaveRanker.promptAllowsEdits(aiContext?.prompt))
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
                    looseArtist.ifEmpty { rawFiltered }
                }
            }
            mode == OurWaveMode.DISCOVER -> {
                val nonLiked = rawFiltered.filterNot { track ->
                    OurWaveRanker.trackTasteKeys(track).any { it in profile.likedKeys }
                }
                nonLiked.ifEmpty { rawFiltered }
            }
            aiContext?.plan?.yearRange?.size == 2 -> {
                val minYear = aiContext.plan.yearRange[0]
                val maxYear = aiContext.plan.yearRange[1]
                val byYear = rawFiltered.filter { track ->
                    val y = track.albums.firstOrNull()?.year
                    y == null || y <= 0 || y in minOf(minYear, maxYear)..maxOf(minYear, maxYear)
                }
                byYear.ifEmpty { rawFiltered }
            }
            else -> rawFiltered
        }
        val seedHasCyrillic = seedTracks.any(OurWaveRanker::hasCyrillicText)
        val seedHasOtherScript = seedTracks.any(OurWaveRanker::hasOtherNonLatinScript)
        val sanitizeOutcome = aiWaveCoordinator?.sanitizeBatch(
            candidates = modeFiltered,
            timeline = recentOutcomeTimeline,
            sessionMood = effectiveSessionMood,
            aiContext = aiContext,
            mode = mode,
            preferLatinScript = !seedHasCyrillic && userLikesCyrillicRatio < 0.20f,
            allowOtherScripts = seedHasOtherScript || userLikesOtherScriptRatio >= 0.05f,
            likedKeys = profile.likedKeys,
        )
        val filtered = sanitizeOutcome?.tracks?.takeIf { it.isNotEmpty() } ?: modeFiltered
        val recentArtists = recentPastTracks.mapNotNull { it.artists.firstOrNull()?.name } +
            anchorTracks.mapNotNull { it.artists.firstOrNull()?.name }
        val delayFamiliarAtFront = anchorTracks.isNotEmpty() || !allowCalibrationAnchor
        val anchorOriginSeedKeys = if (effectiveSessionMood.phase == WaveMoodPhase.LOCKED) {
            val activeAnchors = effectiveSessionMood.positiveAnchors.ifEmpty { effectiveSessionMood.softAttentionAnchors.take(2) }
            activeAnchors.mapNotNullTo(HashSet()) { anchor ->
                val vid = radioResult.resolvedVideoIdsBySeedId[anchor.id] ?: extractYouTubeVideoId(anchor.id)
                vid?.let { "yt:$it" } ?: normalizeCanonicalTrackId(anchor.id).takeIf { it.isNotBlank() }
            }
        } else {
            emptySet()
        }
        val tailResult = OurWaveRanker.rankAndDiversifyDetailed(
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
            aiPickedTrackIds = sanitizeOutcome?.pickedTrackIds.orEmpty(),
            focusedArtist = exclusiveArtist,
            nowMs = now,
        )
        val finalTracks = anchorTracks + tailResult.tracks
        val rankedOrigins = buildMap {
            for (track in finalTracks) {
                val normId = normalizeCanonicalTrackId(track.id)
                originByTrackId[normId]?.let { put(normId, it) }
            }
        }
        val effectiveSource = when {
            usingDeezerFallback -> WaveEngineSource.OUR_DEEZER
            usingSoundCloudFallback -> WaveEngineSource.OUR_SOUNDCLOUD
            mode == OurWaveMode.AI_PROMPT -> WaveEngineSource.OUR_AI
            else -> WaveEngineSource.OUR_YOUTUBE
        }
        val isOnlineFallback = usingDeezerFallback || usingSoundCloudFallback
        val effectiveFallbackReason = if (isOnlineFallback) radioResult.failureReason else null
        traceLogger?.recordBatch(
            WaveBatchTrace(
                ts = now,
                mode = mode.name,
                source = effectiveSource.name,
                isFallback = isOnlineFallback,
                fallbackReason = effectiveFallbackReason,
                phase = sessionMood.phase.name,
                moodConfidence = kotlin.math.round(sessionMood.moodConfidence * 100f) / 100f,
                seedTracks = seedTracks.map { formatTraceTrack(it) },
                positiveAnchors = sessionMood.positiveAnchors.map { formatTraceTrack(it) },
                cooledArtists = sessionMood.cooledArtists.toList(),
                lockedGenres = sessionMood.lockedGenres.toList(),
                cooledGenres = sessionMood.cooledGenres.toList(),
                poolSize = filtered.size,
                picked = anchorTracks.map { anchor ->
                    WaveScoreTraceItem(
                        id = anchor.id,
                        artist = anchor.artists.joinToString(", ") { it.name },
                        title = anchor.title,
                        genre = anchor.albums.firstOrNull()?.genre,
                        year = anchor.albums.firstOrNull()?.year,
                        originSeed = originByTrackId[normalizeCanonicalTrackId(anchor.id)] ?: "calibration_anchor",
                        isLiked = true,
                        score = 99f,
                    )
                } + tailResult.traceItems,
            )
        )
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
                    val artist = seed.artists.firstOrNull()?.name?.trim().orEmpty()
                    val vid = radioResult.resolvedVideoIdsBySeedId[seed.id] ?: extractYouTubeVideoId(seed.id)
                    val scId = extractSoundCloudTrackId(seed.id)
                    val seedActive = (vid != null && "yt:$vid" in activeOrigins) ||
                        (artist.isNotEmpty() && "$DEEZER_ORIGIN_PREFIX$artist" in activeOrigins) ||
                        (scId != null && "$SOUNDCLOUD_ORIGIN_PREFIX$scId" in activeOrigins)
                    if (!seedActive) continue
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
        return OurWaveBatchResult(
            tracks = finalTracks,
            trackOriginSeeds = rankedOrigins,
            effectiveSource = effectiveSource,
            isFallback = isOnlineFallback,
            fallbackReason = effectiveFallbackReason,
            exploredClusterKeys = exploredClusterKeys,
            totalAvailableClusters = totalAvailableClusters,
        )
    }

    private fun generateOfflineBatch(
        downloaded: List<FullTrackInfo>,
        likes: List<LikedTrackEntry>,
        profile: OurWaveTasteProfile,
        excludedNormalized: Set<String>,
        excludedTasteKeys: Set<String>,
        recentPastTracks: List<FullTrackInfo>,
        sessionMood: OurWaveSessionSnapshot,
        batchSize: Int,
        now: Long,
        isFallback: Boolean = false,
        fallbackReason: String? = null,
    ): OurWaveBatchResult {
        val historyTracks = recentPlaybackHistory.toUniqueTracksNewestFirst()
        val enrichedDownloaded = OfflineWaveMetadataTools.enrichLocalTracksMetadata(
            tracks = downloaded,
            likes = likes,
            historyTracks = historyTracks,
        )
        val playlistEdges = OfflineWaveMetadataTools.buildPlaylistCoOccurrenceEdges(
            playlists = getLocalPlaylists(),
            downloadedTracks = enrichedDownloaded,
        )
        val historyEdges = OfflineWaveMetadataTools.buildHistoryCoListeningEdges(
            pairs = recentPlaybackHistory.coListenedArtistPairs(),
        )
        val combinedGraph = (artistSimilarityStore?.snapshotGraph() ?: ArtistSimilarityGraph.EMPTY)
            .mergedWith(playlistEdges)
            .mergedWith(historyEdges)
        val lastPlayedAt = recentPlaybackHistory.lastPlayedAtByTasteKey()
        val statsView = trackPlayStatsStore?.snapshot() ?: TrackPlayStatsView.EMPTY
        val filtered = filterCandidates(enrichedDownloaded, excludedNormalized, excludedTasteKeys)
        val recentArtists = recentPastTracks.mapNotNull { it.artists.firstOrNull()?.name }
        val rankedResult = OurWaveRanker.rankAndDiversifyDetailed(
            candidates = filtered,
            profile = profile,
            mode = OurWaveMode.OFFLINE,
            limit = batchSize,
            recentArtistNames = recentArtists,
            sessionMood = sessionMood,
            similarityGraph = combinedGraph,
            lastPlayedAtByTasteKey = lastPlayedAt,
            trackStats = statsView,
            nowMs = now,
        )
        traceLogger?.recordBatch(
            WaveBatchTrace(
                ts = now,
                mode = OurWaveMode.OFFLINE.name,
                source = WaveEngineSource.OUR_OFFLINE.name,
                isFallback = isFallback,
                fallbackReason = fallbackReason,
                phase = sessionMood.phase.name,
                moodConfidence = kotlin.math.round(sessionMood.moodConfidence * 100f) / 100f,
                positiveAnchors = sessionMood.positiveAnchors.map { formatTraceTrack(it) },
                cooledArtists = sessionMood.cooledArtists.toList(),
                lockedGenres = sessionMood.lockedGenres.toList(),
                cooledGenres = sessionMood.cooledGenres.toList(),
                poolSize = filtered.size,
                picked = rankedResult.traceItems,
            )
        )
        return OurWaveBatchResult(
            tracks = rankedResult.tracks,
            effectiveSource = WaveEngineSource.OUR_OFFLINE,
            isFallback = isFallback,
            fallbackReason = fallbackReason,
        )
    }

    private fun formatTraceTrack(track: FullTrackInfo): String {
        val artist = track.artists.firstOrNull()?.name?.trim().orEmpty()
        return if (artist.isNotEmpty()) "$artist — ${track.title}" else track.title
    }

    private data class RadioCollectionResult(
        val candidates: List<Pair<String, FullTrackInfo>>,
        val resolvedVideoIdsBySeedId: Map<String, String>,
        val failureReason: String? = null,
        val freshOriginKeys: Set<String> = emptySet(),
    )

    private suspend fun collectYouTubeRadioCandidates(
        seedTracks: List<FullTrackInfo>,
        userLikesCyrillicRatio: Float = 0f,
        maxSeeds: Int = MAX_RADIO_SEEDS_PER_BATCH,
        limitPerSeed: Int = RADIO_FETCH_LIMIT,
        targetCandidates: Int = TARGET_RADIO_CANDIDATES,
    ): RadioCollectionResult {
        val now = nowMs()
        if (now < rateLimitedUntilMs) {
            return RadioCollectionResult(
                candidates = emptyList(),
                resolvedVideoIdsBySeedId = emptyMap(),
                failureReason = lastRateLimitReason ?: "YouTube Music временно ограничил запросы",
            )
        }

        val resolvedVideoIds = mutableListOf<String>()
        val resolvedBySeedId = LinkedHashMap<String, String>()
        val seedByVideoId = HashMap<String, FullTrackInfo>()
        val seenSeeds = HashSet<String>()
        var rateLimitFailure: String? = null
        var networkCallsMade = 0

        for (seed in seedTracks) {
            if (resolvedVideoIds.size >= maxSeeds) break
            val res = resolveSeedVideoId(seed, hasPriorNetworkCall = networkCallsMade > 0)
            if (res.madeNetworkCall) networkCallsMade++
            if (res.rateLimitReason != null) {
                rateLimitFailure = res.rateLimitReason
                break
            }
            val vid = res.videoId
            if (vid != null) {
                resolvedBySeedId[seed.id] = vid
                if (seenSeeds.add(vid)) {
                    resolvedVideoIds.add(vid)
                    seedByVideoId[vid] = seed
                }
            }
        }

        if (rateLimitFailure != null && resolvedVideoIds.isEmpty()) {
            return RadioCollectionResult(
                candidates = emptyList(),
                resolvedVideoIdsBySeedId = resolvedBySeedId,
                failureReason = rateLimitFailure,
            )
        }

        if (resolvedVideoIds.isEmpty()) {
            val coldStartTrack = withContext(DispatcherIO) {
                try {
                    if (networkCallsMade > 0) delay(INTER_REQUEST_DELAY_MS)
                    networkCallsMade++
                    repository.searchYouTubeTracks("electronic indie music", limit = 3).firstOrNull()?.toFullTrackInfo()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (isRateLimitError(e)) {
                        rateLimitFailure = recordRateLimit(e)
                    }
                    null
                }
            }
            coldStartTrack?.let { track ->
                extractYouTubeVideoId(track.id)?.let { vid ->
                    resolvedVideoIds.add(vid)
                    seedByVideoId[vid] = track
                }
            }
        }

        if (resolvedVideoIds.isEmpty()) {
            return RadioCollectionResult(
                candidates = emptyList(),
                resolvedVideoIdsBySeedId = resolvedBySeedId,
                failureReason = rateLimitFailure,
            )
        }

        val candidates = ArrayList<Pair<String, FullTrackInfo>>()
        val freshOrigins = HashSet<String>()
        var firstErrorReason: String? = rateLimitFailure

        // Последовательные запросы с кэшем и ранним выходом: не шлём залп параллельных POST.
        for (vid in resolvedVideoIds) {
            val seedKey = "yt:$vid"
            val seedTrack = seedByVideoId[vid]
            val cached = getCachedRadio(vid)
            if (cached != null) {
                val cleanCached = OurWaveRanker.filterPoisonedRadioTracks(seedTrack, cached, userLikesCyrillicRatio)
                for (t in cleanCached.take(limitPerSeed)) candidates.add(seedKey to t)
                if (candidates.size >= targetCandidates) break
                continue
            }

            if (networkCallsMade > 0) {
                delay(INTER_REQUEST_DELAY_MS)
            }
            networkCallsMade++

            val rawTracks = try {
                withContext(DispatcherIO) {
                    repository.getYouTubeRadioTracks(vid, limit = RADIO_FETCH_LIMIT)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Ошибка YouTube Radio для $vid: ${e.message}")
                val reason = formatRadioErrorReason(e)
                if (firstErrorReason == null) firstErrorReason = reason
                if (isRateLimitError(e)) {
                    recordRateLimit(e)
                    break
                }
                emptyList()
            }

            val tracks = OurWaveRanker.filterPoisonedRadioTracks(seedTrack, rawTracks, userLikesCyrillicRatio)
            if (tracks.isNotEmpty()) {
                putCachedRadio(vid, tracks)
                freshOrigins.add(seedKey)
                for (t in tracks.take(limitPerSeed)) candidates.add(seedKey to t)
                if (candidates.size >= targetCandidates) break
            }
        }

        return RadioCollectionResult(
            candidates = candidates,
            resolvedVideoIdsBySeedId = resolvedBySeedId,
            failureReason = if (candidates.isEmpty()) firstErrorReason else null,
            freshOriginKeys = freshOrigins,
        )
    }

    private fun getCachedRadio(videoId: String): List<FullTrackInfo>? {
        val entry = radioCache[videoId] ?: return null
        if (nowMs() - entry.cachedAtMs > RADIO_CACHE_TTL_MS) {
            radioCache.remove(videoId)
            return null
        }
        return entry.tracks
    }

    private fun putCachedRadio(videoId: String, tracks: List<FullTrackInfo>) {
        if (radioCache.size >= RADIO_CACHE_MAX_SIZE && videoId !in radioCache) {
            val oldest = radioCache.keys.firstOrNull()
            if (oldest != null) radioCache.remove(oldest)
        }
        radioCache[videoId] = CachedRadioEntry(tracks = tracks, cachedAtMs = nowMs())
    }

    private fun isRateLimitError(error: Throwable): Boolean {
        val raw = error.message.orEmpty()
        return "403" in raw || "429" in raw
    }

    private fun recordRateLimit(error: Throwable): String {
        val reason = formatRadioErrorReason(error)
        rateLimitedUntilMs = nowMs() + RATE_LIMIT_COOLDOWN_MS
        lastRateLimitReason = reason
        return reason
    }

    private fun formatRadioErrorReason(error: Throwable): String {
        val raw = error.message?.trim().orEmpty()
        return when {
            "403" in raw -> "YouTube Music вернул HTTP 403 (ограничение сети или прокси)"
            "429" in raw -> "YouTube Music вернул HTTP 429 (слишком много запросов)"
            raw.isNotEmpty() -> raw
            else -> "YouTube Music недоступен (проверьте сеть или прокси)"
        }
    }

    private suspend fun collectDeezerRadioCandidates(seedTracks: List<FullTrackInfo>): RadioCollectionResult {
        val uniqueArtists = ArrayList<String>(MAX_RADIO_SEEDS_PER_BATCH)
        val seenArtists = HashSet<String>()
        for (seed in seedTracks) {
            if (uniqueArtists.size >= MAX_RADIO_SEEDS_PER_BATCH) break
            val artist = seed.artists.firstOrNull()?.name?.trim().orEmpty()
            val norm = artist.lowercase()
            if (artist.isNotEmpty() && norm != "unknown artist" && seenArtists.add(norm)) {
                uniqueArtists.add(artist)
            }
        }
        if (uniqueArtists.isEmpty()) {
            return RadioCollectionResult(emptyList(), emptyMap())
        }

        val candidates = ArrayList<Pair<String, FullTrackInfo>>()
        val freshOrigins = HashSet<String>()
        var networkCalls = 0
        for (artist in uniqueArtists) {
            val cacheKey = artist.lowercase()
            val seedKey = "$DEEZER_ORIGIN_PREFIX$artist"
            val cached = getCachedDeezerRadio(cacheKey)
            if (cached != null) {
                for (t in cached) candidates.add(seedKey to t)
                if (candidates.size >= TARGET_RADIO_CANDIDATES) break
                continue
            }

            if (networkCalls > 0) delay(INTER_REQUEST_DELAY_MS)
            networkCalls++

            val tracks = try {
                withContext(DispatcherIO) {
                    repository.getDeezerRadioTracks(artist, limit = 20)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.w(TAG, "Ошибка Deezer Radio для '$artist': ${e.message}")
                emptyList()
            }

            if (tracks.isNotEmpty()) {
                putCachedDeezerRadio(cacheKey, tracks)
                freshOrigins.add(seedKey)
                for (t in tracks) candidates.add(seedKey to t)
                if (candidates.size >= TARGET_RADIO_CANDIDATES) break
            }
        }
        return RadioCollectionResult(
            candidates = candidates,
            resolvedVideoIdsBySeedId = emptyMap(),
            freshOriginKeys = freshOrigins,
        )
    }

    private fun getCachedDeezerRadio(artistKey: String): List<FullTrackInfo>? {
        val entry = deezerRadioCache[artistKey] ?: return null
        if (nowMs() - entry.cachedAtMs > RADIO_CACHE_TTL_MS) {
            deezerRadioCache.remove(artistKey)
            return null
        }
        return entry.tracks
    }

    private fun putCachedDeezerRadio(artistKey: String, tracks: List<FullTrackInfo>) {
        if (deezerRadioCache.size >= RADIO_CACHE_MAX_SIZE && artistKey !in deezerRadioCache) {
            deezerRadioCache.keys.firstOrNull()?.let { deezerRadioCache.remove(it) }
        }
        deezerRadioCache[artistKey] = CachedRadioEntry(tracks = tracks, cachedAtMs = nowMs())
    }

    private suspend fun collectSoundCloudRelatedCandidates(
        seedTracks: List<FullTrackInfo>,
        maxSeeds: Int,
        maxCandidates: Int,
    ): RadioCollectionResult {
        if (seedTracks.isEmpty() || maxSeeds <= 0 || maxCandidates <= 0) {
            return RadioCollectionResult(emptyList(), emptyMap())
        }
        val candidates = ArrayList<Pair<String, FullTrackInfo>>()
        val freshOrigins = HashSet<String>()
        var processedSeeds = 0
        for (seed in seedTracks) {
            if (processedSeeds >= maxSeeds || candidates.size >= maxCandidates) break
            val scId = resolveSoundCloudSeedId(seed) ?: continue
            processedSeeds++
            val seedKey = "$SOUNDCLOUD_ORIGIN_PREFIX$scId"
            val cached = getCachedSoundCloudRadio(scId)
            val tracks = if (cached != null) {
                cached
            } else {
                try {
                    withContext(DispatcherIO) {
                        repository.getSoundCloudRelatedTracks(scId, limit = maxCandidates)
                    }.also {
                        if (it.isNotEmpty()) {
                            putCachedSoundCloudRadio(scId, it)
                            freshOrigins.add(seedKey)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.w(TAG, "Ошибка SoundCloud Related для $scId: ${e.message}")
                    emptyList()
                }
            }
            for (t in tracks) {
                if (candidates.size >= maxCandidates) break
                candidates.add(seedKey to t)
            }
        }
        return RadioCollectionResult(
            candidates = candidates,
            resolvedVideoIdsBySeedId = emptyMap(),
            freshOriginKeys = freshOrigins,
        )
    }

    private suspend fun resolveSoundCloudSeedId(seed: FullTrackInfo): String? {
        extractSoundCloudTrackId(seed.id)?.let { return it }
        seed.realId?.let(::extractSoundCloudTrackId)?.let { return it }
        val artist = seed.artists.firstOrNull()?.name?.trim().orEmpty()
        val query = "$artist ${seed.title}".trim()
        if (query.isBlank()) return null
        val key = query.lowercase()
        val cached = soundCloudSeedCache[key]
        if (cached != null) {
            if (nowMs() - cached.cachedAtMs <= SEED_SEARCH_CACHE_TTL_MS) return cached.videoId
            soundCloudSeedCache.remove(key)
        }
        val match = withContext(DispatcherIO) {
            try {
                repository.searchSoundCloudTracks(query, limit = 5)
                    .firstOrNull { !it.title.endsWith("(превью)") && it.durationMs >= 90_000L }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
        val scId = match?.id?.let(::extractSoundCloudTrackId)
        if (soundCloudSeedCache.size >= SEED_SEARCH_CACHE_MAX_SIZE && key !in soundCloudSeedCache) {
            soundCloudSeedCache.keys.firstOrNull()?.let { soundCloudSeedCache.remove(it) }
        }
        soundCloudSeedCache[key] = CachedSeedResolution(videoId = scId, cachedAtMs = nowMs())
        return scId
    }

    private fun getCachedSoundCloudRadio(scId: String): List<FullTrackInfo>? {
        val entry = soundCloudRadioCache[scId] ?: return null
        if (nowMs() - entry.cachedAtMs > RADIO_CACHE_TTL_MS) {
            soundCloudRadioCache.remove(scId)
            return null
        }
        return entry.tracks
    }

    private fun putCachedSoundCloudRadio(scId: String, tracks: List<FullTrackInfo>) {
        if (soundCloudRadioCache.size >= RADIO_CACHE_MAX_SIZE && scId !in soundCloudRadioCache) {
            soundCloudRadioCache.keys.firstOrNull()?.let { soundCloudRadioCache.remove(it) }
        }
        soundCloudRadioCache[scId] = CachedRadioEntry(tracks = tracks, cachedAtMs = nowMs())
    }

    private fun recordRadioSimilarityEdges(
        seedTracks: List<FullTrackInfo>,
        radioResult: RadioCollectionResult,
        likes: List<LikedTrackEntry>,
    ) {
        val store = artistSimilarityStore ?: return
        if (radioResult.candidates.isEmpty() || radioResult.freshOriginKeys.isEmpty()) return

        // Доминирующая жанровая семья артиста из лайков: ослабляет случайные межжанровые кроссоверы (например, newage <-> pop).
        val genreCountsByArtist = HashMap<String, MutableMap<String, Int>>()
        for (like in likes) {
            val g = like.genre?.let(::normalizeTrackTastePart)?.takeIf { it.isNotEmpty() } ?: continue
            val family = genreFamily(g)
            val artist = normalizeGraphArtist(like.artist.substringBefore(","))
            if (artist.isEmpty()) continue
            val counts = genreCountsByArtist.getOrPut(artist) { HashMap() }
            counts[family] = (counts[family] ?: 0) + 1
        }
        val dominantFamilyByArtist = HashMap<String, String>(genreCountsByArtist.size)
        for ((artist, counts) in genreCountsByArtist) {
            counts.maxByOrNull { it.value }?.key?.let { dominantFamilyByArtist[artist] = it }
        }

        val seedArtistByOriginKey = HashMap<String, String>(seedTracks.size)
        for (seed in seedTracks) {
            val artist = seed.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() } ?: continue
            val vid = radioResult.resolvedVideoIdsBySeedId[seed.id] ?: extractYouTubeVideoId(seed.id)
            if (vid != null) {
                seedArtistByOriginKey["yt:$vid"] = artist
            }
            seedArtistByOriginKey["$DEEZER_ORIGIN_PREFIX$artist"] = artist
            val scId = extractSoundCloudTrackId(seed.id) ?: soundCloudSeedCache["$artist ${seed.title}".trim().lowercase()]?.videoId
            if (scId != null) {
                seedArtistByOriginKey["$SOUNDCLOUD_ORIGIN_PREFIX$scId"] = artist
            }
        }
        val candidatesByOrigin = HashMap<String, MutableList<String>>()
        for ((originKey, candidate) in radioResult.candidates) {
            if (originKey !in radioResult.freshOriginKeys) continue
            val candArtist = candidate.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() } ?: continue
            candidatesByOrigin.getOrPut(originKey) { ArrayList() }.add(candArtist)
        }
        for ((originKey, candArtists) in candidatesByOrigin) {
            val seedArtist = seedArtistByOriginKey[originKey] ?: continue
            val seedFamily = dominantFamilyByArtist[normalizeGraphArtist(seedArtist)]
            store.recordRadioBatch(
                seedArtist = seedArtist,
                candidateArtists = candArtists,
                weightScaleForCandidate = if (seedFamily != null) {
                    { candNorm ->
                        val candFamily = dominantFamilyByArtist[candNorm]
                        if (candFamily != null && candFamily != seedFamily) 0.45f else 1f
                    }
                } else {
                    null
                },
            )
        }
    }

    private fun genreFamily(normGenre: String): String = when {
        "metal" in normGenre -> "metal"
        "rock" in normGenre || normGenre in setOf("alternative", "indie", "punk", "grunge", "postpunk") -> "rock"
        normGenre in setOf("newage", "ambient", "chillout", "relax", "classical", "soundtrack", "neoclassical") -> "ambient_newage"
        normGenre in setOf("electronics", "electronic", "trance", "synthwave", "retrowave", "house", "techno", "dnb", "edm", "dance") -> "electronic"
        normGenre in setOf("pop", "ruspop", "disco", "estrada", "rnb", "soul") -> "pop"
        normGenre in setOf("rap", "hiphop", "rusrap") -> "hiphop"
        else -> normGenre
    }

    private data class SeedResolutionOutcome(
        val videoId: String?,
        val madeNetworkCall: Boolean = false,
        val rateLimitReason: String? = null,
    )

    private suspend fun resolveSeedVideoId(
        seed: FullTrackInfo,
        hasPriorNetworkCall: Boolean,
    ): SeedResolutionOutcome {
        extractYouTubeVideoId(seed.id)?.let { return SeedResolutionOutcome(it) }
        seed.realId?.let(::extractYouTubeVideoId)?.let { return SeedResolutionOutcome(it) }

        val artists = seed.artists.map { it.name }
        val existingEntry = likedTracksStore.findEntry(
            trackId = seed.id,
            realId = seed.realId,
            title = seed.title,
            artist = artists.joinToString(", "),
            artists = artists,
            version = seed.version,
        )
        existingEntry?.sourceIds?.get(PROVIDER_YOUTUBE)?.takeIf { it.isNotBlank() }?.let {
            return SeedResolutionOutcome(it)
        }

        val artistPrefix = artists.firstOrNull()?.takeIf { it.isNotBlank() }?.let { "$it " }.orEmpty()
        val query = "$artistPrefix${seed.title}".trim()
        if (query.isBlank()) return SeedResolutionOutcome(null)

        val cacheKey = query.lowercase()
        val cached = seedSearchCache[cacheKey]
        if (cached != null) {
            if (nowMs() - cached.cachedAtMs <= SEED_SEARCH_CACHE_TTL_MS) {
                return SeedResolutionOutcome(cached.videoId)
            }
            seedSearchCache.remove(cacheKey)
        }

        if (hasPriorNetworkCall) {
            delay(INTER_REQUEST_DELAY_MS)
        }

        var rateLimitReason: String? = null
        val match = withContext(DispatcherIO) {
            try {
                repository.searchYouTubeTracks(query, limit = 3).firstOrNull()?.toFullTrackInfo()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (isRateLimitError(e)) {
                    rateLimitReason = recordRateLimit(e)
                }
                null
            }
        }
        if (rateLimitReason != null) {
            return SeedResolutionOutcome(null, madeNetworkCall = true, rateLimitReason = rateLimitReason)
        }

        val vid = match?.id?.let(::extractYouTubeVideoId)
        if (seedSearchCache.size >= SEED_SEARCH_CACHE_MAX_SIZE && cacheKey !in seedSearchCache) {
            val oldest = seedSearchCache.keys.firstOrNull()
            if (oldest != null) seedSearchCache.remove(oldest)
        }
        seedSearchCache[cacheKey] = CachedSeedResolution(videoId = vid, cachedAtMs = nowMs())

        if (vid != null && existingEntry != null) {
            likedTracksStore.linkProviderIdsIfMatched(seed.copy(id = match.id))
        }
        return SeedResolutionOutcome(vid, madeNetworkCall = true)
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
            if (filterLowQualityUploads &&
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

    companion object {
        private const val TAG = "OurWaveEngine"
        private const val DEEZER_ORIGIN_PREFIX = "dz_artist:"
        private const val SOUNDCLOUD_ORIGIN_PREFIX = "sc_seed:"
        private const val RADIO_CACHE_TTL_MS = 20 * 60_000L
        private const val RADIO_CACHE_MAX_SIZE = 64
        private const val SEED_SEARCH_CACHE_TTL_MS = 30 * 60_000L
        private const val SEED_SEARCH_CACHE_MAX_SIZE = 128
        private const val MAX_RADIO_SEEDS_PER_BATCH = 3
        private const val EXPLORE_RADIO_SEEDS_PER_BATCH = 4
        private const val RADIO_FETCH_LIMIT = 18
        private const val EXPLORE_CANDIDATES_PER_SEED = 10
        private const val TARGET_RADIO_CANDIDATES = 28
        private const val EXPLORE_TARGET_RADIO_CANDIDATES = 36
        private const val INTER_REQUEST_DELAY_MS = 250L
        private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
    }
}
