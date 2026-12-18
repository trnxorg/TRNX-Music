package org.trnx.music.spotify

import org.junit.Assert.*
import org.junit.Test

class SpotifyLinksTest {
    @Test fun canonicalIdsAndLinks() {
        val id = "2up3OPMp9Tb4dAKM2erWXQ"
        val expected = "https://open.spotify.com/track/$id"
        assertEquals(expected, SpotifyLinks.forSearch("spotify:track:$id"))
        assertEquals(expected, SpotifyLinks.forSearch("$expected?si=discard"))
        assertEquals(expected, SpotifyLinks.forSearch("https://open.spotify.com/intl-de/track/$id"))
    }

    @Test fun queryIsOneEncodedPathComponent() {
        val root = "https://open.spotify.com/search/results"
        assertEquals("https://open.spotify.com/search", SpotifyLinks.forSearch(" "))
        assertEquals("$root/Daft%20Punk%2Fa%2Bb%23%3F", SpotifyLinks.forSearch(" Daft Punk/a+b#? "))
        assertTrue(SpotifyLinks.forSearch("javascript:alert(1)").startsWith("$root/javascript%3A"))
        assertTrue(SpotifyLinks.forSearch("https://open.spotify.com.evil").startsWith("$root/https%3A"))
    }
}
