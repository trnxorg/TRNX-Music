package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class YoutubeAudioTest {
    // A small in-memory test sink. Production writes each block to disk.
    private suspend fun downloadYoutubeAudio(
        direct: suspend () -> List<AudioStream>,
        alternative: suspend () -> List<AudioStream>,
        sizeOf: suspend (String) -> Long?,
        fetchRange: suspend (AudioStream, Long, Long) -> ByteArray,
    ) = YoutubeDownload("abcdEFG1234", direct, alternative, sizeOf, fetchRange).save { source ->
        val bytes = ByteArray(source.length.toInt())
        var pos = 0
        while (pos < bytes.size) {
            val chunk = source.read(pos.toLong())
            chunk.copyInto(bytes, pos)
            pos += chunk.size
        }
        io.github.audiz.models.DownloadedTrackAudio(bytes, source.extension, source.bitrate)
    }

    private val aac = AudioStream("a", "audio/mp4", 128000, 65536)
    private val opus = AudioStream("b", "audio/webm; codecs=opus", 155000, 65536)
    private val data = ByteArray(65536).apply { byteArrayOf(26, 69, -33, -93).copyInto(this) }

    @Test
    fun songColumnsKeepPlaysOutOfTheAlbumAndDuration() {
        fun parse(subtitle: String, extra: String, fixed: String) = YtmCatalog.trackOf(
            kotlinx.serialization.json.Json.parseToJsonElement("""
            {
              "playlistItemData":{"videoId":"abcdEFG1234"},
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Harder"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[$subtitle]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$extra"}]}}}
              ],
              "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"simpleText":"$fixed"}}}]
            }
            """) as kotlinx.serialization.json.JsonObject,
        )!!
        val combined = parse("""
            {"text":"Daft Punk","navigationEndpoint":{"browseEndpoint":{"browseId":"UC11"}}},
            {"text":" • "},{"text":"Discovery","navigationEndpoint":{"browseEndpoint":{"browseId":"MPREb_42"}}},
            {"text":" • "},{"text":"3:47"}
        """, "403 млн прослушиваний", "")
        val separate = parse("""{"text":"Daft Punk"}""", "Discovery", "3:47")
        for (track in listOf(combined, separate)) {
            assertEquals("Daft Punk", track.artistName)
            assertEquals("Discovery", track.albumTitle)
            assertEquals(227L, track.durationSec)
        }
        val mix = parse("""{"text":"Artist • 1:04:36"}""", "5 млн просмотров", "")
        assertNull(mix.albumTitle)
        assertEquals(3876L, mix.durationSec)
    }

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
    fun retriesSameVideoOnTruncationAndSkipsDuplicateUrls() = runBlocking {
        val fetched = mutableListOf<String>()
        val broken = opus.copy(url = "short", bitrate = 180000)
        val audio = downloadYoutubeAudio({ listOf(broken) }, { listOf(opus, broken) }, { null }) { stream, _, _ ->
            fetched.add(stream.url)
            if (stream == broken) data.copyOf(100) else data
        }
        assertEquals(listOf("short", "b"), fetched)
        assertEquals(155, audio.bitrate)
    }

    @Test
    fun longMixKeepsBestFormatAndUsesLongOffsets() = runBlocking {
        val length = 3_000_000_000L
        val mix = opus.copy(contentLength = length)
        val calls = mutableListOf<Long>()
        val download = YoutubeDownload("abcdEFG1234", { listOf(aac) }, { listOf(mix) }, { null }) { stream, start, end ->
            assertEquals(mix, stream)
            calls.add(start)
            assertEquals(length - 1, end)
            ByteArray(150)
        }
        download.save {
            assertEquals(length, it.length)
            assertEquals(150, it.read(length - 150).size)
        }
        assertEquals(listOf(length - 150), calls)
        var attempts = 0
        assertFailsWith<IllegalStateException> {
            download.save<Unit> { attempts++; error("ENOSPC") }
        }
        assertEquals(1, attempts)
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
    @Test
    fun lateRangeMustReferToTheSameFile() {
        assertNull(lateProbeOffset(null))
        assertNull(lateProbeOffset(800000))
        val offset = lateProbeOffset(3000000)!!
        val range = "bytes $offset-${offset + 1023}/3000000"
        assertTrue(validLateProbe(206, range, offset, 3000000, 64))
        assertFalse(validLateProbe(200, range, offset, 3000000, 64))
        assertFalse(validLateProbe(206, range, offset, 3000001, 64))
        assertFalse(validLateProbe(206, range, offset, 3000000, -1))
        assertFalse(validLateProbe(403, null, offset, 3000000, 10))
    }

    @Test
    fun expiredUrlRefreshesOnceAndStartsNewContainerAtZero() = runBlocking {
        var calls = 0
        val reads = mutableListOf<Pair<String, Long>>()
        val expired = opus.copy(contentLength = 2000000L)
        val audio = downloadYoutubeAudio({ if (++calls == 1) listOf(expired) else listOf(aac) },
            { emptyList() }, { null }) { stream, start, end ->
            reads.add(stream.url to start)
            if (stream == expired && start > 0) error("CDN вернул HTTP 403")
            ByteArray((end - start + 1).toInt()).apply {
                if (stream == expired) data.copyInto(this) else "ftyp".encodeToByteArray().copyInto(this, 4)
            }
        }
        assertEquals(2, calls)
        assertEquals(listOf(expired.url to 0L, expired.url to 524288L, aac.url to 0L), reads)
        assertEquals("m4a", audio.type)
    }
}
