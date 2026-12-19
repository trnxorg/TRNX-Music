package io.github.audiz.ui

import androidx.compose.runtime.*
import io.github.audiz.SearchViewModel
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.releases.HomeFreshTracksSelector
import io.github.audiz.releases.mergeNewReleases
import io.github.audiz.search.MusicServices
import io.github.audiz.search.SearchSource
import kotlinx.coroutines.CancellationException

internal data class HomeReleaseFeed(
    val releases: List<NewReleaseAlbum>,
    val tracks: List<FullTrackInfo>,
    val shuffle: (() -> Unit)?,
)

private suspend fun <T> optionalRows(load: suspend () -> List<T>): List<T> = try {
    load()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    emptyList()
}

/** Each catalogue can render as soon as its own response arrives. Pinned lists have a separate queue. */
@Composable
internal fun rememberHomeReleaseFeed(vm: SearchViewModel, collections: Boolean): HomeReleaseFeed {
    val services = MusicServices.current
    val plan = homeFeedPlan(vm.homeLayout, collections, vm.homeFreshSourceKey,
        SearchSource.YANDEX in services, SearchSource.YOUTUBE_MUSIC in services)
    val storage = vm.musicStoragePath
    val signedIn = vm.currentAccessToken.isNotBlank()
    val fromYoutube = key(plan.youtubeReleases, storage, services, signedIn, vm.proxySettings) {
        var albums by remember { mutableStateOf(emptyList<NewReleaseAlbum>()) }
        if (plan.youtubeReleases) {
            LaunchedEffect(vm, vm.favoriteCatalogCount, vm.likedTrackIds.size) {
                albums = optionalRows { vm.personalizedReleases() }
            }
        }
        albums
    }
    val fromYandex = if (plan.yandexReleases) vm.editorialNewReleases.toList() else emptyList()
    val albums = remember(fromYandex, fromYoutube) { mergeNewReleases(fromYandex, fromYoutube) }

    val playlists = if (plan.yandexTracks) vm.editorialPlaylists.toList() else emptyList()
    val yaTracks = key(playlists, signedIn, storage) {
        val list = remember { HomeFreshTracksSelector.pickNoveltiesEditorialPlaylist(playlists) }
        var rows by remember { mutableStateOf(emptyList<FullTrackInfo>()) }
        if (list != null) LaunchedEffect(vm) {
            rows = optionalRows {
                vm.homeMediaCoordinator.fetchPlaylistTracksForHome(list.playlistUuid, list.uid, list.kind ?: 0L, 40)
            }
        }
        rows
    }
    val ytTracks = key(plan.youtubeTracks, fromYoutube) {
        var rows by remember { mutableStateOf(emptyList<FullTrackInfo>()) }
        if (plan.youtubeTracks && fromYoutube.isNotEmpty()) LaunchedEffect(vm) {
            rows = optionalRows { vm.homeReleases.songs(fromYoutube) }
        }
        rows
    }
    val ya = yaTracks.filterNot(vm::excludeFreshTrack)
    val yt = ytTracks.filterNot(vm::excludeFreshTrack)
    fun choose(avoid: Set<String>) = HomeFreshTracksSelector.selectFreshTrio(ya, yt, avoidTrackIds = avoid)
    var selected by remember(ya, yt) { mutableStateOf(choose(emptySet())) }
    val shuffle: (() -> Unit)? = if (ya.size + yt.size > 3) {
        { selected = choose(selected.mapTo(hashSetOf()) { it.id }) }
    } else null
    return HomeReleaseFeed(albums, selected, shuffle)
}

internal data class HomeFeedPlan(
    val yandexReleases: Boolean, val youtubeReleases: Boolean,
    val yandexTracks: Boolean, val youtubeTracks: Boolean,
)

internal fun homeFeedPlan(
    layout: HomeLayout, collections: Boolean, pinned: String?, yandex: Boolean, youtube: Boolean,
): HomeFeedPlan {
    val fresh = !collections && layout.isVisible(HomeSection.FRESH_TRACKS) && pinned == null
    val releases = collections || layout.isVisible(HomeSection.NEW_RELEASES)
    return HomeFeedPlan(yandex && releases, youtube && (releases || fresh), yandex && fresh, youtube && fresh)
}
