package io.github.audiz.trnx

import io.github.audiz.util.AudioTags
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

class SoundCloudExportTest {
    private val url = "https://a.sndcdn.com/files/playlist.m3u8".toHttpUrl()
    private val tags = AudioTags("Fixture", "Artist", "Album", "2026", null)
    private val manifest = """
        #EXTM3U
        #EXT-X-MAP:URI="init.mp4"
        #EXTINF:4.012,
        001.m4s
        #EXTINF:3.988,
        https://b.sndcdn.com/files/002.m4s
        #EXT-X-ENDLIST
    """.trimIndent()

    private fun parse(text: String) = SoundCloudExport.parseManifest(url, text, "AAC", 8000)

    @Test fun resolvesOnlyValidatedMediaAndKeepsOrder() {
        val plan = parse(manifest)
        assertEquals("https://a.sndcdn.com/files/init.mp4", plan.init.toString())
        assertEquals(listOf("a.sndcdn.com", "b.sndcdn.com"), plan.media.map { it.host })
        assertEquals(8000L, plan.durationMs)
        assertEquals("m4a", plan.extension)
    }

    @Test fun rejectsShortEncryptedAndUntrustedPlaylists() {
        listOf(
            manifest.replace("4.012", "0.5"),
            manifest.substringBefore("#EXT-X-ENDLIST"),
            manifest.replace("001.m4s", "http://a.sndcdn.com/audio"),
            manifest.replace("001.m4s", "https://a.sndcdn.com.example.com/audio"),
            manifest.replace("001.m4s", "../preview/audio"),
            manifest.replace("001.m4s", "#EXT-X-KEY:METHOD=AES-128\n001.m4s"),
            manifest.replace("001.m4s", "#EXT-X-GAP\n001.m4s"),
            manifest.replace("001.m4s", "#EXT-X-BYTERANGE:123@4\n001.m4s"),
            manifest.replace("001.m4s", "#EXT-X-DISCONTINUITY\n001.m4s"),
        ).forEach { assertFailsWith<IllegalStateException> { parse(it) } }
    }

    private fun fromFiles(bytes: (String) -> ByteArray) = SoundCloudExport { address ->
        CloudReader(address, 0, -1, AtomicBoolean()) { request ->
            Response.Builder().request(request).code(200).protocol(Protocol.HTTP_1_1).message("OK")
                .body(bytes(address.pathSegments.last()).toResponseBody()).build()
        }
    }

    private suspend fun save(writer: SoundCloudExport, plan: SoundCloudExport.Plan): ByteArray {
        val temp = File.createTempFile("cloud", ".${plan.extension}")
        return try {
            temp.outputStream().use { writer.write(plan, tags, it) }
            temp.readBytes()
        } finally {
            temp.delete()
        }
    }

    private fun fragment(version: Int, ticks: Int): ByteArray {
        val size = if (version == 0) 44 else 52
        return ByteBuffer.allocate(size + 20)
            .putInt(size).put("sidx".toByteArray()).putInt(version shl 24).putInt(1).putInt(44100)
            .put(ByteArray(size - 36)).putInt(1).putInt(20).putInt(ticks).putInt(Int.MIN_VALUE)
            .putInt(8).put("moof".toByteArray()).putInt(12).put("mdat".toByteArray()).putInt(123).array()
    }

    @Test fun indexesAllFragmentsAndDoesNotChangeSamples() {
        val temp = File.createTempFile("cloud", ".m4a")
        try {
            temp.outputStream().use { stream ->
                stream.write(byteArrayOf(11, 12))
                val index = SoundCloudFragmentIndex(stream, 2)
                index.append(fragment(0, 44100))
                index.append(fragment(1, 88200))
                index.finish(3000)
                assertEquals(2L + 56 + 64 + 72, stream.channel.position())
            }
            val saved = ByteBuffer.wrap(temp.readBytes()).apply { position(2) }.slice()
            assertEquals(56, saved.getInt(0))
            assertEquals(0x73696478, saved.getInt(4))
            assertEquals(44100, saved.getInt(16))
            assertEquals(2, saved.getShort(30).toInt())
            assertEquals(64, saved.getInt(32))
            assertEquals(44100, saved.getInt(36))
            assertEquals(72, saved.getInt(44))
            assertEquals(88200, saved.getInt(48))
            assertEquals(0x66726565, saved.getInt(60))
            assertEquals(123, saved.getInt(56 + 64 - 4))
            assertEquals(123, saved.getInt(56 + 64 + 72 - 4))
        } finally {
            temp.delete()
        }
    }

