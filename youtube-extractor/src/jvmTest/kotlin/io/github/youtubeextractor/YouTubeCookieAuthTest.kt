package io.github.youtubeextractor

import io.github.youtubeextractor.innertube.YouTubeCookieAuth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeCookieAuthTest {
    @Test
    fun parsesRawCookieHeaderAndExtractsSapisid() {
        val session = YouTubeCookieAuth.parse("Cookie: VISITOR_INFO1_LIVE=abc; SAPISID=123/xyz; __Secure-3PAPISID=999/qwe")
        assertNotNull(session)
        assertEquals("VISITOR_INFO1_LIVE=abc; SAPISID=123/xyz; __Secure-3PAPISID=999/qwe", session.cookieHeader)
        assertEquals("999/qwe", session.sapisid)
    }

    @Test
    fun parsesNetscapeCookiesAndFiltersDomains() {
        val raw = """
            # Netscape HTTP Cookie File
            .example.com	TRUE	/	TRUE	1893456000	OTHER	skip
            .youtube.com	TRUE	/	TRUE	1893456000	SAPISID	sapi_val
            #HttpOnly_.youtube.com	TRUE	/	TRUE	1893456000	__Secure-3PSID	sid_val
            www.youtube.com	FALSE	/	TRUE	1893456000	PREF	tz=Asia
        """.trimIndent()

        val session = YouTubeCookieAuth.parse(raw)
        assertNotNull(session)
        assertEquals("SAPISID=sapi_val; __Secure-3PSID=sid_val; PREF=tz=Asia", session.cookieHeader)
        assertEquals("sapi_val", session.sapisid)
    }

    @Test
    fun buildsSapisidHashAuthorizationHeader() {
        val session = YouTubeCookieAuth.parse("SAPISID=test_sapisid")!!
        val header = YouTubeCookieAuth.buildAuthorizationHeader(
            session = session,
            origin = "https://www.youtube.com/",
            epochSeconds = 1700000000L,
        )
        assertNotNull(header)
        assertTrue(header.startsWith("SAPISIDHASH 1700000000_"))
        assertEquals("SAPISIDHASH 1700000000_".length + 40, header.length)
    }

    @Test
    fun returnsNullForBlankOrMissingSapisidAuth() {
        assertNull(YouTubeCookieAuth.parse("   "))
        val session = YouTubeCookieAuth.parse("PREF=f1=50000000")!!
        assertNull(YouTubeCookieAuth.buildAuthorizationHeader(session, "https://www.youtube.com", 1700000000L))
    }
}
