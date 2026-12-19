package io.github.audiz.fckcensor

import kotlinx.serialization.json.Json
import kotlin.test.*

class YtmDiscoveryTest {
    @Test
    fun radioHandlesDurationInSubtitleAndNestedArtwork() {
        val item = """{"playlistPanelVideoRenderer":{
            "videoId":" aB0123DEfg4 ","title":{"runs":[{"text":"Track"}]},
            "shortBylineText":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UC42"}}},
                {"text":" • "},{"text":"1:03:07"}]},
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"large"}]}}}
        }}"""
        val song = YtmDiscovery.radioTracks(Json.parseToJsonElement(item), "").single()
        assertEquals("aB0123DEfg4", song.videoId)
        assertEquals("Artist", song.artistName)
        assertEquals("UC42", song.artistBrowseId)
        assertEquals(3787L, song.durationSec)
        assertEquals("large", song.coverUrl)
    }

    @Test
    fun radioExplicitDurationWinsAndMinutesInTitleAreIgnored() {
        fun song(length: String) = YtmDiscovery.radioTracks(Json.parseToJsonElement("""
            {"playlistPanelVideoRenderer":{"videoId":"0123456789A","title":{"simpleText":"12:34"},
                "longBylineText":{"simpleText":"Artist • 3:14"},"lengthText":{"simpleText":"$length"}}}
        """), "").single()
        assertEquals(245L, song("4:05").durationSec)
        assertEquals(194L, song("").durationSec)
    }

    @Test
    fun radioSkipsSeedDuplicatesAndUnavailableTracks() {
        fun row(id: String, extra: String = "") = """{"playlistPanelVideoRenderer":{
            "title":{"simpleText":"Song"},"videoId":"$id","shortBylineText":{"runs":[{"text":"Artist"}]},
            "lengthText":{"simpleText":"3:02"},"thumbnail":{"thumbnails":[{"url":"cover"}]}$extra}}"""
        val seed = "abcdefghijk"
        val rows = listOf(row(seed), row("01234567890"), row("01234567890"),
            row("ABCDEFGHIJK", ""","isPlayable":false"""))
        val result = YtmDiscovery.radioTracks(Json.parseToJsonElement(rows.joinToString(",", "[", "]")), seed).single()
        assertEquals("01234567890", result.videoId)
        assertEquals("Artist", result.artistName)
        assertEquals("cover", result.coverUrl)
        assertEquals(182L, result.durationSec)
    }

    @Test
    fun playlistAndReleaseRoutesStaySeparate() {
        fun card(id: String) = """{"musicTwoRowItemRenderer":{"title":{"simpleText":"Same title"},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}}}}"""
        val root = Json.parseToJsonElement(listOf("VL123", "MPREb_42", "VL123", "UC123", "VL456")
            .joinToString(",", "[", "]") { card(it) })
        assertEquals(listOf("VL123","VL456"), YtmDiscovery.collections(root, true).map { it.browseId })
        assertEquals("MPREb_42", YtmDiscovery.collections(root, false).single().browseId)
    }
}
