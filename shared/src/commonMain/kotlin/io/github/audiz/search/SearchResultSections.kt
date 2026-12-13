package io.github.audiz.search

import io.github.audiz.models.TypedResult

/** Keep the queue and the order returned by other search providers intact. */
internal class SearchResultSections(results: List<TypedResult>, groupDeezer: Boolean) {
    private val rows = results.filter { item ->
        when (item.type) {
            "track" -> item.track != null
            "artist" -> item.artist != null
            "playlist" -> item.playlist != null
            "album" -> item.album != null
            "wave" -> item.wave != null
            else -> false
        }
    }

    val groups = if (groupDeezer) {
        listOf(SearchFilter.ARTIST, SearchFilter.ALBUM).associateWith { filter ->
            rows.filter { it.type == filter.key }
        }.filterValues { it.isNotEmpty() }
    } else emptyMap()

    private val mainRows = if (groups.isEmpty()) rows else rows.filterNot {
        it.type == "artist" || it.type == "album"
    }

    val isEmpty get() = rows.isEmpty()
    val initiallyExpanded = if (mainRows.isEmpty()) groups.keys.firstOrNull() else null

    fun visibleRows(expanded: SearchFilter?): List<TypedResult> =
        groups[expanded]?.plus(mainRows) ?: mainRows
}
