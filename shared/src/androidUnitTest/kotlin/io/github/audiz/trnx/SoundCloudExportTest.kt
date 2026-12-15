package io.github.audiz.trnx

import io.github.audiz.util.AudioTags
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream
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

    @Test fun mp3IsTaggedOnceWithoutChangingFrames() = runBlocking {
        val part = ByteArray(150000) { (it % 219).toByte() }
        part[0] = 0xff.toByte()
        part[1] = 0xfb.toByte()
        val writer = fromFiles { part }
        val text = manifest.lines().filterNot { "EXT-X-MAP" in it }.joinToString("\n")
        val plan = SoundCloudExport.parseManifest(url, text, "MP3", 8000)
        val output = ByteArrayOutputStream()
        writer.write(plan, tags, output)
        val saved = output.toByteArray()
        assertEquals("ID3", saved.decodeToString(0, 3))
        assertContentEquals(part + part, saved.copyOfRange(saved.size - 2 * part.size, saved.size))
    }

    @Test fun refusesHtmlInsteadOfAudio() = runBlocking {
        val writer = fromFiles { "<html>error</html>".encodeToByteArray() }
        assertFailsWith<IllegalStateException> {
            writer.write(SoundCloudExport.Plan("mp3", null, listOf(url), 8000), tags, ByteArrayOutputStream())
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
