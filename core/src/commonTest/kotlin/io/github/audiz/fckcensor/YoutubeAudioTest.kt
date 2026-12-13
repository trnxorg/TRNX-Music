package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class YoutubeAudioTest {
    private val aac = AudioStream("a", "audio/mp4", 128000, 65536)
    private val opus = AudioStream("b", "audio/webm; codecs=opus", 155000, 65536)
    private val data = ByteArray(65536).apply { byteArrayOf(26, 69, -33, -93).copyInto(this) }

    @Test
    fun keepsExactSelectionAndSkipsOtherPlatforms() {
        assertEquals("abcdEFG1234", youtubeAudioId("ytm:abcdEFG1234", null))
        assertEquals("video123456", youtubeAudioId("ytm:abcdEFG1234", "video123456"))
        assertEquals("video123456", youtubeAudioId("1234", "video123456"))
        for (override in listOf("ym:123", "dz:42", "orig", "dzorig", "ia:abc")) {
            assertNull(youtubeAudioId("ytm:abcdEFG1234", override))
        }
        assertNull(youtubeAudioId("dz:342", null))
    }

    @Test
    fun fastPlaybackDoesNotStartPythonUnlessNeeded() = runBlocking {
        var calls = 0
        assertEquals(aac, fastYoutubeStream({ aac }, { calls++; listOf(opus) }))
        assertEquals(0, calls)
        assertEquals(opus, fastYoutubeStream({ error("offline") }, { calls++; listOf(aac, opus) }))
        assertEquals(1, calls)
        assertNull(fastYoutubeStream({ null }, { emptyList() }))
    }

    @Test
    fun comparesBothSourcesButDownloadsOnlyBestFile() = runBlocking {
        val high = aac.copy(url = "c", bitrate = 256000)
        val fetched = mutableListOf<String>()
        val audio = downloadYoutubeAudio({ listOf(aac, high) }, { listOf(opus) }, { null }) { stream, _, _ ->
            fetched.add(stream.url)
            ByteArray(65536).apply { "ftyp".encodeToByteArray().copyInto(this, 4) }
        }
        assertEquals(listOf("c"), fetched)
        assertEquals("m4a", audio.type)
        assertEquals(256, audio.bitrate)
        val equal = downloadYoutubeAudio({ listOf(aac) }, { listOf(opus.copy(bitrate = aac.bitrate)) }, { null }) { stream, _, _ ->
            fetched.add(stream.url)
            data
        }
        assertEquals("webm", equal.type)
        assertEquals(listOf("c", "b"), fetched)
    }

    @Test
    fun joinsVerifiedRangesIncludingFinalShortBlock() = runBlocking {
        val content = ByteArray(1_048_579) { (it % 239).toByte() }
        data.copyInto(content)
        val large = opus.copy(contentLength = content.size.toLong())
        val starts = mutableListOf<Long>()
        val downloaded = downloadYoutubeAudio({ listOf(large) }, { emptyList() }, { null }) { _, start, end ->
            starts.add(start)
            content.copyOfRange(start.toInt(), end.toInt() + 1)
        }
        assertEquals(listOf(0L, 524288L, 1048576L), starts)
        assertContentEquals(content, downloaded.result)
    }

    @Test
    fun retriesSameVideoOnTruncationAndSkipsOversizedAndDuplicateUrls() = runBlocking {
        val fetched = mutableListOf<String>()
        val large = opus.copy(url = "too-big", bitrate = 256000, contentLength = YOUTUBE_MAX_BYTES + 1)
        val broken = opus.copy(url = "short", bitrate = 180000)
        val audio = downloadYoutubeAudio({ listOf(broken, large) }, { listOf(opus, broken) }, { null }) { stream, _, _ ->
            fetched.add(stream.url)
            if (stream == broken) data.copyOf(100) else data
        }
        assertEquals(listOf("short", "b"), fetched)
        assertEquals(155, audio.bitrate)
    }

    @Test
    fun oneFailedSourceDoesNotAbortTheOther() = runBlocking {
        val audio = downloadYoutubeAudio({ error("no direct stream") }, { listOf(opus) }, { null }) { _, _, _ -> data }
        assertEquals("webm", audio.type)
        assertFailsWith<CancellationException> {
            fastYoutubeStream({ throw CancellationException() }, { error("must not retry") })
        }
        Unit
    }
}
