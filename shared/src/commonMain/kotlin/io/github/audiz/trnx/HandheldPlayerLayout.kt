package io.github.audiz.trnx

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.audiz.player.PlayerActions
import io.github.audiz.player.PlayerUiState
import io.github.audiz.ui.AnimatedPlayerCover
import io.github.audiz.ui.BackHandler
import io.github.audiz.ui.DesktopVolumeControl
import io.github.audiz.ui.FavoriteButton
import io.github.audiz.ui.FullPlayerContextLabel
import io.github.audiz.ui.FullPlayerTimeline
import io.github.audiz.ui.FullPlayerTrackInfo
import io.github.audiz.ui.PlayerShuffleButton
import io.github.audiz.ui.PlayerTransportControls
import io.github.audiz.ui.PlayingPlaylistButton
import org.trnx.music.handheld.HandheldLayout
import org.trnx.music.handheld.HandheldPlayer
import org.trnx.music.handheld.HandheldPlayback

/** The only binding between the handheld layout and YamSync's player API. */
@Composable
internal fun HandheldPlayerLayout(
    state: PlayerUiState,
    actions: PlayerActions,
    previous: () -> Unit,
    blocked: Boolean,
    isPanelOpen: Boolean,
    onPanelOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    BackHandler(enabled = isPanelOpen && !blocked) { onPanelOpenChange(false) }
    HandheldLayout(
        isPanelOpen = isPanelOpen,
        onPanelOpenChange = onPanelOpenChange,
        modifier = modifier,
        blocked = blocked,
        playback = HandheldPlayback(
            track = state.trackId,
            position = state.currentPositionMs,
            duration = if (state.canSeek) state.durationMs else 0,
            canPlayPause = state.canPlayPause,
            canGoBack = actions.onPrev != null,
            canGoForward = actions.onNext != null,
            playing = state.isActivelyPlaying,
            liked = state.isFavorite,
            play = actions.onPlayPause,
            previous = previous,
            next = { actions.onNext?.invoke() },
            seek = actions.onSeek,
            like = actions.onToggleFavorite,
            versions = actions.onChooseVersion,
            settings = actions.onConfigClick,
            queue = actions.onOpenQueue,
        ),
        player = { playerModifier, split, preview ->
            val toggleFavorite = actions.onToggleFavorite
            HandheldPlayer(
                modifier = playerModifier,
                split = split,
                onSettings = actions.onConfigClick,
                onChooseVersion = actions.onChooseVersion,
                playlist = { size -> actions.onOpenPlayingPlaylist?.let { PlayingPlaylistButton(it, size) } },
                contextLabel = { showGeneric ->
                    if (showGeneric || state.isWave) FullPlayerContextLabel(state)
                },
                cover = { AnimatedPlayerCover(state, it) },
                trackInfo = { bounds, title, artist, lines ->
                    FullPlayerTrackInfo(state, bounds, titleSize = title, artistSize = artist,
                        titleLines = lines, singleArtistLine = split || lines > 1)
                },
                favorite = if (toggleFavorite == null) null else { bounds ->
                    FavoriteButton(state.isFavorite, bounds, size = 48.dp, onClick = toggleFavorite)
                },
                timeline = { height ->
                    val timeline = if (preview != null) state.copy(currentPositionMs = preview) else state
                    FullPlayerTimeline(timeline, actions.onSeek, barHeight = 7.dp, touchTargetHeight = height, thumbSize = 18.dp)
                },
                shuffle = { size, icon -> PlayerShuffleButton(state, actions.onToggleShuffle, size, icon) },
                transport = { skip, play, gap -> PlayerTransportControls(state, actions, skip, play, gap) },
                volume = { size, icon ->
                    DesktopVolumeControl(state.volume, actions.onVolumeChange, buttonSize = size, shuffleIconSize = icon)
                },
            )
        },
        content = content,
    )
}
