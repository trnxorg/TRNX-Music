package io.github.audiz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PortableYandexTrackSignerTest {
    private val timestamp = "1796645934"
    private val now = timestamp.toLong()

    @Test
    fun trackUrlMatchesExistingNativeLibrary() {
        assertEquals(
            "https://api.music.yandex.ru/get-file-info?ts=1796645934&trackId=12345" +
                "&quality=nq&codecs=flac,aac,he-aac,mp3,flac-mp4,aac-mp4,he-aac-mp4" +
                "&transports=encraw&sign=5EnYdc4HN0mF2xWaifpBBdbIBKGqjzpMy+jFjQuGn9k",
            PortableYandexTrackSigner.signTrackUrl("12345", "1", timestamp, now),
        )
    }

    @Test
    fun batchUrlMatchesExistingNativeLibrary() {
        assertEquals(
            "https://api.music.yandex.ru/get-file-info/batch?ts=1796645934&trackIds=123,456" +
                "&quality=lossless&codecs=flac,aac,he-aac,mp3,flac-mp4,aac-mp4,he-aac-mp4" +
                "&transports=encraw&sign=m4mtFse2ad7BDYEup2Li9+cFJT8m/LeVvOspj0cSCbE",
            PortableYandexTrackSigner.signBatchUrl("123,456", "2", timestamp, now),
        )
    }

    @Test
    fun timestampWindowMatchesExistingNativeLibrary() {
        val validPast = (now - 600L).toString()
        val validFuture = (now + 600L).toString()
        val expiredPast = (now - 601L).toString()
        val expiredFuture = (now + 601L).toString()
        checkNotNull(PortableYandexTrackSigner.signTrackUrl("12345", "2", validPast, now))
        checkNotNull(PortableYandexTrackSigner.signTrackUrl("12345", "2", validFuture, now))
        assertNull(PortableYandexTrackSigner.signTrackUrl("12345", "2", expiredPast, now))
        assertNull(PortableYandexTrackSigner.signTrackUrl("12345", "2", expiredFuture, now))
        assertNull(PortableYandexTrackSigner.signTrackUrl("12345", "2", "invalid", now))
    }
}
