package io.github.audiz.player

import io.github.audiz.DispatcherIO
import io.github.audiz.TrackPlaySource
import io.github.audiz.yandexPlaylistId
import io.github.audiz.download.DownloadManager
import io.github.audiz.localFileExists
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LastPlaybackSession
import io.github.audiz.models.LastPlaybackType
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.playlist.PlaylistManager
import io.github.audiz.resolveLocalPath
import io.github.audiz.tracklist.TrackListCoordinator
import io.github.audiz.tracklist.TrackListNavigation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

internal class PlayerTrackRemovalCoordinator(
    private val playlistManager: PlaylistManager,
    private val downloadManager: DownloadManager,
    private val localTrackResolver: LocalTrackResolver,
    private val playbackManager: PlaybackManager,
    private val playbackSessionManager: PlaybackSessionManager,
    private val trackListNavigation: TrackListNavigation<TrackListCoordinator>,
    private val launchSafe: (suspend CoroutineScope.() -> Unit) -> Job,
    private val getCurrentPlayingFilePath: () -> String?,
    private val getPlayerTrackId: () -> String?,
    private val getCurrentWaveTrackId: () -> String?,
    private val getCurrentOpenUserPlaylist: () -> PlaylistInfo?,
    private val isTracksListVisible: () -> Boolean,
    private val getDisplayedCoordinator: () -> TrackListCoordinator,
    private val onRemoveTrackFromYandexPlaylist: (PlaylistInfo, FullTrackInfo) -> Job?,
    private val isLiked: (FullTrackInfo) -> Boolean,
    private val onToggleLike: (FullTrackInfo) -> Unit,
    private val onPlayNextTrack: (TrackPlaySource) -> Unit,
) {
    suspend fun prepare(track: FullTrackInfo): PlayerTrackRemoval {
        val playingFilePath = getCurrentPlayingFilePath().takeIf {
            PlaybackQueueManager.isSameTrack(track, getPlayerTrackId())
        }
        val filePath = withContext(DispatcherIO) {
            sequenceOf(playingFilePath, track.realId, track.id)
                .filterNotNull()
                .filter { isLocalTrackId(it) }
                .map { resolveLocalPath(it.removePrefix("local:")) }
                .firstOrNull(::localFileExists)
                ?: sequenceOf(track.artists.joinToString { it.name }, track.artists.firstOrNull()?.name.orEmpty())
                    .filter { it.isNotBlank() }
                    .distinct()
                    .firstNotNullOfOrNull { artist ->
                        localTrackResolver.getDownloadedTrackPath(artist, track.title, track.version, track.id)
                    }
        }
        val localTrackPaths = setOfNotNull(track.id, track.realId?.takeIf { it.isNotBlank() }, filePath)
        val recommendationTrackId = track.yandexPlaylistId()
        val displayedCoordinator = getDisplayedCoordinator()
        val displayedUserPlaylist = getCurrentOpenUserPlaylist()?.takeIf {
            isTracksListVisible() && displayedCoordinator.loadedTracks.any { item ->
                PlaybackQueueManager.isSameTrack(item, track.id) ||
                    PlaybackQueueManager.isSameTrack(item, track.realId)
            }
        }
        val yandexPlaylists = recommendationTrackId?.let(playlistManager::yandexPlaylistsContaining).orEmpty()
        return PlayerTrackRemoval(
            track = track,
            filePath = filePath,
            localTrackPaths = localTrackPaths,
            localPlaylistIds = playlistManager.localPlaylistsContaining(localTrackPaths),
            yandexPlaylists = if (recommendationTrackId != null && displayedUserPlaylist != null) {
                (yandexPlaylists + displayedUserPlaylist).distinctBy { it.uid to it.kind }
            } else yandexPlaylists,
            recommendationTrackId = recommendationTrackId,
            isHiddenFromRecommendations = playlistManager.isTrackDisliked(recommendationTrackId),
            isLiked = isLiked(track),
        )
    }

    fun apply(
        target: PlayerTrackRemoval,
        selection: TrackRemovalSelection,
    ) {
        val track = target.track
        val fileToDelete = target.filePath.takeIf { selection.deleteFile }
        if (selection.removeFromPlaylists) {
            playlistManager.removeTrackFromLocalPlaylists(target.localTrackPaths, target.localPlaylistIds)
            val activeSession: LastPlaybackSession? = playbackSessionManager.currentSession
            if (fileToDelete == null && activeSession?.type == LastPlaybackType.LOCAL_PLAYLIST &&
                activeSession.id in target.localPlaylistIds
            ) {
                trackListNavigation.active.removeTrack(track.id)
            }
            val previewSession = trackListNavigation.previewSession
            if (previewSession?.type == LastPlaybackType.LOCAL_PLAYLIST && previewSession.id in target.localPlaylistIds) {
                getDisplayedCoordinator().removeTrack(track.id)
            }
            if (target.yandexPlaylists.isNotEmpty() && target.recommendationTrackId != null) {
                val yandexTrack = track.copy(id = target.recommendationTrackId, realId = null)
                launchSafe {
                    for (playlist in target.yandexPlaylists) {
                        onRemoveTrackFromYandexPlaylist(playlist, yandexTrack)?.join()
                    }
                }
            }
        }

        val isStillCurrent = PlaybackQueueManager.isSameTrack(track, getPlayerTrackId() ?: getCurrentWaveTrackId())
        if (selection.removeLike && target.isLiked && isLiked(track)) {
            onToggleLike(track)
            if (target.recommendationTrackId != null && playbackSessionManager.currentSession?.type == LastPlaybackType.YANDEX_LIKES) {
                trackListNavigation.active.removeTrack(track.id)
            }
            if (target.recommendationTrackId != null && trackListNavigation.previewSession?.type == LastPlaybackType.YANDEX_LIKES) {
                getDisplayedCoordinator().removeTrack(track.id)
            }
        }

        val recommendationId = target.recommendationTrackId
        if (selection.changeRecommendations && recommendationId != null &&
            playlistManager.isTrackDisliked(recommendationId) == target.isHiddenFromRecommendations
        ) {
            playlistManager.toggleDislike(recommendationId, track.albums.firstOrNull()?.id) {
                if (fileToDelete == null && isStillCurrent) onPlayNextTrack(TrackPlaySource.PLAY)
            }
        }
        if (isStillCurrent && (selection.removeLike || selection.changeRecommendations)) {
            playbackManager.systemMediaControls.updateLikedState(isLiked(track))
        }

        if (fileToDelete != null) {
            downloadManager.deleteTrack(
                trackId = track.id,
                trackTitle = track.title,
                artistName = track.artists.joinToString { it.name },
                exactFilePath = fileToDelete,
                removePlaylistEntries = false
            )
        }
    }
}
