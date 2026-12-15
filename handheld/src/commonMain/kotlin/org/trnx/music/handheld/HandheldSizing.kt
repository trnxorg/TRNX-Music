package org.trnx.music.handheld

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun canSplitHorizontally(width: Dp, height: Dp): Boolean =
    width >= 640.dp || (width >= 480.dp && width > height)

internal fun showCoverBesideTitle(width: Dp, height: Dp, split: Boolean): Boolean =
    (!split && width >= 540.dp) || (height < 440.dp && width >= 300.dp)

internal class ControlSizes(width: Dp, short: Boolean) {
    private val large = !short && width >= 420.dp
    val skip = minOf(if (large) 76.dp else 56.dp, width / 6)
    val play = skip + if (large) 12.dp else 8.dp
    val side = minOf(skip, 64.dp)
    val icon = minOf(side, 24.dp)
    val sideGap = minOf(12.dp, width / 24)
    val gap = ((width - side * 2 - skip * 2 - play - sideGap * 2) / 2).coerceIn(0.dp, 100.dp)
}
