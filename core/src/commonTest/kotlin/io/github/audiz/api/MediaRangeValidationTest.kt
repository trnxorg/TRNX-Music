package io.github.audiz.api

import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class MediaRangeValidationTest {
    @Test
    fun coverProxyRoutingUsesTheActualHost() {
        assertTrue(isExternalCover("https://i.ytimg.com/vi/test/cover.jpg"))
        assertTrue(isExternalCover("https://i1.sndcdn.com/art.jpg"))
        assertTrue(isExternalCover("https://e-cdns-images.dzcdn.net/a.jpg"))
        assertFalse(isExternalCover("https://avatars.yandex.net/ytimg.com"))
        assertFalse(isExternalCover("https://ytimg.com.example.org/cover"))
    }

    @Test
    fun deezerRangeValidationRejectsShiftedIgnoredAndShortChunks() {
        validateMediaRangeResponse(206, "bytes 1024-2047/9000", 1024, 2047, 1024)
        assertFailsWith<Exception> {
            validateMediaRangeResponse(206, "bytes 0-1023/9000", 1024, 2047, 1024)
        }
        assertFailsWith<Exception> {
            validateMediaRangeResponse(200, null, 1024, 2047, 1024)
        }
        assertFailsWith<Exception> {
            validateMediaRangeResponse(206, "bytes 1024-1535/9000", 1024, 2047, 512)
        }
        assertFailsWith<Exception> {
            validateMediaRangeResponse(206, null, 1024, 2047, 1024)
        }
    }

    @Test
    fun youtubeIgnoredRangeHttp200IsSlicedWithoutShiftingAudio() = runBlocking {
        val fullBody = ByteArray(9_000) { (it % 251).toByte() }
        val middle = readRangeFromFullBody(ByteReadChannel(fullBody), 1_024L, 2_047L)
        assertEquals(1_024, middle.size)
        assertTrue(middle.contentEquals(fullBody.copyOfRange(1_024, 2_048)))

        val beginning = readRangeFromFullBody(ByteReadChannel(fullBody), 0L, 255L)
        assertTrue(beginning.contentEquals(fullBody.copyOfRange(0, 256)))
        assertFailsWith<Exception> {
            readRangeFromFullBody(ByteReadChannel(fullBody.copyOf(2_000)), 1_024L, 2_047L)
        }
        Unit
    }

    @Test fun contentRangeMustMatchBothEndpointsEvenWithCorrectBodyLength() {
        assertFailsWith<Exception> { validateMediaRangeResponse(206, "bytes 8-12/16", 8, 11, 4) }
    }
}
