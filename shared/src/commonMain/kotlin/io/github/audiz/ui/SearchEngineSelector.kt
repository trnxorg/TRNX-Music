package io.github.audiz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.audiz.search.SearchSource

private const val BIT_TORRENT_PATH =
    "M12.0002.0014C5.3735.0004.001 5.3718 0 11.9984a11.9986 11.9986 0 0 0 1.7006 6.1593.132.132 0 0 0 .1128.0384c.0288 0 .048-.0696.048-.1104a.739.739 0 0 0-.0336-.1296 22.14 22.14 0 0 1-.4224-2.2941 9.8389 9.8389 0 0 1 .4272-3.866c1.1014-3.3956 3.3332-5.6993 6.664-6.9376a10.302 10.302 0 0 1 3.398-.5951.7823.7823 0 0 1 .8567.763c0 .4488-.3431.7368-.8495.7656a12.853 12.853 0 0 0-1.6078.1656 8.6918 8.6918 0 0 0-4.8642 2.6397C3.3468 10.8169 2.55 13.4566 3.03 16.4539a8.6846 8.6846 0 0 0 2.4454 4.785 8.9414 8.9414 0 0 0 6.3688 2.7597h.156a11.9507 11.9507 0 0 0 5.613-1.3918h-5.5938a8.3988 8.3988 0 0 1-1.4086-.1296c-4.1387-.7467-6.915-4.673-6.2393-8.8238.5627-3.5271 3.4722-6.2073 7.0336-6.4793a7.6407 7.6407 0 0 1 2.1597.1368.7487.7487 0 0 1 .6168.876.7847.7847 0 0 1-.96.6023 6.0836 6.0836 0 0 0-.8014-.1152 6.328 6.328 0 0 0-2.899.504c-2.5052 1.0803-4.0095 3.6719-3.705 6.3832.3566 3.1366 3.0056 5.5091 6.1624 5.5194h6.9904c.6791 0 .84.0144 1.1375-.24.382-.3525.742-.7284 1.0775-1.1255h-9.3302a4.3483 4.3483 0 0 1-2.0733-.516c-2.4037-1.1787-3.3968-4.0828-2.218-6.4865s4.0828-3.3968 6.4866-2.218c.1195.0586.2365.122.3508.1903a.7511.7511 0 0 1 .3168 1.044.7655.7655 0 0 1-1.0655.2711c-1.5988-.9125-3.6346-.356-4.547 1.2428a3.3332 3.3332 0 0 0-.3964 2.1792c.2433 1.6186 1.6388 2.8127 3.2756 2.8029 3.3596.0336 6.7193 0 10.0789 0a.4224.4224 0 0 0 .2807-.144c3.3584-5.7126 1.45-13.0661-4.2626-16.4245a11.9986 11.9986 0 0 0-6.0802-1.655z"

private val BitTorrentIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "BitTorrent",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = PathParser().parsePathString(BIT_TORRENT_PATH).toNodes(),
        fill = SolidColor(Color.White),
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
                .padding(start = 9.dp, end = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourceIcon(source)
            if (showLabel) {
                Text(source.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SearchSource.entries.forEach { item ->
                if (item == SearchSource.SOUNDCLOUD && io.github.audiz.soundcloud.SoundCloud.client == null) return@forEach
                if (item == SearchSource.YOUTUBE_VIDEO && io.github.audiz.fckcensor.YoutubeEngines.installed == null) return@forEach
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
            DropdownMenuItem(
                text = { Text("Поиск торрентов") },
                leadingIcon = { RoundIcon(Color(0xFF1677A8), BitTorrentIcon) },
                onClick = {
                    expanded = false
                    onTorrentClick()
                },
            )
        }
    }
}

@Composable
private fun SourceIcon(source: SearchSource) {
    when (source) {
        SearchSource.YANDEX -> RoundIcon(Color(0xFFFC3F1D), null)
        SearchSource.DEEZER -> RoundIcon(Color(0xFFA238FF), Icons.Default.BarChart)
        SearchSource.SOUNDCLOUD -> RoundIcon(Color(0xFFFF5500), Icons.Default.Cloud)
        SearchSource.YOUTUBE_VIDEO -> RoundIcon(Color(0xFFFF0000), Icons.Default.PlayArrow)
        SearchSource.YOUTUBE_MUSIC -> RoundIcon(Color(0xFFCE1742), Icons.Default.MusicNote)
    }
}

@Composable
private fun RoundIcon(background: Color, icon: ImageVector?) {
    Box(Modifier.size(24.dp).background(background, CircleShape), contentAlignment = Alignment.Center) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(17.dp), tint = Color.White)
        } else {
            Text("Я", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 16.sp)
        }
    }
}
