package io.github.audiz.player

import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlinx.serialization.Serializable
import kotlin.math.pow

@Serializable
data class TrackPlayStatEntry(
    val key: String,
    val trackId: String,
    val artist: String = "",
    val title: String = "",
    val version: String? = null,
    val album: String? = null,
    val year: Int? = null,
    val genre: String? = null,
    val coverUri: String? = null,
    val durationMs: Long = 0L,
    val playCount: Int = 0,
    val completedCount: Int = 0,
    val skipCount: Int = 0,
    val recentSkips: Int = 0,
    val decayedRecentPlays: Float = 0f,
    val lastPlayedAt: Long = 0L,
    val lastCompletedAt: Long = 0L,
    val lastSkippedAt: Long = 0L,
) {
    fun effectiveRecentPlays(nowMs: Long): Float {
        if (decayedRecentPlays <= 0f || lastPlayedAt <= 0L) return 0f
        val ageDays = ((nowMs - lastPlayedAt).coerceAtLeast(0L) / 86_400_000.0)
        // Полураспад 7 дней: частота прослушиваний за последнюю неделю плавно затухает.
        val decay = 0.5.pow(ageDays / RECENT_PLAYS_HALF_LIFE_DAYS).toFloat()
        return decayedRecentPlays * decay
    }

    fun isFatigued(nowMs: Long): Boolean {
        if (completedCount < 3) return false
        val recent = effectiveRecentPlays(nowMs)
        val hoursSinceLast = if (lastPlayedAt > 0L) (nowMs - lastPlayedAt).coerceAtLeast(0L) / 3_600_000.0 else Double.MAX_VALUE
        return recent >= 2.5f || hoursSinceLast < 72.0
    }

    fun isSoftLiked(minCompletions: Int = SOFT_LIKE_MIN_COMPLETIONS): Boolean =
        completedCount >= minCompletions &&
            completedCount > skipCount &&
            recentSkips == 0

    fun softLikeLevel(): Float {
        if (!isSoftLiked()) return 0f
        return (completedCount.toFloat() / SOFT_LIKE_MAX_COMPLETIONS.toFloat()).coerceIn(0.1f, 1f)
    }

    fun isRediscoveryCandidate(nowMs: Long): Boolean {
        if (completedCount < 3 || skipCount > completedCount) return false
        if (lastPlayedAt <= 0L || title.isBlank() || trackId.isBlank() || trackId.startsWith("liked:")) return false
        val daysSinceLast = (nowMs - lastPlayedAt).coerceAtLeast(0L) / 86_400_000.0
        if (daysSinceLast < REDISCOVERY_MIN_DAYS) return false
        val daysSinceSkip = if (lastSkippedAt > 0L) (nowMs - lastSkippedAt).coerceAtLeast(0L) / 86_400_000.0 else Double.MAX_VALUE
        return daysSinceSkip >= RECENT_SKIP_COOLDOWN_DAYS
    }

    fun toFullTrackInfo(): FullTrackInfo {
        val artistList = artist.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { FullArtistInfo(id = 0L, name = it) }
        val albumList = if (!album.isNullOrBlank() || year != null || !genre.isNullOrBlank()) {
            listOf(FullAlbumInfo(id = 0L, title = album.orEmpty(), year = year, genre = genre))
        } else {
            emptyList()
        }
        return FullTrackInfo(
            id = trackId,
            title = title,
            version = version,
            available = true,
            durationMs = durationMs,
            artists = artistList,
            albums = albumList,
            coverUri = coverUri,
        )
    }

    private companion object {
        const val SOFT_LIKE_MIN_COMPLETIONS = 2
        const val SOFT_LIKE_MAX_COMPLETIONS = 20
        const val RECENT_PLAYS_HALF_LIFE_DAYS = 7.0
        const val REDISCOVERY_MIN_DAYS = 21.0
        const val RECENT_SKIP_COOLDOWN_DAYS = 14.0
    }
}