    @Test fun incompleteOrTruncatedAacIsNotPublished() {
        val temp = File.createTempFile("cloud", ".m4a")
        try {
            temp.outputStream().use { stream ->
                val index = SoundCloudFragmentIndex(stream, 2)
                index.append(fragment(1, 44100))
                assertFailsWith<IllegalStateException> { index.finish(1000) }
                assertFailsWith<IllegalStateException> { index.append(fragment(1, 44100).copyOf(60)) }
                index.append(fragment(1, 44100))
                assertFailsWith<IllegalStateException> { index.finish(8000) }
            }
        } finally {
            temp.delete()
        }
    }

    @Test fun mp3IsTaggedOnceWithoutChangingFrames() = runBlocking {
        val part = ByteArray(150000) { (it % 219).toByte() }
        part[0] = 0xff.toByte()
        part[1] = 0xfb.toByte()
        val writer = fromFiles { part }
        val text = manifest.lines().filterNot { "EXT-X-MAP" in it }.joinToString("\n")
        val plan = SoundCloudExport.parseManifest(url, text, "MP3", 8000)
        val saved = save(writer, plan)
        assertEquals("ID3", saved.decodeToString(0, 3))
        assertContentEquals(part + part, saved.copyOfRange(saved.size - 2 * part.size, saved.size))
    }

    @Test fun retryDoesNotDuplicateOrReorderPartialSegments() = runBlocking {
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val writer = fromFiles { name ->
            if (name == "001.m4s" && attempts.incrementAndGet() == 1) throw java.net.SocketTimeoutException()
            ByteArray(128) { if (name == "001.m4s") 1 else 2 }.apply {
                this[0] = 0xff.toByte()
                this[1] = 0xfb.toByte()
            }
        }
        val text = manifest.lines().filterNot { "EXT-X-MAP" in it }.joinToString("\n")
        val plan = SoundCloudExport.parseManifest(url, text, "MP3", 8000)
        val saved = save(writer, plan)
        assertEquals(2, attempts.get())
        assertEquals(1, saved[saved.lastIndex - 128].toInt())
        assertEquals(2, saved.last().toInt())
        assertEquals(io.github.audiz.util.AudioMetadataTagger.id3Header(tags).size + 256, saved.size)
    }

    @Test fun refusesHtmlInsteadOfAudio() = runBlocking {
        val writer = fromFiles { "<html>error</html>".encodeToByteArray() }
        assertFailsWith<IllegalStateException> {
            save(writer, SoundCloudExport.Plan("mp3", null, listOf(url), 8000))
        }
        Unit
    }

    @Test fun setsOnlyAnEmptyMovieDuration() {
        val header = java.nio.ByteBuffer.allocate(48)
            .putInt(48).put("moov".toByteArray())
            .putInt(28).put("mvhd".toByteArray()).put(ByteArray(12)).putInt(44100).putInt(0)
            .putInt(12).put("trakmp4a".toByteArray()).array()
        SoundCloudExport.setDuration(header, 8000)
        assertEquals(352800, java.nio.ByteBuffer.wrap(header).getInt(32))
        SoundCloudExport.setDuration(header, 1000)
        assertEquals(352800, java.nio.ByteBuffer.wrap(header).getInt(32))
        "enca".toByteArray().copyInto(header, 44)
        assertFailsWith<IllegalStateException> { SoundCloudExport.setDuration(header, 8000) }
    }
}
