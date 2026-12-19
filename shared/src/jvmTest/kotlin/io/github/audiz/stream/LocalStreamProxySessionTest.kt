package io.github.audiz.stream

import com.sun.net.httpserver.HttpServer
import io.github.audiz.api.MusicRepository
import io.github.audiz.models.TrackStreamMeta
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LocalStreamProxySessionTest {

    @Test
    fun marksSessionUnreusableAndInvokesEvictionCallbackWhenChunkFailsPast1MiB() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val totalSize = 6 * 256 * 1024L // 1.5 MiB (6 чанков по 256 KiB)
        server.createContext("/audio") { exchange ->
            val rangeHeader = exchange.requestHeaders.getFirst("Range").orEmpty()
            val start = rangeHeader.removePrefix("bytes=").substringBefore('-').toLongOrNull() ?: 0L
            val end = rangeHeader.substringAfter('-').toLongOrNull() ?: (totalSize - 1L)
            if (start >= 1_048_576L) {
                exchange.sendResponseHeaders(403, -1)
            } else {
                val len = (end - start + 1L).toInt()
                val body = ByteArray(len) { 0x42 }
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/$totalSize")
                exchange.sendResponseHeaders(206, len.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            exchange.close()
        }
        server.start()

        try {
            val url = "http://127.0.0.1:${server.address.port}/audio"
            val meta = TrackStreamMeta(
                directUrl = url,
                aesKey = ByteArray(0),
                encrypted = false,
                codec = "aac",
                bitrate = 128,
                totalSizeBytes = totalSize,
            )
            val evictionCount = AtomicInteger(0)
            val session = LocalStreamProxy.TrackStreamSession(
                trackId = "yt:AgMqrGrUpcU",
                quality = "1",
                meta = meta,
                repository = MusicRepository(),
                onChunkFailed = { evictionCount.incrementAndGet() },
            )

            assertTrue(session.isReusable())
            assertNotNull(session.getChunk(0))
            assertTrue(session.isReusable())

            // Чанк 4 (bytes=1048576-1310719) возвращает 403 -> сессия должна сразу помечаться непригодной и выселяться.
            assertNull(session.getChunk(4))
            assertTrue(session.hasFailed)
            assertFalse(session.isReusable())
            assertTrue(evictionCount.get() >= 1, "Ожидался вызов onChunkFailed для выселения битой сессии")
            session.close()
            assertEquals(true, session.isClosed)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun changingProxyCancelsPendingMetadataAndAllowsNewSession() = runBlocking {
        val repo = MusicRepository()
        val entered = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<TrackStreamMeta>()
        val meta = TrackStreamMeta(
            directUrl = "http://127.0.0.1:1/new",
            aesKey = ByteArray(0), encrypted = false, codec = "aac", bitrate = 128,
            totalSizeBytes = 512 * 1024L,
        )
        try {
            withTimeout(5_000) {
                val first = async {
                    LocalStreamProxy.getOrCreateSessionResult("yt:old_session", "1", repo) { _, _ ->
                        entered.complete(Unit)
                        pending.await()
                    }
                }
                entered.await()
                LocalStreamProxy.invalidateAllSessions()
                assertIs<LocalStreamProxy.SessionInitResult.Failed>(first.await())
                val next = LocalStreamProxy.getOrCreateSessionResult("yt:old_session", "1", repo) { _, _ -> meta }
                assertIs<LocalStreamProxy.SessionInitResult.Ready>(next)
                assertTrue(next.session.isReusable())
            }
        } finally {
            pending.cancel()
            LocalStreamProxy.invalidateAllSessions()
        }
        Unit
    }

    @Test
    fun deduplicatesConcurrentSessionCreationForSameTrack() = runBlocking {
        val metaCalls = AtomicInteger(0)
        val repo = MusicRepository()
        try {
            LocalStreamProxy.invalidateAllSessions()
            val fetcher: suspend (String, String) -> TrackStreamMeta = { _, _ ->
                metaCalls.incrementAndGet()
                kotlinx.coroutines.delay(80)
                TrackStreamMeta(
                    directUrl = "http://127.0.0.1:1/dummy",
                    aesKey = ByteArray(0),
                    encrypted = false,
                    codec = "aac",
                    bitrate = 128,
                    totalSizeBytes = 512 * 1024L,
                )
            }
            val results = (1..3).map {
                async {
                    LocalStreamProxy.getOrCreateSessionResult(
                        trackId = "yt:dedup_test_id",
                        quality = "1",
                        repoOverride = repo,
                        metaFetcher = fetcher,
                    )
                }
            }.awaitAll()

            assertEquals(1, metaCalls.get(), "Параллельные запросы метаданных одного трека должны схлопываться в один")
            val first = assertIs<LocalStreamProxy.SessionInitResult.Ready>(results[0])
            val second = assertIs<LocalStreamProxy.SessionInitResult.Ready>(results[1])
            val third = assertIs<LocalStreamProxy.SessionInitResult.Ready>(results[2])
            assertSame(first.session, second.session)
            assertSame(first.session, third.session)
        } finally {
            LocalStreamProxy.invalidateAllSessions()
        }
    }
}
