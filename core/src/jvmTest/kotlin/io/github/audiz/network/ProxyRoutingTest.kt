package io.github.audiz.network

import com.sun.net.httpserver.HttpServer
import io.github.audiz.api.ApiSessionContext
import io.github.audiz.api.MediaStreamClient
import io.github.audiz.api.MusicRepository
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.*

class ProxyRoutingTest {
    private fun server(label: String, requests: ConcurrentLinkedQueue<String>) =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.use {
                    requests.add("$label ${it.requestURI.path}")
                    val ranged = it.requestHeaders.getFirst("Range") != null
                    val bytes = (if (ranged) "abcd" else label).toByteArray()
                    if (ranged) it.responseHeaders.add("Content-Range", "bytes 0-3/4")
                    it.sendResponseHeaders(if (ranged) 206 else 200, bytes.size.toLong())
                    it.responseBody.write(bytes)
                }
            }
            start()
        }

    @Test
    fun catalogMediaAndYandexChangeRoutesWithoutRestart() = runBlocking {
        val requests = ConcurrentLinkedQueue<String>()
        val origin = server("origin", requests)
        val proxy = server("proxy", requests)
        val base = "http://127.0.0.1:${origin.address.port}"
        val settings = ProxySettings(enabled = true, host = "127.0.0.1", port = proxy.address.port)
        val context = ApiSessionContext()
        val repo = MusicRepository(context)
        val stream = MediaStreamClient(context)
        val sound = RoutedOkHttp { followRedirects(false) }
        fun readSoundCloud() = sound.client().newCall(Request.Builder().url("$base/sc").build())
            .execute().use { it.body?.string() }
        try {
            assertEquals("origin", readSoundCloud())
            repo.updateProxy(settings)
            assertEquals("proxy", CatalogNetwork.youtube.get("$base/yt").bodyAsText())
            assertEquals("proxy", CatalogNetwork.deezer.get("$base/dz").bodyAsText())
            assertEquals("proxy", readSoundCloud())
            assertEquals("origin", context.client.get("$base/ya").bodyAsText())
            stream.fetchEncryptedRange("$base/ya-range", 0, 3)
            stream.fetchEncryptedRange("$base/yt-range", 0, 3, external = true)
            repo.updateProxy(settings.copy(scope = ProxyScope.ALL))
            assertEquals("proxy", context.client.get("$base/ya").bodyAsText())
            repo.updateProxy(ProxySettings())
            assertEquals("origin", readSoundCloud())
            assertEquals("origin", CatalogNetwork.youtube.get("$base/yt").bodyAsText())
            assertEquals(listOf("origin /sc", "proxy /yt", "proxy /dz", "proxy /sc", "origin /ya",
                "origin /ya-range", "proxy /yt-range", "proxy /ya", "origin /sc", "origin /yt"), requests.toList())
        } finally {
            repo.updateProxy(ProxySettings())
            context.client.close()
            proxy.stop(0)
            origin.stop(0)
        }
    }
}
