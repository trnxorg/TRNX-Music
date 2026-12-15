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
    contextLabel: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
    trackInfo: @Composable (modifier: Modifier, titleSize: TextUnit, artistSize: TextUnit) -> Unit,
    favorite: (@Composable (Modifier) -> Unit)?,
    timeline: @Composable (touchTargetHeight: Dp) -> Unit,
    shuffle: @Composable (buttonSize: Dp, iconSize: Dp) -> Unit,
    transport: @Composable (skipSize: Dp, playSize: Dp, spacing: Dp) -> Unit,
    volume: @Composable (buttonSize: Dp, iconSize: Dp) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val short = maxHeight < 440.dp
        val beside = showCoverBesideTitle(maxWidth, maxHeight, split)
        val inset = if (maxWidth >= 540.dp) 24.dp else 12.dp
        val gap = if (short) 4.dp else 12.dp
        // Leave breathing room below the controls without overlapping the timeline.
        val bottomGap = gap + (maxHeight - 280.dp).coerceIn(0.dp, 10.dp)
        val sizes = ControlSizes((maxWidth - inset * 2).coerceAtLeast(0.dp), short)
        val info: @Composable (Modifier) -> Unit = { bounds ->
            val pinFavorite = beside && !split
            Row(
                modifier = if (pinFavorite) bounds.fillMaxHeight() else bounds,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                trackInfo(
                    Modifier.weight(1f),
                    if (!beside) 22.sp else if (short) 20.sp else 32.sp,
                    if (!beside) 15.sp else if (short) 14.sp else 20.sp,
                )
                if (favorite != null) {
                    Spacer(Modifier.width(8.dp))
                    favorite(if (pinFavorite) Modifier.align(Alignment.Bottom) else Modifier)
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(start = inset, end = inset, top = gap, bottom = bottomGap),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            PlayerHeader(if (short) 44.dp else 54.dp, playlist, contextLabel, onChooseVersion, onSettings)
            if (beside) {
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    SquareCover(Modifier.weight(1f).fillMaxHeight(), cover)
                    info(Modifier.weight(1f))
                }
            } else {
                SquareCover(Modifier.weight(1f).fillMaxWidth(), cover)
                info(Modifier.fillMaxWidth())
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

@Composable
private fun PlayerHeader(
    size: Dp,
    playlist: @Composable (Dp) -> Unit,
    contextLabel: @Composable () -> Unit,
    onChooseVersion: (() -> Unit)?,
    onSettings: (() -> Unit)?,
) {
    val button = Modifier.size(size).pointerHoverIcon(PointerIcon.Hand)
    Row(Modifier.fillMaxWidth().height(size), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(size)) { playlist(size) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { contextLabel() }
        if (onChooseVersion != null) {
            IconButton(onClick = onChooseVersion, modifier = button) {
                Icon(Icons.AutoMirrored.Filled.ManageSearch, contentDescription = "Другие версии")
            }
        }
        IconButton(onClick = { onSettings?.invoke() }, enabled = onSettings != null, modifier = button) {
            Icon(
                Icons.Filled.Settings,
                contentDescription = "Настройки",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
