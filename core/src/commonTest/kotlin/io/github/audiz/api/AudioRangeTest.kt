package io.github.audiz.api

import io.github.audiz.models.TrackStreamMeta
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class AudioRangeTest {
    private val raw = TrackStreamMeta("https://example.invalid", byteArrayOf(), "opus", null, 16, encrypted = false)

    @Test fun directAudioIsUnchangedAndTruncationIsNotEndOfTrack() {
        val data = byteArrayOf(1, 2, 3, 4)
        assertContentEquals(data, decodeAudioRange(raw, data, 12, 15))
        assertFailsWith<IllegalStateException> { decodeAudioRange(raw, data, 11, 15) }
        assertFailsWith<IllegalStateException> { decodeAudioRange(raw, byteArrayOf(), 15, 15) }
    }

    @Test fun contentRangeMustMatchBothEndpointsEvenWithCorrectBodyLength() {
        assertFailsWith<Exception> { validateMediaRangeResponse(206, "bytes 8-12/16", 8, 11, 4) }
    }
}
