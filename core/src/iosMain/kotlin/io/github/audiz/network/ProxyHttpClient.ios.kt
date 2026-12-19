package io.github.audiz.network

import io.ktor.client.*
import io.ktor.client.engine.darwin.*

actual fun createPlatformHttpClient(
    proxy: ProxySettings?,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient {
    val active = proxy?.normalized()?.takeIf { it.isConfigured }
    return HttpClient(Darwin) {
        engine {
            if (active != null) {
                configureSession {
                    connectionProxyDictionary = buildDarwinProxyDictionary(active)
                }
            }
        }
        configure()
    }
}

private fun buildDarwinProxyDictionary(proxy: ProxySettings): Map<Any?, Any?> {
    val map = mutableMapOf<Any?, Any?>()
    when (proxy.type) {
        ProxyType.HTTP -> {
            map["HTTPEnable"] = 1
            map["HTTPProxy"] = proxy.host
            map["HTTPPort"] = proxy.port
            map["HTTPSEnable"] = 1
            map["HTTPSProxy"] = proxy.host
            map["HTTPSPort"] = proxy.port
            if (proxy.username.isNotEmpty()) {
                map["HTTPUser"] = proxy.username
                map["HTTPPassword"] = proxy.password
                map["HTTPSUser"] = proxy.username
                map["HTTPSPassword"] = proxy.password
            }
        }
        ProxyType.SOCKS5 -> {
            map["SOCKSEnable"] = 1
            map["SOCKSProxy"] = proxy.host
            map["SOCKSPort"] = proxy.port
            if (proxy.username.isNotEmpty()) {
                map["SOCKSUser"] = proxy.username
                map["SOCKSPassword"] = proxy.password
            }
        }
    }
    return map
}