class TrackPlayStatsView(
    private val byKey: Map<String, TrackPlayStatEntry>,
) {
    fun isEmpty(): Boolean = byKey.isEmpty()

    fun find(tasteKeys: List<String>): TrackPlayStatEntry? {
        for (k in tasteKeys) {
            val found = byKey[k]
            if (found != null) return found
        }
        return null
    }

    fun isSoftLiked(tasteKeys: List<String>, minCompletions: Int = 2): Boolean =
        find(tasteKeys)?.isSoftLiked(minCompletions) == true

    fun softLikedEntries(minCompletions: Int = 2): List<TrackPlayStatEntry> {
        if (byKey.isEmpty()) return emptyList()
        return byKey.values
            .filter { it.isSoftLiked(minCompletions) }
            .sortedWith(compareByDescending<TrackPlayStatEntry> { it.completedCount }.thenByDescending { it.lastCompletedAt })
    }

    fun softLikedKeys(minCompletions: Int = 2): Set<String> {
        if (byKey.isEmpty()) return emptySet()
        val result = HashSet<String>()
        for ((k, entry) in byKey) {
            if (entry.isSoftLiked(minCompletions)) result.add(k)
        }
        return result
    }

    fun fatiguedKeys(nowMs: Long): Set<String> {
        if (byKey.isEmpty()) return emptySet()
        val result = HashSet<String>()
        for ((k, entry) in byKey) {
            if (entry.isFatigued(nowMs)) result.add(k)
        }
        return result
    }

    fun freshnessAdjustment(
        tasteKeys: List<String>,
        nowMs: Long,
        isOffline: Boolean,
    ): Float {
        if (nowMs <= 0L) return 0f
        val entry = find(tasteKeys)
        if (entry == null) {
            return if (isOffline) 0.45f else 0f
        }

        var delta = 0f
        if (entry.lastPlayedAt > 0L) {
            val ageHours = (nowMs - entry.lastPlayedAt).coerceAtLeast(0L) / 3_600_000.0
            delta += when {
                ageHours < 12.0 -> -1.2f
                ageHours < 48.0 -> -0.55f
                ageHours < 96.0 && entry.effectiveRecentPlays(nowMs) >= 2.0f -> -0.35f
                else -> 0f
            }
        }

        val recentPlays = entry.effectiveRecentPlays(nowMs)
        if (recentPlays >= 3.0f) {
            delta -= minOf(1.05f, (recentPlays - 2.0f) * 0.35f)
        }

        if (entry.lastSkippedAt > 0L && (entry.recentSkips >= 1 || entry.skipCount >= 2)) {
            val daysSinceSkip = (nowMs - entry.lastSkippedAt).coerceAtLeast(0L) / 86_400_000.0
            val uncompletedSkips = maxOf(entry.recentSkips, entry.skipCount)
            if (entry.completedCount >= 3 && entry.recentSkips >= 1 && daysSinceSkip < 14.0) {
                // Заезженный любимый трек скипнули — даём отдохнуть 2 недели.
                delta -= 1.1f
            } else if (entry.completedCount == 0 && uncompletedSkips >= 3 && daysSinceSkip < 60.0) {
                delta -= 2.6f
            } else if (entry.completedCount == 0 && uncompletedSkips >= 2 && daysSinceSkip < 30.0) {
                delta -= 1.8f
            }
        }

        if (entry.isRediscoveryCandidate(nowMs)) {
            val daysSinceLast = (nowMs - entry.lastPlayedAt).coerceAtLeast(0L) / 86_400_000.0
            delta += if (daysSinceLast >= 45.0) 0.95f else 0.75f
        } else if (isOffline && entry.lastPlayedAt > 0L) {
            val daysSinceLast = (nowMs - entry.lastPlayedAt).coerceAtLeast(0L) / 86_400_000.0
            if (daysSinceLast >= 14.0) {
                delta += 0.35f
            }
        }

        return delta.coerceIn(-3.0f, 1.0f)
    }

    fun rediscoveryTracks(nowMs: Long, limit: Int = 20): List<FullTrackInfo> {
        if (byKey.isEmpty() || nowMs <= 0L || limit <= 0) return emptyList()
        return byKey.values
            .filter { it.isRediscoveryCandidate(nowMs) }
            .sortedByDescending { entry ->
                val days = (nowMs - entry.lastPlayedAt).coerceAtLeast(0L) / 86_400_000.0
                entry.completedCount * 1.5 + minOf(days, 90.0) * 0.1
            }
            .take(limit)
            .map { it.toFullTrackInfo() }
    }

    companion object {
        val EMPTY = TrackPlayStatsView(emptyMap())
    }
}
