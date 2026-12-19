package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.yield
import io.github.audiz.api.MediaRangeException
import io.github.audiz.api.isCdnHttp403
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class YoutubeAudioTest {

    private suspend fun fastYoutubeStream(
        direct: suspend () -> AudioStream?,
        fallback: suspend () -> List<AudioStream>,
        verify: suspend (AudioStream) -> AudioStream? = { it },
    ) = playbackStream(YoutubePlayback.AUTO, direct, { error("no comparison") }, fallback, verify)

    @Test
    fun automaticIsDefaultAndFastNeverStartsDlp() = runBlocking {
        assertEquals(YoutubePlayback.AUTO, YoutubePlayback.fromSetting(null))
        assertEquals(YoutubePlayback.AUTO, YoutubePlayback.fromSetting("old"))
        assertEquals(YoutubePlayback.FAST, YoutubePlayback.fromSetting("FAST"))
        assertNull(playbackStream(YoutubePlayback.FAST, { null }, { error("catalogue") },
            { error("Python") }, { error("probe") }))
    }

    @Test
    fun qualityComparesSourcesAndFallsBackToVerifiedDirectStream() = runBlocking {
        val probes = mutableListOf<String>()
        suspend fun play(failed: Boolean) = playbackStream(
            YoutubePlayback.QUALITY, { error("no extra lookup") }, { listOf(aac) },
            { listOf(aac, opus, opus) }, { probes.add(it.url); if (failed) null else it },
        )
        assertEquals(opus, play(false))
        assertEquals(aac, play(true))
        assertEquals(listOf("b", "b"), probes)
    }

    @Test
    fun videoSearchAvoidsPythonForTextWithUsableResults() = runBlocking {
        val row = """{"videoRenderer":{"videoId":"abcdEFG1234","title":{"simpleText":"Live mix"},
            "ownerText":{"simpleText":"DJ"},"lengthText":{"simpleText":"3:15:01"}}}"""
        val root = kotlinx.serialization.json.Json.parseToJsonElement("""{"results":[$row,$row]}""").jsonObject
        val results = YoutubeVideoSearch.search("Live mix", { root }) { error("Python") }
        val single = results.single()
        assertEquals("abcdEFG1234", single.videoId)
        assertEquals(11701L, single.durationSec)
        assertEquals("DJ", single.artistName)
    }

    @Test
    fun videoSearchFallsBackOnceOnlyWhenNecessaryAndHonorsCancellation() = runBlocking {
        val untimed = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"videoRenderer":{"videoId":"abcdEFG1234","title":{"simpleText":"Upcoming"}}}"""
        ).jsonObject
        var calls = 0
        YoutubeVideoSearch.search("q", { untimed }) { calls++; emptyList() }
        YoutubeVideoSearch.search("q", { error("no response") }) { calls++; emptyList() }
        assertFailsWith<CancellationException> {
            YoutubeVideoSearch.search("q", { throw CancellationException() }) { calls++; emptyList() }
        }
        assertEquals(2, calls)
    }

    @AfterTest
    fun forgetTestUrls() = youtubeStreamHealth.clear()

    @Test
    fun handlesEveryFileJustPastOneMiB() {
        val boundary = 1048576L
        assertNull(lateProbeOffset(boundary))
        for (size in listOf(boundary + 1, boundary + 1024, boundary + 1700, 3_000_000_000)) {
            val offset = checkNotNull(lateProbeOffset(size))
            val end = probeEnd(offset, size)
            assertTrue(offset in boundary until size && end in offset until size)
            assertTrue(validLateProbe(206, "bytes $offset-$end/$size", offset, size, 1))
            assertFalse(validLateProbe(206, "bytes 0-1023/$size", offset, size, 1))
        }
    }

    @Test
    fun fallbackVerifiesFormatsInOrderAndOnlyOnce() = runBlocking {
        val probes = mutableListOf<String>()
        val stream = fastYoutubeStream({ null }, { listOf(aac, opus, opus) }) {
            probes.add(it.url)
            if (it == opus) throw MediaRangeException(403, 1024, 2047)
            it
        }
        assertEquals(listOf(opus.url, aac.url), probes)
        assertEquals(aac, stream)
        assertFailsWith<CancellationException> {
            fastYoutubeStream({ null }, { listOf(aac) }) { throw CancellationException() }
        }
        Unit
    }

    @Test
    fun realRangeErrorRefreshesOnceAndNeverSplicesThePreviousFormat() = runBlocking {
        assertTrue(isCdnHttp403(YoutubeReadFailure("read", MediaRangeException(403, 0, 1))))
        assertFalse(isCdnHttp403(MediaRangeException(500, 403, 410)))
        var requests = 0
        val old = aac.copy(url = "broken-url", contentLength = 1_300_000L)
        val fresh = opus.copy(url = "new-url")
        val reads = mutableListOf<Pair<String, Long>>()
        val saved = downloadYoutubeAudio({
            if (++requests == 1) listOf(old) else listOf(old, fresh)
        }, { emptyList() }, { null }) { stream, start, end ->
            reads.add(stream.url to start)
            if (stream == old && start >= 1048576L) throw MediaRangeException(403, start, end)
            data.copyOf((end - start + 1).toInt())
        }
        assertEquals(2, requests)
        assertEquals(listOf(0L, 524288L, 1048576L, 0L), reads.map { it.second })
        assertEquals("new-url", reads.last().first)
        assertContentEquals(data, saved.result)
    }

    @Test
    fun prefetchAndPlaybackShareAliasesAndDropTheFailedEntry() = runBlocking {
        val id = "vid12345678"
        val first = "yt:$id"
        val second = "ytm:$id:0"
        var calls = 0
        suspend fun get(key: String) = YtmFallback.resolveYtmDirect(key, { error("size known") }) { video ->
            assertEquals(id, video)
            yield()
            aac.copy(url = "direct-${++calls}")
        }
        try {
            val pair = listOf(first, second).map { async { get(it) } }.awaitAll()
            assertEquals(1, calls)
            assertEquals("direct-1", pair.first()?.directUrl)
            assertSame(pair.first(), pair.last())
            YtmFallback.invalidate(second)
            assertEquals("direct-2", get(first)?.directUrl)
            youtubeStreamHealth.reject(id, "direct-2", "profile")
            assertEquals("direct-3", get(second)?.directUrl)
            youtubeStreamHealth.reject(id, "direct-2", "profile")
            assertEquals("direct-3", get(first)?.directUrl)
            assertEquals(3, calls)
        } finally {
            YtmFallback.invalidate(first)
        }
    }

    @Test
    fun failedProfileOnlyMovesBackTemporarilyForOneVideo() {
        var time = 0L
        val state = YoutubeStreamHealth { time }
        state.reject("video", "url", "ua1")
        state.reject("video", "url2", "ua2")
        assertTrue(state.rejected("url"))
        assertTrue(state.delayed("video", "ua1"))
        assertFalse(state.delayed("other", "ua1"))
        assertFalse(state.rejected("other"))
        time += 60_001L
        assertFalse(state.rejected("url"))
        assertFalse(state.delayed("video", "ua1"))
        state.reject("video", "url", "ua1")
        state.clear()
        assertFalse(state.rejected("url"))
    }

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
