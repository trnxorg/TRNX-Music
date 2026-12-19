package io.github.audiz.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.AppConfigKeys
import io.github.audiz.fckcensor.YoutubeEngines
import io.github.audiz.loadAppConfig
import io.github.audiz.saveAppConfig
import io.github.audiz.soundcloud.SoundCloud

internal val SearchSource.available: Boolean get() = when (this) {
    SearchSource.SPOTIFY -> SpotifyEntry.client != null
    SearchSource.SOUNDCLOUD -> SoundCloud.client != null
    SearchSource.YOUTUBE_VIDEO -> YoutubeEngines.installed != null
    else -> true
}

/** Search preferences are independent of credentials, saved tracks and the download queue. */
internal data class ServiceSelection(
    val hidden: Set<SearchSource> = setOf(SearchSource.SPOTIFY),
    val torrents: Boolean = true,
) {
    operator fun contains(source: SearchSource) = source !in hidden

    fun withSource(source: SearchSource, enabled: Boolean, available: List<SearchSource>): ServiceSelection {
        val next = copy(hidden = if (enabled) hidden - source else hidden + source)
        return if (available.any { it in next }) next else this
    }

    fun encode() = buildList {
        hidden.forEach { add(it.name) }
        if (SearchSource.SPOTIFY !in hidden) add(SPOTIFY_OPT_IN)
        if (!torrents) add("TORRENTS")
    }.joinToString(",")

    companion object {
        // Earlier versions stored only exclusions. Absence of an exclusion is not an opt-in.
        private const val SPOTIFY_OPT_IN = "+SPOTIFY"

        fun decode(raw: String?, available: List<SearchSource>): ServiceSelection {
            val disabled = raw.orEmpty().split(',')
            val hidden = SearchSource.entries.filterTo(mutableSetOf()) { it.name in disabled }
            if (SPOTIFY_OPT_IN !in disabled) hidden.add(SearchSource.SPOTIFY)
            // A build without an optional client still needs a usable search field.
            if (available.none { it !in hidden }) hidden.remove(SearchSource.YANDEX)
            return ServiceSelection(hidden, "TORRENTS" !in disabled)
        }
    }
}

// Torrent search opens a separate screen. Keep it between the online catalogues and local files.
internal inline fun List<SearchSource>.forEachSearchRow(
    showTorrents: Boolean,
    torrentRow: () -> Unit,
    sourceRow: (SearchSource) -> Unit,
) {
    for (source in this) if (source != SearchSource.LOCAL) sourceRow(source)
    if (showTorrents) torrentRow()
    if (SearchSource.LOCAL in this) sourceRow(SearchSource.LOCAL)
}

internal object MusicServices {
    val available get() = SearchSource.entries.filter { it.available }
    var current by mutableStateOf(ServiceSelection.decode(loadAppConfig(AppConfigKeys.DISABLED_SERVICES), available))
        private set
    val enabled get() = available.filter { it in current }

    fun save(selection: ServiceSelection) {
        if (current == selection) return
        val stopSpotify = SearchSource.SPOTIFY in current && SearchSource.SPOTIFY !in selection
        current = selection
        saveAppConfig(AppConfigKeys.DISABLED_SERVICES, selection.encode())
        if (stopSpotify) SpotifyEntry.client?.disable()
    }
}
