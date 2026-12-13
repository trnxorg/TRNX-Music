package io.github.audiz.trnx

import org.json.JSONObject
import org.jsoup.Jsoup
import kotlin.test.*

class SourceAdapterTest {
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

    @Test
    fun musicTopicsHaveStableKeysBeforeFetchingTorrentMetadata() {
        val input = Jsoup.parse("""
            <table id="tor-tbl">
                <tr><td class="f-name-col"><a href="viewforum.php?f=23">Music</a></td>
                <td><a class="tLink" href="viewtopic.php?t=456">Album</a></td>
                <td class="tor-size" data-ts_text="322"><a class="tr-dl"></a></td>
                <td></td><td></td><td></td><td>12</td></tr>
            </table>""")
        val row = parseMusicRows(input, setOf(23)).single()
        assertEquals("456", row.topicId)
        assertTrue(row.infoHash.isEmpty())
        assertEquals(322L, row.sizeBytes)
        assertEquals(12, row.seeds)
        assertTrue(parseMusicRows(input, setOf(22)).isEmpty())
    }

    @Test
    fun challengePageIsNotAnEmptySearch() {
        assertFailsWith<IllegalStateException> {
            parseMusicRows(Jsoup.parse("<html><title>Just a moment…</title></html>"), setOf(23))
        }
    }
}
