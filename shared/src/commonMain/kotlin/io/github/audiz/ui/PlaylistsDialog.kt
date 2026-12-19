package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.audiz.models.CustomMediaSource
import io.github.audiz.models.FolderListing
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.playlist.PlaylistDownloadProgress
import io.github.audiz.ui.playlists.*
import org.trnx.music.handheld.HandheldDialogInput
import org.trnx.music.handheld.handheldFocusGroup

data class PlaylistsDialogUiState(
    val activeBrowsedFolderSource: CustomMediaSource?,
    val activeBrowsedFolderPath: String?,
    val customMediaSources: List<CustomMediaSource>,
    val localPlaylists: List<LocalPlaylist>,
    val localMediaStatusMessage: String?,
    val isMobileUi: Boolean,
    val isAuthorized: Boolean,
    val isUserPlaylistsLoading: Boolean,
    val userPlaylists: List<PlaylistInfo>,
    val activePlaylistDownloadProgress: PlaylistDownloadProgress?,
    val playerTrackId: String?,
    val playerIsPlaying: Boolean,
    val playerIsPaused: Boolean,
)

data class PlaylistsDialogActions(
    val onResetBrowsedFolder: () -> Unit,
    val onUpdateBrowsedFolder: (CustomMediaSource?, String?) -> Unit,
    val onBrowseFolder: suspend (path: String, rootPath: String) -> FolderListing,
    val onPlayFolder: (folderPath: String, folderName: String, source: CustomMediaSource, isRecursive: Boolean) -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onPlaySingleLocalTrack: (track: FullTrackInfo, folderTracks: List<FullTrackInfo>, folderName: String, folderPath: String, source: CustomMediaSource) -> Unit,
    val onAddToUpNext: (FullTrackInfo) -> Unit,
    val onAddCustomSource: (path: String, customName: String?) -> CustomMediaSource?,
    val onRemoveCustomSource: (String) -> Unit,
    val onOpenCustomSource: (CustomMediaSource) -> Unit,
    val onCountAvailableTracks: suspend (List<String>) -> Int,
    val onExportLocalPlaylist: (String) -> Unit,
    val onOpenLocalPlaylist: (LocalPlaylist) -> Unit,
    val onCreateLocalPlaylist: (title: String, description: String) -> Unit,
    val onRenameLocalPlaylist: (playlistId: String, newTitle: String) -> Unit,
    val onApplyLocalPlaylistRemoval: (playlistId: String, deletePlaylist: Boolean, deleteDownloadedTracks: Boolean) -> Unit,
    val onOpenYandexPlaylist: (PlaylistInfo) -> Unit,
    val onDownloadYandexPlaylist: (PlaylistInfo) -> Unit,
    val onCancelPlaylistDownload: () -> Unit,
    val onRenameYandexPlaylist: (PlaylistInfo, String, (Boolean) -> Unit) -> Unit,
)

