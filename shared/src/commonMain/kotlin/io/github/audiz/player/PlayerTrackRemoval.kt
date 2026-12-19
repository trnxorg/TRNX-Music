package io.github.audiz.player

import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.PlaylistInfo

internal data class PlayerTrackRemoval(
    val track: FullTrackInfo,
    val filePath: String?,
    val localTrackPaths: Set<String>,
    val localPlaylistIds: Set<String>,
    val yandexPlaylists: List<PlaylistInfo>,
    val recommendationTrackId: String?,
    val isHiddenFromRecommendations: Boolean,
    val isLiked: Boolean = false,
    val canChangeRecommendations: Boolean = recommendationTrackId != null,
    val primaryArtistName: String? = null,
    val isArtistHiddenFromRecommendations: Boolean = false,
) {
    val playlistCount: Int get() = localPlaylistIds.size + yandexPlaylists.size

    fun defaultSelection(): TrackRemovalSelection {
        val hasPlaylists = playlistCount > 0
        val isLocalOnly = recommendationTrackId == null &&
            filePath != null &&
            !io.github.audiz.external.isExternalTrackId(track.id)
        return TrackRemovalSelection(
            removeFromPlaylists = hasPlaylists,
            deleteFile = filePath != null && (hasPlaylists || isLocalOnly),
            changeRecommendations = canChangeRecommendations && !hasPlaylists && !isLocalOnly,
            changeArtistRecommendations = false,
            removeLike = false,
        )
    }
}


internal data class TrackRemovalSelection(
    val removeFromPlaylists: Boolean = false,
    val deleteFile: Boolean = false,
    val changeRecommendations: Boolean = false,
    val changeArtistRecommendations: Boolean = false,
    val removeLike: Boolean = false,
) {
    val hasActions: Boolean
        get() = removeFromPlaylists || deleteFile || changeRecommendations || changeArtistRecommendations || removeLike
}
