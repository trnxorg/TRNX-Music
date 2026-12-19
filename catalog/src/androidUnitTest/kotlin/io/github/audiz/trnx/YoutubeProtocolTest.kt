package io.github.audiz.trnx

import org.json.JSONObject
import kotlin.test.*

class YoutubeProtocolTest {
    @Test
    fun proxyArgumentsAreEncodedAndRestrictedToHosts() {
        val proxy = io.github.audiz.network.ProxySettings(
            enabled = true, host = "::1", port = 8000, username = "proxy user", password = "a@b#c:d",
        )
        assertEquals("http://proxy%20user:a%40b%23c%3Ad@[::1]:8000", YoutubeProtocol.proxyUrl(proxy))
        assertFailsWith<IllegalArgumentException> { YoutubeProtocol.proxyUrl(proxy.copy(host = "bad/url")) }
        assertFalse(proxy.toString().contains(proxy.password))
    }

    @Test
    fun extractsOnlyDownloadableFormatsOfTheSelectedVideoAndLanguage() {
        val id = "Abcdef123_-"
        val data = JSONObject("""
            {"id":"$id","duration":10,"language":"en","formats":[
                {"url":"https://a","protocol":"https","vcodec":"none","acodec":"opus","ext":"webm","filesize":200000},
                {"url":"https://b","protocol":"https","vcodec":"none","acodec":"mp4a.40.2","ext":"m4a","abr":128},
                {"url":"https://c","protocol":"https","vcodec":"vp9","acodec":"opus","ext":"webm"},
                {"url":"https://d","protocol":"https","vcodec":"none","acodec":"opus","ext":"webm","has_drm":true},
                {"url":"https://e","protocol":"https","vcodec":"none","acodec":"opus","ext":"webm","language":"es"},
                {"url":"http://f","protocol":"http","vcodec":"none","acodec":"opus","ext":"webm"}
            ]}
        """)
        val audio = YoutubeProtocol.audioStreams(data, id)
        assertEquals(listOf("https://a", "https://b"), audio.map { it.url })
        assertEquals(listOf(160000, 128000), audio.map { it.bitrate })
        assertFailsWith<IllegalArgumentException> { YoutubeProtocol.audioStreams(data, "Another_id1") }
    }

    @Test
    fun acceptsOneYoutubeVideoAndRejectsOtherOrigins() {
        val id = "Abcdef123_-"
        assertEquals(id, YoutubeProtocol.parseUrl("https://music.youtube.com/watch?v=$id"))
        assertEquals(id, YoutubeProtocol.parseUrl("https://youtu.be/$id?t=5"))
        assertFailsWith<IllegalArgumentException> { YoutubeProtocol.parseUrl("https://example.com/watch?v=$id") }
        assertFailsWith<IllegalArgumentException> { YoutubeProtocol.parseUrl("https://youtube.com/watch?v=$id&v=$id") }
        assertEquals("ytsearch20:Air", YoutubeProtocol.searchSpec("Air", 0).first)
    }

    @Test
    fun errorsDistinguishAccountAndRateLimit() {
        assertEquals("age_restricted", YoutubeProtocol.error("Please confirm your age").first)
        assertEquals("rate_limit", YoutubeProtocol.error("HTTP Error 429").first)
    }
}
