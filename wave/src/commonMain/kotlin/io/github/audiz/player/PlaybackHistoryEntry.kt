package io.github.audiz.player

import kotlinx.serialization.Serializable

@Serializable
data class PlaybackHistoryEntry(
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
    val listenedMs: Long = 0L,
    val completed: Boolean = false,
    val playedAt: Long = 0L,
    val origin: String? = null,
) {
    fun isMeaningfulListen(): Boolean {
        if (completed) return true
        if (durationMs > 0L) {
            val minThreshold = minOf(15_000L, durationMs)
            val threshold = (durationMs * 0.30).toLong().coerceIn(minThreshold, durationMs)
            return listenedMs >= threshold
        }
        return listenedMs >= 30_000L
    }
}
