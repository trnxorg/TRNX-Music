package org.trnx.music.handheld

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// A 512 dp landscape screen with the Android navigation rail leaves 464 dp.
internal fun canSplitHorizontally(width: Dp, height: Dp): Boolean =
    width >= 640.dp || (width >= 464.dp && width > height)

internal enum class PlayerLayout { Stacked, Beside, Wide }

// Use the measured player pane, after system bars, the library and the hints.
internal fun playerLayout(width: Dp, height: Dp, split: Boolean): PlayerLayout = when {
    split && width >= 280.dp && width >= height * .86f -> PlayerLayout.Wide
    split -> PlayerLayout.Stacked
    width >= 480.dp && width >= height * 1.52f -> PlayerLayout.Wide
    width >= 540.dp || (height < 440.dp && width >= 300.dp) -> PlayerLayout.Beside
    else -> PlayerLayout.Stacked
}

internal fun useCompactSearch(panelHeight: Dp): Boolean = panelHeight < 440.dp

internal class ControlSizes(width: Dp, short: Boolean) {
    private val large = !short && width >= 420.dp
    val skip = minOf(if (large) 76.dp else 56.dp, width / 6)
    val play = skip + if (large) 12.dp else 8.dp
    val side = minOf(skip, 64.dp)
    val icon = minOf(side, 24.dp)
    val sideGap = minOf(12.dp, width / 24)
    val gap = ((width - side * 2 - skip * 2 - play - sideGap * 2) / 2).coerceIn(0.dp, 100.dp)
}
