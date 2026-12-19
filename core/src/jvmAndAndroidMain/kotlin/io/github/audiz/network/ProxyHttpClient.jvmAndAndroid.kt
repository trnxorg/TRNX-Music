package io.github.audiz.network

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy

private fun OkHttpClient.Builder.route(settings: ProxySettings?) {
    val active = settings?.takeIf { it.isConfigured } ?: return
    val type = if (active.type == ProxyType.HTTP) Proxy.Type.HTTP else Proxy.Type.SOCKS
    proxy(Proxy(type, InetSocketAddress.createUnresolved(active.host, active.port)))
    if (active.username.isNotEmpty()) {
        require(type == Proxy.Type.HTTP) { "SOCKS5 поддерживается только без авторизации" }
        val basic = Credentials.basic(active.username, active.password)
        proxyAuthenticator { _, response ->
            if (response.request.header("Proxy-Authorization") != null) null
            else response.request.newBuilder().header("Proxy-Authorization", basic).build()
        }
    }
}

actual fun createPlatformHttpClient(
    proxy: ProxySettings?,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient {
    val settings = proxy
    return HttpClient(OkHttp) {
        engine { config { route(settings) } }
        configure()
    }
}

/** Rebuild the private client on route changes. Keep the system proxy and other apps untouched. */
class RoutedOkHttp(private val configure: OkHttpClient.Builder.() -> Unit) {
    private var current: OkHttpClient? = null
    private var applied: ProxySettings? = null

    @Synchronized
    fun client(): OkHttpClient {
        val proxy = CatalogNetwork.proxy
        current?.takeIf { applied == proxy }?.let { return it }
        val next = OkHttpClient.Builder().apply(configure).apply { route(proxy) }.build()
        current?.connectionPool?.evictAll()
        applied = proxy
        current = next
        return next
    }
}