@Composable
fun PlaylistsDialog(
    state: PlaylistsDialogUiState,
    actions: PlaylistsDialogActions,
    onDismiss: () -> Unit,
    onOpenSync: (() -> Unit)? = null,
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    favoriteTab: @Composable (Int) -> Unit,
) {
    val tabs = listOf("💾 Локальные", "☁️ Яндекс", "❤️ Исполнители", "❤️ Альбомы")

    var showCreateDialog by remember { mutableStateOf(false) }
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var browsingFolderSource by remember(state.activeBrowsedFolderSource) {
        mutableStateOf(state.activeBrowsedFolderSource)
    }

    var playlistToRename by remember { mutableStateOf<LocalPlaylist?>(null) }
    var playlistToDelete by remember { mutableStateOf<LocalPlaylist?>(null) }
    var yandexPlaylistToRename by remember { mutableStateOf<PlaylistInfo?>(null) }

    val backToLibrary = {
        browsingFolderSource = null
        actions.onUpdateBrowsedFolder(null, null)
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        HandheldDialogInput(onBack = if (browsingFolderSource != null) backToLibrary else onDismiss)
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            elevation = CardDefaults.cardElevation(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 12.dp)
                .fillMaxHeight(0.92f)
                .handheldFocusGroup(active = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .appWallpaper()
                    .padding(14.dp)
            ) {
                if (browsingFolderSource != null) {
                    val src = browsingFolderSource!!
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    actions.onResetBrowsedFolder()
                                    onDismiss()
                                },
                                modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Filled.Home, contentDescription = "Домой")
                            }
                            IconButton(
                                onClick = backToLibrary,
                                modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад к медиатеке")
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = src.name,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "📁 Проводник по папкам и трекам",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp).pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.Close, contentDescription = "Закрыть")
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.LibraryMusic,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Медиатека",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Локальные коллекции и Яндекс Музыка",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (onOpenSync != null) {
                                IconButton(onClick = onOpenSync, modifier = Modifier.size(32.dp)) {
                                    Icon(
                                        imageVector = Icons.Filled.Wifi,
                                        contentDescription = "Синхронизация YamSync",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp).pointerHoverIcon(PointerIcon.Hand)) {
                                Icon(Icons.Filled.Close, contentDescription = "Закрыть")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    TabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.clip(RoundedCornerShape(12.dp))
                    ) {
                        tabs.forEachIndexed { index, title ->
                            Tab(
                                selected = selectedTab == index,
                                onClick = { onTabSelected(index) },
                                text = {
                                    Text(
                                        text = title,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 12.sp,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (browsingFolderSource != null) {
                        LocalFolderBrowserView(
                            source = browsingFolderSource!!,
                            initialPath = state.activeBrowsedFolderPath,
                            playerTrackId = state.playerTrackId,
                            playerIsPlaying = state.playerIsPlaying,
                            playerIsPaused = state.playerIsPaused,
                            onBrowseStateChanged = { src, path -> actions.onUpdateBrowsedFolder(src, path) },
                            onBrowseFolder = actions.onBrowseFolder,
                            onPlayFolder = actions.onPlayFolder,
                            onTogglePlayPause = actions.onTogglePlayPause,
                            onPlaySingleLocalTrack = actions.onPlaySingleLocalTrack,
                            onAddToUpNext = actions.onAddToUpNext,
                            onBack = backToLibrary,
                            onDismiss = onDismiss
                        )
                    } else {
                        when (selectedTab) {
                            0 -> LocalPlaylistsTab(
                                customMediaSources = state.customMediaSources,
                                localPlaylists = state.localPlaylists,
                                isMobileUi = state.isMobileUi,
                                onRemoveCustomSource = actions.onRemoveCustomSource,
                                onCountAvailableTracks = actions.onCountAvailableTracks,
                                onExportLocalPlaylist = actions.onExportLocalPlaylist,
                                onAddSourceClick = { showAddSourceDialog = true },
                                onOpenSource = {
                                    actions.onOpenCustomSource(it)
                                    onDismiss()
                                },
                                onBrowseFolder = { browsingFolderSource = it },
                                onCreateClick = { showCreateDialog = true },
                                onRenameClick = { playlistToRename = it },
                                onDeleteClick = { playlistToDelete = it },
                                onOpenPlaylist = {
                                    actions.onOpenLocalPlaylist(it)
                                    onDismiss()
                                },
                                onOpenSync = onOpenSync,
                                onDismiss = onDismiss
                            )
                            1 -> YandexUserPlaylistsTab(
                                isAuthorized = state.isAuthorized,
                                isLoading = state.isUserPlaylistsLoading,
                                playlists = state.userPlaylists,
                                downloadProgress = state.activePlaylistDownloadProgress,
                                onDownloadPlaylist = actions.onDownloadYandexPlaylist,
                                onCancelDownload = actions.onCancelPlaylistDownload,
                                onOpenPlaylist = {
                                    actions.onOpenYandexPlaylist(it)
                                    onDismiss()
                                },
                                onRenameClick = { yandexPlaylistToRename = it }
                            )
                            2, 3 -> favoriteTab(selectedTab)
                        }
                    }
                }
            }
        }
    }

    if (showAddSourceDialog) {
        AddSourceDialog(
            statusMessage = state.localMediaStatusMessage,
            onAddSource = actions.onAddCustomSource,
            onDismiss = { showAddSourceDialog = false }
        )
    }

    if (showCreateDialog) {
        CreatePlaylistDialog(
            onDismiss = { showCreateDialog = false },
            onCreate = { title, desc ->
                actions.onCreateLocalPlaylist(title, desc)
                showCreateDialog = false
            }
        )
    }

    playlistToRename?.let { pl ->
        RenameLocalPlaylistDialog(
            playlist = pl,
            onDismiss = { playlistToRename = null },
            onConfirm = { newTitle ->
                actions.onRenameLocalPlaylist(pl.id, newTitle)
                playlistToRename = null
            }
        )
    }

    playlistToDelete?.let { target ->
        DeletePlaylistConfirmDialog(
            playlist = target,
            onDismiss = { playlistToDelete = null },
            onConfirm = { deletePlaylist, deleteAllTracks ->
                actions.onApplyLocalPlaylistRemoval(target.id, deletePlaylist, deleteAllTracks)
                playlistToDelete = null
            }
        )
    }

    yandexPlaylistToRename?.let { pl ->
        RenameYandexPlaylistDialog(
            playlist = pl,
            onDismiss = { yandexPlaylistToRename = null },
            onConfirm = { newTitle ->
                actions.onRenameYandexPlaylist(pl, newTitle) { success ->
                    if (success) {
                        yandexPlaylistToRename = null
                    }
                }
            }
        )
    }
}
