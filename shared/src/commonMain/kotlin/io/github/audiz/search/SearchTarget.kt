package io.github.audiz.search

import io.github.audiz.DeepLinkHandler

/** A search scope belongs to the query field, independently of the home library. */
internal enum class SearchSource(val label: String) {
    YANDEX("Яндекс Музыка"),
    DEEZER("Deezer"),
    YOUTUBE_MUSIC("YouTube Music"),
    YOUTUBE_VIDEO("YouTube"),
    SOUNDCLOUD("SoundCloud"),
    SPOTIFY("Spotify"),
    LOCAL("На устройстве");

    val hasMusicGroups: Boolean get() = this == DEEZER || this == YOUTUBE_MUSIC || this == SOUNDCLOUD
}

internal enum class SearchFilter(val key: String, val label: String) {
    ALL("all", "Всё"),
    TRACK("track", "Треки"),
    ALBUM("album", "Альбомы"),
    ARTIST("artist", "Исполнители"),
    PLAYLIST("playlist", "Плейлисты"),
}

internal data class SearchTarget(
    val source: SearchSource = SearchSource.YANDEX,
    val filter: SearchFilter = SearchFilter.ALL,
) {
    val tab: String get() = when (source) {
        SearchSource.YANDEX -> filter.key
        SearchSource.DEEZER -> "deezer"
        SearchSource.SOUNDCLOUD -> "soundcloud"
        SearchSource.SPOTIFY -> "spotify"
        SearchSource.LOCAL -> "local"
        SearchSource.YOUTUBE_VIDEO -> "youtube"
        SearchSource.YOUTUBE_MUSIC -> "ytm"
    }

    // Numeric queries in external catalogs must not start a Yandex track.
    fun trackLink(query: String): String? =
        if (source == SearchSource.YANDEX) DeepLinkHandler.extractTrackId(query) else null

    val supportsSuggestions: Boolean get() = source == SearchSource.YANDEX

    val filters: List<SearchFilter> get() = if (source == SearchSource.YANDEX) SearchFilter.entries else emptyList()

    fun showFilters(query: String) = filters.isNotEmpty() && query.isNotBlank()

    fun clearQuery() = copy(filter = SearchFilter.ALL)
}
