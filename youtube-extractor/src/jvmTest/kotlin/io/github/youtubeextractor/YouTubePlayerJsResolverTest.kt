package io.github.youtubeextractor

import com.sun.net.httpserver.HttpServer
import io.github.youtubeextractor.api.YouTubeExtractorConfig
import io.github.youtubeextractor.innertube.YouTubeClientProfile
import io.github.youtubeextractor.innertube.YouTubePlayerJsResolver
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YouTubePlayerJsResolverTest {

    @Test
    fun extractsNestedYtcfgJsonAndBuildsPlayerUrls() {
        val html = """
            <html><script>
            ytcfg.set({"INNERTUBE_API_KEY":"abc123","PLAYER_JS_URL":"/s/player/9a8b7c6d/tv-player-ias.vflset/tv-player-ias.js","NESTED":{"text":"brace } inside \"string\""}});
            </script></html>
        """.trimIndent()

        val extracted = YouTubePlayerJsResolver.extractYtcfgJson(html)!!
        val obj = Json.parseToJsonElement(extracted).jsonObject
        val rawPath = YouTubePlayerJsResolver.extractRawPlayerPath(obj)
        assertEquals("/s/player/9a8b7c6d/tv-player-ias.vflset/tv-player-ias.js", rawPath)

        assertEquals(
            "https://www.youtube.com/s/player/9a8b7c6d/tv-player-ias.vflset/tv-player-ias.js",
            YouTubePlayerJsResolver.constructPlayerUrl(rawPath!!, forceStsSuffix = null),
        )
        assertEquals(
            "https://www.youtube.com/s/player/9a8b7c6d/player_ias_tcl.vflset/en_US/base.js",
            YouTubePlayerJsResolver.constructPlayerUrl(rawPath, forceStsSuffix = "001"),
        )
        assertEquals(20456, YouTubePlayerJsResolver.extractStsFromPlayerCode("foo={signatureTimestamp:20456,bar:1};"))
        assertEquals(75013312, YouTubePlayerJsResolver.extractStsFromPlayerCode("sts: 75013312"))
    }

    @Test
    fun cachesYtcfgWithinTtlDeduplicatesConcurrentFetchesAndProtectsVerifiedVisitorData() = runBlocking {
        val fetchCount = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/tv") { exchange ->
            val n = fetchCount.incrementAndGet()
            Thread.sleep(60)
            val body = """
                <html><script>
                ytcfg.set({"VISITOR_DATA":"tv-visitor-$n","INNERTUBE_API_KEY":"k1","STS":20500});
                </script></html>
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
            exchange.close()
        }
        server.start()

        val client = HttpClient(OkHttp)
        try {
            var now = 1_000L
            val resolver = YouTubePlayerJsResolver(
                getHttpClient = { client },
                visitorDataProvider = { "music-api-visitor" },
                nowMs = { now },
            )
            val noConfigProfile = YouTubeClientProfile(
                id = "visionos",
                clientName = "VISIONOS",
                clientVersion = "1.02",
                clientNumber = "101",
                userAgent = "TestVisionOS",
                requireJsPlayer = false,
            )
            val tvProfile = YouTubeClientProfile(
                id = "tv_samsung",
                clientName = "TVHTML5",
                clientVersion = "5.20260707",
                clientNumber = "7",
                userAgent = "TestTV",
                configUrl = "http://127.0.0.1:${server.address.port}/tv",
                requireJsPlayer = false,
                discardFetchedConfig = true,
            )

            // Холодный старт visionos берёт visitorData из visitorDataProvider без лишних HTML-запросов.
            val coldVisionOs = resolver.resolveForClient(noConfigProfile)
            assertEquals("music-api-visitor", coldVisionOs.visitorData)
            assertEquals(0, fetchCount.get())

            // Три параллельных вызова resolveForClient(tv_samsung) должны сделать ровно один GET /tv.
            val concurrent = (1..3).map { async { resolver.resolveForClient(tvProfile) } }.awaitAll()
            assertEquals(1, fetchCount.get())
            assertTrue(concurrent.all { it.visitorData == "tv-visitor-1" })

            // Повторный вызов в пределах TTL использует кэш.
            now += 60_000L
            assertEquals("tv-visitor-1", resolver.resolveForClient(tvProfile).visitorData)
            assertEquals(1, fetchCount.get())

            // Подтверждённый visitorData не перетирается фоновым ytcfg после истечения TTL.
            resolver.rememberVerifiedVisitorData("verified-good-visitor")
            now += 11 * 60_000L
            val afterTtlTv = resolver.resolveForClient(tvProfile)
            assertEquals(2, fetchCount.get())
            assertEquals("tv-visitor-2", afterTtlTv.visitorData)
            assertEquals("verified-good-visitor", resolver.resolveForClient(noConfigProfile).visitorData)

            // Сброс сессии (при смене прокси) очищает кэш ytcfg и visitorData.
            resolver.resetSessionState()
            val afterReset = resolver.resolveForClient(tvProfile)
            assertEquals(3, fetchCount.get())
            assertEquals("tv-visitor-3", afterReset.visitorData)
        } finally {
            client.close()
            server.stop(0)
        }
    }

    @Test
    fun defaultClientOrderKeepsVisionOsFirstAndExcludesDeadProfiles() {
        val order = YouTubeExtractorConfig.DEFAULT_CLIENT_ORDER
        assertEquals("visionos", order.first())
        assertFalse("ios" in order)
        assertFalse("web_safari" in order)
        assertTrue("web_music" in order)
        assertTrue(order.indexOf("web_music") < order.indexOf("tv_downgraded"))
        assertTrue("tv_samsung" in order)
        assertTrue("tv_downgraded" in order)
    }
}
