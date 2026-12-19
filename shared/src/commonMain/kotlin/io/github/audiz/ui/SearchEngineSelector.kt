package io.github.audiz.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.audiz.search.SearchSource
import io.github.audiz.search.MusicServices
import io.github.audiz.search.forEachSearchRow
import org.jetbrains.compose.resources.painterResource
import yandexmusicdownloader.shared.generated.resources.*

// https://github.com/simple-icons/simple-icons/blob/develop/icons/spotify.svg
internal val SpotifyIcon by lazy {
    ImageVector.Builder("Spotify", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString("M12 0C5.4 0 0 5.4 0 12s5.4 12 12 12 12-5.4 12-12S18.66 0 12 0zm5.521 17.34c-.24.359-.66.48-1.021.24-2.82-1.74-6.36-2.101-10.561-1.141-.418.122-.779-.179-.899-.539-.12-.421.18-.78.54-.9 4.56-1.021 8.52-.6 11.64 1.32.42.18.479.659.301 1.02zm1.44-3.3c-.301.42-.841.6-1.262.3-3.239-1.98-8.159-2.58-11.939-1.38-.479.12-1.02-.12-1.14-.6-.12-.48.12-1.021.6-1.141C9.6 9.9 15 10.561 18.72 12.84c.361.181.54.78.241 1.2zm.12-3.36C15.24 8.4 8.82 8.16 5.16 9.301c-.6.179-1.2-.181-1.38-.721-.18-.601.18-1.2.72-1.381 4.26-1.26 11.28-1.02 15.721 1.621.539.3.719 1.02.419 1.56-.299.421-1.02.599-1.559.3z").toNodes(),
        fill = SolidColor(Color.Black),
    ).build()
}

/** Torrent search has its own screen and query. Launch it without changing the catalog. */
@Composable
internal fun SearchEngineSelector(
    source: SearchSource,
    showLabel: Boolean,
    onSourceChange: (SearchSource) -> Unit,
    onTorrentClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Box {
        Row(
            modifier = modifier
                .height(42.dp)
                .clip(shape)
                .background(colors.surfaceVariant.copy(alpha = 0.45f))
                .border(
                    if (focused || expanded) 2.dp else 1.dp,
                    if (focused || expanded) colors.primary else colors.outlineVariant,
                    shape,
                )
                .semantics { contentDescription = "Источник поиска, ${source.label}" }
                .clickable(
                    interactionSource = interaction,
                    indication = androidx.compose.foundation.LocalIndication.current,
                    role = Role.Button,
                    onClickLabel = "Выбрать источник поиска",
                ) {
                    keyboard?.hide()
                    if (!focused) focus.clearFocus()
                    expanded = true
                }
                .padding(start = if (compact) 3.dp else 9.dp, end = if (compact) 0.dp else 5.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourceIcon(source)
            if (showLabel) {
                Text(source.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MusicServices.enabled.forEachSearchRow(MusicServices.current.torrents, torrentRow = {
                DropdownMenuItem(
                    text = { Text("Торренты") },
                    leadingIcon = { Image(painterResource(Res.drawable.source_rutracker), null, Modifier.size(24.dp)) },
                    onClick = {
                        expanded = false
                        onTorrentClick()
                    },
                )
            }) { item ->
                DropdownMenuItem(
                    text = { Text(item.label, maxLines = 1) },
                    leadingIcon = { SourceIcon(item) },
                    trailingIcon = {
                        if (item == source) Icon(Icons.Default.Check, "Выбрано", tint = colors.primary)
                    },
                    onClick = {
                        expanded = false
                        onSourceChange(item)
                    },
                )
            }
        }
    }
}

@Composable
internal fun SourceIcon(source: SearchSource) {
    val logo = when (source) {
        SearchSource.YANDEX -> Res.drawable.source_yandex_music
        SearchSource.DEEZER -> Res.drawable.source_deezer
        SearchSource.SOUNDCLOUD -> Res.drawable.source_soundcloud
        SearchSource.SPOTIFY -> Res.drawable.source_spotify
        SearchSource.LOCAL -> Res.drawable.source_local
        SearchSource.YOUTUBE_VIDEO -> Res.drawable.source_youtube
        SearchSource.YOUTUBE_MUSIC -> Res.drawable.source_youtube_music
    }
    Image(painterResource(logo), null, Modifier.size(24.dp))
}
