package io.github.audiz.network

import io.ktor.client.*
import io.ktor.client.plugins.*

expect fun createPlatformHttpClient(
    proxy: ProxySettings?,
    configure: HttpClientConfig<*>.() -> Unit = {},
): HttpClient

/** The catalogues are process-wide. Swap the route once, including clients used for media ranges. */
object CatalogNetwork {
    private class Clients(val proxy: ProxySettings?) {
        val model = lazy { http(25_000, 6_000, redirects = false) }
        val youtube = lazy { http(12_000, 6_000) }
        val deezer = lazy { http(15_000, 8_000) }
        val media = lazy { http(20_000, 8_000, redirects = false) }

        private fun http(timeout: Long, connect: Long, redirects: Boolean = true): HttpClient {
            val config: HttpClientConfig<*>.() -> Unit = {
                followRedirects = redirects
                expectSuccess = false
                install(HttpTimeout) {
                    requestTimeoutMillis = timeout
                    connectTimeoutMillis = connect
                    socketTimeoutMillis = timeout
                }
            }
            return if (proxy == null) HttpClient { config() } else createPlatformHttpClient(proxy, config)
        }

        fun close() {
            listOf(youtube, deezer, media, model).forEach { if (it.isInitialized()) it.value.close() }
        }
    }

    @kotlin.concurrent.Volatile
    private var active = Clients(null)
    val proxy get() = active.proxy

    // A settings change can race the first use of a lazy client on another thread.
    private inline fun resolve(select: (Clients) -> HttpClient): HttpClient {
        while (true) {
            val snapshot = active
            val client = select(snapshot)
            if (snapshot === active) return client
            snapshot.close()
        }
    }

    val model get() = resolve { it.model.value }
    val youtube get() = resolve { it.youtube.value }
    // Same redirect-enabled external transport. Account headers are set only on individual API requests.
    internal val images get() = resolve { it.youtube.value }
    val deezer get() = resolve { it.deezer.value }
    internal fun media(default: HttpClient) = resolve { if (it.proxy == null) default else it.media.value }

    fun updateProxy(settings: ProxySettings) {
        val next = settings.normalized().takeIf { it.appliesToExternal() }
        val previous = active
        if (previous.proxy == next) return
        active = Clients(next)
        previous.close()
    }
}
