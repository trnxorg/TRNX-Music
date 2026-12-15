package io.github.audiz.search

import io.github.audiz.models.TypedResult

/** Keep the queue and the order returned by other search providers intact. */
internal class SearchResultSections(results: List<TypedResult>, source: SearchSource) {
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

    val groups = if (source.hasMusicGroups) {
        listOf(SearchFilter.ARTIST, SearchFilter.ALBUM, SearchFilter.PLAYLIST).associateWith { filter ->
            rows.filter { it.type == filter.key }
        }.filterValues { it.isNotEmpty() }
    } else emptyMap()

    private val mainRows = if (groups.isEmpty()) rows else rows.filterNot {
        it.type == "artist" || it.type == "album" || it.type == "playlist"
    }

    val isEmpty get() = rows.isEmpty()
    val initiallyExpanded = if (mainRows.isEmpty()) groups.keys.firstOrNull() else null

    fun visibleRows(expanded: SearchFilter?): List<TypedResult> =
        groups[expanded]?.plus(mainRows) ?: mainRows
}

internal data class AlbumDetails(val artist: String?, val year: Int?)

/** YouTube Music can return a single line containing the release type, artist and year. */
internal fun musicAlbumDetails(subtitle: String?): AlbumDetails {
    val parts = subtitle.orEmpty().split('•', '·').map(String::trim).filter(String::isNotEmpty)
    val year = parts.lastOrNull()?.toIntOrNull()?.takeIf { parts.size > 1 && it in 1000..2999 }
    val fields = if (year == null) parts else parts.dropLast(1)
    return AlbumDetails(fields.lastOrNull(), year)
}
