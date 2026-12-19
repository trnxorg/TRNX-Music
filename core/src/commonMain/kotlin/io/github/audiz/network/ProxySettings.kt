package io.github.audiz.network

import kotlinx.serialization.Serializable

@Serializable
enum class ProxyType {
    HTTP,
    SOCKS5,
}

@Serializable
enum class ProxyScope {
    EXTERNAL_ONLY,
    ALL,
}

@Serializable
data class ProxySettings(
    val enabled: Boolean = false,
    val type: ProxyType = ProxyType.HTTP,
    val host: String = "",
    val port: Int = DEFAULT_HTTP_PORT,
    val username: String = "",
    val password: String = "",
    val scope: ProxyScope = ProxyScope.EXTERNAL_ONLY,
) {
    val isConfigured: Boolean
        get() = enabled && validProxyHost(host) && port in 1..65535 &&
            (type != ProxyType.SOCKS5 || (username.isBlank() && password.isEmpty())) &&
            (username.isNotBlank() || password.isEmpty())

    fun appliesToExternal(): Boolean = isConfigured

    fun appliesToAll(): Boolean = isConfigured && scope == ProxyScope.ALL

    fun normalized(): ProxySettings = copy(
        host = host.trim(),
        username = username.trim(),
    )

    override fun toString() = "ProxySettings(enabled=$enabled, type=$type, scope=$scope)"

    companion object {
        const val DEFAULT_HTTP_PORT = 8080
        const val DEFAULT_SOCKS_PORT = 1080
    }
}

data class ParsedProxy(
    val type: ProxyType?,
    val host: String,
    val port: Int?,
    val username: String?,
    val password: String?,
)

private fun validProxyHost(host: String): Boolean {
    if (host.isBlank()) return false
    return if (':' in host) {
        host.count { it == ':' } >= 2 && host.all { it in "0123456789abcdefABCDEF:." }
    } else host.all { it.isLetterOrDigit() || it in ".-_" }
}

fun parseProxyInput(raw: String): ParsedProxy? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null

    var rest = trimmed
    var type: ProxyType? = null

    val schemeIdx = rest.indexOf("://")
    if (schemeIdx >= 0) {
        val scheme = rest.substring(0, schemeIdx).lowercase()
        type = when (scheme) {
            "http" -> ProxyType.HTTP
            "socks", "socks5", "socks5h" -> ProxyType.SOCKS5
            else -> return null
        }
        rest = rest.substring(schemeIdx + 3)
    }

    val slashIdx = rest.indexOf('/')
    if (slashIdx >= 0) {
        rest = rest.substring(0, slashIdx)
    }
    if (rest.isEmpty()) return null

    var username: String? = null
    var password: String? = null
    val atIdx = rest.lastIndexOf('@')
    if (atIdx >= 0) {
        val creds = rest.substring(0, atIdx)
        rest = rest.substring(atIdx + 1)
        val colonIdx = creds.indexOf(':')
        if (colonIdx >= 0) {
            username = creds.substring(0, colonIdx)
            password = creds.substring(colonIdx + 1)
        } else {
            username = creds
            password = ""
        }
    }

    if (rest.isEmpty()) return null

    val host: String
    val port: Int?
    if (rest.startsWith('[')) {
        val closeIdx = rest.indexOf(']')
        if (closeIdx <= 1) return null
        host = rest.substring(1, closeIdx)
        val after = rest.substring(closeIdx + 1)
        port = when {
            after.isEmpty() -> null
            after.startsWith(':') -> after.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            else -> return null
        }
    } else {
        val colonIdx = rest.lastIndexOf(':')
        if (colonIdx > 0 && rest.indexOf(':') == colonIdx) {
            val parsedPort = rest.substring(colonIdx + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            host = rest.substring(0, colonIdx)
            port = parsedPort
        } else if (colonIdx == -1) {
            host = rest
            port = null
        } else {
            return null
        }
    }

    if (!validProxyHost(host)) return null
    return ParsedProxy(
        type = type,
        host = host,
        port = port,
        username = username,
        password = password,
    )
}
