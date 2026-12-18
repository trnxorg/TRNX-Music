package org.trnx.music.handheld

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HandheldSizingTest {
    @Test
    fun landscapeAndSquarePanelsUseAvailableWidth() {
        assertTrue(canSplitHorizontally(512.dp, 384.dp)) // 1024 × 768 at 320 dpi
        assertTrue(canSplitHorizontally(464.dp, 328.dp)) // same screen with side navigation
        assertFalse(canSplitHorizontally(464.dp, 464.dp))
        assertTrue(canSplitHorizontally(640.dp, 640.dp))
        assertFalse(canSplitHorizontally(480.dp, 480.dp))
        assertFalse(canSplitHorizontally(384.dp, 512.dp))
    }

    @Test
    fun openingLibraryKeepsSpaceForTheTitleOnSmallScreens() {
        assertEquals(PlayerLayout.Beside, playerLayout(456.dp, 384.dp, split = false))
        assertEquals(PlayerLayout.Stacked, playerLayout(256.dp, 384.dp, split = true))
        assertEquals(PlayerLayout.Beside, playerLayout(574.dp, 473.dp, split = false))
        assertEquals(PlayerLayout.Stacked, playerLayout(315.dp, 473.dp, split = true))
    }

    @Test
    fun fourByThreeUsesFullWidthForTheTitleWhenBrowsing() {
        for ((width, height) in listOf(232 to 328, 260 to 371, 256 to 310, 284 to 354)) {
            assertEquals(PlayerLayout.Stacked, playerLayout(width.dp, height.dp, split = true))
            assertEquals(PlayerLayout.Beside, playerLayout((2 * width - 57).dp, height.dp, split = false))
        }
    }

    @Test
    fun widescreenHasRoomForArtworkAndTwoLinesOfText() {
        for ((width, height) in listOf(296 to 304, 342 to 355, 403 to 424, 456 to 484)) {
            assertEquals(PlayerLayout.Wide, playerLayout(width.dp, height.dp, split = true))
            assertEquals(PlayerLayout.Wide, playerLayout((2 * width - 57).dp, height.dp, split = false))
        }
    }

    @Test
    fun compactSearchUsesPanelHeight() {
        assertTrue(useCompactSearch(304.dp))
        assertTrue(useCompactSearch(384.dp))
        assertTrue(useCompactSearch(424.dp))
        assertFalse(useCompactSearch(440.dp))
        assertFalse(useCompactSearch(484.dp))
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
