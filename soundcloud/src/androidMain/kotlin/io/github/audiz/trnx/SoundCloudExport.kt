package io.github.audiz.trnx

import io.github.audiz.util.AudioMetadataTagger
import io.github.audiz.util.AudioTags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToLong

/** Clear, complete SoundCloud VOD only. No account headers on the CDN. */
internal class SoundCloudExport(
    private val createReader: ((HttpUrl) -> CloudReader)? = null,
) {
    // A stalled connection is usually a property of the network, not of one
    // fragment. Remember CloudReader's range fallback until this export ends.
    private val smallRanges = AtomicBoolean()
    private fun reader(url: HttpUrl) = createReader?.invoke(url) ?: CloudReader(url, 0, -1, smallRanges)

    internal data class Plan(
        val extension: String, val init: HttpUrl?, val media: List<HttpUrl>, val durationMs: Long,
    )

    suspend fun plan(url: HttpUrl, choice: CloudChoice, durationMs: Long): Plan {
        check(!choice.widevine && fullMedia(url) && durationMs > 0) { unavailable }
        if (!choice.hls) {
            check(choice.format.codec == "MP3") { unavailable }
            return Plan("mp3", null, listOf(url), durationMs)
        }
        val manifest = smallFile(url).decodeToString()
        return parseManifest(url, manifest, choice.format.codec, durationMs)
    }

    private suspend fun smallFile(url: HttpUrl): ByteArray {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return readPart(url)
            } catch (e: java.io.IOException) {
                currentCoroutineContext().ensureActive()
                val code = e.message?.substringAfter("SoundCloud · HTTP ", "")?.toIntOrNull()
                if (++attempt >= 3 || (code != null && code in 400..499 && code != 408)) {
                    error("Не удалось получить фрагмент SoundCloud" + (code?.let { " · HTTP $it" } ?: ""))
                }
                delay(attempt * 250L)
            }
        }
    }

    private suspend fun readPart(url: HttpUrl): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        reader(url).use { input ->
            input.open()
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer, 0, buffer.size)
                if (count < 0) break
                check(output.size() + count <= 2 * 1024 * 1024) { "Слишком большой заголовок SoundCloud" }
                output.write(buffer, 0, count)
            }
        }
        return output.toByteArray()
    }

    suspend fun write(plan: Plan, tags: AudioTags, output: FileOutputStream) {
        val index = if (plan.init != null) {
            val header = smallFile(plan.init)
            setDuration(header, plan.durationMs)
            output.write(AudioMetadataTagger.embedM4a(header, tags.title, tags.artist, tags.album,
                tags.year, tags.cover, beforeMedia = true))
            SoundCloudFragmentIndex(output, plan.media.size)
        } else {
            output.write(AudioMetadataTagger.id3Header(tags))
            null
        }
        if (index != null || plan.media.size > 1) {
            // At most three complete segments in flight. A retry happens entirely
            // in memory. Only the next verified segment reaches the file.
            for (window in plan.media.asSequence().chunked(3)) coroutineScope {
                val parts = window.map { url -> async(Dispatchers.IO) { smallFile(url) } }
                for (task in parts) {
                    val bytes = task.await()
                    currentCoroutineContext().ensureActive()
                    if (index != null) {
                        index.append(bytes)
                    } else {
                        val skip = mp3HeaderSize(bytes)
                        check(skip < bytes.size) { unavailable }
                        output.write(bytes, skip, bytes.size - skip)
                    }
                }
            }
            index?.finish(plan.durationMs)
        } else {
            // Progressive MP3 can be hours long. Never collect it in memory.
            val buffer = ByteArray(128 * 1024)
            reader(plan.media.single()).use { input ->
                input.open()
                var size = 0
                while (size < 10) {
                    val n = input.read(buffer, size, buffer.size - size)
                    check(n > 0) { unavailable }
                    size += n
                }
                var skip = mp3HeaderSize(buffer)
                while (skip > size) {
                    currentCoroutineContext().ensureActive()
                    skip -= size
                    size = input.read(buffer, 0, buffer.size)
                    check(size > 0) { unavailable }
                }
                output.write(buffer, skip, size - skip)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer, 0, buffer.size)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                }
            }
        }
    }

    private fun mp3HeaderSize(buffer: ByteArray): Int {
        check(buffer.size >= 10) { unavailable }
        if (buffer.decodeToString(0, 3) != "ID3") {
            check(buffer[0].toInt() == -1 && (buffer[1].toInt() and 0xe6) == 0xe2) { unavailable }
            return 0
        }
        var length = 0
        for (i in 6..9) length = (length shl 7) or (buffer[i].toInt() and 127)
        val total = 10 + length + if ((buffer[5].toInt() and 16) != 0) 10 else 0
        check(total <= 2 * 1024 * 1024) { unavailable }
        return total
    }

    companion object {
        private const val unavailable = "Нужна полная незащищённая запись SoundCloud в AAC или MP3"
        private val mapTag = Regex("""#EXT-X-MAP:URI="([^"]+)"""")

        fun fullMedia(url: HttpUrl): Boolean =
            SoundCloudProtocol.mediaUrl(url.toString()) != null &&
                url.pathSegments.none { it == "preview" || "encrypted" in it } &&
                "/playlist/0/30/" !in url.encodedPath

        fun parseManifest(base: HttpUrl, text: String, codec: String, expectedMs: Long): Plan {
            fun resolve(value: String): HttpUrl =
                checkNotNull(base.resolve(value)?.takeIf(::fullMedia)) { "Недопустимый адрес сегмента SoundCloud" }
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
            check(lines.firstOrNull() == "#EXTM3U" && lines.last() == "#EXT-X-ENDLIST") { unavailable }
            val segments = mutableListOf<HttpUrl>()
            var init: HttpUrl? = null
            var duration = 0.0
            var pending = false
            for (line in lines) {
                when {
                    line.startsWith("#EXT-X-MAP:") -> {
                        check(init == null && !pending && segments.isEmpty()) { unavailable }
                        init = resolve(checkNotNull(mapTag.matchEntire(line)) { unavailable }.groupValues[1])
                    }
                    line.startsWith("#EXTINF:") -> {
                        val seconds = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                        check(!pending && seconds != null && seconds.isFinite() && seconds > 0) { unavailable }
                        duration += seconds
                        pending = true
                    }
                    line.startsWith("#EXT-X-KEY") || line.startsWith("#EXT-X-SESSION-KEY") ||
                        line.startsWith("#EXT-X-BYTERANGE") || line.startsWith("#EXT-X-DISCONTINUITY") ||
                        line.startsWith("#EXT-X-STREAM-INF") || line.startsWith("#EXT-X-GAP") -> error(unavailable)
                    !line.startsWith('#') -> {
                        check(pending) { unavailable }
                        segments.add(resolve(line))
                        pending = false
                    }
                }
            }
            val length = (duration * 1000).roundToLong()
            check(!pending && segments.isNotEmpty() && expectedMs > 0 && abs(length - expectedMs) <= 1500) {
                "Длительность записи SoundCloud не совпала с каталогом"
            }
            check((codec == "AAC" && init != null) || (codec == "MP3" && init == null)) { unavailable }
            return Plan(if (init == null) "mp3" else "m4a", init, segments, length)
        }

        // fMP4 init segments often report zero in mvhd. Use the complete VOD duration.
        internal fun setDuration(header: ByteArray, durationMs: Long) {
            val data = ByteBuffer.wrap(header)
            fun box(start: Int, end: Int, type: String): IntRange {
                var pos = start
                while (pos + 8 <= end) {
                    val size = data.getInt(pos)
                    check(size in 8..(end - pos)) { unavailable }
                    if (header.decodeToString(pos + 4, pos + 8) == type) return pos + 8 until pos + size
                    pos += size
                }
                error(unavailable)
            }
            val moov = box(0, header.size, "moov")
            val ascii = header.toString(Charsets.ISO_8859_1)
            check(listOf("enca", "pssh", "sinf", "tenc").none { it in ascii } && "mp4a" in ascii) { unavailable }
            val mvhd = box(moov.first, moov.last + 1, "mvhd")
            val version = data.get(mvhd.first).toInt()
            check(version in 0..1 && mvhd.count() >= if (version == 0) 20 else 32) { unavailable }
            val scale = mvhd.first + if (version == 0) 12 else 20
            val ticks = data.getInt(scale).toLong() * durationMs / 1000
            check(ticks > 0) { unavailable }
            val pos = scale + 4
            if (version == 0 && data.getInt(pos) == 0) {
                check(ticks <= 0xffffffffL) { unavailable }
                data.putInt(pos, ticks.toInt())
            } else if (version == 1 && data.getLong(pos) == 0L) {
                data.putLong(pos, ticks)
            }
        }
    }
}
