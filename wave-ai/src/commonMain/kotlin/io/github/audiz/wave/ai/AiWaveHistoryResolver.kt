package io.github.audiz.wave.ai

import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.PlaybackHistoryEntry
import io.ktor.util.date.GMTDate

object AiWaveHistoryResolver {

    fun resolveWindow(
        entries: List<PlaybackHistoryEntry>,
        window: AiHistoryWindow,
        tzOffsetMs: Long,
        limit: Int = 8,
    ): List<FullTrackInfo> {
        val startKey = parseDateKey(window.startDate) ?: return emptyList()
        val endKey = parseDateKey(window.endDate) ?: startKey
        val lowDate = minOf(startKey, endKey)
        val highDate = maxOf(startKey, endKey)
        val hourStart = window.hourStart.coerceIn(0, 23)
        val hourEnd = window.hourEnd.coerceIn(0, 23)

        val matched = entries.filter { entry ->
            if (entry.playedAt <= 0L || !entry.isMeaningfulListen()) return@filter false
            val local = GMTDate(entry.playedAt + tzOffsetMs)
            val dateKey = local.year * 10_000 + (local.month.ordinal + 1) * 100 + local.dayOfMonth
            if (dateKey !in lowDate..highDate) return@filter false
            if (hourStart <= hourEnd) {
                local.hours in hourStart..hourEnd
            } else {
                // Supports overnight windows like 22..4.
                local.hours >= hourStart || local.hours <= hourEnd
            }
        }
        if (matched.isEmpty()) return emptyList()

        val sorted = matched.sortedWith(
            compareByDescending<PlaybackHistoryEntry> { it.completed }
                .thenByDescending { it.listenedMs }
                .thenByDescending { it.playedAt }
        )

        val seenKeys = HashSet<String>()
        val result = ArrayList<FullTrackInfo>(minOf(limit, sorted.size))
        for (entry in sorted) {
            if (result.size >= limit) break
            val dedupKey = "${normalizeTrackTastePart(entry.artist)}|${normalizeTrackTastePart(entry.title)}"
            if (dedupKey == "|" || !seenKeys.add(dedupKey)) continue
            result.add(entry.toFullTrackInfo())
        }
        return result
    }

    private fun parseDateKey(raw: String): Int? {
        val parts = raw.trim().split("-")
        if (parts.size != 3) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val d = parts[2].toIntOrNull()?.takeIf { it in 1..31 } ?: return null
        return y * 10_000 + m * 100 + d
    }

    private fun PlaybackHistoryEntry.toFullTrackInfo(): FullTrackInfo {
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
}
