package io.github.audiz.fckcensor

import kotlinx.serialization.json.Json
import kotlin.test.*

class YtmDiscoveryTest {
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
