package io.github.audiz.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RuTrackerSessionTest {
    @Test
    fun acceptsOnlyExplicitNonEmptySessionCookie() {
        assertEquals("bb_session=abc123", normalizeRuTrackerSessionCookie(" bb_session=abc123 "))
        assertEquals(
            "bb_session=abc123; cf_clearance=token",
            normalizeRuTrackerSessionCookie("Cookie: bb_session=abc123; cf_clearance=token"),
        )
        assertNull(normalizeRuTrackerSessionCookie(""))
        assertNull(normalizeRuTrackerSessionCookie("cf_clearance=token"))
        assertNull(normalizeRuTrackerSessionCookie("bb_session="))
        assertNull(normalizeRuTrackerSessionCookie("bb_session=abc\r\nCookie: other=value"))
    }

    @Test
    fun userAgentIsOptionalButMustBeSafeSingleLine() {
        val ua = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
        assertEquals(ua, io.github.audiz.fckcensor.TorrentSearch.normalizeRuTrackerUserAgent(" $ua "))
        assertNull(io.github.audiz.fckcensor.TorrentSearch.normalizeRuTrackerUserAgent(""))
        assertNull(io.github.audiz.fckcensor.TorrentSearch.normalizeRuTrackerUserAgent("Mozilla/5.0\r\nCookie: secret=value"))
        assertNull(io.github.audiz.fckcensor.TorrentSearch.normalizeRuTrackerUserAgent("Mozilla/5.0 (браузер)"))
    }
}
