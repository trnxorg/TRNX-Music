package io.github.audiz.trnx

import org.jsoup.Jsoup
import kotlin.test.*

class SourceAdapterTest {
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
