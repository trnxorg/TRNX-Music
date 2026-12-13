package io.github.audiz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaPlaybackServiceActionTest {
    @Test
    fun stopForDeletionNeverRequestsProcessExit() {
        assertFalse(mediaServiceRequestsProcessExit(MediaPlaybackService.ACTION_STOP))
        assertFalse(mediaServiceRequestsProcessExit(MediaPlaybackService.ACTION_PAUSE))
        assertFalse(mediaServiceRequestsProcessExit(null))
    }

    @Test
    fun onlyExplicitCloseRequestsProcessExit() {
        assertTrue(mediaServiceRequestsProcessExit(MediaPlaybackService.ACTION_CLOSE_APP))
    }

    @Test
    fun youtubeAndYandexReplacementHaveIndependentPreparationBudgets() {
        assertEquals(40_000L, playbackPrepareTimeoutMs("ytm:video-id", isTorrent = false))
        // Numeric Yandex IDs may resolve external replacements through LocalStreamProxy.
        assertEquals(45_000L, playbackPrepareTimeoutMs("12345", isTorrent = false))
    }

    @Test
    fun torrentBudgetTakesPriorityOverCatalog() {
        assertEquals(150_000L, playbackPrepareTimeoutMs("ytm:video-id", isTorrent = true))
    }
}
