package io.github.audiz.wave.ai

import io.github.audiz.likes.normalizeTrackTastePart
import io.github.audiz.models.FullTrackInfo

object AiWaveRerankApplier {

    data class AppliedResult(
        val tracks: List<FullTrackInfo>,
        val droppedCount: Int,
        val pickedCount: Int,
        val pickedTracks: List<FullTrackInfo> = emptyList(),
        val droppedTracks: List<FullTrackInfo> = emptyList(),
    )

    fun apply(
        candidates: List<FullTrackInfo>,
        response: AiBatchRerankResponse,
        promotePickedToFront: Boolean,
    ): AppliedResult {
        if (candidates.isEmpty()) return AppliedResult(emptyList(), 0, 0)
        val size = candidates.size
        val validPicks = response.pick.filter { it in 1..size }.distinct()
        val pickSet = validPicks.toHashSet()
        // Never allow a track to be both picked and dropped, and guard against models dropping the whole pool.
        val rawDrops = response.drop.filter { it in 1..size && it !in pickSet }.distinct()
        val maxAllowedDrops = if (validPicks.isNotEmpty()) {
            (size - validPicks.size).coerceAtMost(size - 1)
        } else {
            ((size * 0.65f).toInt()).coerceAtLeast(1).coerceAtMost(size - 1)
        }
        val dropList = if (rawDrops.size <= maxAllowedDrops) rawDrops else rawDrops.take(maxAllowedDrops)
        val dropSet = dropList.toHashSet()

        val ordered = ArrayList<FullTrackInfo>(size)
        if (promotePickedToFront && validPicks.isNotEmpty()) {
            for (oneBased in validPicks) {
                ordered.add(candidates[oneBased - 1])
            }
            for (idx in candidates.indices) {
                val oneBased = idx + 1
                if (oneBased !in pickSet && oneBased !in dropSet) {
                    ordered.add(candidates[idx])
                }
            }
        } else {
            for (idx in candidates.indices) {
                if ((idx + 1) !in dropSet) {
                    ordered.add(candidates[idx])
                }
            }
        }

        val droppedItems = if (ordered.isEmpty()) emptyList() else dropList.map { candidates[it - 1] }
        val pickedItems = validPicks.map { candidates[it - 1] }

        return AppliedResult(
            tracks = ordered.ifEmpty { candidates },
            droppedCount = droppedItems.size,
            pickedCount = pickedItems.size,
            pickedTracks = pickedItems,
            droppedTracks = droppedItems,
        )
    }

    fun filterOutSkippedSeeds(
        rawSeeds: List<String>,
        recentTimeline: List<AiTimelineEntry>,
        oftenSkippedLabels: Set<String>,
        avoidArtists: Set<String> = emptySet(),
    ): List<String> {
        val blocked = HashSet<String>(oftenSkippedLabels.size + recentTimeline.size)
        val blockedArtists = HashSet<String>(avoidArtists.size + recentTimeline.size)
        for (artist in avoidArtists) {
            val norm = normalizePrimaryArtist(artist)
            if (norm.isNotEmpty()) blockedArtists.add(norm)
        }
        for (label in oftenSkippedLabels) {
            val norm = normalizeSeed(label)
            if (norm.isNotEmpty()) blocked.add(norm)
        }
        for (entry in recentTimeline) {
            if (entry.verdict == AiTimelineVerdict.SKIP) {
                val norm = normalizeSeed("${entry.artist} ${entry.title}")
                if (norm.isNotEmpty()) blocked.add(norm)
                val titleOnly = normalizeTrackTastePart(entry.title)
                if (titleOnly.length >= 4) blocked.add(titleOnly)
                val skippedArtist = normalizePrimaryArtist(entry.artist)
                if (skippedArtist.length >= 2) blockedArtists.add(skippedArtist)
            }
        }
        return rawSeeds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { normalizeSeed(it) }
            .filterNot { seed ->
                val norm = normalizeSeed(seed)
                val parts = seed.split("—", " - ", " – ")
                val artistPart = if (parts.size >= 2) normalizePrimaryArtist(parts.first()) else ""
                val titlePart = parts.lastOrNull()?.let(::normalizeTrackTastePart).orEmpty()
                norm in blocked ||
                    (titlePart.length >= 4 && titlePart in blocked) ||
                    (artistPart.isNotEmpty() && artistPart in blockedArtists)
            }
    }

    private fun normalizePrimaryArtist(raw: String): String =
        normalizeTrackTastePart(
            raw.substringBefore(",")
                .substringBefore("&")
                .substringBefore(" feat.")
                .substringBefore(" feat ")
                .substringBefore(" ft.")
        )

    private fun normalizeSeed(raw: String): String =
        normalizeTrackTastePart(
            raw.replace("—", " ").replace("–", " ").replace("-", " ").replace("&", " ")
        )
}
