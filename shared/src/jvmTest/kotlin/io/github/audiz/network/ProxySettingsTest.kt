package io.github.audiz.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProxySettingsTest {

    @Test
    fun parsesFullSocksUrlWithCredentials() {
        val parsed = parseProxyInput("socks5://alice:s3cr:et@proxy.example.com:1080/path")
        assertEquals(ProxyType.SOCKS5, parsed?.type)
        assertEquals("proxy.example.com", parsed?.host)
        assertEquals(1080, parsed?.port)
        assertEquals("alice", parsed?.username)
        assertEquals("s3cr:et", parsed?.password)
    }

    @Test
    fun parsesHttpHostPortAndIpv6() {
        val http = parseProxyInput("http://127.0.0.1:8080")
        assertEquals(ProxyType.HTTP, http?.type)
        assertEquals("127.0.0.1", http?.host)
        assertEquals(8080, http?.port)
        assertNull(http?.username)

        val bare = parseProxyInput("10.0.0.2:3128")
        assertNull(bare?.type)
        assertEquals("10.0.0.2", bare?.host)
        assertEquals(3128, bare?.port)

        val ipv6 = parseProxyInput("socks5://[::1]:1080")
        assertEquals(ProxyType.SOCKS5, ipv6?.type)
        assertEquals("::1", ipv6?.host)
        assertEquals(1080, ipv6?.port)
    }

    @Test
    fun rejectsInvalidProxyInputs() {
        assertNull(parseProxyInput(""))
        assertNull(parseProxyInput("ftp://127.0.0.1:8080"))
        assertNull(parseProxyInput("127.0.0.1:99999"))
        assertNull(parseProxyInput("127.0.0.1:0"))
        assertNull(parseProxyInput("http://"))
    }

    @Test
    fun routingScopeSeparatesExternalAndAllTraffic() {
        val externalOnly = ProxySettings(
            enabled = true,
            type = ProxyType.SOCKS5,
            host = "127.0.0.1",
            port = 1080,
            scope = ProxyScope.EXTERNAL_ONLY,
        )
        assertTrue(externalOnly.appliesToExternal())
        assertFalse(externalOnly.appliesToAll())

        val all = externalOnly.copy(scope = ProxyScope.ALL)
        assertTrue(all.appliesToExternal())
        assertTrue(all.appliesToAll())

        val disabled = all.copy(enabled = false)
        assertFalse(disabled.appliesToExternal())
        assertFalse(disabled.appliesToAll())
    }
}
