package org.trnx.music.handheld

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HandheldSizingTest {
    @Test
    fun landscapeAndSquarePanelsUseAvailableWidth() {
        assertTrue(canSplitHorizontally(512.dp, 384.dp)) // 1024 × 768 at 320 dpi
        assertTrue(canSplitHorizontally(640.dp, 640.dp))
        assertFalse(canSplitHorizontally(480.dp, 480.dp))
        assertFalse(canSplitHorizontally(384.dp, 512.dp))
    }

    @Test
    fun openingLibraryKeepsSpaceForTheTitleOnSmallScreens() {
        assertTrue(showCoverBesideTitle(456.dp, 384.dp, split = false))
        assertFalse(showCoverBesideTitle(256.dp, 384.dp, split = true))
        assertTrue(showCoverBesideTitle(574.dp, 473.dp, split = false))
        assertFalse(showCoverBesideTitle(315.dp, 473.dp, split = true))
    }

    @Test
    fun transportAndSideButtonsFitThePlayer() {
        for (width in listOf(180, 216, 232, 276, 420, 512, 800)) {
            for (short in listOf(true, false)) {
                val sizes = ControlSizes(width.dp, short)
                with(sizes) {
                    assertTrue(gap >= 0.dp)
                    assertTrue(skip * 2 + play + side * 2 + gap * 2 + sideGap * 2 <= width.dp + 0.01.dp)
                }
            }
        }
    }
}
