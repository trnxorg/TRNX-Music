package io.github.audiz.stream

import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.player.streamLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamIdentityTest {
    private val meta = TrackStreamMeta("https://example.invalid", byteArrayOf(1), "flac", 850, 4096)

    @Test fun renewedLinkCannotSpliceAnotherRecordingIntoTheStream() {
        val fresh = meta.copy(directUrl = "https://example.invalid/new", aesKey = byteArrayOf(1))
        assertTrue(meta.sameAudioLayout(fresh))
        assertFalse(meta.sameAudioLayout(fresh.copy(totalSizeBytes = 8192)))
        assertFalse(meta.sameAudioLayout(fresh.copy(aesKey = byteArrayOf(2))))
        assertFalse(meta.sameAudioLayout(fresh.copy(sourceId = "video")))
        assertFalse(meta.sameAudioLayout(fresh.copy(codec = "opus")))
        assertFalse(meta.sameAudioLayout(fresh.copy(encrypted = false)))
    }

    @Test fun labelFollowsTheActualStreamAfterManualSelection() {
        assertEquals("Яндекс", streamLabel(meta))
        assertEquals("Deezer", streamLabel(meta.copy(sourceId = YtmFallback.DZ_FULL_SOURCE_ID)))
        assertEquals("YouTube Music", streamLabel(meta.copy(sourceId = YtmFallback.YTM_DIRECT_SOURCE_ID)))
        assertEquals("YouTube", streamLabel(meta.copy(sourceId = "video")))
        assertEquals("YM Liberty", streamLabel(meta.copy(sourceId = "ym-liberty:123")))
        assertEquals("FckCensor", streamLabel(meta.copy(sourceId = "fck:123")))
    }
}
