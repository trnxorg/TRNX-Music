package org.trnx.music.handheld

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The host supplies live player components. This module owns only their layout. */
@Composable
fun HandheldPlayer(
    split: Boolean,
    onSettings: (() -> Unit)?,
    onChooseVersion: (() -> Unit)?,
    playlist: @Composable (buttonSize: Dp) -> Unit,
    contextLabel: @Composable (showGeneric: Boolean) -> Unit,
    cover: @Composable (Modifier) -> Unit,
    trackInfo: @Composable (modifier: Modifier, titleSize: TextUnit, artistSize: TextUnit, titleLines: Int) -> Unit,
    favorite: (@Composable (Modifier) -> Unit)?,
    timeline: @Composable (touchTargetHeight: Dp) -> Unit,
    shuffle: @Composable (buttonSize: Dp, iconSize: Dp) -> Unit,
    transport: @Composable (skipSize: Dp, playSize: Dp, spacing: Dp) -> Unit,
    volume: @Composable (buttonSize: Dp, iconSize: Dp) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val short = maxHeight < 440.dp
        val layout = playerLayout(maxWidth, maxHeight, split)
        val narrow = maxWidth < 240.dp
        val button = if (short) 44.dp else 54.dp
        val inset = if (maxWidth >= 540.dp) 24.dp else 12.dp
        val gap = if (short) 4.dp else 12.dp
        val flankCover = split && layout == PlayerLayout.Stacked
        val topInset = if (short && (flankCover || layout == PlayerLayout.Wide)) 12.dp else gap
        // Leave breathing room below the controls without overlapping the timeline.
        val bottomGap = gap + (maxHeight - 280.dp).coerceIn(0.dp, 10.dp)
        val sizes = ControlSizes((maxWidth - inset * 2).coerceAtLeast(0.dp), short)
        val versions: @Composable () -> Unit = {
            if (onChooseVersion != null) {
                IconButton(onClick = onChooseVersion, modifier = Modifier.size(button).pointerHoverIcon(PointerIcon.Hand)) {
                    Icon(Icons.AutoMirrored.Filled.ManageSearch, contentDescription = "Другие версии")
                }
            }
        }
        val settings: @Composable () -> Unit = {
            IconButton(onClick = { onSettings?.invoke() }, enabled = onSettings != null,
                modifier = Modifier.size(button).pointerHoverIcon(PointerIcon.Hand)) {
                Icon(Icons.Filled.Settings, contentDescription = "Настройки", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(start = inset, end = inset, top = topInset, bottom = bottomGap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (!flankCover && layout != PlayerLayout.Wide) {
                Row(Modifier.fillMaxWidth().height(button), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(button)) { playlist(button) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { contextLabel(true) }
                    versions()
                    settings()
                }
            }
            when (layout) {
                PlayerLayout.Wide -> {
                    // The controls and heart use the space above and below the text.
                    // Neither the cover nor the title has to share a row with them.
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(.47f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            contextLabel(false)
                            SquareCover(Modifier.weight(1f).fillMaxWidth(), cover)
                        }
                        Column(Modifier.weight(.53f).fillMaxHeight()) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                playlist(button)
                                versions()
                                settings()
                            }
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                val title = when {
                                    split && short -> 18.sp
                                    split -> 22.sp
                                    short -> 20.sp
                                    else -> 32.sp
                                }
                                val artist = if (short) 14.sp else if (split) 15.sp else 20.sp
                                trackInfo(Modifier.fillMaxWidth(), title, artist, 2)
                            }
                            favorite?.invoke(Modifier.align(Alignment.End))
                        }
                    }
                }
                PlayerLayout.Beside -> {
                    Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        SquareCover(Modifier.weight(1f).fillMaxHeight(), cover)
                        Row(Modifier.weight(1f).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                            trackInfo(Modifier.weight(1f), if (short) 20.sp else 32.sp, if (short) 14.sp else 20.sp, 1)
                            if (favorite != null) {
                                Spacer(Modifier.width(8.dp))
                                favorite(Modifier.align(Alignment.Bottom))
                            }
                        }
                    }
                }
                PlayerLayout.Stacked -> {
                    if (flankCover) {
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            Column(Modifier.width(button)) {
                                playlist(button)
                                versions()
                            }
                            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                                contextLabel(false)
                                SquareCover(Modifier.weight(1f).fillMaxWidth(), cover)
                            }
                            settings()
                        }
                    } else SquareCover(Modifier.weight(1f).fillMaxWidth(), cover)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        trackInfo(Modifier.weight(1f), if (split && narrow) 20.sp else 22.sp, 15.sp, 1)
                        if (favorite != null) {
                            Spacer(Modifier.width(8.dp))
                            favorite(Modifier)
                        }
                    }
                }
            }
            timeline(if (short) 30.dp else 44.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    shuffle(sizes.side, sizes.icon)
                }
                Spacer(Modifier.width(sizes.sideGap))
                transport(sizes.skip, sizes.play, sizes.gap)
                Spacer(Modifier.width(sizes.sideGap))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    volume(sizes.side, sizes.icon)
                }
            }
        }
    }
}

@Composable
private fun SquareCover(modifier: Modifier, cover: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        cover(Modifier.size(minOf(maxWidth, maxHeight)))
    }
}
