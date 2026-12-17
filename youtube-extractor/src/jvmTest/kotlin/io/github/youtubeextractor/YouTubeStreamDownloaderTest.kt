package io.github.youtubeextractor

import com.sun.net.httpserver.HttpServer
import io.github.youtubeextractor.api.AudioCodec
import io.github.youtubeextractor.api.AudioStream
import io.github.youtubeextractor.api.StreamProtocol
import io.github.youtubeextractor.stream.YouTubeStreamDownloader
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class YouTubeStreamDownloaderTest {

    @Test
    fun probeRejectsStreamsThatOnlyServeUpTo1MiBAndHonorsMinProbeOffset() = runBlocking {
        val observedRanges = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/blocked_past_1mb") { exchange ->
            val range = exchange.requestURI.rawQuery.orEmpty()
                .split('&')
                .firstOrNull { it.startsWith("range=") }
                ?.substringAfter("range=")
                .orEmpty()
            observedRanges.add("blocked:$range")
            val end = range.substringAfter('-', "").toLongOrNull() ?: 0L
            // Симулируем YouTube CDN: отдаёт 200 даже для 1048576-1048576, но 403 при end > 1048576.
            if (end > 1_048_576L) {
                exchange.sendResponseHeaders(403, -1)
            } else {
                val payload = ByteArray(1)
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            exchange.close()
        }
        server.createContext("/ok_stream") { exchange ->
            val range = exchange.requestURI.rawQuery.orEmpty()
                .split('&')
                .firstOrNull { it.startsWith("range=") }
                ?.substringAfter("range=")
                .orEmpty()
            observedRanges.add("ok:$range")
            val parts = range.split('-')
            val start = parts.getOrNull(0)?.toLongOrNull() ?: 0L
            val end = parts.getOrNull(1)?.toLongOrNull() ?: start
            val payload = ByteArray((end - start + 1L).toInt().coerceIn(1, 8192))
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
            exchange.close()
        }
        server.start()

        val client = HttpClient(OkHttp)
        try {
            val downloader = YouTubeStreamDownloader(getHttpClient = { client })
            val port = server.address.port

            val blockedStream = AudioStream(
                url = "http://127.0.0.1:$port/blocked_past_1mb?itag=140",
                userAgent = "TestAgent",
                codec = AudioCodec.AAC,
                bitrateKbps = 128,
                contentLengthBytes = 3_173_039L,
                itag = 140,
                protocol = StreamProtocol.HTTPS,
                clientName = "android_vr",
            )
            val blockedResult = downloader.probeHttpsStream(blockedStream)
            assertIs<YouTubeStreamDownloader.ProbeResult.Forbidden>(blockedResult)

            val okStream = blockedStream.copy(
                url = "http://127.0.0.1:$port/ok_stream?itag=140",
                clientName = "visionos",
            )
            val okResult = downloader.probeHttpsStream(okStream, minProbeOffset = 1_572_864L)
            assertIs<YouTubeStreamDownloader.ProbeResult.Ready>(okResult)
            assertEquals(3_173_039L, okResult.contentLengthBytes)

            val okRange = observedRanges.last { it.startsWith("ok:") }.removePrefix("ok:")
            val start = okRange.substringBefore('-').toLong()
            val end = okRange.substringAfter('-').toLong()
            assertTrue(start >= 1_572_864L, "Проба должна уважать minProbeOffset: $okRange")
            assertTrue(end > start, "Проба должна запрашивать окно > 1 байта: $okRange")
        } finally {
            client.close()
            server.stop(0)
        }
    }
}
